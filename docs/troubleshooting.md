# Troubleshooting

Start with `docker compose ps` and `docker compose logs engine`.

| Symptom | Cause and solution |
|---|---|
| Compose says a password variable is missing | `.env` is missing or incomplete. Copy `.env.example` and set the three passwords |
| `port is already allocated` | Change `KNOTPAY_DB_PORT` or `KNOTPAY_HTTP_PORT` in `.env`. For the demo: `KNOTPAY_BASE_URL=http://127.0.0.1:<port> scripts/demo/run-demo.sh` |
| Engine log: `password authentication failed` | The volume was created with other passwords. Use the old ones, set new ones (below), or start fresh under another name: `docker compose -p knotpay2 up -d --build --wait` |
| Image build cannot download Maven packages | Your network needs a proxy or its own certificate. `compose-e2e.sh` accepts an extra Compose file in `KNOTPAY_E2E_OVERRIDE`; `docker compose` accepts one with `-f` |
| Flyway: `checksum mismatch` | A released migration was edited. Restore the file and add a new migration |
| Demo exits with code 2, "did not answer" | The engine is not running, or uses another address. Set `KNOTPAY_BASE_URL` |
| Demo scenarios 11 to 14 fail | `KNOTPAY_EVENT_DISPATCH_ENABLED` is `false` |
| Demo scenario 5 shows `NOT_ELIGIBLE` | Normal: the sweep was faster. The final state is still checked |
| `400 Malformed request` | `amountMinor` must be a JSON integer, not `"2500"` or `25.00`. Unknown fields are refused |
| `415` | Add `-H 'Content-Type: application/json'` |
| `503` | The database cannot be reached. Send the request again later with the **same** key |
| A payment stays in `RECONCILIATION_REQUIRED` | Look at `/reconciliation-attempts` and at `needsAttention` in `/api/v1/operations/summary`, then call `/reconcile` |
| Events stay `PENDING` | Dispatch is off, or the next attempt is in the future (`nextAttemptAt`) |
| Events are `DEAD` | Read `lastError`, remove the cause, then `POST /api/v1/events/{eventId}/replay` |
| Integration tests cannot find a database | Start Docker, or set `KNOTPAY_TEST_DB_URL`; see [testing](testing.md) |

## Setting new database passwords

Put the new values in `.env`, recreate the containers, then apply them to the existing roles:

```bash
docker compose up -d --wait postgres
docker compose exec postgres bash /docker-entrypoint-initdb.d/02-set-passwords.sh
docker compose up -d --wait
```
