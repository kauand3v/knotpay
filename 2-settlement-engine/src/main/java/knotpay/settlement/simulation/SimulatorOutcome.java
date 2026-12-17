package knotpay.settlement.simulation;

/** Outcome recorded on the simulator's side for a simulation id. */
public enum SimulatorOutcome {
    /** The simulated settlement was executed. Nothing real happened. */
    SETTLED,
    /** The simulator refused the settlement; definitively not executed. */
    DECLINED,
    /** Fenced off during reconciliation; definitively not executed and never will be. */
    VOIDED
}
