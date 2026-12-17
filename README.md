# KnotPay — Polyglot Transaction Processing & Resilience Lab

<p align="center">
  <img src="https://img.shields.io/badge/status-research%20prototype-blue?style=for-the-badge" alt="Project status: Research Prototype">
  <img src="https://img.shields.io/badge/focus-distributed%20systems-6f42c1?style=for-the-badge" alt="Focus: Distributed Systems">
  <img src="https://img.shields.io/badge/architecture-event--driven-0a7ea4?style=for-the-badge" alt="Architecture: Event-Driven">
  <img src="https://img.shields.io/badge/domain-transaction%20processing-2e8b57?style=for-the-badge" alt="Domain: Transaction Processing">
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Python-3.12-3776AB?logo=python&logoColor=white&style=flat-square" alt="Python 3.12 target">
  <img src="https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white&style=flat-square" alt="Java 21 target">
  <img src="https://img.shields.io/badge/PostgreSQL-target-4169E1?logo=postgresql&logoColor=white&style=flat-square" alt="PostgreSQL target">
  <img src="https://img.shields.io/badge/RabbitMQ-candidate-FF6600?logo=rabbitmq&logoColor=white&style=flat-square" alt="RabbitMQ initial candidate">
  <img src="https://img.shields.io/badge/Go-stress%20testing-00ADD8?logo=go&logoColor=white&style=flat-square" alt="Go stress testing workstream">
  <img src="https://img.shields.io/badge/Ruby-experimental-CC342D?logo=ruby&logoColor=white&style=flat-square" alt="Ruby experimental workstream">
</p>

**An experimental platform for event-driven processing, transaction integrity, concurrency control, and fault-tolerant execution.**

<sub>Technology badges describe the intended project direction and workstreams; they do not certify that every component is implemented or runnable.</sub>

> KnotPay explores how independently developed services can exchange validated business events and process simulated financial operations safely under retries, concurrency, and partial failure.

