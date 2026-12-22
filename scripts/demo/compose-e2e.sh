#!/usr/bin/env bash
# End-to-end check of the documented setup: builds the engine image, starts the real
# docker-compose.yml in a DISPOSABLE project, and checks the demo, restarts, a database outage and
# shutdown.
#
#   scripts/demo/compose-e2e.sh
#
# What it does, and what it never does:
#   - Creates a unique Compose project (knotpay-e2e-<timestamp>-<pid>) with its own volume and image.
#     It never touches the default "knotpay" project or its data.
#   - Generates random passwords into a temporary file (mode 600). It never reads or writes your .env.
#   - Publishes PostgreSQL and the API on 127.0.0.1 only, on ports you can override:
#       KNOTPAY_E2E_DB_PORT (default 55439), KNOTPAY_E2E_HTTP_PORT (default 18089)
#   - On exit it removes the containers, network, image and the one volume of ITS project only.
#     Set KNOTPAY_E2E_KEEP=1 to keep them for inspection.
#   - KNOTPAY_E2E_OVERRIDE may name one extra Compose file, for example for a build behind a proxy.
#
# Requirements: Docker with Compose v2, curl, jq.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
PROJECT="knotpay-e2e-$(date -u +%Y%m%d%H%M%S)-$$"
DB_PORT="${KNOTPAY_E2E_DB_PORT:-55439}"
HTTP_PORT="${KNOTPAY_E2E_HTTP_PORT:-18089}"
BASE_URL="http://127.0.0.1:$HTTP_PORT"
TMP="$(mktemp -d "${TMPDIR:-/tmp}/knotpay-e2e.XXXXXX")"
ENV_FILE="$TMP/e2e.env"

for tool in docker curl jq; do
    command -v "$tool" >/dev/null 2>&1 || { echo "e2e: '$tool' is required" >&2; exit 2; }
done
docker info >/dev/null 2>&1 || { echo "e2e: the Docker daemon is not reachable" >&2; exit 2; }

# Exported variables win over --env-file, for example after `set -a; . ../.env`. Drop them, so that
# this project always gets its own ports and passwords.
unset POSTGRES_SUPERUSER POSTGRES_SUPERUSER_PASSWORD KNOTPAY_MIGRATOR_DB_PASSWORD KNOTPAY_APP_DB_PASSWORD \
    KNOTPAY_DB_PORT KNOTPAY_HTTP_PORT KNOTPAY_RECONCILIATION_SWEEP_ENABLED KNOTPAY_EVENT_DISPATCH_ENABLED

COMPOSE=(docker compose --env-file "$ENV_FILE" -p "$PROJECT" -f "$ROOT/docker-compose.yml")
if [ -n "${KNOTPAY_E2E_OVERRIDE:-}" ]; then COMPOSE+=(-f "$KNOTPAY_E2E_OVERRIDE"); fi

say() { printf 'e2e: %s\n' "$1"; }
fail() { printf 'e2e: FAILED: %s\n' "$1" >&2; exit 1; }
expect() { # expect <description> <expected> <actual>
    if [ "$2" != "$3" ]; then fail "$1: expected $2, got $3"; fi
    say "ok: $1 ($3)"
}

cleanup() {
    status=$?
    if [ "$status" -ne 0 ]; then "${COMPOSE[@]}" logs --tail 40 engine >&2 || true; fi
    if [ "${KNOTPAY_E2E_KEEP:-0}" = "1" ]; then
        say "kept project $PROJECT (settings: $ENV_FILE)"
        exit "$status"
    fi
    # The project name is unique to this run, so -v can only remove the volume created above.
    "${COMPOSE[@]}" down -v --rmi local >/dev/null 2>&1 || true
    say "removed the containers, network, volume and image of $PROJECT"
    rm -f "$ENV_FILE"
    rmdir "$TMP"
    exit "$status"
}
trap cleanup EXIT

pw() { od -An -N16 -tx1 /dev/urandom | tr -d ' \n'; }
http() { curl -s -o /dev/null -w '%{http_code}' --max-time 15 "$@" || true; }
sql() { "${COMPOSE[@]}" exec -T postgres psql -U knotpay_admin -d knotpay -Atc "$1"; }
wait_http() { # wait_http <expected status>
    local code=""
    for _ in $(seq 1 60); do
        code=$(http "$BASE_URL/actuator/health/readiness")
        [ "$code" = "$1" ] && break
        sleep 1
    done
    printf '%s' "$code"
}

umask 077
cat > "$ENV_FILE" <<SETTINGS
POSTGRES_SUPERUSER='knotpay_admin'
POSTGRES_SUPERUSER_PASSWORD='$(pw)'
KNOTPAY_MIGRATOR_DB_PASSWORD='$(pw)'
KNOTPAY_APP_DB_PASSWORD='$(pw)'
KNOTPAY_DB_PORT='$DB_PORT'
KNOTPAY_HTTP_PORT='$HTTP_PORT'
SETTINGS

say "building and starting $PROJECT"
"${COMPOSE[@]}" up -d --build --wait
expect "ready as soon as Compose reports healthy" 200 "$(http "$BASE_URL/actuator/health/readiness")"
expect "migrations applied" "1,2" "$(sql "SELECT string_agg(version, ',' ORDER BY installed_rank) FROM knotpay.flyway_schema_history WHERE success")"
expect "engine runs unprivileged" 10001 "$("${COMPOSE[@]}" exec -T engine id -u)"

say "demo, first run"
KNOTPAY_BASE_URL="$BASE_URL" "$ROOT/scripts/demo/run-demo.sh"
say "demo, second run on the same database"
KNOTPAY_BASE_URL="$BASE_URL" "$ROOT/scripts/demo/run-demo.sh" | tail -n 5

say "stopping PostgreSQL"
"${COMPOSE[@]}" stop postgres >/dev/null 2>&1
expect "readiness reports the outage" 503 "$(wait_http 503)"
expect "liveness is unaffected" 200 "$(http "$BASE_URL/actuator/health/liveness")"
expect "a submission is refused clearly" 503 "$(http -X POST "$BASE_URL/api/v1/simulated-transactions" \
    -H 'Content-Type: application/json' -H "Idempotency-Key: outage-$PROJECT" \
    -d '{"payerRef":"a","payeeRef":"b","amountMinor":100,"currency":"BRL"}')"
"${COMPOSE[@]}" start postgres >/dev/null 2>&1
expect "the engine recovers without a restart" 200 "$(wait_http 200)"

before="$(sql "SELECT count(*) FROM knotpay.simulated_transaction")"
"${COMPOSE[@]}" stop engine >/dev/null 2>&1
expect "clean shutdown on SIGTERM" 143 "$(docker inspect -f '{{.State.ExitCode}}' "$("${COMPOSE[@]}" ps -aq engine)")"
"${COMPOSE[@]}" down >/dev/null 2>&1
"${COMPOSE[@]}" up -d --wait >/dev/null 2>&1
expect "payments kept after down and up" "$before" "$(sql "SELECT count(*) FROM knotpay.simulated_transaction")"

expect "no payment with two settlements" 0 "$(sql "SELECT count(*) FROM (SELECT 1 FROM knotpay.transaction_state_history WHERE to_state = 'SETTLED' GROUP BY transaction_id HAVING count(*) > 1) x")"
expect "no history entry without its event" 0 "$(sql "SELECT count(*) FROM knotpay.transaction_state_history h LEFT JOIN knotpay.transaction_event e USING (transaction_id, sequence_no) WHERE e.event_id IS NULL")"
say "all checks passed"
