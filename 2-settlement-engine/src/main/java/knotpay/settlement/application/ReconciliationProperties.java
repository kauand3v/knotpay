package knotpay.settlement.application;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Reconciliation settings ({@code knotpay.reconciliation.*}).
 *
 * @param processingStaleAfter how long a transaction may stay PROCESSING before reconciliation
 *     treats its outcome as unknown
 * @param batchSize maximum transactions per sweep
 * @param sweepEnabled whether the scheduled sweep runs
 * @param sweepInterval delay between sweeps
 */
@ConfigurationProperties("knotpay.reconciliation")
public record ReconciliationProperties(
        @DefaultValue("30s") Duration processingStaleAfter,
        @DefaultValue("100") int batchSize,
        @DefaultValue("false") boolean sweepEnabled,
        @DefaultValue("15s") Duration sweepInterval) {
}
