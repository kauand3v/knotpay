# Security

KnotPay is a laboratory for one person on one machine. This page describes what it protects, what it does not, and what was found on 2026-12-22. It is a self-review, not an independent audit, and it says nothing about PCI DSS or any other standard.

## Threat model

**Worth protecting:** the correctness of the records, the database passwords, and the machine that runs KnotPay. There is no real money or personal data.

| Trust boundary | Assumption |
|---|---|
| Client to API | **Everyone who can reach the port is trusted.** No authentication |
| Engine to PostgreSQL | Engine code can have defects; the database checks the most important rules itself |
| Engine to consumer | Event payloads are checked before use |
| Containers to host | The engine container is restricted |

| Threat | Protection | What remains |
|---|---|---|
| Access from the network | Ports bound to `127.0.0.1` | Any local program or user can call the API |
| A web page you visit calls the API | A payment needs a JSON content type and a custom header, which browsers do not send across sites without permission, and the API grants none | Requests without a body (`reconcile`, `replay`, new reconciliation run) can be triggered blindly. They cannot create or falsify a payment |
| SQL injection | Bind parameters only | |
| Oversized or malformed input | Field patterns, length limits, integers only, unknown fields refused | No rate limit; a local program can fill the disk |
| Duplicate or concurrent requests | Unique key, locks, constraints | |
| Rewriting history | Append-only tables, no rights for the application | A database superuser can do anything |
| Information in errors or logs | Fixed messages, no input repeated, exception types instead of driver messages. Logs contain ids and states | Unexpected errors are logged with a stack trace, on your machine only |
| Stolen application password | No schema changes, no deletion, single columns only | Payments can still be created and read |
| Defect in the engine used to attack the host | Unprivileged user, read-only file system, no capabilities, no privilege escalation | |

## Findings

| # | Severity | Finding | Evidence | Status |
|---|---|---|---|---|
| 1 | High if exposed, accepted locally | No authentication, authorization, TLS or rate limit | By design, [specification](v1/specification.md) | **Open.** Do not expose the ports |
| 2 | Medium | The engine's base image contains 11 known High vulnerabilities (glibc, passwd, and Go code in the tool `pebble`, which KnotPay does not start), and 210 Medium | Trivy scan of the built image. Fixed packages exist, but the published base image did not include them yet | **Open.** Run `docker compose build --pull engine` regularly |
| 3 | Medium | The official `postgres:16` image contains 2 Critical and 102 High known vulnerabilities. 30 have a fix and are all in `gosu`, a helper that runs only at container start. For the others Debian has no fixed package | Trivy scan | **Open.** Run `docker compose pull postgres` regularly. PostgreSQL is reachable only locally |
| 4 | Medium | A request with an unsupported `Accept` header created a payment and then reported an error | `OperationsApiIT.unacceptableResponseFormatIsRefusedBeforeAnythingIsWritten` | **Fixed** |
| 5 | Medium | Payments with an unreachable simulator were retried forever and could block others | `ReconciliationIT.sweepGivesUpAfterTheConfiguredLimitAndListsTheTransaction` | **Fixed** |
| 6 | Low | A malformed id was repeated in the error answer | `ApiErrorReportingIT.malformedIdDoesNotEchoTheInput` | **Fixed** |
| 7 | Low | Zero or negative settings were accepted | `ConfigurationTest` | **Fixed** |
| 8 | Low | Image names have no digest, so builds on different days can differ | `docker-compose.yml`, `Dockerfile` | **Accepted**, so that security updates arrive without a change |
| 9 | Low | Passwords are environment variables, visible to Docker users of the machine | `docker-compose.yml` | **Accepted** for local use |
| 10 | Info | No known vulnerability (Medium or higher) in the 55 Java libraries of the jar | Trivy scan | |
| 11 | Info | No secret found in the repository files | Trivy secret scan | |

A vulnerability count says which packages are old, not whether KnotPay can be attacked through them. That was not analysed case by case.

## Before anything beyond a local laboratory

At least: authentication and authorization per client, TLS, rate limits, secrets outside environment variables, a data retention policy, monitoring and alerts, backups that have been restored, load tests, an independent security review, and legal advice for anything involving real payments.
