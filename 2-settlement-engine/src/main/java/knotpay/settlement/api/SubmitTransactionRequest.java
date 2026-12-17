package knotpay.settlement.api;

/**
 * JSON body of {@code POST /api/v1/simulated-transactions}. {@code amountMinor} is an integer
 * number of minor units; fractional JSON numbers are rejected (see application.yml).
 */
public record SubmitTransactionRequest(
        String payerRef,
        String payeeRef,
        Long amountMinor,
        String currency,
        String reference) {
}
