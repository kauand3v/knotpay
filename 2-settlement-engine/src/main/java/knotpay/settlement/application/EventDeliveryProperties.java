package knotpay.settlement.application;

import java.time.Duration;
import knotpay.settlement.domain.ExponentialBackoff;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Event delivery settings ({@code knotpay.events.*}). Invalid values stop the application at startup.
 *
 * @param dispatchEnabled whether the scheduled dispatcher runs
 * @param pollInterval delay between dispatch rounds
 * @param batchSize maximum events claimed per round
 * @param lease how long a claimed batch is reserved; must be longer than processing one batch takes
 * @param maxAttempts attempts before an event becomes a dead letter
 * @param baseBackoff delay after the first failure, doubled after each further failure
 * @param maxBackoff upper limit of that delay
 */
@ConfigurationProperties("knotpay.events")
public record EventDeliveryProperties(
        @DefaultValue("false") boolean dispatchEnabled,
        @DefaultValue("1s") Duration pollInterval,
        @DefaultValue("50") int batchSize,
        @DefaultValue("30s") Duration lease,
        @DefaultValue("5") int maxAttempts,
        @DefaultValue("1s") Duration baseBackoff,
        @DefaultValue("1m") Duration maxBackoff) {

    public EventDeliveryProperties {
        if (!pollInterval.isPositive() || !lease.isPositive() || batchSize < 1 || maxAttempts < 1) {
            throw new IllegalArgumentException(
                    "knotpay.events: poll-interval, batch-size, lease and max-attempts must be positive");
        }
        new ExponentialBackoff(baseBackoff, maxBackoff);
    }

    ExponentialBackoff backoff() {
        return new ExponentialBackoff(baseBackoff, maxBackoff);
    }
}
