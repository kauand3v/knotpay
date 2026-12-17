package knotpay.settlement.simulation;

/**
 * The caller cannot know whether the simulated settlement was executed (timeout, lost response,
 * unreachable simulator). Must lead to RECONCILIATION_REQUIRED, never to an assumed success.
 */
public class SimulatorOutcomeUnknownException extends RuntimeException {

    public SimulatorOutcomeUnknownException(String message) {
        super(message);
    }
}
