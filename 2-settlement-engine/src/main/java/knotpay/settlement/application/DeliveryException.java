package knotpay.settlement.application;

/** The event was not acknowledged; a later attempt may succeed. The message is stored and shown to operators. */
public class DeliveryException extends RuntimeException {

    public DeliveryException(String message) {
        super(message);
    }
}
