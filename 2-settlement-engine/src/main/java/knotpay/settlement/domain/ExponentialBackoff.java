package knotpay.settlement.domain;

import java.time.Duration;

/**
 * Deterministic exponential backoff: {@code base * 2^(failures - 1)}, never more than {@code max}.
 * There is no random jitter, so that tests and demonstrations are repeatable.
 */
public record ExponentialBackoff(Duration base, Duration max) {

    public ExponentialBackoff {
        if (base.isNegative() || max.compareTo(base) < 0) {
            throw new IllegalArgumentException("backoff needs 0 <= base <= max");
        }
    }

    /** Delay after the given number of consecutive failures (at least 1). */
    public Duration after(int failures) {
        if (failures < 1) {
            throw new IllegalArgumentException("failures must be at least 1");
        }
        Duration delay = base;
        for (int i = 1; i < failures && delay.compareTo(max) < 0 && !delay.isZero(); i++) {
            delay = delay.multipliedBy(2);
        }
        return delay.compareTo(max) > 0 ? max : delay;
    }
}
