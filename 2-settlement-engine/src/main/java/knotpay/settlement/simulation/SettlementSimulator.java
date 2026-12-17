package knotpay.settlement.simulation;

import java.util.Optional;
import java.util.UUID;

/**
 * Stand-in for an external settlement counterparty. Implementations must be idempotent per
 * {@link SettlementInstruction#simulationId()}: repeating a call never creates a second settlement.
 *
 * <p>There is deliberately no implementation that talks to a real payment provider.
 */
public interface SettlementSimulator {

    /**
     * Requests a simulated settlement.
     *
     * @return the recorded outcome (an earlier outcome if this simulation id was already handled)
     * @throws SimulatorOutcomeUnknownException if the outcome cannot be known by the caller
     */
    SimulatorOutcome settle(SettlementInstruction instruction);

    /** Read-only status query. Empty means the simulator has no record (yet). */
    Optional<SimulatorOutcome> lookup(UUID simulationId);

    /**
     * Reconciliation query that also fences: returns the recorded outcome, or, if there is none,
     * atomically records {@link SimulatorOutcome#VOIDED} so that a late or retried settle call for
     * this simulation id can never execute afterwards.
     */
    SimulatorOutcome resolveOrVoid(SettlementInstruction instruction);
}
