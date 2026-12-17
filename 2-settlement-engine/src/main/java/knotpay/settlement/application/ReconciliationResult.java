package knotpay.settlement.application;

import knotpay.settlement.persistence.TransactionRecord;

public record ReconciliationResult(TransactionRecord transaction, ReconciliationAction action) {
}
