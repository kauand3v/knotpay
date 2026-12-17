package knotpay.settlement.domain;

import java.util.Set;

/**
 * Deterministic business rules for simulated transactions. A failing rule produces a persisted,
 * auditable REJECTED transaction (as opposed to malformed input, which is never persisted).
 */
public final class SettlementPolicy {

    /** Currencies the simulator accepts. All use two decimal minor units. */
    public static final Set<String> SUPPORTED_CURRENCIES = Set.of("BRL", "USD", "EUR");

    /** Upper bound per simulated transaction, in minor units (1,000,000.00). */
    public static final long MAX_AMOUNT_MINOR = 100_000_000L;

    public PolicyDecision evaluate(SubmitTransactionCommand c) {
        if (!SUPPORTED_CURRENCIES.contains(c.currency())) {
            return PolicyDecision.reject("currency not supported by the simulator");
        }
        if (c.amountMinor() > MAX_AMOUNT_MINOR) {
            return PolicyDecision.reject("amount exceeds simulated per-transaction limit");
        }
        if (c.payerRef().equals(c.payeeRef())) {
            return PolicyDecision.reject("payer and payee must differ");
        }
        return PolicyDecision.accept();
    }
}
