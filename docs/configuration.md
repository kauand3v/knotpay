# Configuration

Compose reads `.env` in the repository root. Copy `.env.example` and keep every value in single quotes. Git ignores `.env`.

## Settings in `.env`

| Variable | Default | Meaning |
|---|---|---|
| `POSTGRES_SUPERUSER_PASSWORD` | required | Superuser of the local container, used only for the first setup |
| `KNOTPAY_MIGRATOR_DB_PASSWORD` | required | Role that applies migrations |
| `KNOTPAY_APP_DB_PASSWORD` | required | Role of the running engine |
| `POSTGRES_SUPERUSER` | `knotpay_admin` | Name of the superuser |
| `KNOTPAY_DB_PORT` | `5432` | PostgreSQL port on your machine |
| `KNOTPAY_HTTP_PORT` | `8080` | API port on your machine |
| `KNOTPAY_RECONCILIATION_SWEEP_ENABLED` | `true` | Resolve unknown outcomes automatically |
| `KNOTPAY_EVENT_DISPATCH_ENABLED` | `true` | Deliver events. The demo needs it |

Only for running the engine from source:

| Variable | Default | Meaning |
|---|---|---|
| `KNOTPAY_DB_URL` | `jdbc:postgresql://127.0.0.1:5432/knotpay?currentSchema=knotpay` | If you change `KNOTPAY_DB_PORT`, change it here too |
| `KNOTPAY_HTTP_ADDRESS` | `127.0.0.1` | Do not change: the API has no authentication |
| `KNOTPAY_MIGRATOR_DB_USER`, `KNOTPAY_APP_DB_USER` | `knotpay_migrator`, `knotpay_app` | The setup scripts create exactly these names |

## Settings in `application.yml`

Defaults for the laboratory. From source, any of them can be overridden, for example with `KNOTPAY_EVENTS_MAX_ATTEMPTS=3`. Compose passes only the variables listed above.

| Property | Default | Meaning |
|---|---|---|
| `knotpay.reconciliation.processing-stale-after` | `30s` | When a payment in `PROCESSING` counts as stuck |
| `knotpay.reconciliation.sweep-interval` | `15s` | Pause between sweeps |
| `knotpay.reconciliation.batch-size` | `100` | Payments per sweep |
| `knotpay.reconciliation.max-automatic-attempts` | `8` | Then a person must act; `/reconcile` still works |
| `knotpay.reconciliation.retry-backoff`, `max-retry-backoff` | `15s`, `15m` | Pause after a failed attempt: doubles up to the maximum |
| `knotpay.events.poll-interval` | `1s` | Pause between delivery rounds |
| `knotpay.events.batch-size` | `50` | Events per round |
| `knotpay.events.lease` | `30s` | How long a dispatcher owns an event. Must exceed the time for one batch |
| `knotpay.events.max-attempts` | `5` | Then the event is a dead letter |
| `knotpay.events.base-backoff`, `max-backoff` | `1s`, `1m` | Pause after a failed delivery: doubles up to the maximum |

Zero, negative or contradictory values stop the engine at startup with a message naming the setting.
