# Architecture

One Spring Boot service and one PostgreSQL 16 database. For the overview diagram and the state machine, see the [README](../README.md#architecture).

## Packages

All below `2-settlement-engine/src/main/java/knotpay/settlement/`.

| Package | Responsibility |
|---|---|
| `domain` | State machine, validation, fingerprint, policy, backoff, event contract. No HTTP, no SQL |
| `application` | `SettlementService` (submit, settle, reconcile), `EventDispatcher`, `ReconciliationRunService`, schedulers, settings |
| `persistence` | SQL through `JdbcTemplate`, bind parameters only |
| `simulation` | Settlement simulator and event transport that fail on purpose |
| `consumer` | The receiving side of events. Reads only event payloads |
| `api` | HTTP controllers and error handling |

## Submitting a payment

```mermaid
sequenceDiagram
    participant C as Client
    participant E as Engine
    participant DB as PostgreSQL
    participant S as Simulator
    C->>E: POST + Idempotency-Key
    E->>DB: Transaction 1: RECEIVED ... PROCESSING, history, events
    E->>S: settle(simulation id), no database transaction open
    alt answer arrives
        S-->>E: SETTLED or DECLINED
        E->>DB: Transaction 2: lock row, final state, history, event
    else timeout or lost answer
        E->>DB: Transaction 2: lock row, RECONCILIATION_REQUIRED
        Note over E,S: later: reconcile
        E->>S: resolveOrVoid(simulation id)
        S-->>E: recorded result, or VOIDED if there was none
        E->>DB: Transaction 3: lock row, final state
    end
```

| Crash | What remains | Recovery |
|---|---|---|
| During transaction 1 | Nothing | The client sends the request again with the same key |
| Between 1 and 2 | `PROCESSING` | After 30 seconds the sweep looks up the result |
| During transaction 2 | `PROCESSING` | Same |

A waiting answer can arrive after reconciliation has closed the payment. It is ignored, because the state is checked again under the row lock.

## Delivering events

```mermaid
sequenceDiagram
    participant D as Dispatcher
    participant DB as Outbox
    participant T as Consumer
    D->>DB: Claim due events (lease, attempt + 1)
    D->>T: Deliver, no lease transaction open
    T->>T: One transaction: inbox entry and effect
    D->>DB: DELIVERED, or next attempt, or DEAD (only while the lease is held)
```

- **At least once.** If the dispatcher dies after the consumer committed, the lease expires after 30 seconds and the event is delivered again. The inbox ignores the repeat.
- **Bounded.** Attempts are counted when an event is claimed. An event that crashes every dispatcher therefore also ends as a dead letter.
- **Several dispatchers** can run together: `FOR UPDATE SKIP LOCKED` gives each its own events.
- **No order.** Each event carries the sequence number of its state change. The consumer keeps the highest it has seen.
- **Versioned.** An unknown type or version becomes a dead letter at once, because repeating it cannot help.

Event payload, type `simulated-transaction.state-changed`, version 1:

```json
{"simulated": true, "transactionId": "…", "sequenceNo": 5, "fromState": "PROCESSING", "toState": "SETTLED",
 "payeeRef": "acct_demo_b", "amountMinor": 1999, "currency": "BRL"}
```

## Decisions

| Decision | Reason | Price |
|---|---|---|
| Rules in Java **and** PostgreSQL | A bug or a manual SQL statement cannot create an impossible state | Two places to change; a test keeps them equal |
| `RECONCILIATION_REQUIRED` separate from `FAILED` | "No" and "unknown" need different actions | One more state |
| Void instead of read-only lookup when nothing was found | Otherwise a late request could still execute after the payment was closed | The provider must support it. Many real ones do not; then you must wait or ask by identifier |
| Simulator called outside database transactions | A slow provider must not hold locks and connections | Needs the unknown state |
| Outbox in PostgreSQL, no broker | The guarantees come from the outbox and the inbox. A broker would replace only the transport | Polling adds up to one second |
| Reconciliation reports, never corrects | An automatic correction can hide a defect or create a second one | A person must decide |
| JDBC instead of an object mapper | Locks, conflict clauses and constraints are visible | More SQL |
| Integers in minor units | No rounding | Only currencies with two decimals |

## Concurrency

- Same key at the same time: `INSERT … ON CONFLICT DO NOTHING`. The losers wait for the winner's commit and read its row.
- State changes: `SELECT … FOR UPDATE` plus a version check.
- Same event at the same time: the second delivery waits on the inbox key.
- Reconciliation runs and payment reads with history: one `REPEATABLE READ` snapshot.
