package knotpay.settlement.application;

/** Places in the settlement flow where tests can inject a failure (see {@link FaultInjector}). */
public enum FaultPoint {
    /** After input validation, before anything is written. */
    BEFORE_PERSIST,
    /** Inside the intake transaction, after the RECEIVED row and its history entry are written. */
    AFTER_RECEIVED,
    /** Inside the intake transaction, after the VALIDATED transition. */
    AFTER_VALIDATED,
    /** Inside the intake transaction, after PROCESSING is written but before COMMIT. */
    BEFORE_INTAKE_COMMIT,
    /** After the simulator call returned (or failed), before the outcome is recorded: a crash here leaves PROCESSING. */
    AFTER_SIMULATOR_RESPONSE,
    /** Inside the outcome transaction, after the outcome transition but before COMMIT. */
    BEFORE_OUTCOME_COMMIT,
    /** Just before reconciliation queries the simulator: a failure here means the simulator is unreachable. */
    BEFORE_RECONCILIATION_LOOKUP,
    /** Inside the consumer's transaction, after its effect is written but before COMMIT. */
    BEFORE_CONSUMER_COMMIT,
    /** After the consumer acknowledged an event, before the dispatcher records it: a crash here causes redelivery. */
    BEFORE_DELIVERY_RECORDED
}
