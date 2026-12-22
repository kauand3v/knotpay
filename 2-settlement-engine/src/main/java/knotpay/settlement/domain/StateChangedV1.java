package knotpay.settlement.domain;

import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Payload of {@code simulated-transaction.state-changed}, schema version 1.
 *
 * <p>Adding an optional field keeps the version. Removing a field or changing its meaning needs a new
 * version. The idempotency key and the payer are left out because no consumer needs them.
 */
public record StateChangedV1(boolean simulated, UUID transactionId, int sequenceNo, TransactionState fromState,
                             TransactionState toState, String payeeRef, long amountMinor, String currency) {

    public static final String TYPE = "simulated-transaction.state-changed";
    public static final int VERSION = 1;

    /** Separate from the HTTP mapper: the event contract must not change with API settings. */
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public String toJson() {
        return JSON.writeValueAsString(this);
    }

    /** @throws IllegalArgumentException if the payload does not match this version */
    public static StateChangedV1 fromJson(String payload) {
        StateChangedV1 e;
        try {
            e = JSON.readValue(payload, StateChangedV1.class);
        } catch (JacksonException ex) {
            // The cause is dropped on purpose: its message can quote the payload.
            throw new IllegalArgumentException("payload does not match " + TYPE + " version " + VERSION);
        }
        if (e.transactionId() == null || e.toState() == null || e.payeeRef() == null || e.currency() == null
                || e.amountMinor() <= 0 || e.sequenceNo() < 1) {
            throw new IllegalArgumentException("payload of " + TYPE + " version " + VERSION + " is incomplete");
        }
        return e;
    }
}
