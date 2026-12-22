package knotpay.settlement.simulation;

/**
 * Deterministic behaviour of {@link DeterministicSettlementSimulator}, selected by the last two
 * digits of the amount in minor units. Lets tests and local users reproduce every outcome.
 *
 * <ul>
 *   <li>{@code ..13} &rarr; {@link #DECLINE}</li>
 *   <li>{@code ..77} &rarr; {@link #LOST_RESPONSE}</li>
 *   <li>{@code ..78} &rarr; {@link #TIMEOUT_BEFORE_EXECUTION}</li>
 *   <li>{@code ..79} &rarr; {@link #MISREPORTED_AMOUNT}</li>
 *   <li>anything else &rarr; {@link #SETTLE}</li>
 * </ul>
 */
public enum SimulationScenario {
    /** Settlement executes and the response arrives. */
    SETTLE,
    /** Settlement is refused. */
    DECLINE,
    /** Settlement executes but the response is lost: the caller sees an unknown outcome. */
    LOST_RESPONSE,
    /** The request times out before the simulator executes anything: unknown outcome, nothing recorded. */
    TIMEOUT_BEFORE_EXECUTION,
    /**
     * Settlement executes and is reported as settled, but the simulator's own record shows one minor
     * unit more than requested. Only a reconciliation run can find this.
     */
    MISREPORTED_AMOUNT;

    public static SimulationScenario forAmount(long amountMinor) {
        return switch ((int) (amountMinor % 100)) {
            case 13 -> DECLINE;
            case 77 -> LOST_RESPONSE;
            case 78 -> TIMEOUT_BEFORE_EXECUTION;
            case 79 -> MISREPORTED_AMOUNT;
            default -> SETTLE;
        };
    }
}
