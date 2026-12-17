package knotpay.settlement.application;

import knotpay.settlement.persistence.TransactionRecord;

/**
 * Result of a submission.
 *
 * @param transaction the transaction identified by the idempotency key, with its current state
 * @param replayed true if this request repeated an earlier one (same key, same payload) and
 *     therefore created nothing
 */
public record SubmissionResult(TransactionRecord transaction, boolean replayed) {
}
