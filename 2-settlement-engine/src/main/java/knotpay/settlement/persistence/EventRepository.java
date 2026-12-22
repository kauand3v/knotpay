package knotpay.settlement.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import knotpay.settlement.domain.StateChangedV1;
import knotpay.settlement.domain.TransactionEvent;
import knotpay.settlement.domain.TransactionState;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** JDBC access to the transactional outbox ({@code transaction_event}) and its delivery state. */
@Repository
public class EventRepository {

    private static final String VIEW = """
            SELECT e.event_id, e.transaction_id, e.sequence_no, h.to_state, e.event_type, e.schema_version,
                   d.status, d.attempts, d.replay_count, d.last_error, e.created_at, d.next_attempt_at, d.delivered_at
              FROM transaction_event e
              JOIN event_delivery d ON d.event_id = e.event_id
              JOIN transaction_state_history h
                ON h.transaction_id = e.transaction_id AND h.sequence_no = e.sequence_no
            """;

    private final JdbcTemplate jdbc;

    public EventRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Writes the event of one state change. Must run in the database transaction of that change. */
    public void append(StateChangedV1 e) {
        UUID eventId = UUID.randomUUID();
        jdbc.update("""
                        INSERT INTO transaction_event
                            (event_id, transaction_id, sequence_no, event_type, schema_version, payload)
                        VALUES (?, ?, ?, ?, ?, ?::jsonb)""",
                eventId, e.transactionId(), e.sequenceNo(), StateChangedV1.TYPE, StateChangedV1.VERSION, e.toJson());
        jdbc.update("INSERT INTO event_delivery (event_id) VALUES (?)", eventId);
    }

    /**
     * Leases up to {@code limit} due events and counts the attempt. {@code SKIP LOCKED} lets several
     * dispatchers work at once without waiting for each other. A lease that expired, because its
     * holder crashed, can be claimed again.
     */
    public List<ClaimedEvent> claimDue(int limit, Duration lease) {
        UUID token = UUID.randomUUID();
        return jdbc.query("""
                        WITH due AS MATERIALIZED (
                            SELECT event_id FROM event_delivery
                             WHERE status = 'PENDING'
                               AND next_attempt_at <= clock_timestamp()
                               AND (lease_until IS NULL OR lease_until <= clock_timestamp())
                             ORDER BY next_attempt_at
                             LIMIT ?
                               FOR UPDATE SKIP LOCKED),
                        claimed AS (
                            UPDATE event_delivery d
                               SET attempts = d.attempts + 1, lease_token = ?,
                                   lease_until = clock_timestamp() + make_interval(secs => ?)
                              FROM due WHERE d.event_id = due.event_id
                            RETURNING d.event_id, d.attempts, d.replay_count, d.next_attempt_at)
                        SELECT e.event_id, e.transaction_id, e.sequence_no, e.event_type, e.schema_version,
                               e.payload, c.attempts, c.replay_count
                          FROM claimed c JOIN transaction_event e ON e.event_id = c.event_id
                         ORDER BY c.next_attempt_at, e.transaction_id, e.sequence_no""",
                (rs, n) -> new ClaimedEvent(
                        new TransactionEvent(rs.getObject("event_id", UUID.class),
                                rs.getObject("transaction_id", UUID.class), rs.getInt("sequence_no"),
                                rs.getString("event_type"), rs.getInt("schema_version"), rs.getString("payload")),
                        token, rs.getInt("attempts"), rs.getInt("replay_count")),
                limit, token, seconds(lease));
    }

    /** @return false if the lease was lost meanwhile, in which case nothing changed */
    public boolean markDelivered(ClaimedEvent c) {
        return jdbc.update("""
                        UPDATE event_delivery
                           SET status = 'DELIVERED', delivered_at = clock_timestamp(), last_error = NULL,
                               lease_token = NULL, lease_until = NULL
                         WHERE event_id = ? AND lease_token = ?""",
                c.event().eventId(), c.leaseToken()) == 1;
    }

    /** @return false if the lease was lost meanwhile, in which case nothing changed */
    public boolean scheduleRetry(ClaimedEvent c, Duration delay, String error) {
        return jdbc.update("""
                        UPDATE event_delivery
                           SET next_attempt_at = clock_timestamp() + make_interval(secs => ?), last_error = ?,
                               lease_token = NULL, lease_until = NULL
                         WHERE event_id = ? AND lease_token = ?""",
                seconds(delay), error, c.event().eventId(), c.leaseToken()) == 1;
    }

    /** @return false if the lease was lost meanwhile, in which case nothing changed */
    public boolean markDead(ClaimedEvent c, String error) {
        return jdbc.update("""
                        UPDATE event_delivery
                           SET status = 'DEAD', last_error = ?, lease_token = NULL, lease_until = NULL
                         WHERE event_id = ? AND lease_token = ?""",
                error, c.event().eventId(), c.leaseToken()) == 1;
    }

    /** Returns a dead letter to the queue with a fresh set of attempts. False if it is not a dead letter. */
    public boolean replay(UUID eventId) {
        return jdbc.update("""
                        UPDATE event_delivery
                           SET status = 'PENDING', attempts = 0, next_attempt_at = clock_timestamp(),
                               replay_count = replay_count + 1, last_replayed_at = clock_timestamp()
                         WHERE event_id = ? AND status = 'DEAD'""", eventId) == 1;
    }

    public Optional<EventDeliveryRecord> findDelivery(UUID eventId) {
        return jdbc.query(VIEW + " WHERE e.event_id = ?", EventRepository::map, eventId).stream().findFirst();
    }

    public List<EventDeliveryRecord> deliveriesOf(UUID transactionId) {
        return jdbc.query(VIEW + " WHERE e.transaction_id = ? ORDER BY e.sequence_no", EventRepository::map,
                transactionId);
    }

    /** Oldest dead letters first. */
    public List<EventDeliveryRecord> deadLetters(int limit) {
        return jdbc.query(VIEW + " WHERE d.status = 'DEAD' ORDER BY e.created_at, e.event_id LIMIT ?",
                EventRepository::map, limit);
    }

    static double seconds(Duration d) {
        return d.toMillis() / 1000.0;
    }

    private static EventDeliveryRecord map(ResultSet rs, int n) throws SQLException {
        return new EventDeliveryRecord(rs.getObject("event_id", UUID.class),
                rs.getObject("transaction_id", UUID.class), rs.getInt("sequence_no"),
                TransactionState.valueOf(rs.getString("to_state")), rs.getString("event_type"),
                rs.getInt("schema_version"), rs.getString("status"), rs.getInt("attempts"),
                rs.getInt("replay_count"), rs.getString("last_error"),
                rs.getObject("created_at", OffsetDateTime.class), rs.getObject("next_attempt_at", OffsetDateTime.class),
                rs.getObject("delivered_at", OffsetDateTime.class));
    }
}
