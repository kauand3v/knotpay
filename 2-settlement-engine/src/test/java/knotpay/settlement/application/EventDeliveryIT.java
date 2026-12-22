package knotpay.settlement.application;

import static knotpay.settlement.domain.TransactionState.RECONCILIATION_REQUIRED;
import static knotpay.settlement.domain.TransactionState.SETTLED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import knotpay.settlement.consumer.PayeeTotalsConsumer;
import knotpay.settlement.consumer.PayeeTotalsConsumer.PayeeTotal;
import knotpay.settlement.consumer.PayeeTotalsConsumer.TransactionView;
import knotpay.settlement.domain.StateChangedV1;
import knotpay.settlement.domain.TransactionEvent;
import knotpay.settlement.persistence.ClaimedEvent;
import knotpay.settlement.persistence.EventDeliveryRecord;
import knotpay.settlement.persistence.EventRepository;
import knotpay.settlement.persistence.TransactionRecord;
import knotpay.settlement.support.PostgresIntegrationTest;
import knotpay.settlement.support.ScriptedFaultInjector.InjectedFault;
import knotpay.settlement.support.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Outbox, dispatcher and inbox: delivered at least once, applied once. */
class EventDeliveryIT extends PostgresIntegrationTest {

    @Autowired
    SettlementService service;

    @Autowired
    EventDispatcher dispatcher;

    @Autowired
    EventRepository events;

    @Autowired
    PayeeTotalsConsumer consumer;

    private final String payee = newPayee();

    @BeforeEach
    void emptyTheQueue() {
        drain();
    }

    /** Terminates because every event ends as DELIVERED or DEAD after a limited number of attempts. */
    private void drain() {
        while (dispatcher.dispatchDue() > 0) {
            // next round
        }
    }

    private TransactionRecord submit(long amount) {
        return service.submit(newKey(), commandFor(payee, amount)).transaction();
    }

    private void assertSettledTotal(long count, long amount) {
        assertThat(consumer.totals(payee)).containsExactly(new PayeeTotal("BRL", count, BigInteger.valueOf(amount)));
    }

    private OffsetDateTime processedAt(UUID eventId) {
        return jdbc.queryForObject("SELECT processed_at FROM consumer_inbox WHERE event_id = ?",
                OffsetDateTime.class, eventId);
    }

    // --- Outbox ------------------------------------------------------------------------------

    @Test
    void everyStateChangeHasExactlyOneEventAndDeliveryAppliesIt() {
        TransactionRecord t = submit(1_000);
        assertThat(events.deliveriesOf(t.id())).hasSize(5).allMatch(d -> d.status().equals("PENDING"));
        assertThat(consumer.view(t.id())).isEmpty();

        drain();

        assertThat(events.deliveriesOf(t.id())).allMatch(d -> d.status().equals("DELIVERED") && d.attempts() == 1);
        assertThat(events.deliveriesOf(t.id())).extracting(EventDeliveryRecord::sequenceNo).containsExactly(1, 2, 3, 4, 5);
        assertThat(consumer.view(t.id())).contains(new TransactionView(t.id(), SETTLED, 5, 5, 0));
        assertSettledTotal(1, 1_000);
    }

    @Test
    void rolledBackIntakeLeavesNoEvent() {
        long before = jdbc.queryForObject("SELECT count(*) FROM transaction_event", Long.class);
        faults.failOnceAt(FaultPoint.BEFORE_INTAKE_COMMIT);
        assertThatThrownBy(() -> submit(1_000)).isInstanceOf(InjectedFault.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM transaction_event", Long.class)).isEqualTo(before);
    }

    @Test
    void replayedSubmissionCreatesNoEvent() {
        String key = newKey();
        UUID id = service.submit(key, commandFor(payee, 1_000)).transaction().id();
        service.submit(key, commandFor(payee, 1_000));
        assertThat(events.deliveriesOf(id)).hasSize(5);
    }

    @Test
    void databaseRefusesAStateChangeWithoutItsEvent() throws Exception {
        TransactionRecord t = submit(2_077); // RECONCILIATION_REQUIRED
        try (Connection c = TestDatabase.get().connectAsApp()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE simulated_transaction SET status = 'SETTLED', version = version + 1 WHERE id = ?")) {
                ps.setObject(1, t.id());
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("""
                    INSERT INTO transaction_state_history (transaction_id, sequence_no, from_state, to_state, actor)
                    VALUES (?, ?, 'RECONCILIATION_REQUIRED', 'SETTLED', 'test')""")) {
                ps.setObject(1, t.id());
                ps.setInt(2, t.version() + 1);
                ps.executeUpdate();
            }
            assertThatThrownBy(c::commit).hasMessageContaining("has no event");
        }
        assertThat(service.get(t.id()).status()).isEqualTo(RECONCILIATION_REQUIRED);
    }

