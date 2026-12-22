package knotpay.settlement.persistence;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** JDBC access to the append-only {@code reconciliation_attempt} table. */
@Repository
public class ReconciliationAttemptRepository {

    private final JdbcTemplate jdbc;

    public ReconciliationAttemptRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The caller must hold the row lock of the transaction, which keeps {@code attempt_no} gap-free. */
    public void append(UUID transactionId, String action, String initiatedBy, String error) {
        jdbc.update("""
                        INSERT INTO reconciliation_attempt (transaction_id, attempt_no, action, initiated_by, error)
                        SELECT ?, coalesce(max(attempt_no), 0) + 1, ?, ?, ?
                          FROM reconciliation_attempt WHERE transaction_id = ?""",
                transactionId, action, initiatedBy, error, transactionId);
    }

    public List<ReconciliationAttempt> of(UUID transactionId) {
        return jdbc.query("""
                        SELECT attempt_no, action, initiated_by, error, attempted_at
                          FROM reconciliation_attempt WHERE transaction_id = ? ORDER BY attempt_no""",
                (rs, n) -> new ReconciliationAttempt(rs.getInt("attempt_no"), rs.getString("action"),
                        rs.getString("initiated_by"), rs.getString("error"),
                        rs.getObject("attempted_at", OffsetDateTime.class)),
                transactionId);
    }
}
