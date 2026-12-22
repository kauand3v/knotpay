package knotpay.settlement.simulation;

/**
 * Deterministic behaviour of {@link SimulatedEventTransport}, selected by the last two digits of the
 * amount. The settlement itself is not affected: all of these amounts settle normally.
 *
 * <ul>
 *   <li>{@code ..21} &rarr; {@link #DUPLICATED}</li>
 *   <li>{@code ..22} &rarr; {@link #OUT_OF_ORDER}</li>
 *   <li>{@code ..23} &rarr; {@link #TEMPORARY_OUTAGE}</li>
 *   <li>{@code ..24} &rarr; {@link #OUTAGE_UNTIL_REPLAY}</li>
 *   <li>{@code ..25} &rarr; {@link #LOST_ACKNOWLEDGEMENT}</li>
 *   <li>anything else &rarr; {@link #NORMAL}</li>
 * </ul>
 */
public enum DeliveryScenario {
    NORMAL,
    /** Every event arrives twice in a row. */
    DUPLICATED,
    /** Non-final events miss their first attempt, so the final state arrives before the earlier ones. */
    OUT_OF_ORDER,
    /** The consumer cannot be reached for the first two attempts. */
    TEMPORARY_OUTAGE,
    /** The consumer cannot be reached until an operator replays the dead letter. */
    OUTAGE_UNTIL_REPLAY,
    /** The first attempt is processed, but the acknowledgement is lost, so the event is sent again. */
    LOST_ACKNOWLEDGEMENT;

    public static DeliveryScenario forAmount(long amountMinor) {
        return switch ((int) (amountMinor % 100)) {
            case 21 -> DUPLICATED;
            case 22 -> OUT_OF_ORDER;
            case 23 -> TEMPORARY_OUTAGE;
            case 24 -> OUTAGE_UNTIL_REPLAY;
            case 25 -> LOST_ACKNOWLEDGEMENT;
            default -> NORMAL;
        };
    }
}
