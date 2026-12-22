package knotpay.settlement.application;

/** A replay was requested for an event that is still pending or already delivered. */
public class NotADeadLetterException extends RuntimeException {

    public NotADeadLetterException() {
        super("Only dead letters can be replayed.");
    }
}
