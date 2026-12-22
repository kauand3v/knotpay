# V1 audit and gap analysis

Date: 2026-12-22. Written before any V1 code change. It describes the repository as it was found.

## Starting state

| Item | Value |
|---|---|
| Repository | `kauand3v/knotpay`, `main` at `94158280b7e0cd91b1a43c6a85999f6d715180a8` (merge of PR 1) |
| Uncommitted work | Earlier changes (error handling, demo scripts) existed only as a patch file. It applied cleanly to `main` and is preserved here |
| Working branch | `v1/complete-knotpay`, local only |
| AGENTS.md, LICENSE, CHANGELOG | Not present |
| Baseline, re-run on 2026-12-22 | `./mvnw -B clean verify`: 136 run, 0 failed, 0 errors, 0 skipped (Testcontainers, PostgreSQL 16) |

## Inventory

States: 1 implemented and verified, 2 implemented but insufficiently tested, 3 partial, 4 missing, 5 broken, 6 obsolete scaffolding, 7 intentionally deferred.

| Component | State | Evidence | Missing work | Priority |
|---|---|---|---|---|
| State machine (8 states) | 1 | `TransactionStateMachine`, all 64 pairs tested, mirrored in PostgreSQL | None | |
| Submission idempotency | 1 | Unique key, SHA-256 fingerprint, 24-thread test | None | |
| State history | 2 | Append-only by grant and trigger | `recorded_at` uses the start of the database transaction, `updated_at` uses the real time. After a lock wait the two disagree | Medium |
| Per-transaction simulated settlement | 1 | `DeterministicSettlementSimulator`, unique record per transaction | Test for a response that arrives after reconciliation | Medium |
| Reconciliation of unknown outcomes | 3 | Manual endpoint and sweep | No attempt limit, no backoff, no record of attempts. A full batch of unreachable items is retried every sweep and starves newer ones | High |
| Reconciliation of records (engine against simulator) | 4 | Nothing compares amounts, totals or missing records | Reconciliation runs with stored totals and findings | High |
| Outbox, inbox, retries, backoff, dead letters, replay, duplicate detection | 4 | README phase 2, charter section 6; postponed after milestone 1 | All of it | High |
| HTTP API | 3 | Four routes tested | An unacceptable `Accept` header returns 406 after the transaction was already committed. No OpenAPI document. No operational view | High |
| Configuration | 2 | `application.yml` | Invalid values (zero batch, negative durations) are accepted at startup | Medium |
| Docker Compose | 3 | PostgreSQL only | **The engine is not in Compose and there is no Dockerfile.** Earlier summaries said Compose starts the application end to end; in fact a script starts PostgreSQL in Compose and runs the jar on the host | High |
| Health and readiness | 4 | No endpoint; scripts probe for a 404 | Readiness that includes the database | High |
| Migrations | 2 | V1 on an empty database | No upgrade path tested, because only one version existed | High |
| Demo, 10 scenarios | 1 | `scripts/demo/run-demo.sh`, 34 checks against the real API | Scenarios for the new V1 capabilities | Medium |
| Static analysis, formatting | 4 | Nothing configured | Add both to the build | Medium |
| CI | 3 | Runs tests | Quality gates and Compose check | Medium |
| README | 3 | Accurate, but mixes a polyglot target architecture with the implementation | Rewrite around what exists | High |
| `.docker/`, `1-ingestion-stream/`, `engine-ruby/`, `scraper-python/`, `core-mojo/`, `dashboard/`, `scripts/go-stress-test/` | 6 | Every file is 0 or 1 byte | Remove (see below) | Medium |
| Java placeholders `broker/`, `repository/`, `state/`, and `schema-postgres/init.sql` | 6 | 0 bytes, superseded | Remove | Medium |
| Python ingestion, Ruby rules, Laravel, Vue, Go, Mojo | 7 | Ideas in the README only | Kept in the roadmap as ideas, not in V1 | |

## Contradictions found

1. "Compose starts the application" (reports) against `docker-compose.yml`, which defines PostgreSQL only.
2. The README architecture shows five runtimes and a broker; one Java service exists.
3. An earlier planning note postponed the outbox, while the charter lists event delivery guarantees, retries and dead letters as the purpose of the project. V1 follows the charter.

## Proposed removals

All files listed as state 6 contain nothing: 25 are empty and 24 hold a single newline. Checks made before removal: no reference from Maven, Compose, CI or scripts; only the README layout section mentions them. Several names (`concorrente_spider.py`, `ChatBot.vue`, `thresholds.yml`) come from the earlier FluxoScrape idea. They stay available in Git history and on the old remote branch, and the ideas behind them stay in `docs/roadmap.md`.
