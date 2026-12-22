package knotpay.settlement.persistence;

import java.time.OffsetDateTime;

/** One stored attempt to establish an unknown outcome. {@code error} is set only if it failed. */
public record ReconciliationAttempt(int attemptNo, String action, String initiatedBy, String error,
                                    OffsetDateTime attemptedAt) {
}
