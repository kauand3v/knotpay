package knotpay.settlement.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import knotpay.settlement.domain.StateChangedV1;
import knotpay.settlement.domain.TransactionState;
import knotpay.settlement.support.TestDatabase;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Migrations on an empty database and on a version 1 database that already holds data. */
@Tag("postgres")
class MigrationIT {

    private static final String[] TABLES = {"simulated_transaction", "transaction_state_history", "simulator_settlement"};

    private static Flyway flyway(TestDatabase db, String target) {
        return Flyway.configure()
                .dataSource(db.url(), TestDatabase.MIGRATOR_USER, TestDatabase.MIGRATOR_PASSWORD)
                .schemas("knotpay").defaultSchema("knotpay").createSchemas(false)
                .placeholders(Map.of("app_role", TestDatabase.APP_USER))
                .target(MigrationVersion.fromVersion(target)).load();
    }

    private static List<String> dump(Connection c, String table) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT x::text FROM " + table + " x ORDER BY 1")) {
            while (rs.next()) {
                rows.add(rs.getString(1));
            }
        }
        return rows;
    }

    @Test
    void emptyDatabaseMigratesOnceAndASecondRunDoesNothing() {
        TestDatabase db = TestDatabase.fresh();
        assertThat(flyway(db, "2").migrate().migrationsExecuted).isEqualTo(2);
        assertThat(flyway(db, "2").migrate().migrationsExecuted).isZero();
        flyway(db, "2").validate();
    }

    @Test
    void versionOneDataSurvivesTheUpgradeAndGetsItsEvents() throws SQLException {
        TestDatabase db = TestDatabase.fresh();
        flyway(db, "1").migrate();
        List<List<String>> before = new ArrayList<>();
        try (Connection app = db.connectAsApp()) {
            // Written the way version 1 wrote it: one settled and one rejected transaction.
            app.setAutoCommit(false);
            try (Statement st = app.createStatement()) {
                st.execute("""
                        INSERT INTO simulated_transaction (id, idempotency_key, request_fingerprint, payer_ref, payee_ref,
                            amount_minor, currency, status, version)
                        VALUES ('00000000-0000-0000-0000-00000000000a', 'upgrade-key-a', repeat('a', 64), 'p', 'q',
                                1234, 'BRL', 'RECEIVED', 1),
                               ('00000000-0000-0000-0000-00000000000b', 'upgrade-key-b', repeat('b', 64), 'p', 'q',
                                99, 'JPY', 'RECEIVED', 1);
                        INSERT INTO transaction_state_history (transaction_id, sequence_no, from_state, to_state, actor)
                        VALUES ('00000000-0000-0000-0000-00000000000a', 1, NULL, 'RECEIVED', 'api'),
                               ('00000000-0000-0000-0000-00000000000b', 1, NULL, 'RECEIVED', 'api')""");
                String[] path = {"VALIDATED", "ACCEPTED", "PROCESSING", "SETTLED"};
                String from = "RECEIVED";
                for (int i = 0; i < path.length; i++) {
                    step(st, "00000000-0000-0000-0000-00000000000a", i + 2, from, path[i]);
                    from = path[i];
                }
                step(st, "00000000-0000-0000-0000-00000000000b", 2, "RECEIVED", "REJECTED");
            }
            app.commit();
            for (String table : TABLES) {
                before.add(dump(app, table));
            }
            app.commit();
        }

        assertThat(flyway(db, "2").migrate().migrationsExecuted).isEqualTo(1);

        try (Connection app = db.connectAsApp(); Statement st = app.createStatement()) {
            for (int i = 0; i < TABLES.length; i++) {
                assertThat(dump(app, TABLES[i])).as(TABLES[i]).isEqualTo(before.get(i));
            }
            List<StateChangedV1> events = new ArrayList<>();
            try (ResultSet rs = st.executeQuery("""
                    SELECT e.payload FROM transaction_event e JOIN event_delivery d ON d.event_id = e.event_id
                     WHERE d.status = 'PENDING' AND e.event_type = 'simulated-transaction.state-changed'
                       AND e.schema_version = 1 ORDER BY e.transaction_id, e.sequence_no""")) {
                while (rs.next()) {
                    events.add(StateChangedV1.fromJson(rs.getString(1)));
                }
            }
            assertThat(events).hasSize(7);
            assertThat(events.get(0).fromState()).isNull();
            assertThat(events.get(4)).isEqualTo(new StateChangedV1(true,
                    java.util.UUID.fromString("00000000-0000-0000-0000-00000000000a"), 5, TransactionState.PROCESSING,
                    TransactionState.SETTLED, "q", 1234, "BRL"));
        }
    }

    private static void step(Statement st, String id, int sequence, String from, String to) throws SQLException {
        st.execute("UPDATE simulated_transaction SET status = '" + to + "', version = " + sequence
                + ("PROCESSING".equals(to) ? ", simulation_id = gen_random_uuid()" : "") + " WHERE id = '" + id + "'");
        st.execute("INSERT INTO transaction_state_history (transaction_id, sequence_no, from_state, to_state, actor)"
                + " VALUES ('" + id + "', " + sequence + ", '" + from + "', '" + to + "', 'engine')");
    }
}
