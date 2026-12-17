package knotpay.settlement.application;

/** The idempotency key was already used for a different request payload. */
public final class IdempotencyConflictException extends RuntimeException {

    public IdempotencyConflictException() {
        super("Idempotency-Key was already used with a different request payload");
    }
}
