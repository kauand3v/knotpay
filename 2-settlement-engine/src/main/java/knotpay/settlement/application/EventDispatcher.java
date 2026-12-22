package knotpay.settlement.application;

import java.util.List;
import java.util.UUID;
import knotpay.settlement.persistence.ClaimedEvent;
import knotpay.settlement.persistence.EventDeliveryRecord;
import knotpay.settlement.persistence.EventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Delivers outbox events at least once.
 *
 * <ol>
 *   <li>Claim due events in one short database transaction (lease, attempt counted).</li>
 *   <li>Hand each event to the transport with no database transaction open.</li>
 *   <li>Record the result, only if the lease is still held.</li>
 * </ol>
 * A crash between 2 and 3 leads to a second delivery after the lease expires. That is intended: the
 * consumer's inbox makes the repeat harmless. Events are not delivered in a guaranteed order.
 */
@Service
public class EventDispatcher {

    private static final Logger log = LoggerFactory.getLogger(EventDispatcher.class);

    private final EventRepository repository;
    private final EventTransport transport;
    private final EventDeliveryProperties properties;
    private final FaultInjector faults;

    public EventDispatcher(EventRepository repository, EventTransport transport,
                           EventDeliveryProperties properties, FaultInjector faults) {
        this.repository = repository;
        this.transport = transport;
        this.properties = properties;
        this.faults = faults;
    }

    /** Runs one round and returns the number of events claimed. */
    public int dispatchDue() {
        List<ClaimedEvent> claimed = repository.claimDue(properties.batchSize(), properties.lease());
        claimed.forEach(this::deliver);
        return claimed.size();
    }

    private void deliver(ClaimedEvent c) {
        if (c.attempt() > properties.maxAttempts()) {
            // Only possible if dispatchers kept dying before they could record a result.
            markDead(c, "attempt limit reached without a recorded result");
            return;
        }
        try {
            transport.deliver(c);
        } catch (PermanentDeliveryException e) {
            markDead(c, e.getMessage());
            return;
        } catch (RuntimeException e) {
            // Other exceptions are stored by type only: driver messages can contain row values.
            String error = e instanceof DeliveryException ? e.getMessage() : e.getClass().getSimpleName();
            if (c.attempt() >= properties.maxAttempts()) {
                markDead(c, error);
            } else {
                recorded(c, repository.scheduleRetry(c, properties.backoff().after(c.attempt()), error));
            }
            return;
        }
        faults.at(FaultPoint.BEFORE_DELIVERY_RECORDED);
        recorded(c, repository.markDelivered(c));
    }

    private void markDead(ClaimedEvent c, String error) {
        log.warn("event {} is now a dead letter after attempt {}", c.event().eventId(), c.attempt());
        recorded(c, repository.markDead(c, error));
    }

    private static void recorded(ClaimedEvent c, boolean leaseHeld) {
        if (!leaseHeld) {
            log.warn("lease of event {} expired during delivery; another dispatcher owns it", c.event().eventId());
        }
    }

    // -----------------------------------------------------------------------------------------
    // Operator actions and queries
    // -----------------------------------------------------------------------------------------

    /** Puts a dead letter back in the queue. */
    public EventDeliveryRecord replay(UUID eventId) {
        if (!repository.replay(eventId)) {
            repository.findDelivery(eventId).orElseThrow(() -> new ResourceNotFoundException("Event"));
            throw new NotADeadLetterException();
        }
        log.info("event {} replayed on request", eventId);
        return repository.findDelivery(eventId).orElseThrow();
    }

    public List<EventDeliveryRecord> deliveriesOf(UUID transactionId) {
        List<EventDeliveryRecord> deliveries = repository.deliveriesOf(transactionId);
        if (deliveries.isEmpty()) {
            throw new TransactionNotFoundException(transactionId); // every transaction has at least one event
        }
        return deliveries;
    }

    public List<EventDeliveryRecord> deadLetters(int limit) {
        return repository.deadLetters(limit);
    }
}
