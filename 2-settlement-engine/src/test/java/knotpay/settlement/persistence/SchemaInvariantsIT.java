package knotpay.settlement.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import knotpay.settlement.application.SettlementService;
import knotpay.settlement.domain.TransactionState;
import knotpay.settlement.domain.TransactionStateMachine;
import knotpay.settlement.support.PostgresIntegrationTest;
import knotpay.settlement.support.TestDatabase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Proves that critical invariants are enforced by PostgreSQL itself, not only by Java code. */
class SchemaInvariantsIT extends PostgresIntegrationTest {

    @Autowired
    SettlementService service;

    private UUID settledTransaction() {
        return service.submit(newKey(), command(1_000)).transaction().id();
    }

    private static String sqlState(Throwable t) {
        while (t != null) {
            if (t instanceof SQLException s) {
                return s.getSQLState();
            }
            t = t.getCause();
        }
        return null;
    }

    @Test
    void runtimeRoleCannotReadOrTouchFlywayHistory() {
        assertThatThrownBy(() -> jdbc.queryForList("SELECT version FROM knotpay.flyway_schema_history", String.class))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
    }

    @Test
    void flywayHistoryIsReadableByTheMigrator() throws SQLException {
        try (Connection c = TestDatabase.get().connectAsMigrator();
             Statement st = c.createStatement();
             var rs = st.executeQuery("SELECT version, success FROM flyway_schema_history ORDER BY installed_rank")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).isEqualTo("1");
            assertThat(rs.getBoolean(2)).isTrue();
        }
    }

    @Test
    void databaseTransitionTableMatchesTheJavaStateMachine() {
        Set<List<String>> db = new HashSet<>(jdbc.query("SELECT from_state, to_state FROM allowed_transition",
                (rs, n) -> List.of(rs.getString(1), rs.getString(2))));
        Set<List<String>> java = new HashSet<>();
        for (TransactionState from : TransactionState.values()) {
            for (TransactionState to : TransactionStateMachine.allowedTargets(from)) {
                java.add(List.of(from.name(), to.name()));
            }
        }
        assertThat(db).isEqualTo(java);

        Set<List<String>> dbStates = new HashSet<>(jdbc.query("SELECT code, terminal::text FROM transaction_state",
                (rs, n) -> List.of(rs.getString(1), rs.getString(2))));
        Set<List<String>> javaStates = new HashSet<>();
        for (TransactionState s : TransactionState.values()) {
            javaStates.add(List.of(s.name(), Boolean.toString(s.isTerminal())));
        }
        assertThat(dbStates).isEqualTo(javaStates);
    }

    @Test
    void runtimeRoleCannotUpdateOrDeleteHistory() {
        UUID id = settledTransaction();
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE transaction_state_history SET reason = 'rewritten' WHERE transaction_id = ?", id))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        assertThatThrownBy(() -> jdbc.update("DELETE FROM transaction_state_history WHERE transaction_id = ?", id))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        assertThatThrownBy(() -> jdbc.update("DELETE FROM simulated_transaction WHERE id = ?", id))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        assertThatThrownBy(() -> jdbc.update("UPDATE simulator_settlement SET outcome = 'VOIDED' WHERE transaction_id = ?", id))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
    }

    @Test
    void runtimeRoleCannotChangeImmutableBusinessColumns() {
        UUID id = settledTransaction();
        assertThatThrownBy(() -> jdbc.update("UPDATE simulated_transaction SET amount_minor = 1 WHERE id = ?", id))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        assertThatThrownBy(() -> jdbc.update("UPDATE simulated_transaction SET idempotency_key = 'other-key-123' WHERE id = ?", id))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
    }

    @Test
    void runtimeRoleCannotRunDdl() {
        assertThatThrownBy(() -> jdbc.execute("DROP TABLE transaction_state_history"))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
        assertThatThrownBy(() -> jdbc.execute("CREATE TABLE knotpay.sneaky (id int)"))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
    }

    @Test
    void historyIsAppendOnlyEvenForTheSchemaOwner() throws SQLException {
        UUID id = settledTransaction();
        try (Connection c = TestDatabase.get().connectAsMigrator();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE transaction_state_history SET reason = 'rewritten' WHERE transaction_id = ?")) {
            ps.setObject(1, id);
            assertThatThrownBy(ps::executeUpdate).hasMessageContaining("append-only");
        }
        try (Connection c = TestDatabase.get().connectAsMigrator();
             PreparedStatement ps = c.prepareStatement("DELETE FROM simulated_transaction WHERE id = ?")) {
            ps.setObject(1, id);
            assertThatThrownBy(ps::executeUpdate).hasMessageContaining("never deleted");
        }
    }

    @Test
    void settledTransactionCannotBeRewrittenOrSettledTwice() {
        UUID id = settledTransaction();
        // SETTLED -> anything is refused by the trigger.
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE simulated_transaction SET status = 'FAILED', version = version + 1 WHERE id = ?", id))
                .hasMessageContaining("invalid transition SETTLED -> FAILED");
        // A second SETTLED history entry is refused by the partial unique index / FK.
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO transaction_state_history (transaction_id, sequence_no, from_state, to_state, actor)
                VALUES (?, 6, 'RECONCILIATION_REQUIRED', 'SETTLED', 'test')""", id))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23505"));
        // Version-preserving rewrite of the outcome reason is still possible only on lifecycle columns,
        // but cannot fake a state change without history:
        assertThat(repository.findById(id).orElseThrow().status()).isEqualTo(TransactionState.SETTLED);
    }

    @Test
    void stateChangeWithoutHistoryCannotCommit() throws SQLException {
        TransactionRecord t = service.submit(newKey(), command(2_077)).transaction(); // RECONCILIATION_REQUIRED
        try (Connection c = TestDatabase.get().connectAsApp()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE simulated_transaction SET status = 'SETTLED', version = version + 1 WHERE id = ?")) {
                ps.setObject(1, t.id());
                assertThat(ps.executeUpdate()).isEqualTo(1); // allowed transition, but no history row
            }
            assertThatThrownBy(c::commit).hasMessageContaining("inconsistent");
        }
        assertThat(repository.findById(t.id()).orElseThrow().status())
                .isEqualTo(TransactionState.RECONCILIATION_REQUIRED);
        assertHistoryConsistent(t.id());
    }

    @Test
    void historyWithoutStateChangeCannotCommit() throws SQLException {
        TransactionRecord t = service.submit(newKey(), command(3_077)).transaction(); // RECONCILIATION_REQUIRED
        try (Connection c = TestDatabase.get().connectAsApp()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("""
                    INSERT INTO transaction_state_history (transaction_id, sequence_no, from_state, to_state, actor)
                    VALUES (?, ?, 'RECONCILIATION_REQUIRED', 'SETTLED', 'test')""")) {
                ps.setObject(1, t.id());
                ps.setInt(2, t.version() + 1);
                ps.executeUpdate();
            }
            assertThatThrownBy(c::commit).hasMessageContaining("inconsistent");
        }
        assertHistoryConsistent(t.id());
    }

    @Test
    void transactionsCannotBeInsertedPastTheInitialState() throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection c = TestDatabase.get().connectAsApp()) {
            c.setAutoCommit(false);
            // A fabricated, otherwise self-consistent SETTLED row with a two-entry history.
            try (PreparedStatement ps = c.prepareStatement("""
                    INSERT INTO simulated_transaction (id, idempotency_key, request_fingerprint, payer_ref, payee_ref,
                        amount_minor, currency, status, version, simulation_id)
                    VALUES (?, ?, ?, 'acct_a', 'acct_b', 100, 'BRL', 'SETTLED', 2, ?)""")) {
                ps.setObject(1, id);
                ps.setString(2, newKey());
                ps.setString(3, "c".repeat(64));
                ps.setObject(4, UUID.randomUUID());
                assertThatThrownBy(ps::executeUpdate)
                        .hasMessageContaining("must start as RECEIVED")
                        .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23514"));
            }
            c.rollback();
        }
        assertThat(repository.findById(id)).isEmpty();
    }

    @Test
    void historyMustFormAnUnbrokenChain() throws SQLException {
        TransactionRecord t = service.submit(newKey(), command(5_077)).transaction(); // RECONCILIATION_REQUIRED
        try (Connection c = TestDatabase.get().connectAsApp()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE simulated_transaction SET status = 'SETTLED', version = version + 1 WHERE id = ?")) {
                ps.setObject(1, t.id());
                ps.executeUpdate();
            }
            // PROCESSING -> SETTLED is an allowed edge, but the previous entry ended in RECONCILIATION_REQUIRED.
            try (PreparedStatement ps = c.prepareStatement("""
                    INSERT INTO transaction_state_history (transaction_id, sequence_no, from_state, to_state, actor)
                    VALUES (?, ?, 'PROCESSING', 'SETTLED', 'test')""")) {
                ps.setObject(1, t.id());
                ps.setInt(2, t.version() + 1);
                ps.executeUpdate();
            }
            assertThatThrownBy(c::commit).hasMessageContaining("broken transition chain");
        }
        assertThat(repository.findById(t.id()).orElseThrow().status())
                .isEqualTo(TransactionState.RECONCILIATION_REQUIRED);
        assertHistoryConsistent(t.id());
    }

    @Test
    void versionMustAdvanceByExactlyOnePerTransition() {
        TransactionRecord t = service.submit(newKey(), command(4_077)).transaction();
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE simulated_transaction SET status = 'SETTLED', version = version + 2 WHERE id = ?", t.id()))
                .hasMessageContaining("increment version by exactly 1");
    }

    @Test
    void checkConstraintsRejectInvalidRows() {
        UUID id = UUID.randomUUID();
        String insert = """
                INSERT INTO simulated_transaction (id, idempotency_key, request_fingerprint, simulated, payer_ref,
                    payee_ref, amount_minor, currency, status, version)
                VALUES (?, ?, ?, ?, 'acct_a', 'acct_b', ?, ?, 'RECEIVED', 1)""";
        String fp = "a".repeat(64);
        // Not simulated.
        assertThatThrownBy(() -> jdbc.update(insert, id, newKey(), fp, false, 100L, "BRL"))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23514"));
        // Non-positive amount.
        assertThatThrownBy(() -> jdbc.update(insert, id, newKey(), fp, true, 0L, "BRL"))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23514"));
        // Bad currency.
        assertThatThrownBy(() -> jdbc.update(insert, id, newKey(), fp, true, 100L, "brl"))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23514"));
    }

    @Test
    void duplicateIdempotencyKeyIsRefusedByTheDatabase() {
        String key = newKey();
        service.submit(key, command(500));
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO simulated_transaction (id, idempotency_key, request_fingerprint, payer_ref,
                    payee_ref, amount_minor, currency, status, version)
                VALUES (?, ?, ?, 'acct_a', 'acct_b', 500, 'BRL', 'RECEIVED', 1)""",
                UUID.randomUUID(), key, "b".repeat(64)))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23505"));
    }

    @Test
    void simulatorAllowsOnlyOneSettlementRecordPerTransaction() {
        UUID id = settledTransaction();
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO simulator_settlement (simulation_id, transaction_id, outcome, amount_minor, currency)
                VALUES (?, ?, 'SETTLED', 1000, 'BRL')""", UUID.randomUUID(), id))
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23505"));
    }
}
