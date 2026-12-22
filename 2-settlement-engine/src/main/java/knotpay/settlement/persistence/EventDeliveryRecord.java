package knotpay.settlement.persistence;

import java.time.OffsetDateTime;
import java.util.UUID;
import knotpay.settlement.domain.TransactionState;

/** An event with its delivery state. {@code status} is PENDING, DELIVERED or DEAD. */
public record EventDeliveryRecord(
        UUID eventId,
        UUID transactionId,
        int sequenceNo,
        TransactionState toState,
        String type,
        int schemaVersion,
        String status,
        int attempts,
        int replayCount,
        String lastError,
        OffsetDateTime createdAt,
        OffsetDateTime nextAttemptAt,
        OffsetDateTime deliveredAt) {
}
