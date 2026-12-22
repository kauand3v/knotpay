package knotpay.settlement.consumer;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import knotpay.settlement.application.FaultInjector;
import knotpay.settlement.application.FaultPoint;
import knotpay.settlement.application.PermanentDeliveryException;
import knotpay.settlement.domain.StateChangedV1;
import knotpay.settlement.domain.TransactionEvent;
import knotpay.settlement.domain.TransactionState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The receiving side of event delivery, standing in for a separate system such as a merchant's backend.
 * It reads only event payloads, never the engine's tables, and keeps the settled total per payee.
 *
 * <p>Adding to a total is not repeatable, so the event id is recorded in {@code consumer_inbox} in the
 * same database transaction as the addition. A repeat finds its id there and changes nothing. If two
 * copies arrive at once, the second waits on the inbox key until the first commits or rolls back.
 *
 * <p>Events may arrive in any order. The status view keeps the highest sequence number it has seen.
 */
@Component
public class PayeeTotalsConsumer {

    static final String NAME = "payee-totals";

    private static final Logger log = LoggerFactory.getLogger(PayeeTotalsConsumer.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final FaultInjector faults;

    public PayeeTotalsConsumer(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, FaultInjector faults) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactionManager);
        this.faults = faults;
    }

    /** What the consumer believes about one transaction. */
    public record TransactionView(UUID transactionId, TransactionState status, int lastSequence,
                                  int eventsProcessed, int duplicatesIgnored) {
    }

    public record PayeeTotal(String currency, long settledCount, BigInteger settledAmountMinor) {
    }

    public void handle(TransactionEvent event) {
        if (!StateChangedV1.TYPE.equals(event.type()) || event.schemaVersion() != StateChangedV1.VERSION) {
            throw new PermanentDeliveryException("consumer does not support this event type or schema version");
        }
        StateChangedV1 change;
        try {
            change = StateChangedV1.fromJson(event.payload());
        } catch (IllegalArgumentException e) {
            throw new PermanentDeliveryException(e.getMessage());
        }
        tx.executeWithoutResult(status -> {
            if (!recordFirstReceipt(event)) {
                log.info("consumer ignored duplicate event {}", event.eventId());
                return;
            }
            apply(change);
            faults.at(FaultPoint.BEFORE_CONSUMER_COMMIT);
        });
    }

    private boolean recordFirstReceipt(TransactionEvent event) {
        Integer times = jdbc.queryForObject("""
                        INSERT INTO consumer_inbox (consumer, event_id, transaction_id) VALUES (?, ?, ?)
                        ON CONFLICT (consumer, event_id) DO UPDATE
                           SET times_received = consumer_inbox.times_received + 1,
                               last_received_at = clock_timestamp()
                        RETURNING times_received""",
                Integer.class, NAME, event.eventId(), event.transactionId());
        return times != null && times == 1;
    }

    private void apply(StateChangedV1 change) {
        jdbc.update("""
                        INSERT INTO consumer_transaction_view (transaction_id, status, last_sequence)
                        VALUES (?, ?, ?)
                        ON CONFLICT (transaction_id) DO UPDATE
                           SET status = excluded.status, last_sequence = excluded.last_sequence,
                               updated_at = clock_timestamp()
                         WHERE consumer_transaction_view.last_sequence < excluded.last_sequence""",
                change.transactionId(), change.toState().name(), change.sequenceNo());
        if (change.toState() == TransactionState.SETTLED) {
            jdbc.update("""
                            INSERT INTO consumer_payee_total (payee_ref, currency, settled_count, settled_amount_minor)
                            VALUES (?, ?, 1, ?)
                            ON CONFLICT (payee_ref, currency) DO UPDATE
                               SET settled_count = consumer_payee_total.settled_count + 1,
                                   settled_amount_minor =
                                       consumer_payee_total.settled_amount_minor + excluded.settled_amount_minor,
                                   updated_at = clock_timestamp()""",
                    change.payeeRef(), change.currency(), change.amountMinor());
        }
    }

    public Optional<TransactionView> view(UUID transactionId) {
        return jdbc.query("""
                        SELECT v.transaction_id, v.status, v.last_sequence, count(i.event_id) AS processed,
                               coalesce(sum(i.times_received - 1), 0) AS duplicates
                          FROM consumer_transaction_view v
                          LEFT JOIN consumer_inbox i ON i.transaction_id = v.transaction_id AND i.consumer = ?
                         WHERE v.transaction_id = ?
                         GROUP BY v.transaction_id, v.status, v.last_sequence""",
                (rs, n) -> new TransactionView(rs.getObject("transaction_id", UUID.class),
                        TransactionState.valueOf(rs.getString("status")), rs.getInt("last_sequence"),
                        rs.getInt("processed"), rs.getInt("duplicates")),
                NAME, transactionId).stream().findFirst();
    }

    public List<PayeeTotal> totals(String payeeRef) {
        return jdbc.query("""
                        SELECT currency, settled_count, settled_amount_minor FROM consumer_payee_total
                         WHERE payee_ref = ? ORDER BY currency""",
                (rs, n) -> new PayeeTotal(rs.getString("currency"), rs.getLong("settled_count"),
                        rs.getBigDecimal("settled_amount_minor").toBigIntegerExact()),
                payeeRef);
    }
}
