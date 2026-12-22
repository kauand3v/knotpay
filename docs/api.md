# API

The complete contract is [`openapi.yaml`](../2-settlement-engine/src/main/resources/static/openapi.yaml), also served at `http://127.0.0.1:8080/openapi.yaml`. A test compares it with the real routes and response fields.

There is no authentication. Use the API only on your own machine.

## Examples

These commands need a running engine, `curl` and `jq`.

```bash
API=http://127.0.0.1:8080/api/v1
KEY="example-$(date +%s)"

# Submit. The amount ends in 77: executed, but the response is lost
ID=$(curl -s -X POST "$API/simulated-transactions" \
  -H 'Content-Type: application/json' -H "Idempotency-Key: $KEY" \
  -d '{"payerRef":"acct_demo_a","payeeRef":"acct_demo_b","amountMinor":4077,"currency":"BRL"}' | jq -r .id)

# Read with history
curl -s "$API/simulated-transactions/$ID" | jq '{status, history: [.history[].toState]}'

# Resolve the unknown outcome, then list the attempts
curl -s -X POST "$API/simulated-transactions/$ID/reconcile" | jq '{action, status: .transaction.status}'
curl -s "$API/simulated-transactions/$ID/reconciliation-attempts" | jq

# Events, and what the consumer made of them. Delivery runs in the background, once per second
sleep 3
curl -s "$API/simulated-transactions/$ID/events" | jq '.[] | {toState, status, attempts}'
curl -s "$API/consumer/transactions/$ID" | jq
curl -s "$API/consumer/payees/acct_demo_b/totals" | jq

# Dead letters
curl -s "$API/events/dead-letters" | jq 'length'

# Compare all records of both sides
curl -s -X POST "$API/reconciliation-runs" | jq '{run: .run, findings: (.findings | length)}'

# Overview
curl -s "$API/operations/summary" | jq
```

If the sweep was faster, `reconcile` answers `NOT_ELIGIBLE`, because the payment is already final.

## Answers of `reconcile`

| `action` | Meaning |
|---|---|
| `RESOLVED` | The outcome was found and applied |
| `STILL_UNKNOWN` | The simulator could not be reached; nothing changed |
| `MARKED_RECONCILIATION_REQUIRED` | The payment was stuck in `PROCESSING` and no record exists; the next attempt resolves it |
| `ALREADY_RESOLVED` | Someone else resolved it at the same moment |
| `NOT_ELIGIBLE` | Already final, or still being processed normally |

## Errors

Errors use the problem details format (RFC 9457, `application/problem+json`). Invalid fields are listed in `violations`.

```json
{"title": "Idempotency key reused with a different payload", "status": 409, "detail": "Idempotency-Key was already used with a different request payload"}
```

| Status | When | Repeat with the same key? |
|---|---|---|
| 400 | Malformed body, invalid field, missing or invalid key | After correcting the request |
| 404 | Unknown payment, event or run | |
| 406, 415 | Unsupported `Accept` or `Content-Type`; nothing was created | After correcting the header |
| 409 | Key used with another body, or the event is not a dead letter | No |
| 503 | Database unavailable | Yes |
| 500 | Unexpected error | Yes. The key prevents a second payment |

`REJECTED` and `FAILED` are not errors. They are results, returned with `201`.