**Project status:** Research prototype. Milestone 1 is implemented: a Java 21 / Spring Boot settlement engine with a PostgreSQL 16 schema, a simulated transaction state machine, database-enforced idempotency, an append-only state history and minimal reconciliation, covered by unit and PostgreSQL integration tests. Every other component in the repository is still empty scaffolding. Nothing here processes real payments. See [Implementation Status](#13-implementation-status).

---

## Table of Contents

- [1. Overview](#1-overview)
- [2. The Problem](#2-the-problem)
- [3. Project Goals](#3-project-goals)
- [4. Design Principles](#4-design-principles)
- [5. Architecture at a Glance](#5-architecture-at-a-glance)
- [6. Runtime Responsibilities](#6-runtime-responsibilities)
- [7. Transaction Processing Model](#7-transaction-processing-model)
- [8. Consistency, Idempotency, and Delivery](#8-consistency-idempotency-and-delivery)
- [9. Ouroboros — Resilience Testing Engine](#9-ouroboros--resilience-testing-engine)
- [10. Testing and Fault Models](#10-testing-and-fault-models)
- [11. Security and Operational Boundaries](#11-security-and-operational-boundaries)
- [12. Repository Layout](#12-repository-layout)
- [13. Implementation Status](#13-implementation-status)
- [14. Technical Stack](#14-technical-stack)
- [15. Development Roadmap](#15-development-roadmap)
- [16. Building, Running, and Testing](#16-building-running-and-testing)
- [17. Non-Goals and Current Limitations](#17-non-goals-and-current-limitations)
- [18. Contributing](#18-contributing)
- [19. License](#19-license)
- [20. Author](#20-author)

---

## 1. Overview

KnotPay is an independent systems-engineering project focused on the boundaries between data ingestion, business-rule evaluation, asynchronous messaging, and transactional persistence.

The project investigates a polyglot architecture in which services can use different runtimes when there is a clear engineering reason to do so. Its central challenge is not simply moving data quickly. It is preserving correctness when messages are duplicated, workers restart, requests arrive concurrently, or a dependency becomes temporarily unavailable.

The initial domain is **simulated opportunity evaluation and settlement**. External data may be collected from permitted sources or generated synthetically, normalized into a canonical representation, evaluated against configurable rules, and passed to a settlement service that records simulated operations in PostgreSQL.

KnotPay is not currently presented as a payment processor, brokerage, arbitrage service, or production financial platform. No real funds should be moved through this project.

### Why “KnotPay”?

The name combines two ideas:

- **Knot:** the point where separate strands are joined and held together. In this project, those strands represent independent services, event streams, and transaction boundaries.
- **Pay:** the simulated settlement domain used to study transactional correctness and ledger-style persistence.

KnotPay explores the engineering required to connect data and decisions to a durable, auditable transaction record without assuming that a distributed workflow is one global ACID transaction.

---

## 2. The Problem

Event-driven systems often cross several independent failure boundaries:

- A data source may change or become unavailable.
- A worker may crash after publishing an event but before recording its local result.
- A broker may redeliver a message.
- Two consumers may attempt to process the same business operation concurrently.
- A database transaction may commit while the caller loses the response.
- A downstream dependency may time out even though the operation eventually succeeded.

These situations create questions that a reliable system must answer:

1. Can the same event be delivered more than once without repeating its business effect?
2. Can concurrent requests attempt the same operation without corrupting the ledger?
3. Can the system recover after a process or network failure?
4. Can an operator reconstruct what happened and why?
5. Can the system prove its invariants through repeatable tests?

KnotPay uses these questions as the basis for its architecture and testing strategy.

---

## 3. Project Goals

The project aims to explore and demonstrate the following engineering capabilities:

### Transaction integrity

Model business operations as explicit state transitions and persist them using database transactions and constraints.

### Idempotent event handling

Ensure that duplicate delivery of the same logical event does not create duplicate settlement effects.

### Concurrency control

Exercise simultaneous requests and workers while preserving defined invariants.

### Reliable event processing

Study message acknowledgement, retry behavior, dead-letter handling, and the relationship between database commits and message publication.

### Polyglot service boundaries

Evaluate interoperability between runtimes through explicit contracts rather than using multiple languages for appearance alone.

### Resilience testing

Use fuzzing, concurrency stress, and controlled fault injection to expose invalid states and recovery defects.

### Auditable behavior

Preserve enough structured information to explain the lifecycle of a simulated operation.

---

## 4. Design Principles

1. **Correctness before throughput.** Performance optimization must not weaken transaction invariants.
2. **Explicit boundaries.** Each service must have a defined responsibility, input contract, output contract, and failure model.
3. **At-least-once delivery is expected.** Consumers must tolerate duplicate messages unless a stronger delivery guarantee is actually established and tested.
4. **Database constraints are part of the design.** Critical invariants should not exist only in application code.
5. **No hidden financial side effects.** The initial system uses synthetic data and simulated settlement only.
6. **Observable failure.** Errors, retries, state transitions, and recovery decisions should be inspectable.
7. **Polyglot only when justified.** A runtime is retained when it provides a useful learning or operational boundary, not merely to increase the language count.

---

## 5. Architecture at a Glance

The following diagram describes the **target architecture**. It is not a statement that every connection or service is currently implemented.

```mermaid
flowchart TD
    SOURCE["Permitted Data Sources / Synthetic Fixtures"]
    INGEST["Ingestion — Python"]
    NORMALIZE["Validation & Normalization — Python"]
    RISK["Risk / Strategy Rules — Ruby (Experimental)"]
    ORCH["Application Orchestration"]
    BROKER["Message Broker — RabbitMQ (Initial Candidate)"]
    SETTLE["Settlement Service — Java"]
    DB[("PostgreSQL — Simulated Ledger")]
    OBS["Audit, Metrics & Operational Views"]
    OURO["Ouroboros — Test and Resilience Harness"]

    SOURCE --> INGEST
    INGEST --> NORMALIZE
    NORMALIZE --> RISK
    RISK --> ORCH
    ORCH --> BROKER
    BROKER --> SETTLE
    SETTLE --> DB
    INGEST -. telemetry .-> OBS
    RISK -. decisions .-> OBS
    SETTLE -. transitions .-> OBS
    OURO -. test scenarios .-> INGEST
    OURO -. test scenarios .-> BROKER
    OURO -. test scenarios .-> SETTLE
```

### Architectural boundaries

| Boundary | Main responsibility | Main concern |
|---|---|---|
| Ingestion | Collect source data or load fixtures | Source reliability, rate limits, input quality |
| Normalization | Validate and produce canonical records | Schema correctness, currency and unit handling |
| Risk evaluation | Apply deterministic business rules | Reproducibility and explainable decisions |
| Orchestration | Coordinate workflow and publish events | Durable handoff and traceability |
| Messaging | Transport events between services | Redelivery, ordering, retries, dead letters |
| Settlement | Enforce transaction state and persist effects | Idempotency, concurrency, database invariants |
| Observability | Expose lifecycle and failure context | Auditability and diagnosis |
| Ouroboros | Exercise components and system invariants | Reproducible failures and regression coverage |

### Simplified data flow

```text
Authorized source / fixture
        ↓
Python ingestion
        ↓
Python validation and normalization
        ↓
Ruby strategy evaluation (optional experiment)
        ↓
Application orchestration
        ↓
Message broker
        ↓
Java settlement service
        ↓
PostgreSQL simulated ledger
```

The first end-to-end milestone should use the smallest number of services necessary to prove the transaction lifecycle. Optional runtimes should not block that milestone.

---

## 6. Runtime Responsibilities

The repository explores multiple runtimes. The table below documents the **intended specialization**, not verified implementation or production suitability.

| Component | Intended runtime | Intended responsibility | Status in the target design |
|---|---|---|---|
| Ingestion | Python 3.12 / Scrapy | Fetch permitted sources and extract structured records | Core workstream |
| Validation | Python / Pydantic; Pandas where useful | Validate schemas, normalize values, and prepare canonical records | Core workstream |
| Strategy | Ruby 3.3 | Experiment with a small business-rule engine | Optional / experimental |
| Orchestration | Existing application service; Laravel may remain an adapter | Coordinate workflow, audit decisions, and publish events | To be simplified and verified |
| Messaging | RabbitMQ initially | Asynchronous event transport | Initial broker candidate; Kafka is not required for the MVP |
| Settlement | Java 21 / Spring Boot | Model transaction states and persist simulated settlement | Core workstream |
| Persistence | PostgreSQL | Durable records, constraints, and transaction isolation | Core workstream |
| Resilience tests | Go | Concurrent load and race-oriented test scenarios | Test workstream |
| Experimental runtime | Mojo | Language and performance experiments | Research only; not required by the MVP |
| Dashboard | Vue.js | Optional read-only operational interface | Optional |

### Runtime selection policy

The project should not run both RabbitMQ and Kafka simply to list both technologies. Start with one broker and document why it is sufficient. Reconsider the choice only when a measured requirement justifies another system.

Likewise, Laravel should not sit in the critical transaction path by default. It may be retained as an optional control-plane or dashboard backend if the implementation demonstrates a clear benefit.

---

## 7. Transaction Processing Model

The settlement engine (`2-settlement-engine/`) implements a simulated transaction as an explicit finite-state machine. The rules live in one domain class, `TransactionStateMachine`, and are mirrored in the `allowed_transition` table so that PostgreSQL enforces them too. A test checks that the two tables are identical.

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

| From | Allowed targets | Meaning |
|---|---|---|
| `RECEIVED` | `VALIDATED`, `REJECTED` | Persisted under its idempotency key; policy checks run next |
| `VALIDATED` | `ACCEPTED`, `REJECTED` | Policy passed |
| `ACCEPTED` | `PROCESSING` | Admitted for simulated settlement |
| `PROCESSING` | `SETTLED`, `FAILED`, `RECONCILIATION_REQUIRED` | Simulation id assigned; simulator called |
| `RECONCILIATION_REQUIRED` | `SETTLED`, `FAILED` | Outcome unknown; only reconciliation may resolve it |
| `SETTLED`, `REJECTED`, `FAILED` | none (terminal) | Can never change again |

**Change from the earlier proposal:** the earlier diagram had `FAILED -> RECONCILIATION_REQUIRED` and no `PROCESSING -> RECONCILIATION_REQUIRED`. The implementation reverses this. `FAILED` now means "definitively not executed" and is terminal, and an unknown outcome goes straight from `PROCESSING` to `RECONCILIATION_REQUIRED`. This keeps a failed operation distinguishable from one whose outcome is unknown.

### Invariants and where they are enforced

| Invariant | Application | Database |
|---|---|---|
| Only allowed transitions | `TransactionStateMachine.requireTransition` | `BEFORE UPDATE` trigger and history FK to `allowed_transition` |
| A transaction settles at most once | state check under row lock | partial unique index on history (`to_state = 'SETTLED'`), terminal states have no exits |
| Rejected never settles | state machine | trigger refuses `REJECTED -> SETTLED` |
| State and history agree | each transition writes both in one DB transaction | deferred constraint triggers reject any commit where they disagree |
| History is append-only | no update code exists | no `UPDATE`/`DELETE` grant for the runtime role, plus a trigger that blocks even the owner |
| Business fields are immutable | no update code exists | column-level `UPDATE` grant, plus trigger |
| One key, one transaction | `INSERT ... ON CONFLICT DO NOTHING` | `UNIQUE (idempotency_key)` |
| One simulated settlement per transaction | simulator is idempotent per simulation id | `UNIQUE (transaction_id)` on `simulator_settlement` |
| Every row is simulated | always written as `true` | `CHECK (simulated)` |

The project keeps a clear distinction between a local database transaction and a workflow that spans services. The state history is an audit trail of transitions. It is **not** a double-entry accounting ledger.

## 8. Consistency, Idempotency, and Delivery

### What milestone 1 implements

- **Idempotency key per submission.** `POST /api/v1/simulated-transactions` requires an `Idempotency-Key` header (8 to 128 visible ASCII characters). The key is stored on the transaction row under a unique constraint, together with a deterministic SHA-256 fingerprint of the payload.
- **Replay.** Same key and same payload returns the same transaction (`200`, `Idempotent-Replayed: true`) and creates nothing. The response shows the transaction's current persisted state.
- **Conflict.** Same key with a different payload returns `409` and changes nothing.
- **Concurrency.** Concurrent first requests race on `INSERT ... ON CONFLICT DO NOTHING`. PostgreSQL makes the losers wait for the winner's commit, then they read its row. State changes lock the row with `SELECT ... FOR UPDATE` and also use a version compare-and-set.
- **Transaction boundaries.** Intake (RECEIVED through PROCESSING, or REJECTED) is one database transaction, so any failure rolls everything back and frees the key. The simulator is called with no database transaction open. The outcome is recorded in a second database transaction.
- **Unknown outcomes.** Any exception from the simulator call leads to `RECONCILIATION_REQUIRED`, never to an assumed success.
- **Reconciliation.** `POST /api/v1/simulated-transactions/{id}/reconcile`, plus an optional scheduled sweep. For `RECONCILIATION_REQUIRED` the engine asks the simulator to resolve the simulation id: a recorded outcome is applied, and if there is none the simulator records `VOIDED` so a late settle call can never execute (fencing). A `PROCESSING` transaction older than `processing-stale-after` gets a read-only lookup; if the simulator has no record it moves to `RECONCILIATION_REQUIRED` rather than being guessed.
- **Retry after a final outcome.** An idempotency key is bound to exactly one transaction, permanently. Repeating a key whose transaction ended `FAILED` or `REJECTED` returns that same final result and never starts a new settlement attempt. To try again, a client must send a new request with a new key, which creates a new, independent transaction. The engine never retries a `FAILED` settlement on its own. ("Retry" inside the engine means only redelivery of the same attempt, which is idempotent, and reconciliation of an unknown outcome.)
- **Not yet implemented:** the outbox, inbox, broker, retries with backoff and dead letters described below. They remain planned for Phase 2.

### Target design

A database transaction can provide atomicity within one database boundary. It does not make an entire workflow across a broker, several services, and external systems one global ACID transaction.

KnotPay's target design therefore investigates the following patterns.

### Idempotency keys

Each logical operation should carry a stable idempotency key. The settlement database should enforce uniqueness for the relevant scope, rather than trusting application-level checks alone.

### Transactional Outbox

When a service must commit local state and publish an event, an outbox record can be written in the same database transaction as the business change. A separate publisher can deliver the event to the broker and mark it as published.

### Consumer Inbox / Deduplication

A consumer can record processed event identifiers under a unique constraint. The deduplication record and the resulting business effect should be committed in the same local transaction.

### Row-level locking

PostgreSQL row locks, including `SELECT ... FOR UPDATE`, may be appropriate when a transaction must serialize updates to an existing row. They are not a substitute for unique constraints, correct isolation choices, or idempotent consumers.

### Retry and dead-letter handling

Retries should be bounded, observable, and appropriate to the failure type. Permanently invalid messages should not be retried indefinitely. A dead-letter path should preserve enough context for investigation and controlled replay.

### Delivery semantics

The initial design assumes that broker delivery may be repeated. The goal is to make business effects idempotent and recoverable. Do not describe the system as providing end-to-end “exactly-once processing” unless the specific scope and mechanism are demonstrated by tests.

---

## 9. Ouroboros — Resilience Testing Engine

**Ouroboros** is the proposed adversarial testing and resilience layer for KnotPay.

Its purpose is not to autonomously attack production systems, discover zero-day vulnerabilities by promise, or inject runtime “vaccines.” It is a controlled test harness for finding defects in parsers, state machines, concurrency boundaries, and recovery workflows.

The name references the Ouroboros, the serpent that consumes its own tail. In this project, the symbol represents a feedback loop in which failures found during testing become reproducible regression cases.

### Core capabilities under consideration

| Capability | Purpose |
|---|---|
| Input fuzzing | Generate malformed, unexpected, and boundary-value inputs |
| Schema/property testing | Check that records obey validation rules and invariants |
| State-machine testing | Explore valid and invalid transaction transitions |
| Concurrency stress | Exercise simultaneous requests and duplicate event delivery |
| Fault injection | Simulate timeouts, unavailable dependencies, and interrupted workers |
| Failure reproduction | Preserve seeds, inputs, and execution context for repeatability |
| Regression corpus | Turn confirmed defects into permanent test cases |

### Ouroboros feedback loop

```mermaid
flowchart TD
    GENERATE["Generate Inputs and Failure Scenarios"]
    EXECUTE["Run in an Isolated Test Environment"]
    OBSERVE["Observe Outputs, State, and Invariants"]
    FOUND{"Failure or Invariant Violation?"}
    SAVE["Save Reproduction Data"]
    REGRESSION["Create / Add Regression Test"]
    PASS["Record Successful Scenario"]

    GENERATE --> EXECUTE
    EXECUTE --> OBSERVE
    OBSERVE --> FOUND
    FOUND -->|Yes| SAVE
    SAVE --> REGRESSION
    FOUND -->|No| PASS
```

### Safety boundary

Ouroboros must run against synthetic data, test databases, local services, or explicitly authorized environments. It must not mutate live customer data, send uncontrolled traffic to third-party services, or execute destructive scenarios against production infrastructure.

A discovered failure should produce a reproducible test case and an engineering investigation. It should not automatically modify production filters or security rules.

---

## 10. Testing and Fault Models

The testing strategy should verify both component behavior and cross-service invariants.

### Unit tests

Validate parsing, normalization, business rules, state transitions, and error handling in isolation.

### Integration tests

Validate service contracts, persistence behavior, broker publication and consumption, and the relationship between message handling and database commits.

### Concurrency tests

Exercise cases such as:

- Two requests using the same idempotency key.
- Two consumers receiving the same logical event.
- Multiple workers attempting to update the same transaction.
- A worker restarting while a message is in flight.
- A response being lost after a database commit.

### Fault-injection scenarios

Simulate controlled failures such as:

- Broker unavailable before publication.
- Broker connection lost after publication.
- Database unavailable before commit.
- Worker terminated before acknowledgement.
- Delayed or duplicated messages.
- Invalid or out-of-order events.

### Evidence to retain

A useful test report should include the test seed or input, environment, expected invariant, observed result, and reproduction steps. Performance claims should include the hardware, software versions, workload, duration, and measurement method.

---

## 11. Security and Operational Boundaries

KnotPay is an experimental software project. Its simulated transaction model is not a substitute for the controls required by a regulated financial system.

### Data collection

Use synthetic fixtures, documented public datasets, or sources whose terms explicitly permit the intended access. Respect rate limits, access policies, and applicable terms. Proxy rotation must not be used to evade restrictions or access controls.

### Secrets

Do not commit API keys, credentials, payment tokens, private datasets, or production connection strings. Use local environment configuration and provide a sanitized example file only when the application supports it.

### Simulated settlement

The initial project must not initiate real payments, place real orders, or connect to banking rails. Settlement records should be clearly identified as simulated.

### Least privilege

Services should receive only the permissions required for their role. Database credentials and broker permissions should be scoped per service where practical.

### Auditability

Important state transitions, rejected operations, retry decisions, and administrative actions should be recorded without exposing secrets or unnecessary personal data.

### Failure handling

A failure in an analysis or monitoring component must not silently authorize a financial operation. Uncertain outcomes should be represented explicitly and handled through reconciliation rather than guessed.

---

## 12. Repository Layout

```text
knotpay/
├── 2-settlement-engine/          # IMPLEMENTED (milestone 1): Java 21 / Spring Boot settlement engine
│   ├── pom.xml, mvnw             # Maven build (wrapper pins Maven 3.9.11)
│   ├── db/bootstrap/             # One-time role and schema bootstrap (also used by Docker and tests)
│   ├── src/main/java/knotpay/settlement/
│   │   ├── domain/               # State machine, validation, fingerprint, policy (no DB or HTTP code)
│   │   ├── application/          # Settlement service, reconciliation, fault-injection hook
│   │   ├── persistence/          # JDBC repository (bind parameters only)
│   │   ├── simulation/           # Deterministic settlement simulator (no real provider)
│   │   └── api/                  # HTTP API
│   ├── src/main/resources/db/migration/   # Flyway migrations (V1)
│   ├── src/test/java/            # Unit tests and PostgreSQL integration tests
│   ├── src/main/java/{broker,repository,state}/  # Empty legacy placeholders, superseded, not used
│   └── schema-postgres/init.sql  # Empty legacy placeholder, superseded by Flyway
├── docker-compose.yml            # PostgreSQL 16 for local development
├── .env.example                  # Placeholder settings; copy to .env (ignored)
├── .github/workflows/            # CI: build and test the settlement engine
├── .docker/                      # Empty scaffolding
├── 1-ingestion-stream/           # Empty scaffolding (Laravel, Ruby, Python)
├── core-mojo/                    # Empty scaffolding (research only)
├── dashboard/                    # Empty scaffolding
├── engine-ruby/                  # Empty scaffolding, duplicates 1-ingestion-stream/engine-ruby
├── scraper-python/               # Empty scaffolding, duplicates 1-ingestion-stream/scraper-python
└── scripts/go-stress-test/       # Empty scaffolding
```

The empty directories are kept as they are. `engine-ruby/` and `scraper-python/` duplicate the folders under `1-ingestion-stream/`, and some names (`concorrente_spider.py`, `thresholds.yml`) come from the earlier FluxoScrape price-monitoring concept on the `kauandias747474-hue-patch-1` branch, not from the current KnotPay design. A cleanup is proposed but not done.

## 13. Implementation Status

Labels: **Implemented** means code exists and its behavior is exercised by repeatable tests. **Empty scaffolding** means files exist but are empty or contain only a blank line.

| Area | Status | Evidence |
|---|---|---|
| Settlement state machine | Implemented | `TransactionStateMachine`, 71 unit tests covering every state pair |
| PostgreSQL schema and migrations | Implemented | Flyway `V1__simulated_settlement_core.sql`; schema invariant tests |
| Simulated settlement | Implemented | `DeterministicSettlementSimulator`; outcome chosen by the amount's last two digits |
| Idempotency and concurrency | Implemented | Unique key plus fingerprint; concurrent tests with 16 and 24 threads |
| Append-only state history | Implemented | Grants plus triggers; tests as runtime role and as schema owner |
| Minimal reconciliation | Implemented | Manual endpoint and scheduled sweep; lost-response and timeout tests |
| HTTP API | Implemented | MockMvc tests and a manual run against PostgreSQL 16 |
| Local PostgreSQL via Docker Compose | Written, not yet run | `docker compose config` validates; no Docker daemon in the build environment |
| CI workflow | Written, not yet run | `.github/workflows/settlement-engine.yml` |
| Transactional outbox, consumer inbox, broker, retries, dead letters | Planned (Phase 2) | Not implemented |
| Python ingestion, Ruby rules, Laravel, Vue dashboard, Go stress tests, Mojo | Empty scaffolding | All files empty |

No benchmark, coverage percentage or production-readiness claim is made.

## 14. Technical Stack

The following technologies are part of the project direction or existing repository workspaces. Exact versions and compatible combinations must be pinned in the relevant component manifests.

| Technology | Intended use |
|---|---|
| Python | Ingestion, parsing, validation, and data normalization |
| Scrapy | Structured crawling where source access is permitted |
| Pydantic | Input and event schema validation |
| Pandas / NumPy | Data analysis where vectorized operations are useful |
| Ruby | Experimental strategy and rule evaluation |
| PHP / Laravel | Optional orchestration or control-plane integration |
| Java | Transaction lifecycle and settlement service |
| PostgreSQL | Durable transaction and audit persistence |
| RabbitMQ | Initial candidate for asynchronous event transport |
| Go | Concurrent load generation and stress testing |
| Mojo | Experimental runtime and performance research |
| Vue.js | Optional operational dashboard |
| Docker | Reproducible local development environments, once configured |

The project should minimize required dependencies for the first working end-to-end path. Kafka, Mojo, Laravel, and the dashboard are not prerequisites for proving the initial transaction invariants.

---

## 15. Development Roadmap

The roadmap prioritizes a small, demonstrable transaction path before expanding the number of runtimes.

### Phase 1 — Transaction Processing Core (done in milestone 1)

- Define the transaction data model.
- Implement the settlement state machine.
- Persist simulated operations in PostgreSQL.
- Add database constraints for critical invariants.
- Test commit, rollback, and invalid transitions.

**Milestone:** a repeatable local test proving that valid simulated operations are persisted and invalid transitions are rejected.

### Phase 2 — Reliable Event Delivery

- Introduce one message broker, initially RabbitMQ if it matches the current implementation.
- Define versioned event contracts.
- Add idempotency handling.
- Investigate Transactional Outbox and Consumer Inbox patterns.
- Add bounded retry and dead-letter handling.

**Milestone:** duplicate event delivery does not duplicate the simulated business effect.

### Phase 3 — Concurrency and Consistency

- Add concurrent request and consumer tests.
- Test row-level locking and unique constraints.
- Exercise worker restarts and lost responses.
- Document transaction isolation and recovery behavior.

**Milestone:** concurrency tests preserve documented transaction invariants.

### Phase 4 — Ouroboros Resilience Testing

- Add input fuzzing and boundary-value tests.
- Add state-machine property tests.
- Add Go-based concurrent load scenarios where useful.
- Add deterministic fault injection.
- Preserve regressions as repeatable tests.

**Milestone:** confirmed defects can be reproduced and prevented by regression tests.

### Phase 5 — Observability and Extended Polyglot Integration

- Add structured logs and useful metrics.
- Integrate optional runtime components through explicit contracts.
- Evaluate the value of Ruby strategy isolation, Laravel orchestration, Mojo experiments, and a dashboard.
- Publish reproducible performance reports.

**Milestone:** each added runtime demonstrates a measurable or educational benefit and has a documented operational cost.

---

## 16. Building, Running, and Testing

Everything below concerns the settlement engine, the only runnable component.

### Requirements

- Java 21 (the Maven wrapper downloads Maven 3.9.11)
- PostgreSQL 16, either through Docker Compose or an existing server
- Docker, if you want Testcontainers to provide the test database automatically

### Run the tests

```bash
cd 2-settlement-engine
./mvnw test                               # unit tests + PostgreSQL integration tests
./mvnw test -DexcludedGroups=postgres     # unit tests only, no database needed
```

Integration tests need a real PostgreSQL 16. With Docker running, Testcontainers starts `postgres:16-alpine`. Without Docker, point them at a **throwaway** server with a superuser connection:

```bash
export KNOTPAY_TEST_DB_URL=jdbc:postgresql://127.0.0.1:5432/postgres
export KNOTPAY_TEST_DB_USER=postgres
export KNOTPAY_TEST_DB_PASSWORD=...
./mvnw test
```

Each run creates a fresh `knotpay_it_<random>` database, applies the same bootstrap and migrations as a local run, and drops it at the end. If neither Docker nor `KNOTPAY_TEST_DB_URL` is available, the integration tests fail with an explanation instead of being skipped silently.

### Run the engine locally

```bash
cp .env.example .env              # edit the passwords; keep values in 'single quotes'
docker compose up -d --wait       # waits until PostgreSQL 16 is bootstrapped and healthy
cd 2-settlement-engine
set -a; . ../.env; set +a
./mvnw spring-boot:run            # Flyway migrates as knotpay_migrator, the app runs as knotpay_app
```

Without Docker, run `db/bootstrap/01-roles-and-schema.sql` once as a superuser in an empty `knotpay` database, set the two role passwords, and start the engine with the same environment variables.

### Try it

```bash
curl -i -X POST localhost:8080/api/v1/simulated-transactions \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-key-0001' \
  -d '{"payerRef":"acct_demo_a","payeeRef":"acct_demo_b","amountMinor":1999,"currency":"BRL"}'
```

Repeat the same request to see `Idempotent-Replayed: true`; change the amount with the same key to see `409`. The simulator picks the outcome from the last two digits of `amountMinor`:

| Last two digits | Simulated scenario | Engine result |
|---|---|---|
| `13` | Decline | `FAILED` |
| `77` | Executed, but the response is lost | `RECONCILIATION_REQUIRED`, then `SETTLED` after reconciliation |
| `78` | Timeout before execution | `RECONCILIATION_REQUIRED`, then `FAILED` (voided) after reconciliation |
| anything else | Executed | `SETTLED` |

Supported currencies are `BRL`, `USD` and `EUR`. Amounts above 1,000,000.00, unsupported currencies and identical payer and payee are persisted as `REJECTED`. Malformed input returns `400` and is never persisted.

## 17. Non-Goals and Current Limitations

KnotPay does not currently claim to provide:

- Real-money payment processing.
- A connection to banking rails or payment processors.
- Guaranteed profit, arbitrage, or market execution.
- Global atomicity across independent services.
- End-to-end exactly-once message delivery.
- Automatic zero-day discovery.
- An AI system that autonomously generates production security filters.
- Production-grade financial, regulatory, or compliance certification.
- Benchmark throughput or latency without published measurements.

Current limitations of the milestone 1 engine:

- Replays return the transaction's current state rather than a stored snapshot of the first response.
- A transaction stuck in `PROCESSING` is not re-driven automatically on replay; reconciliation handles it.
- The simulator shares the engine's database (in its own table and its own statements), which is a simplification of a real external system.
- No authentication or rate limiting on the HTTP API; it is meant for local use only.
- No outbox, broker, retry policy, metrics or load tests yet.

These boundaries are intentional. The project prioritizes correctness, reproducibility, and engineering evidence over broad claims.

---

## 18. Contributing

Contributions and technical discussions are welcome as the project matures.

Please prioritize:

- Small, reviewable changes.
- Explicit service contracts.
- Reproducible tests.
- Clear failure handling.
- Database-enforced invariants.
- Security-conscious defaults.
- Documentation that matches executable behavior.

When reporting a defect, include the component, runtime version, reproduction steps, expected behavior, observed behavior, and relevant logs with secrets removed.

Open an issue through the repository's GitHub Issues page:

[https://github.com/kauand3v/KnotPay/issues](https://github.com/kauand3v/KnotPay/issues)

---

## 19. License

A license should only be claimed after a corresponding `LICENSE` file is present in the repository. No reuse or redistribution terms are asserted by this README alone.

---

## 20. Author

**Kauan Oliveira**  
Independent Software Developer  
GitHub: [@kauand3v](https://github.com/kauand3v)

---

<p align="center">
  <strong>KnotPay</strong><br>
  <em>Make distributed decisions reliable. Make transaction behavior testable.</em>
</p>
