# Demo

The demo talks to the public API, compares every answer with the expected one, and exits with code 0 only if all 56 checks pass. Exit code 1 means a check failed, 2 means the engine did not answer or a tool is missing.

```bash
docker compose up -d --build --wait
scripts/demo/run-demo.sh
```

It takes about 25 seconds, most of it waiting for the dead letters of scenario 14. You can repeat it on the same database: every run uses new keys and a new payee.

For a run that leaves nothing behind, use `scripts/demo/compose-e2e.sh`.

## Scenarios

Recorded on 2026-12-22 with the Compose setup. In every scenario the actual result was the expected one.

### Payments

| # | Name | Problem | Input | Expected and actual result | Evidence checked | Related tests |
|---|---|---|---|---|---|---|
| 1 | Normal settlement | Baseline | Amount `2500`, new key | `201`, `SETTLED` | Five history entries in order | `SettlementLifecycleIT.validTransactionIsPersistedAndSettledWithFullHistory` |
| 2 | Decline | A definite "no" must be final | Amount `1013` | `201`, `FAILED`, terminal | Status, reason | `declinedSettlementIsFailedNotSettled` |
| 3 | Response lost | The payment happened, but nobody told us | Amount `4077` | `201`, `RECONCILIATION_REQUIRED` | Not reported as settled | `lostResponseIsNeverReportedAsSettledUntilReconciled` |
| 4 | Timeout before execution | Looks the same as 3, but nothing happened | Amount `5078` | `201`, `RECONCILIATION_REQUIRED` | Not reported as failed either | `timeoutBeforeExecutionIsVoidedAndFencedDuringReconciliation` |
| 5 | Reconciliation | Find the truth for 3 and 4 | `POST …/reconcile` | 3 is `SETTLED`, 4 is `FAILED` (voided) | A second call is `NOT_ELIGIBLE` | `concurrentReconciliationResolvesOnce`, `ReconciliationIT.slowResponseArrivingAfterReconciliationChangesNothing` |
| 6 | Replay | The client repeats a request | Key and body of 1 | `200`, replay header, same id | History still has five entries | `IdempotencyIT.identicalRequestReturnsTheOriginalResultAndCreatesNothing` |
| 7 | Conflict | A key is used for something else | Key of 1, amount `2501` | `409` | Original amount unchanged | `sameKeyWithDifferentPayloadIsAConflictAndChangesNothing` |
| 8 | Concurrent duplicates | Double click, racing workers | 20 identical requests at once | One `201`, nineteen `200`, one id | One `SETTLED` entry | `concurrentIdenticalRequestsCreateExactlyOneTransactionAndOneSettlement` |
| 9 | `FAILED` is final | Silent retries hide failures | Key and body of 2 | `200`, same id, still `FAILED` | Version unchanged | `SchemaInvariantsIT.settledTransactionCannotBeRewrittenOrSettledTwice`, `TransactionStateMachineTest` |
| 10 | New attempt | Trying again is a decision | Body of 2, new key | `201`, new id | Old payment unchanged | `IdempotencyIT` |

Tests without a class name are in the class named last in the rows above them.

### Event delivery and reconciliation runs

| # | Name | Problem | Input | Expected and actual result | Evidence checked | Related tests |
|---|---|---|---|---|---|---|
| 11 | Duplicated events | A webhook arrives twice | Amount `1121` | Five events applied, five repeats ignored | Consumer's inbox counts | `EventDeliveryIT.duplicatedEventsAreAppliedOnce` |
| 12 | Temporary outage | The receiver is down for a moment | Amount `1223` | Delivered by the third attempt | Three attempts per event, no duplicates | `temporaryOutageIsRetriedUntilDelivered` |
| 13 | Wrong order | The final event arrives first | Amount `1322` | Status stays `SETTLED` | Delivery times prove the order | `finalStateArrivingFirstIsNotOverwrittenByOlderEvents` |
| 14 | Dead letter and replay | The receiver stays down | Amount `1424` | Dead after five attempts; delivered after replay | Totals before `[4, 5245]` and after `[5, 6669]`; replaying a delivered event gives `409` | `exhaustedAttemptsBecomeDeadLettersThatCanBeReplayedOnce` |
| 15 | Wrong amount | Both sides say "settled" but the sums differ | Amount `1579` | Finding `AMOUNT_MISMATCH`, 1579 against 1580 | Payment not changed; result stored | `ReconciliationIT.amountDifferenceIsFoundReportedInTotalsAndNeverCorrected` |

The total of 6669 in scenario 14 is 1121 + 1223 + 1322 + 1424 + 1579.

## Recorded output (excerpt)

```text
== 5. Reconciliation resolves both unknown outcomes ==
   lost response -> reconcile action: RESOLVED
   PASS lost response resolves to (SETTLED)
   timeout -> reconcile action: RESOLVED
   PASS timeout resolves to (FAILED)
   reason: voided: simulator confirms no settlement was executed (confirmed by reconciliation)
   PASS second reconcile is a no-op (NOT_ELIGIBLE)

== 14. Consumer unreachable until an operator acts (amount ending in 24) ==
   PASS all events are dead letters (true)
   PASS attempts were bounded ([5])
   PASS the payment itself is unaffected (SETTLED)
   PASS payee total without the undelivered payment ([4,5245])
   PASS delivered after the replay (true)
   PASS payee total now complete ([5,6669])
   PASS a delivered event cannot be replayed (409)

== Summary ==
   56 checks passed, 0 failed
```

## Step by step

To resolve unknown outcomes by hand, set `KNOTPAY_RECONCILIATION_SWEEP_ENABLED='false'` in `.env` and run `docker compose up -d --wait`. Otherwise the sweep may be faster than you. Commands for single requests are in [api.md](api.md).
