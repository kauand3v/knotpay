package knotpay.settlement.application;

/** What a reconciliation attempt did. */
public enum ReconciliationAction {
    /** The outcome was established and recorded (SETTLED or FAILED). */
    RESOLVED,
    /** A stale PROCESSING transaction had no known outcome and was moved to RECONCILIATION_REQUIRED. */
    MARKED_RECONCILIATION_REQUIRED,
    /** The simulator could not be reached; the transaction stays RECONCILIATION_REQUIRED. */
    STILL_UNKNOWN,
    /** Another worker resolved the transaction first; nothing was changed. */
    ALREADY_RESOLVED,
    /** The transaction is not awaiting reconciliation (terminal, or PROCESSING but not yet stale). */
    NOT_ELIGIBLE
}
