package knotpay.settlement.application;

import java.util.List;
import knotpay.settlement.persistence.StateHistoryEntry;
import knotpay.settlement.persistence.TransactionRecord;

/** A transaction and its state history, read from the same database snapshot. */
public record TransactionWithHistory(TransactionRecord transaction, List<StateHistoryEntry> history) {
}
