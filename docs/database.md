# Database and migrations

PostgreSQL 16, schema `knotpay`.

## Tables

| Table | Content | Can the application change it? |
|---|---|---|
| `transaction_state`, `allowed_transition` | States and allowed changes | No |
| `simulated_transaction` | One row per payment, current state | Only state columns, only along allowed changes |
| `transaction_state_history` | One row per state change | Append only |
| `transaction_event` | Outbox: one event per history row | Append only |
| `event_delivery` | Attempts, lease, status of each event | Yes, but `DELIVERED` is final and dead letters can only be replayed |
| `simulator_settlement` | The simulator's own records | Append only |
| `consumer_inbox`, `consumer_transaction_view`, `consumer_payee_total` | The consumer's data | Yes |
| `reconciliation_attempt` | Attempts to resolve an unknown outcome | Append only |
| `reconciliation_run`, `…_run_total`, `reconciliation_finding` | Results of reconciliation runs | Append only |

## Rules enforced by PostgreSQL

| Rule | Mechanism |
|---|---|
| One payment per idempotency key | Unique constraint |
| Only allowed state changes, version + 1 | Trigger and foreign key to `allowed_transition` |
| Payment, history and version agree at commit | Deferred constraint triggers |
| At most one `SETTLED` per payment | Partial unique index |
| One simulator record per payment | Unique constraint |
| No history entry without its event, no event without its delivery | Deferred constraint trigger and foreign key |
| No event applied twice by a consumer | Primary key of `consumer_inbox` |
| Append-only tables | No rights for the application, plus triggers that also stop the schema owner |
| Every payment is simulated | `CHECK (simulated)` |

## Roles

| Role | Use | Rights |
|---|---|---|
| Superuser | Creates roles and schema once | Only in the PostgreSQL container |
| `knotpay_migrator` | Flyway | Owns the schema |
| `knotpay_app` | The running engine | `SELECT`, `INSERT`, `UPDATE` on single columns. No `DELETE`, no schema changes |

`db/bootstrap/` runs once, when Compose starts with an empty volume. It creates the roles and sets their passwords.

## Migrations

Flyway applies `src/main/resources/db/migration/V*.sql` at startup, before the API accepts requests.

| Version | Content |
|---|---|
| `V1` | Payments, history, simulator, reference data |
| `V2` | Events, consumer, reconciliation attempts and runs. Adds tables only; creates an event for every existing history row. Those events are delivered after the upgrade |

Rules for new migrations:

1. Never change a released file. Flyway compares checksums and refuses to start.
2. Grant the application only what it needs, at the end of the file.
3. Extend `MigrationIT`: the upgrade must work with existing data, not only on an empty database.

There are no down migrations. Before upgrading data you want to keep, make a backup:

```bash
docker compose exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d knotpay -Fc' > knotpay.dump
```

An older engine does not run against a newer schema: PostgreSQL refuses its history entries, because they have no events. To go back, restore a backup with the matching engine version.

To restore, use a **new, empty** project, because the command replaces what is in the target. Set free ports in `.env` first:

```bash
docker compose -p knotpay-restored up -d --wait postgres
docker compose -p knotpay-restored exec -T postgres \
  sh -c 'pg_restore -U "$POSTGRES_USER" -d knotpay --clean --if-exists --exit-on-error' < knotpay.dump
docker compose -p knotpay-restored up -d --wait
```

## Looking inside

```bash
docker compose exec postgres sh -c 'psql -U "$POSTGRES_USER" -d knotpay -c "SELECT status, count(*) FROM knotpay.simulated_transaction GROUP BY status"'
```
