package knotpay.settlement.persistence;

import java.math.BigInteger;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Stored result of comparing all engine records with all simulator records.
 * {@code comparedCount = matchedCount + unresolvedCount + discrepancyCount}.
 */
public record ReconciliationRun(UUID id, OffsetDateTime snapshotAt, long comparedCount, long matchedCount,
                                long unresolvedCount, long discrepancyCount, List<Total> totals) {

    /** Settled totals of both sides for one currency. */
    public record Total(String currency, long engineCount, BigInteger engineAmountMinor,
                        long simulatorCount, BigInteger simulatorAmountMinor) {

        /** The two sides agree on both count and amount. */
        public boolean isBalanced() {
            return engineCount == simulatorCount && engineAmountMinor.equals(simulatorAmountMinor);
        }
    }

    /**
     * One transaction that did not match. Fields are null where that side has no record.
     *
     * @param finding UNRESOLVED means the engine has no final state yet, which is not an error by itself
     */
    public record Finding(UUID transactionId, String finding, String engineStatus, String simulatorOutcome,
                          Long engineAmountMinor, Long simulatorAmountMinor, String engineCurrency,
                          String simulatorCurrency) {
    }
}
