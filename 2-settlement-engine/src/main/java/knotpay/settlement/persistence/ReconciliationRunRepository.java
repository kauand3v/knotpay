package knotpay.settlement.persistence;

import java.math.BigInteger;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** JDBC access to reconciliation runs. A run only reads payments; it writes nothing but its own result. */
@Repository
public class ReconciliationRunRepository {

    /**
     * Pairs both sides by transaction and names the first difference found, in this order: missing
     * record, unresolved, status, identifier, currency, amount. A rejected transaction must have no
     * simulator record. The simulator cannot hold two records for one transaction, because its table
     * has a unique constraint on the transaction id.
     */
    private static final String COMPARISON = """
            WITH comparison AS (
                SELECT coalesce(t.id, s.transaction_id) AS transaction_id, t.status, s.outcome,
                       t.amount_minor AS engine_amount, s.amount_minor AS simulator_amount,
                       t.currency AS engine_currency, s.currency AS simulator_currency,
                       CASE
                           WHEN t.id IS NULL THEN 'MISSING_IN_ENGINE'
                           WHEN NOT st.terminal THEN 'UNRESOLVED'
                           WHEN t.status = 'REJECTED' AND s.simulation_id IS NULL THEN 'MATCHED'
                           WHEN s.simulation_id IS NULL THEN 'MISSING_IN_SIMULATOR'
                           WHEN NOT ((t.status = 'SETTLED' AND s.outcome = 'SETTLED')
                                  OR (t.status = 'FAILED' AND s.outcome IN ('DECLINED', 'VOIDED')))
                               THEN 'STATUS_MISMATCH'
                           WHEN t.simulation_id IS DISTINCT FROM s.simulation_id THEN 'IDENTIFIER_MISMATCH'
                           WHEN t.currency <> s.currency THEN 'CURRENCY_MISMATCH'
                           WHEN t.amount_minor <> s.amount_minor THEN 'AMOUNT_MISMATCH'
                           ELSE 'MATCHED'
                       END AS finding
                  FROM simulated_transaction t
                  JOIN transaction_state st ON st.code = t.status
                  FULL JOIN simulator_settlement s ON s.transaction_id = t.id)
            """;

    private static final String RUN_COLUMNS =
            "SELECT id, snapshot_at, compared_count, matched_count, unresolved_count, discrepancy_count"
                    + " FROM reconciliation_run";

    private final JdbcTemplate jdbc;

    public ReconciliationRunRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Must run in one REPEATABLE READ transaction, so that all statements see the same snapshot. */
    public void execute(UUID runId) {
        jdbc.update(COMPARISON + """
                        INSERT INTO reconciliation_run
                            (id, snapshot_at, compared_count, matched_count, unresolved_count, discrepancy_count)
                        SELECT ?, now(), count(*),
                               count(*) FILTER (WHERE finding = 'MATCHED'),
                               count(*) FILTER (WHERE finding = 'UNRESOLVED'),
                               count(*) FILTER (WHERE finding NOT IN ('MATCHED', 'UNRESOLVED'))
                          FROM comparison""", runId);
        jdbc.update(COMPARISON + """
                        INSERT INTO reconciliation_finding
                            (run_id, transaction_id, finding, engine_status, simulator_outcome, engine_amount_minor,
                             simulator_amount_minor, engine_currency, simulator_currency)
                        SELECT ?, transaction_id, finding, status, outcome, engine_amount, simulator_amount,
                               engine_currency, simulator_currency
                          FROM comparison WHERE finding <> 'MATCHED'""", runId);
        jdbc.update("""
                        INSERT INTO reconciliation_run_total
                            (run_id, currency, engine_count, engine_amount_minor, simulator_count, simulator_amount_minor)
                        SELECT ?, coalesce(e.currency, s.currency), coalesce(e.n, 0), coalesce(e.amount, 0),
                               coalesce(s.n, 0), coalesce(s.amount, 0)
                          FROM (SELECT currency, count(*) AS n, sum(amount_minor) AS amount
                                  FROM simulated_transaction WHERE status = 'SETTLED' GROUP BY currency) e
                          FULL JOIN (SELECT currency, count(*) AS n, sum(amount_minor) AS amount
                                       FROM simulator_settlement WHERE outcome = 'SETTLED' GROUP BY currency) s
                            ON s.currency = e.currency""", runId);
    }

    public Optional<ReconciliationRun> find(UUID runId) {
        return jdbc.query(RUN_COLUMNS + " WHERE id = ?", this::mapRun, runId).stream().findFirst();
    }

    /** Most recent runs first. */
    public List<ReconciliationRun> latest(int limit) {
        return jdbc.query(RUN_COLUMNS + " ORDER BY snapshot_at DESC, id LIMIT ?", this::mapRun, limit);
    }

    /** Discrepancies before unresolved entries, so that a limit never hides a discrepancy behind them. */
    public List<ReconciliationRun.Finding> findings(UUID runId, int limit) {
        return jdbc.query("""
                        SELECT transaction_id, finding, engine_status, simulator_outcome, engine_amount_minor,
                               simulator_amount_minor, engine_currency, simulator_currency
                          FROM reconciliation_finding
                         WHERE run_id = ?
                         ORDER BY finding = 'UNRESOLVED', finding, transaction_id
                         LIMIT ?""",
                (rs, n) -> new ReconciliationRun.Finding(rs.getObject("transaction_id", UUID.class),
                        rs.getString("finding"), rs.getString("engine_status"), rs.getString("simulator_outcome"),
                        rs.getObject("engine_amount_minor", Long.class),
                        rs.getObject("simulator_amount_minor", Long.class), rs.getString("engine_currency"),
                        rs.getString("simulator_currency")),
                runId, limit);
    }

    private ReconciliationRun mapRun(ResultSet rs, int n) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        return new ReconciliationRun(id, rs.getObject("snapshot_at", OffsetDateTime.class),
                rs.getLong("compared_count"), rs.getLong("matched_count"), rs.getLong("unresolved_count"),
                rs.getLong("discrepancy_count"), totals(id));
    }

    private List<ReconciliationRun.Total> totals(UUID runId) {
        return jdbc.query("""
                        SELECT currency, engine_count, engine_amount_minor, simulator_count, simulator_amount_minor
                          FROM reconciliation_run_total WHERE run_id = ? ORDER BY currency""",
                (rs, n) -> new ReconciliationRun.Total(rs.getString("currency"), rs.getLong("engine_count"),
                        integer(rs, "engine_amount_minor"), rs.getLong("simulator_count"),
                        integer(rs, "simulator_amount_minor")),
                runId);
    }

    private static BigInteger integer(ResultSet rs, String column) throws SQLException {
        return rs.getBigDecimal(column).toBigIntegerExact();
    }
}
