package knotpay.settlement.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import knotpay.settlement.domain.SubmitTransactionCommand;
import knotpay.settlement.domain.TransactionState;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * JDBC access to simulated transactions and their state history.
 *
 * <p>All SQL uses bind parameters; no value is ever concatenated into a statement. Methods that
 * write expect to run inside a transaction opened by the application layer.
 */
@Repository
public class TransactionRepository {

    private static final String COLUMNS = """
            id, idempotency_key, request_fingerprint, simulated, payer_ref, payee_ref,
            amount_minor, currency, reference, status, version, simulation_id, outcome_reason,
            created_at, updated_at""";

    private static final RowMapper<TransactionRecord> TRANSACTION = TransactionRepository::mapTransaction;
    private static final RowMapper<StateHistoryEntry> HISTORY = TransactionRepository::mapHistory;

    private final JdbcTemplate jdbc;

    public TransactionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Inserts a new RECEIVED transaction unless the idempotency key is already taken.
     *
     * <p>{@code ON CONFLICT DO NOTHING} on the unique key makes concurrent first requests safe: a
     * second inserter blocks until the first one commits or rolls back, then either sees the
     * conflict (returns empty) or succeeds (if the first rolled back).
     *
     * @return the new id, or empty if a transaction with this key already exists
     */
    public Optional<UUID> insertReceivedIfAbsent(UUID id, String idempotencyKey, String fingerprint,
                                                 SubmitTransactionCommand c) {
        List<UUID> ids = jdbc.query("""
                        INSERT INTO simulated_transaction
                            (id, idempotency_key, request_fingerprint, simulated, payer_ref, payee_ref,
                             amount_minor, currency, reference, status, version)
                        VALUES (?, ?, ?, true, ?, ?, ?, ?, ?, ?, 1)
                        ON CONFLICT (idempotency_key) DO NOTHING
                        RETURNING id""",
                (rs, n) -> rs.getObject(1, UUID.class),
                id, idempotencyKey, fingerprint, c.payerRef(), c.payeeRef(), c.amountMinor(),
                c.currency(), c.reference(), TransactionState.RECEIVED.name());
        return ids.stream().findFirst();
    }

    public Optional<TransactionRecord> findById(UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM simulated_transaction WHERE id = ?", TRANSACTION, id)
                .stream().findFirst();
    }

    public Optional<TransactionRecord> findByIdempotencyKey(String key) {
        return jdbc.query("SELECT " + COLUMNS + " FROM simulated_transaction WHERE idempotency_key = ?",
                TRANSACTION, key).stream().findFirst();
    }

    /** Reads and row-locks a transaction ({@code SELECT ... FOR UPDATE}) until the surrounding transaction ends. */
    public Optional<TransactionRecord> lockById(UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM simulated_transaction WHERE id = ? FOR UPDATE",
                TRANSACTION, id).stream().findFirst();
    }

    /**
     * Compare-and-set state update. {@code updated_at} uses {@code clock_timestamp()}, the time of
     * the state change itself, not {@code now()}, which is the start of the database transaction
     * (possibly long before, if the transaction waited on a lock); staleness checks rely on it.
     *
     * <p>The {@code version} predicate is a second line of defence in
     * case a caller forgot to lock the row; the database trigger validates the transition itself.
     */
    public void updateState(TransactionRecord current, TransactionState next, UUID simulationId,
                            String outcomeReason) {
        int updated = jdbc.update("""
                        UPDATE simulated_transaction
                           SET status = ?, version = ?, simulation_id = ?, outcome_reason = ?, updated_at = clock_timestamp()
                         WHERE id = ? AND version = ? AND status = ?""",
                next.name(), current.version() + 1, simulationId, outcomeReason,
                current.id(), current.version(), current.status().name());
        if (updated != 1) {
            throw new OptimisticLockingFailureException(
                    "Transaction " + current.id() + " changed concurrently (expected version "
                            + current.version() + ")");
        }
    }

    public void appendHistory(UUID transactionId, int sequenceNo, TransactionState from,
                              TransactionState to, String reason, String actor) {
        jdbc.update("""
                        INSERT INTO transaction_state_history
                            (transaction_id, sequence_no, from_state, to_state, reason, actor)
                        VALUES (?, ?, ?, ?, ?, ?)""",
                transactionId, sequenceNo, from == null ? null : from.name(), to.name(), reason, actor);
    }

    public List<StateHistoryEntry> history(UUID transactionId) {
        return jdbc.query("""
                        SELECT transaction_id, sequence_no, from_state, to_state, reason, actor, recorded_at
                          FROM transaction_state_history
                         WHERE transaction_id = ?
                         ORDER BY sequence_no""",
                HISTORY, transactionId);
    }

    /** Ids of transactions awaiting reconciliation, or stuck in PROCESSING for longer than {@code staleAfter}. */
    public List<UUID> findReconciliationCandidates(Duration staleAfter, int limit) {
        return jdbc.query("""
                        SELECT id FROM simulated_transaction
                         WHERE status = 'RECONCILIATION_REQUIRED'
                            OR (status = 'PROCESSING' AND updated_at <= now() - make_interval(secs => ?))
                         ORDER BY updated_at
                         LIMIT ?""",
                (rs, n) -> rs.getObject(1, UUID.class),
                (double) staleAfter.toMillis() / 1000.0, limit);
    }

    /** True if the transaction has been in PROCESSING for at least {@code staleAfter} (database clock). */
    public boolean isProcessingStale(UUID id, Duration staleAfter) {
        Boolean stale = jdbc.queryForObject("""
                        SELECT status = 'PROCESSING' AND updated_at <= now() - make_interval(secs => ?)
                          FROM simulated_transaction WHERE id = ?""",
                Boolean.class, (double) staleAfter.toMillis() / 1000.0, id);
        return Boolean.TRUE.equals(stale);
    }

    private static TransactionRecord mapTransaction(ResultSet rs, int n) throws SQLException {
        return new TransactionRecord(
                rs.getObject("id", UUID.class),
                rs.getString("idempotency_key"),
                rs.getString("request_fingerprint"),
                rs.getBoolean("simulated"),
                rs.getString("payer_ref"),
                rs.getString("payee_ref"),
                rs.getLong("amount_minor"),
                rs.getString("currency"),
                rs.getString("reference"),
                TransactionState.valueOf(rs.getString("status")),
                rs.getInt("version"),
                rs.getObject("simulation_id", UUID.class),
                rs.getString("outcome_reason"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    private static StateHistoryEntry mapHistory(ResultSet rs, int n) throws SQLException {
        String from = rs.getString("from_state");
        return new StateHistoryEntry(
                rs.getObject("transaction_id", UUID.class),
                rs.getInt("sequence_no"),
                from == null ? null : TransactionState.valueOf(from),
                TransactionState.valueOf(rs.getString("to_state")),
                rs.getString("reason"),
                rs.getString("actor"),
                rs.getObject("recorded_at", OffsetDateTime.class));
    }
}
