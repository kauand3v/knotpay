package knotpay.settlement.persistence;

import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Counts for operators. */
@Repository
public class OperationsRepository {

    private final JdbcTemplate jdbc;

    public OperationsRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Long> transactionsByStatus() {
        return counts("""
                SELECT s.code, count(t.id) FROM transaction_state s
                  LEFT JOIN simulated_transaction t ON t.status = s.code GROUP BY s.code""");
    }

    public Map<String, Long> deliveriesByStatus() {
        return counts("""
                SELECT s.code, count(d.event_id) FROM (VALUES ('PENDING'), ('DELIVERED'), ('DEAD')) s (code)
                  LEFT JOIN event_delivery d ON d.status = s.code GROUP BY s.code""");
    }

    private Map<String, Long> counts(String sql) {
        Map<String, Long> result = new TreeMap<>();
        jdbc.query(sql, rs -> {
            result.put(rs.getString(1), rs.getLong(2));
        });
        return result;
    }
}