    @Test
    void eventsAndFinishedDeliveriesCannotBeRewritten() throws Exception {
        TransactionRecord t = submit(1_000);
        drain();
        UUID eventId = events.deliveriesOf(t.id()).getFirst().eventId();
        assertThatThrownBy(() -> jdbc.update("UPDATE transaction_event SET schema_version = 2 WHERE event_id = ?", eventId))
                .hasMessageContaining("permission denied");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM event_delivery WHERE event_id = ?", eventId))
                .hasMessageContaining("permission denied");
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE event_delivery SET status = 'PENDING', delivered_at = NULL WHERE event_id = ?", eventId))
                .hasMessageContaining("already delivered");
        try (Connection owner = TestDatabase.get().connectAsMigrator();
             PreparedStatement ps = owner.prepareStatement("DELETE FROM transaction_event WHERE event_id = ?")) {
            ps.setObject(1, eventId);
            assertThatThrownBy(ps::executeUpdate).hasMessageContaining("append-only");
        }
    }

    // --- Delivery scenarios ------------------------------------------------------------------

    @Test
    void duplicatedEventsAreAppliedOnce() {
        TransactionRecord t = submit(1_021);
        drain();
        assertThat(consumer.view(t.id())).contains(new TransactionView(t.id(), SETTLED, 5, 5, 5));
        assertSettledTotal(1, 1_021);
    }

    @Test
    void finalStateArrivingFirstIsNotOverwrittenByOlderEvents() {
        TransactionRecord t = submit(1_022);
        drain();
        List<EventDeliveryRecord> d = events.deliveriesOf(t.id());
        assertThat(processedAt(d.getLast().eventId())).isBefore(processedAt(d.getFirst().eventId()));
        assertThat(consumer.view(t.id())).contains(new TransactionView(t.id(), SETTLED, 5, 5, 0));
        assertSettledTotal(1, 1_022);
    }

    @Test
    void temporaryOutageIsRetriedUntilDelivered() {
        TransactionRecord t = submit(1_023);
        drain();
        assertThat(events.deliveriesOf(t.id())).allMatch(d -> d.status().equals("DELIVERED") && d.attempts() == 3);
        assertSettledTotal(1, 1_023);
    }

    @Test
    void lostAcknowledgementCausesRedeliveryButNoSecondEffect() {
        TransactionRecord t = submit(1_025);
        drain();
        assertThat(events.deliveriesOf(t.id())).allMatch(d -> d.status().equals("DELIVERED") && d.attempts() == 2);
        assertThat(consumer.view(t.id()).orElseThrow().duplicatesIgnored()).isEqualTo(5);
        assertSettledTotal(1, 1_025);
    }

    @Test
    void exhaustedAttemptsBecomeDeadLettersThatCanBeReplayedOnce() {
        TransactionRecord t = submit(1_024);
        drain();
        List<EventDeliveryRecord> dead = events.deliveriesOf(t.id());
        assertThat(dead).hasSize(5).allSatisfy(d -> {
            assertThat(d.status()).isEqualTo("DEAD");
            assertThat(d.attempts()).isEqualTo(5);
            assertThat(d.lastError()).isEqualTo("simulated: consumer unreachable");
        });
        assertThat(dispatcher.dispatchDue()).as("dead letters are not retried automatically").isZero();
        assertThat(consumer.totals(payee)).isEmpty();
        assertThat(service.get(t.id()).status()).as("delivery problems never change the payment").isEqualTo(SETTLED);

        dead.forEach(d -> assertThat(dispatcher.replay(d.eventId()).status()).isEqualTo("PENDING"));
        assertThatThrownBy(() -> dispatcher.replay(dead.getFirst().eventId())).isInstanceOf(NotADeadLetterException.class);
        drain();

        assertThat(events.deliveriesOf(t.id())).allMatch(d -> d.status().equals("DELIVERED") && d.replayCount() == 1);
        assertThatThrownBy(() -> dispatcher.replay(dead.getFirst().eventId())).isInstanceOf(NotADeadLetterException.class);
        assertThatThrownBy(() -> dispatcher.replay(UUID.randomUUID())).isInstanceOf(ResourceNotFoundException.class);
        assertSettledTotal(1, 1_024);
    }

    @Test
    void unsupportedSchemaVersionIsRefusedPermanently() {
        TransactionEvent future = new TransactionEvent(UUID.randomUUID(), UUID.randomUUID(), 1, StateChangedV1.TYPE, 2, "{}");
        assertThatThrownBy(() -> consumer.handle(future)).isInstanceOf(PermanentDeliveryException.class);
        TransactionEvent broken = new TransactionEvent(UUID.randomUUID(), UUID.randomUUID(), 1, StateChangedV1.TYPE, 1, "{}");
        assertThatThrownBy(() -> consumer.handle(broken)).isInstanceOf(PermanentDeliveryException.class);
    }

    @Test
    void permanentFailureBecomesADeadLetterAfterOneAttempt() {
        TransactionRecord t = submit(1_000);
        EventDispatcher refusing = new EventDispatcher(events, e -> {
            throw new PermanentDeliveryException("cannot read");
        }, new EventDeliveryProperties(false, Duration.ofSeconds(1), 50, Duration.ofSeconds(30), 5,
                Duration.ZERO, Duration.ZERO), faults);
        refusing.dispatchDue();
        assertThat(events.deliveriesOf(t.id())).allMatch(d -> d.status().equals("DEAD") && d.attempts() == 1
                && d.lastError().equals("cannot read"));
    }

