# KnotPay

**A runnable laboratory for payment reliability.** KnotPay simulates payment settlement and shows, with executable checks, how a system stays correct when requests are duplicated, responses are lost, processes crash and events arrive twice, late or out of order.

Everything is simulated. KnotPay moves no money and connects to no bank, card network, Pix or payment provider.

**Status:** V1, a local engineering laboratory. Not for production and not for real funds. See [V1 status](#v1-status).

## Contents

[Problem](#the-problem) · [What it is not](#what-knotpay-is-not) · [Quick start](#quick-start) · [Capabilities](#capabilities) · [Architecture](#architecture) · [Payment lifecycle](#payment-lifecycle) · [Idempotency](#idempotency) · [Settlement and reconciliation](#settlement-and-reconciliation) · [Event delivery](#event-delivery) · [Failure simulation](#failure-simulation) · [API](#api) · [Database](#database) · [Demo](#demo) · [Development](#local-development) · [Testing](#testing) · [Configuration](#configuration) · [Security](#security) · [Limitations](#limitations) · [V1 status](#v1-status) · [Roadmap](#roadmap) · [License](#license) · [Contributing](#contributing)

## The problem

A service calls a payment provider and gets a timeout. Did the payment happen?

If the service assumes it failed and tries again, it may pay twice. If it assumes success, it may report a payment that never happened. The same doubt appears when two workers handle one request, when a process dies between the provider's answer and its own commit, and when a webhook arrives twice.

KnotPay answers each of these cases with a rule, enforces the rule in the database, and proves it with a test and a demo scenario.

## What KnotPay is not

- Not a payment gateway, processor or wallet, and not suitable for real customer funds.
- Not a tool that tests your own code. It is a reference and a demonstration.
- Not an accounting ledger. The history records state changes, not debits and credits.
- Not exactly-once delivery. Events are delivered at least once and *applied* once.
- Not certified or assessed for PCI DSS or any other standard.

## Quick start

You need Docker with Compose v2, `curl` and `jq`.

```bash
cp .env.example .env                 # then change the three passwords in .env
docker compose up -d --build --wait  # builds the engine; returns when everything is ready
scripts/demo/run-demo.sh             # 15 scenarios, 56 checks, about 25 seconds
docker compose down                  # stops everything and keeps the data
```

The API listens on `http://127.0.0.1:8080`. Try one payment:

```bash
curl -i -X POST http://127.0.0.1:8080/api/v1/simulated-transactions \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-key-0001' \
  -d '{"payerRef":"acct_demo_a","payeeRef":"acct_demo_b","amountMinor":1999,"currency":"BRL"}'
```

Send it again: you get `200` and `Idempotent-Replayed: true`. Change the amount and keep the key: you get `409`.

If something does not work, see [troubleshooting](docs/troubleshooting.md).

## Capabilities

| Capability | How it is guaranteed |
|---|---|
| A payment follows only allowed state changes | Checked in Java and again by PostgreSQL triggers |
| One idempotency key creates one payment, also under concurrency | Unique constraint and payload fingerprint |
| A payment settles at most once | Row lock, unique index, terminal states without exits |
| An unknown outcome is never guessed | Separate state `RECONCILIATION_REQUIRED` |
| A late answer cannot settle a payment already closed | The simulator voids the attempt during reconciliation |
| Every state change has exactly one event | Same database transaction; PostgreSQL refuses the commit otherwise |
| A repeated event has no second effect | Consumer inbox in the same database transaction as the effect |
| Failed deliveries end | Exponential backoff, attempt limit, dead letters, counted replay |
| Differences between both sides are found | Stored reconciliation runs with totals and one finding per difference |
| History cannot be rewritten | Append-only tables, no `UPDATE` or `DELETE` rights for the application |

## Architecture

One Java service and one PostgreSQL database. The settlement simulator and the event consumer run inside the service, but use their own tables and their own database transactions, as separate systems would.

```mermaid
flowchart LR
    client([Client]) -->|HTTP + Idempotency-Key| api
    subgraph engine [Settlement engine]
        api[API] --> service[Settlement service]
        sweep[Reconciliation sweep] --> service
        dispatcher[Event dispatcher] --> transport[Simulated transport] --> consumer[Payee totals consumer]
        service --> simulator[Settlement simulator]
    end
    service --> core[(Payments, history, outbox)]
    dispatcher --> core
    simulator --> sim[(Simulator records)]
    consumer --> cons[(Inbox and totals)]
```

Stack: Java 21, Spring Boot 4.2, JDBC, Flyway, PostgreSQL 16, Docker Compose, JUnit 5, Testcontainers. There is no message broker. [docs/architecture.md](docs/architecture.md) explains the design and its trade-offs.

```text
2-settlement-engine/    the service: code, migrations, tests, Dockerfile
docker-compose.yml      PostgreSQL and the engine
scripts/demo/           the demo and the end-to-end check
docs/                   documentation
```

## Payment lifecycle

```mermaid
stateDiagram-v2
    [*] --> RECEIVED
    RECEIVED --> VALIDATED
    RECEIVED --> REJECTED
    VALIDATED --> ACCEPTED
    VALIDATED --> REJECTED
    ACCEPTED --> PROCESSING
    PROCESSING --> SETTLED
    PROCESSING --> FAILED
    PROCESSING --> RECONCILIATION_REQUIRED
    RECONCILIATION_REQUIRED --> SETTLED
    RECONCILIATION_REQUIRED --> FAILED
    SETTLED --> [*]
    REJECTED --> [*]
    FAILED --> [*]
```

`FAILED` means "certainly not executed". `RECONCILIATION_REQUIRED` means "we do not know". Keeping them apart is the central idea of the project. `SETTLED`, `REJECTED` and `FAILED` are final.

A payment is `REJECTED` when payer and payee are the same, the currency is not BRL, USD or EUR, or the amount is above 1,000,000.00. Malformed input gets `400` and is not stored.

## Idempotency

Every submission needs an `Idempotency-Key` header of 8 to 128 visible ASCII characters.

| Request | Result |
|---|---|
| New key | `201`, payment created |
| Same key, same body | `200`, the same payment in its current state, `Idempotent-Replayed: true` |
| Same key, different body | `409`, nothing changes |
| Many identical requests at once | One `201`; the others wait for it and get `200` |

A key belongs to its first payment forever, also when that payment failed. Trying again is a new decision and needs a new key. KnotPay never repeats a failed payment by itself.

## Settlement and reconciliation

The simulator is called while no database transaction is open. Its answer is stored in a second transaction. If the call times out or the answer is lost, the payment becomes `RECONCILIATION_REQUIRED`.

**Resolving one payment.** `POST /api/v1/simulated-transactions/{id}/reconcile`, or the automatic sweep, asks the simulator what happened. If it has a record, that result is applied. If not, the simulator records the attempt as void, so a late request can never execute it, and the payment becomes `FAILED`. Every attempt is stored. The sweep waits longer after each failed attempt and stops after eight. The payment is then listed under `needsAttention` in `/api/v1/operations/summary`.

**Comparing all records.** `POST /api/v1/reconciliation-runs` compares every payment with every simulator record in one snapshot. It stores totals per currency and one finding per difference: missing on either side, wrong status, identifier, currency or amount. It reports differences and never corrects them.

## Event delivery

Each state change writes an event in the same database transaction (transactional outbox). A dispatcher leases due events, hands them to a consumer and records the result. A crash at any point leads to a second delivery, never to a lost event. The consumer stores each event id together with its effect, so repeats are recognised and ignored, and older events never overwrite a newer status.

Failed deliveries are retried after 1, 2, 4 and 8 seconds. After five attempts the event is a dead letter, which an operator can list and replay.

## Failure simulation

The last two digits of `amountMinor` choose the behaviour, so every failure can be repeated exactly.

| Ends in | Simulated situation | Result |
|---|---|---|
| `13` | Declined | `FAILED` |
| `77` | Executed, response lost | `RECONCILIATION_REQUIRED`, then `SETTLED` |
| `78` | Timeout before execution | `RECONCILIATION_REQUIRED`, then `FAILED` |
| `79` | Simulator books one minor unit too much | `SETTLED`; a reconciliation run reports `AMOUNT_MISMATCH` |
| `21` | Every event delivered twice | Applied once |
| `22` | Final event arrives first | Status stays correct |
| `23` | Consumer unreachable for two attempts | Delivered by retries |
| `24` | Consumer unreachable until replay | Dead letters, then delivered |
| `25` | First acknowledgement lost | Delivered twice, applied once |
| other | Normal | `SETTLED` |

Crashes, database errors and expired leases are injected in the tests, not through the API.

## API

| Method and path | Purpose |
|---|---|
| `POST /api/v1/simulated-transactions` | Submit a payment |
| `GET /api/v1/simulated-transactions/{id}` | Payment with history |
| `POST /api/v1/simulated-transactions/{id}/reconcile` | Try to resolve an unknown outcome |
| `GET /api/v1/simulated-transactions/{id}/reconciliation-attempts` | Stored attempts |
| `GET /api/v1/simulated-transactions/{id}/events` | Events and their delivery state |
| `GET /api/v1/events/dead-letters` | Undeliverable events |
| `POST /api/v1/events/{eventId}/replay` | Queue a dead letter again |
| `GET /api/v1/consumer/transactions/{id}` | What the consumer knows about a payment |
| `GET /api/v1/consumer/payees/{payeeRef}/totals` | The consumer's settled totals |
| `POST` and `GET /api/v1/reconciliation-runs`, `GET …/{id}` | Compare all records; read results |
| `GET /api/v1/operations/summary` | Counts, and payments that need a person |
| `GET /actuator/health/readiness`, `/liveness` | Health |
| `GET /openapi.yaml` | OpenAPI description, checked against the code by a test |

Examples and error format: [docs/api.md](docs/api.md).

## Database

PostgreSQL 16, two Flyway migrations. A migration role owns the schema. The application uses a second role that cannot change the schema, delete rows or update history. Table reference and migration rules: [docs/database.md](docs/database.md).

## Demo

`scripts/demo/run-demo.sh` runs 15 scenarios against a running engine and exits with an error if any of its 56 checks fails. It uses new keys each time, so you can repeat it on the same database. The first ten scenarios cover payments; the other five cover event delivery and reconciliation runs. Each one is described with its input, expected result and tests in [docs/demo.md](docs/demo.md).

`scripts/demo/compose-e2e.sh` does the complete check in a disposable environment: build, start, demo twice, database outage, restart, clean up.

## Local development

You need Java 21 and Docker. Start only the database in Compose and run the engine from source:

```bash
cp .env.example .env                 # once; then change the passwords
docker compose up -d --wait postgres
cd 2-settlement-engine
set -a; . ../.env; set +a
./mvnw spring-boot:run
```

If the Compose engine is running, stop it first with `docker compose stop engine`, because both use port 8080.

## Testing

```bash
cd 2-settlement-engine
./mvnw verify                             # all tests, compiler warnings, Checkstyle, SpotBugs
./mvnw test -DexcludedGroups=postgres     # unit tests only, no Docker needed
```

204 tests: 108 unit tests and 96 integration tests against a real PostgreSQL 16. If no database is available, integration tests fail; they are never skipped silently. More, including how to use your own PostgreSQL: [docs/testing.md](docs/testing.md).

## Configuration

Settings come from environment variables; Compose reads them from `.env`. The three passwords are mandatory. Invalid values stop the engine at startup. All settings: [docs/configuration.md](docs/configuration.md).

## Security

There is **no authentication**. Both ports are therefore bound to `127.0.0.1`, and you must not expose them. The container runs as an unprivileged user with a read-only file system. Errors do not reveal internals or repeat submitted values. Do not enter real personal or payment data. Threat model, findings and open risks: [docs/security.md](docs/security.md).

## Limitations

- One service, one database, one machine. No high availability, load tests or metrics.
- Simulator and consumer share the engine's process and database server. A real provider would add network behaviour that is not simulated here.
- Separate authorization and capture, cancellation, refunds, fees, payouts and currency conversion are not part of the model.
- Events have no guaranteed order. Consumers use the sequence number.
- A replayed request returns the payment's current state, not a copy of the first response.
- Idempotency keys never expire, and nothing is ever deleted, so the database only grows.

## V1 status

V1 covers everything in the [V1 specification](docs/v1/specification.md), with an automated test for each requirement. The [gap analysis](docs/v1/gap-analysis.md) shows where it started and the [changelog](CHANGELOG.md) what changed. V1 means the laboratory is complete. It does not mean the software is ready for production.

## Roadmap

Ideas after V1, including the earlier multi-language concept and a message broker, are in [docs/roadmap.md](docs/roadmap.md). None of them is promised.

## License

No license has been chosen yet. Without a `LICENSE` file, nobody receives permission to use, copy or distribute this code. The owner will decide.

## Contributing

Open an [issue](https://github.com/kauand3v/KnotPay/issues) before a larger change. For a pull request:

- Keep it small, and add a test that fails without your change.
- `./mvnw verify` must pass. Do not skip or weaken tests.
- Never edit an existing migration; add a new one.
- Put important rules in the database as well as in the code.
- Update `openapi.yaml` and the documentation together with the behaviour.
- Use synthetic data only, and no secrets.

Report a security problem privately to the owner, not in a public issue.

## Author

Kauan Oliveira, [@kauand3v](https://github.com/kauand3v)
