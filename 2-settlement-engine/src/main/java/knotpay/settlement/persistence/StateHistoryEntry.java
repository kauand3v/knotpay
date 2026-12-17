package knotpay.settlement.persistence;

import java.time.OffsetDateTime;
import java.util.UUID;
import knotpay.settlement.domain.TransactionState;

/** One row of the append-only {@code transaction_state_history}. {@code fromState} is null for creation. */
public record StateHistoryEntry(
        UUID transactionId,
        int sequenceNo,
        TransactionState fromState,
        TransactionState toState,
        String reason,
        String actor,
        OffsetDateTime recordedAt) {
}
