package knotpay.settlement.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** Unusable settings must stop the application at startup instead of failing later. */
class ConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Config.class);

    @Test
    void defaultsAreValid() {
        runner.run(context -> assertThat(context).hasNotFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "knotpay.events.batch-size=0",
            "knotpay.events.max-attempts=0",
            "knotpay.events.lease=0s",
            "knotpay.events.poll-interval=-1s",
            "knotpay.events.base-backoff=2m",
            "knotpay.events.lease=soon",
            "knotpay.reconciliation.batch-size=-5",
            "knotpay.reconciliation.max-automatic-attempts=0",
            "knotpay.reconciliation.processing-stale-after=-1s",
            "knotpay.reconciliation.sweep-interval=0s",
            "knotpay.reconciliation.retry-backoff=1h"})
    void invalidValueStopsStartup(String property) {
        runner.withPropertyValues(property).run(context -> assertThat(context).hasFailed());
    }

    @Configuration
    @EnableConfigurationProperties({EventDeliveryProperties.class, ReconciliationProperties.class})
    static class Config {
    }
}
