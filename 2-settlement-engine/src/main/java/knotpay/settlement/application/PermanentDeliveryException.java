package knotpay.settlement.application;

/** The consumer cannot process this event at all, so it becomes a dead letter without further attempts. */
public class PermanentDeliveryException extends DeliveryException {

    public PermanentDeliveryException(String message) {
        super(message);
    }
}
