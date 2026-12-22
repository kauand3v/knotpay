package knotpay.settlement.persistence;

import java.util.UUID;
import knotpay.settlement.domain.TransactionEvent;

/** An event leased to one dispatcher. {@code attempt} already counts the attempt about to be made. */
public record ClaimedEvent(TransactionEvent event, UUID leaseToken, int attempt, int replayCount) {
}
