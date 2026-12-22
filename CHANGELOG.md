# Changelog

## 1.0.0 (unreleased)

### Added
- Transactional outbox: every state change commits together with its event.
- Event delivery with leases, exponential backoff, attempt limit, dead letters and replay.
- A demo consumer with an inbox that ignores repeated events and tolerates any order.
- Record of every reconciliation attempt; backoff and a limit for automatic attempts.
- Reconciliation runs that compare all payments with all simulator records.
- API for events, dead letters, consumer totals, reconciliation runs and an operations summary; OpenAPI document.
- Readiness and liveness checks.
- Dockerfile, and the engine as a service in Docker Compose.
- Five demo scenarios (11 to 15); the end-to-end script now checks the real Compose setup, a database outage and restarts.
- Compiler warnings as errors, Checkstyle and SpotBugs in `./mvnw verify`.
- Migration `V2`, which also creates events for payments stored by version 1.

### Changed
- An unsupported `Accept` header is refused with `406` **before** the payment is created. Earlier, the payment was created first.
- A request without a reachable database gets `503` after 5 seconds. Earlier it was `500` after 30.
- Invalid reconciliation settings stop startup.
- History timestamps use the time of the change instead of the start of the database transaction.
- `docker compose up` now also starts the engine. To run the engine from source, start only the database: `docker compose up -d --wait postgres`.
- Spring Boot 4.2.0 to 4.2.1.

### Fixed
- Payments whose simulator was unreachable could fill every reconciliation batch and block newer ones.
- API error messages for malformed requests never reached the client, and a malformed id was repeated in the answer.

### Removed
- 49 empty scaffolding files for Laravel, Ruby, Python, Mojo, Go and Vue, and unused Java placeholders. The ideas are in `docs/roadmap.md`.

## Milestone 1

- Simulated settlement engine: state machine, idempotent submission, append-only history, minimal reconciliation, schema invariants in PostgreSQL, tests, and PostgreSQL in Docker Compose.
