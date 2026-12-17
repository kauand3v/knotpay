package knotpay.settlement.api;

public record ReconciliationResponse(String action, TransactionResponse transaction) {
}
