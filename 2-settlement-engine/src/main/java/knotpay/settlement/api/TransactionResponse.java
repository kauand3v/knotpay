package knotpay.settlement.api;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import knotpay.settlement.persistence.StateHistoryEntry;
import knotpay.settlement.persistence.TransactionRecord;

/** API view of a simulated transaction. The idempotency key and fingerprint are not echoed. */
public record TransactionResponse(
        UUID id,
        boolean simulated,
        UUID simulationId,
        String status,
        boolean terminal,
        long amountMinor,
        String currency,
        String payerRef,
        String payeeRef,
        String reference,
        String outcomeReason,
        int version,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        List<HistoryItem> history) {

    public record HistoryItem(int sequenceNo, String fromState, String toState, String reason,
                              String actor, OffsetDateTime recordedAt) {

        static HistoryItem of(StateHistoryEntry e) {
            return new HistoryItem(e.sequenceNo(), e.fromState() == null ? null : e.fromState().name(),
                    e.toState().name(), e.reason(), e.actor(), e.recordedAt());
        }
    }

    static TransactionResponse of(TransactionRecord t, List<StateHistoryEntry> history) {
        return new TransactionResponse(t.id(), t.simulated(), t.simulationId(), t.status().name(),
                t.status().isTerminal(), t.amountMinor(), t.currency(), t.payerRef(), t.payeeRef(),
                t.reference(), t.outcomeReason(), t.version(), t.createdAt(), t.updatedAt(),
                history == null ? null : history.stream().map(HistoryItem::of).toList());
    }
}
