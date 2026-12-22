package knotpay.settlement.application;

import java.time.Duration;
import knotpay.settlement.domain.ExponentialBackoff;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Reconciliation settings ({@code knotpay.reconciliation.*}). Invalid values stop the application at startup.
 *
 * @param processingStaleAfter how long a transaction may stay PROCESSING before reconciliation
 *     treats its outcome as unknown
 * @param batchSize maximum transactions per sweep
 * @param sweepEnabled whether the scheduled sweep runs
 * @param sweepInterval delay between sweeps
 * @param maxAutomaticAttempts failed attempts after which the sweep stops trying and the transaction is
 *     listed as needing attention; a manual attempt is always possible
 * @param retryBackoff delay after the first failed attempt, doubled after each further failure
 * @param maxRetryBackoff upper limit of that delay
 */
@ConfigurationProperties("knotpay.reconciliation")
public record ReconciliationProperties(
        @DefaultValue("30s") Duration processingStaleAfter,
        @DefaultValue("100") int batchSize,
        @DefaultValue("false") boolean sweepEnabled,
        @DefaultValue("15s") Duration sweepInterval,
        @DefaultValue("8") int maxAutomaticAttempts,
        @DefaultValue("15s") Duration retryBackoff,
        @DefaultValue("15m") Duration maxRetryBackoff) {

    public ReconciliationProperties {
        if (processingStaleAfter.isNegative() || !sweepInterval.isPositive() || batchSize < 1
                || maxAutomaticAttempts < 1) {
            throw new IllegalArgumentException("knotpay.reconciliation: sweep-interval, batch-size and"
                    + " max-automatic-attempts must be positive, processing-stale-after must not be negative");
        }
        new ExponentialBackoff(retryBackoff, maxRetryBackoff);
    }
}