    // --- Crashes and concurrency -------------------------------------------------------------

    @Test
    void crashInsideTheConsumerRollsBackItsEffectAndTheInboxTogether() {
        TransactionRecord t = submit(1_000);
        ClaimedEvent settled = events.claimDue(50, Duration.ZERO).getLast();
        faults.failOnceAt(FaultPoint.BEFORE_CONSUMER_COMMIT);
        assertThatThrownBy(() -> consumer.handle(settled.event())).isInstanceOf(InjectedFault.class);
        assertThat(consumer.view(t.id())).isEmpty();
        assertThat(consumer.totals(payee)).isEmpty();

        drain();
        assertSettledTotal(1, 1_000);
    }

    @Test
    void crashAfterTheConsumerCommittedCausesRedeliveryWithoutASecondEffect() {
        TransactionRecord t = submit(1_000);
        faults.failOnceAt(FaultPoint.BEFORE_DELIVERY_RECORDED);
        assertThatThrownBy(() -> dispatcher.dispatchDue()).isInstanceOf(InjectedFault.class);

        // The crashed dispatcher still holds its lease, so nobody else takes the events yet.
        assertThat(dispatcher.dispatchDue()).isZero();
        jdbc.update("UPDATE event_delivery SET lease_until = clock_timestamp() WHERE lease_token IS NOT NULL");
        drain();

        assertThat(events.deliveriesOf(t.id())).allMatch(d -> d.status().equals("DELIVERED") && d.attempts() == 2);
        assertThat(consumer.view(t.id()).orElseThrow().duplicatesIgnored()).isEqualTo(1);
        assertSettledTotal(1, 1_000);
    }

    @Test
    void repeatedCrashesDuringDeliveryAlsoEndInADeadLetter() {
        TransactionRecord t = submit(1_000);
        for (int i = 0; i < 5; i++) {
            assertThat(events.claimDue(50, Duration.ZERO)).hasSize(5); // claimed, then the process dies
        }
        drain();
        assertThat(events.deliveriesOf(t.id())).allMatch(d -> d.status().equals("DEAD")
                && d.lastError().contains("attempt limit"));
    }

    @Test
    void resultFromAnExpiredLeaseIsIgnored() {
        submit(1_000);
        ClaimedEvent slow = events.claimDue(1, Duration.ZERO).getFirst();
        List<ClaimedEvent> taken = events.claimDue(50, Duration.ofMinutes(1));
        assertThat(taken).extracting(c -> c.event().eventId()).contains(slow.event().eventId());

        assertThat(events.markDead(slow, "late")).isFalse();
        assertThat(events.scheduleRetry(slow, Duration.ZERO, "late")).isFalse();
        assertThat(events.markDelivered(slow)).isFalse();
        assertThat(taken).allMatch(events::markDelivered);
    }

    @Test
    void retryWaitsForItsBackoff() {
        submit(1_000);
        List<ClaimedEvent> claimed = events.claimDue(50, Duration.ofMinutes(1));
        claimed.forEach(c -> assertThat(events.scheduleRetry(c, Duration.ofHours(1), "later")).isTrue());
        assertThat(events.claimDue(50, Duration.ofMinutes(1))).isEmpty();
        jdbc.update("UPDATE event_delivery SET next_attempt_at = clock_timestamp() WHERE status = 'PENDING'");
        assertThat(events.claimDue(50, Duration.ZERO)).hasSameSizeAs(claimed);
    }

    @Test
    void parallelDispatchersShareTheWorkWithoutDuplicates() throws Exception {
        for (int i = 0; i < 40; i++) {
            submit(1_000);
        }
        int claimed = concurrently(6, () -> {
            int sum = 0;
            for (int n = dispatcher.dispatchDue(); n > 0; n = dispatcher.dispatchDue()) {
                sum += n;
            }
            return sum;
        }).stream().mapToInt(Integer::intValue).sum();
        assertThat(claimed).isEqualTo(200);
        assertSettledTotal(40, 40_000);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM consumer_inbox i JOIN transaction_event e ON e.event_id = i.event_id
                 WHERE i.times_received > 1 AND e.payload ->> 'payeeRef' = ?""", Integer.class, payee)).isZero();
    }

    @Test
    void sameEventHandledConcurrentlyIsAppliedOnce() throws Exception {
        TransactionRecord t = submit(1_000);
        TransactionEvent settled = events.claimDue(50, Duration.ZERO).getLast().event();
        assertThat(settled.sequenceNo()).isEqualTo(5);
        concurrently(8, () -> {
            consumer.handle(settled);
            return null;
        });
        assertSettledTotal(1, 1_000);
        assertThat(consumer.view(t.id()).orElseThrow().duplicatesIgnored()).isEqualTo(7);
    }
}
