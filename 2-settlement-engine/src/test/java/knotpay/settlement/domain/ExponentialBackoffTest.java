package knotpay.settlement.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class ExponentialBackoffTest {

    @Test
    void doublesUntilTheMaximum() {
        ExponentialBackoff b = new ExponentialBackoff(Duration.ofSeconds(1), Duration.ofSeconds(10));
        assertThat(b.after(1)).hasSeconds(1);
        assertThat(b.after(2)).hasSeconds(2);
        assertThat(b.after(4)).hasSeconds(8);
        assertThat(b.after(5)).hasSeconds(10);
        assertThat(b.after(Integer.MAX_VALUE)).hasSeconds(10);
    }

    @Test
    void zeroBaseMeansNoDelay() {
        assertThat(new ExponentialBackoff(Duration.ZERO, Duration.ofMinutes(1)).after(1_000_000)).isZero();
    }

    @Test
    void rejectsImpossibleSettings() {
        assertThatThrownBy(() -> new ExponentialBackoff(Duration.ofSeconds(-1), Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ExponentialBackoff(Duration.ofSeconds(2), Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ExponentialBackoff(Duration.ZERO, Duration.ZERO).after(0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
