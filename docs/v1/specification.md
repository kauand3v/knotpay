# KnotPay V1 completion specification

Date: 2026-12-22. Written before implementation.

## Purpose

KnotPay is a runnable laboratory for payment reliability. It simulates payment settlement and shows, with executable evidence, how a system stays correct under duplicates, concurrency, lost responses, crashes and unreliable event delivery. No real money, provider, card or Pix is involved.

## Milestone 2 decision

| Capability | V1 | Reason |
|---|---|---|
| Transactional outbox | **Required** | "Event delivery guarantees" is a stated purpose of the project |
| Consumer inbox, duplicate detection, consumer idempotency | **Required** | Phase 2 milestone: duplicate delivery must not duplicate the effect |
| Bounded retries, exponential backoff, dead letters, replay | **Required** | Listed in the original charter |
| Versioned event contract | **Required** | Needed for safe consumers |
| RabbitMQ or Kafka | Out | The charter says not to add a broker for appearance. The guarantees are proven in PostgreSQL; a broker would replace only the transport |
| Polyglot services, dashboard | Out | Unrelated to proving the invariants |

## Core workflows

1. Submit a simulated payment with an idempotency key and read it with its history.
2. Recover an unknown outcome through reconciliation.
3. Deliver every state change to a consumer at least once, with the effect applied once.
4. Inspect dead letters and replay them.
5. Compare engine records with simulator records and inspect stored discrepancies.

## Functional requirements

| Id | Requirement |
|---|---|
| F1 | Eight-state machine, enforced in Java and PostgreSQL (unchanged from milestone 1) |
| F2 | Same key and payload replays; same key and different payload is 409; concurrent duplicates create one transaction |
| F3 | Each history entry commits with exactly one event. PostgreSQL refuses a commit without it |
| F4 | Events are immutable. Delivery state is kept separately |
| F5 | Dispatchers claim work with a lease, so several can run at once and a crashed one is replaced |
| F6 | Failed deliveries retry with exponential backoff up to a limit, then become `DEAD`. Attempts are counted at claim time so that crash loops also end |
| F7 | A dead letter can be replayed; replays are counted. Anything else cannot be replayed (409) |
| F8 | The consumer records each event id in the same database transaction as its effect. Out-of-order events never move its view backwards |
| F9 | Every attempt to resolve an unknown outcome is stored. Automatic attempts back off and stop at a limit; the transaction is then listed as needing attention |
| F10 | A reconciliation run compares all engine and simulator records in one snapshot and stores totals per currency and one finding per discrepancy. It never changes a payment |
| F11 | Failure scenarios are chosen by the last two digits of the amount, so each one is reproducible |

## Non-functional requirements

- Money is integer minor units plus an explicit currency. BRL, USD and EUR are accepted, all with two decimals. There is no rounding because there is no division or conversion.
- The runtime database role has no DDL, no DELETE and only column-level UPDATE.
- Invalid configuration stops startup. Shutdown lets running work finish.
- Error responses are RFC 9457 problem details without internals or echoed input.
- The API and database are reachable only from the local machine by default.

## System boundaries

One Java service and one PostgreSQL 16 database. The settlement simulator and the event consumer run inside the service but use their own tables and their own database transactions, as separate systems would. There is no authentication, so the API must not be exposed.

## API

| Method and path | Result |
|---|---|
| `POST /api/v1/simulated-transactions` | 201, 200 replay, 409 conflict, 400 invalid |
| `GET /api/v1/simulated-transactions/{id}` | Payment with history |
| `POST /api/v1/simulated-transactions/{id}/reconcile` | One resolution attempt |
| `GET /api/v1/simulated-transactions/{id}/reconciliation-attempts` | Stored attempts |
| `GET /api/v1/simulated-transactions/{id}/events` | Events with delivery state |
| `GET /api/v1/events/dead-letters`, `POST /api/v1/events/{eventId}/replay` | Dead letters and replay |
| `GET /api/v1/consumer/transactions/{id}`, `GET /api/v1/consumer/payees/{payeeRef}/totals` | What the consumer knows |
| `POST /api/v1/reconciliation-runs`, `GET …`, `GET …/{id}` | Reconciliation runs |
| `GET /api/v1/operations/summary` | Counts by state, dead letters, items needing attention |
| `GET /actuator/health/readiness`, `GET /openapi.yaml` | Readiness, API contract |

Existing routes and responses do not change, with one exception: an unsupported `Accept` header is now refused before anything is written.

## Failure handling

| Failure | Behaviour |
|---|---|
| Timeout or lost response from the simulator | `RECONCILIATION_REQUIRED`, never a guess |
| Response arrives after reconciliation resolved the payment | Ignored; the simulator refuses a late settlement of a voided id |
| Crash before commit | Full rollback; the key is free |
| Crash after commit, before delivery | The event is already stored and is delivered later |
| Consumer unavailable | Backoff, then dead letter, then replay |
| Acknowledgement lost | Delivered again; the inbox ignores it |
| Unknown event version | Dead letter at once, because retrying cannot help |
| Database unavailable | Requests get 503 and readiness turns red; nothing is half-written |

## Testing requirements

Real PostgreSQL 16 for everything that depends on database behaviour. Concurrency tests for submission, settlement, reconciliation, dispatch and consumption. Fault injection at each commit boundary. Migration tested both on an empty database and from version 1 with data. OpenAPI checked against the real routes. Demo run against the Compose stack, twice.

## Explicit exclusions

| Excluded | Reason |
|---|---|
| Separate authorization and capture, cancellation, refunds | Never part of the KnotPay state machine. Intake is atomic, so there is no window in which a client could cancel. Refunds need a ledger |
| Settlement batches, payouts per payee, fees | KnotPay settles each payment individually. Totals appear in reconciliation runs |
| Double-entry ledger, currency conversion | Not needed to prove the reliability properties |
| Outbound HTTP webhooks | The in-process transport shows duplicates, delays, reordering and lost acknowledgements deterministically, without calling external addresses |
| Expiry of idempotency keys | Keys are permanent, which is the safest rule for a laboratory |
| Authentication, TLS, rate limits, high availability | Needed for production, which is not a goal |

## Definition of done

V1 is done when F1 to F11 each have an automated test, `./mvnw verify` passes with static analysis and formatting checks and no skipped tests, the version 1 to 2 upgrade test passes, `docker compose up` from a clean clone reaches readiness and passes the demo twice, every documented command has been run as written, and no empty scaffolding remains.
