package knotpay.settlement.domain;

/** Raised when a state change is not allowed by {@link TransactionStateMachine}. */
public final class InvalidStateTransitionException extends RuntimeException {

    private final TransactionState from;
    private final TransactionState to;

    public InvalidStateTransitionException(TransactionState from, TransactionState to) {
        super("Invalid transaction state transition: " + from + " -> " + to);
        this.from = from;
        this.to = to;
    }

    public TransactionState from() {
        return from;
    }

    public TransactionState to() {
        return to;
    }
}
