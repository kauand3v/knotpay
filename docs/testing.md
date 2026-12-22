# Testing

```bash
cd 2-settlement-engine
./mvnw verify                             # everything below
./mvnw test                               # tests only
./mvnw test -DexcludedGroups=postgres     # unit tests only, no Docker needed
./mvnw test -Dtest=EventDeliveryIT        # one class
```

`verify` stops on a failing test, a compiler warning, a Checkstyle violation (`config/checkstyle.xml`) or a SpotBugs finding. One SpotBugs pattern is switched off, with the reason in `config/spotbugs-exclude.xml`.

## Database for integration tests

With Docker, Testcontainers starts PostgreSQL 16 automatically. Without Docker, name a **throwaway** server and a superuser:

```bash
export KNOTPAY_TEST_DB_URL=jdbc:postgresql://127.0.0.1:5432/postgres
export KNOTPAY_TEST_DB_USER=postgres
export KNOTPAY_TEST_DB_PASSWORD=...
./mvnw verify
```

The tests create databases named `knotpay_it_<random>` and remove them at the end. They also create the two KnotPay roles **and set test passwords on them**, so do not point them at the server of your local KnotPay.

## What is covered

| Class | Subject |
|---|---|
| `TransactionStateMachineTest` | All 64 combinations of states |
| `InputValidationTest`, `RequestFingerprintTest`, `SimulationScenarioTest`, `ExponentialBackoffTest`, `StateChangedV1Test`, `ConfigurationTest` | Rules without a database |
| `IdempotencyIT` | Replay, conflict, rollback, 24 identical and 16 conflicting requests at once |
| `SettlementLifecycleIT` | Settlement, decline, lost response, timeout, crashes, concurrent reconciliation |
| `EventDeliveryIT` | Outbox, inbox, duplicates, order, retries, dead letters, replay, crashes, leases, parallel dispatchers |
| `ReconciliationIT` | Attempts, backoff, limit, late answers, every kind of finding |
| `ResilienceIT` | Random failures and parallel work with three fixed seeds, then all invariants |
| `SchemaInvariantsIT` | PostgreSQL refuses invalid changes, also from the schema owner |
| `MigrationIT` | Empty database, and upgrade from version 1 with data |
| `ApplicationLifecycleIT` | Restart, database outage and recovery, wrong password, invalid settings, roles |
| `SimulatedTransactionApiIT`, `OperationsApiIT`, `ApiErrorReportingIT`, `OpenApiContractIT` | HTTP behaviour and contract |

If `ResilienceIT` fails, its message names the seed, so the same sequence of injected failures can be repeated. Thread timing still varies between runs.

## Do the tests notice defects?

On 2026-12-22, nine defects were introduced one at a time into a scratch copy. At least one test failed for each.

| Defect | Failing tests |
|---|---|
| Consumer ignores its inbox | 4 |
| Result stored after the lease was lost | 1 |
| Delivery retries never end | 1 |
| Older event overwrites newer status | 2 |
| Key accepted with another body | 3 |
| Unknown outcome treated as failed | 19 |
| Automatic reconciliation never gives up | 1 |
| Two dispatchers claim the same event | 2 |
| State change without its event | 66 |

This is a sample, not a coverage measurement.

## End-to-end check

```bash
scripts/demo/compose-e2e.sh
```

It builds the image and starts the real `docker-compose.yml` under a unique name. It runs the demo twice, stops and restarts PostgreSQL, checks a clean shutdown, checks that data survives, and removes everything it created. Your own KnotPay containers and data are not touched. CI runs `./mvnw verify` and this script.

Not tested: load, long running times, several engine instances on different machines, disk failures.
