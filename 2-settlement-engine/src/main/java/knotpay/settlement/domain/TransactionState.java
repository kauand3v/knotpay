package knotpay.settlement.domain;

/**
 * Lifecycle states of a simulated transaction.
 *
 * <p>{@link #RECONCILIATION_REQUIRED} means the outcome of the simulated settlement is unknown.
 * It is never reported as success: only an explicit reconciliation step may move it to
 * {@link #SETTLED} or {@link #FAILED}.
 */
public enum TransactionState {
    RECEIVED(false),
    VALIDATED(false),
    ACCEPTED(false),
    PROCESSING(false),
    SETTLED(true),
    REJECTED(true),
    FAILED(true),
    RECONCILIATION_REQUIRED(false);

    private final boolean terminal;

    TransactionState(boolean terminal) {
        this.terminal = terminal;
    }

    public boolean isTerminal() {
        return terminal;
    }
}
