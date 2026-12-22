package knotpay.settlement.application;

import knotpay.settlement.persistence.ClaimedEvent;

/**
 * Hands an event to its consumer. Returning normally means the consumer acknowledged it. Any exception
 * means there was no acknowledgement; the consumer may still have processed the event.
 */
@FunctionalInterface
public interface EventTransport {

    /** @throws PermanentDeliveryException if trying again can never succeed */
    void deliver(ClaimedEvent event);
}
