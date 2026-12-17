package knotpay.settlement.persistence;

import java.time.OffsetDateTime;
import java.util.UUID;
import knotpay.settlement.domain.TransactionState;

/** One row of {@code simulated_transaction}. Always simulated. */
public record TransactionRecord(
        UUID id,
        String idempotencyKey,
        String requestFingerprint,
        boolean simulated,
        String payerRef,
        String payeeRef,
        long amountMinor,
        String currency,
        String reference,
        TransactionState status,
        int version,
        UUID simulationId,
        String outcomeReason,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
