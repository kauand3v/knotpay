package knotpay.settlement.domain;

import java.util.UUID;

/**
 * An immutable fact taken from the outbox: transaction {@code transactionId} made its transition
 * number {@code sequenceNo}. Delivery is at least once and unordered, so consumers must recognise
 * {@code eventId} and compare {@code sequenceNo}.
 *
 * @param payload JSON whose shape is defined by {@code type} and {@code schemaVersion}
 */
public record TransactionEvent(UUID eventId, UUID transactionId, int sequenceNo, String type,
                               int schemaVersion, String payload) {
}
