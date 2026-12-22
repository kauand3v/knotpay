#!/usr/bin/env bash
# KnotPay demo: walks through the reliability scenarios of the SIMULATED settlement engine and
# checks every expected result through the public API. Scenarios 1 to 10 cover payments, 11 to 15
# cover event delivery and reconciliation runs. Nothing here touches real money, a real provider
# or a real account; every request uses synthetic data.
#
# Requirements: bash, curl, jq, and a running engine with event dispatch enabled (the default).
# What each scenario shows and which tests cover it: docs/demo.md
#
#   scripts/demo/run-demo.sh                      # engine on http://127.0.0.1:8080
#   KNOTPAY_BASE_URL=http://127.0.0.1:18080 scripts/demo/run-demo.sh
#
# Every run uses fresh idempotency keys and a fresh payee, so it can be repeated against the same
# database. The payments it creates stay there, because KnotPay never deletes payments; use
# scripts/demo/compose-e2e.sh for a run that leaves nothing behind.
# Exit code 0 means every check passed; 1 means at least one check failed; 2 means setup failed.
set -uo pipefail

BASE_URL="${KNOTPAY_BASE_URL:-http://127.0.0.1:8080}"
V1="${BASE_URL%/}/api/v1"
API="$V1/simulated-transactions"
RUN_ID="$(date -u +%Y%m%dT%H%M%S)-$$"
CONCURRENCY="${KNOTPAY_DEMO_CONCURRENCY:-20}"
WORKDIR="$(mktemp -d "${TMPDIR:-/tmp}/knotpay-demo.XXXXXX")"
trap 'rm -rf "$WORKDIR"' EXIT

PASS=0
FAIL=0

for tool in curl jq; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        echo "setup: '$tool' is required but not installed" >&2
        exit 2
    fi
done

if [ -t 1 ]; then GREEN=$'\e[32m'; RED=$'\e[31m'; BOLD=$'\e[1m'; RESET=$'\e[0m'; else GREEN=""; RED=""; BOLD=""; RESET=""; fi

section() { printf '\n%s== %s ==%s\n' "$BOLD" "$1" "$RESET"; }
note() { printf '   %s\n' "$1"; }
check() { # check <description> <expected> <actual>
    if [ "$2" = "$3" ]; then
        PASS=$((PASS + 1)); printf '   %sPASS%s %s (%s)\n' "$GREEN" "$RESET" "$1" "$3"
    else
        FAIL=$((FAIL + 1)); printf '   %sFAIL%s %s: expected %s, got %s\n' "$RED" "$RESET" "$1" "$2" "$3"
    fi
}

key() { printf 'demo-%s-%s' "$RUN_ID" "$1"; }

body() { # body <amountMinor> [payee]
    jq -cn --argjson amount "$1" --arg payee "${2:-acct_demo_payee}" \
        '{payerRef:"acct_demo_payer", payeeRef:$payee, amountMinor:$amount, currency:"BRL", reference:"knotpay demo"}'
}

wait_for() { # wait_for <seconds> <expected> <command...>: polls, then prints the last output
    local deadline=$((SECONDS + $1)) expected=$2 actual=""
    shift 2
    while :; do
        actual=$("$@" 2>/dev/null)
        if [ "$actual" = "$expected" ] || [ "$SECONDS" -ge "$deadline" ]; then break; fi
        sleep 0.3
    done
    printf '%s' "$actual"
}

# submit <name> <idempotency-key> <json-body>: writes $WORKDIR/<name>.status, .headers, .json
submit() {
    curl -sS -o "$WORKDIR/$1.json" -D "$WORKDIR/$1.headers" -w '%{http_code}' \
        -X POST "$API" -H 'Content-Type: application/json' -H "Idempotency-Key: $2" \
        --data "$3" > "$WORKDIR/$1.status" 2>"$WORKDIR/$1.err" || echo "000" > "$WORKDIR/$1.status"
}
status_of() { cat "$WORKDIR/$1.status"; }
field() { jq -r "$2" "$WORKDIR/$1.json"; }
replayed_header() { tr -d '\r' < "$WORKDIR/$1.headers" | awk -F': ' 'tolower($1)=="idempotent-replayed"{print $2}'; }
get_tx() { curl -sS "$API/$1"; }
reconcile() { curl -sS -X POST "$API/$1/reconcile"; }
events() { curl -sS "$API/$1/events" | jq -c "$2"; }        # events <transaction id> <jq filter>
consumer() { curl -sS "$V1/consumer/transactions/$1" | jq -c "$2"; }
payee_total() { curl -sS "$V1/consumer/payees/$PAYEE/totals" | jq -c '.[0] | [.settledCount, .settledAmountMinor]'; }

# --- Preflight ------------------------------------------------------------------------------
printf '%sKnotPay simulated settlement engine: reliability demo%s\n' "$BOLD" "$RESET"
note "API:    $API"
note "Run id: $RUN_ID (all data is synthetic; nothing real is settled)"
probe=$(curl -sS -o /dev/null -w '%{http_code}' "$API/00000000-0000-0000-0000-000000000000" 2>/dev/null || true)
if [ "$probe" != "404" ]; then
    echo "setup: the engine did not answer at $API (HTTP '$probe'). Start it first; see docs/demo.md" >&2
    exit 2
fi

# --- 1. Normal settlement -------------------------------------------------------------------
section "1. Normal simulated settlement (amount 25.00 BRL)"
K1=$(key 01); B1=$(body 2500)
submit s1 "$K1" "$B1"
check "HTTP status" 201 "$(status_of s1)"
check "status" SETTLED "$(field s1 .status)"
check "simulated flag" true "$(field s1 .simulated)"
TX1=$(field s1 .id)
check "history entries" 5 "$(get_tx "$TX1" | jq '.history | length')"
note "history: $(get_tx "$TX1" | jq -r '[.history[].toState] | join(" -> ")')"

# --- 2. Decline -----------------------------------------------------------------------------
section "2. Declined by the simulator (amount ending in 13)"
K2=$(key 02); B2=$(body 1013)
submit s2 "$K2" "$B2"
check "HTTP status" 201 "$(status_of s2)"
check "status" FAILED "$(field s2 .status)"
check "terminal" true "$(field s2 .terminal)"
TX2=$(field s2 .id)
note "reason: $(field s2 .outcomeReason)"

# --- 3. Unknown outcome after execution -----------------------------------------------------
section "3. Executed, but the response was lost (amount ending in 77)"
K3=$(key 03); B3=$(body 4077)
submit s3 "$K3" "$B3"
check "HTTP status" 201 "$(status_of s3)"
check "status (never assumed SETTLED)" RECONCILIATION_REQUIRED "$(field s3 .status)"
check "terminal" false "$(field s3 .terminal)"
TX3=$(field s3 .id)

# --- 4. Timeout before execution ------------------------------------------------------------
section "4. Timed out before the simulator executed anything (amount ending in 78)"
K4=$(key 04); B4=$(body 5078)
submit s4 "$K4" "$B4"
check "HTTP status" 201 "$(status_of s4)"
check "status (never assumed FAILED either)" RECONCILIATION_REQUIRED "$(field s4 .status)"
TX4=$(field s4 .id)

# --- 5. Reconciliation ----------------------------------------------------------------------
section "5. Reconciliation resolves both unknown outcomes"
# If the engine runs with the scheduled sweep enabled, it may already have resolved them; the
# final state is what matters, so both RESOLVED and NOT_ELIGIBLE (already terminal) are reported.
R3=$(reconcile "$TX3"); A3=$(jq -r .action <<<"$R3")
note "lost response -> reconcile action: $A3"
check "lost response resolves to" SETTLED "$(jq -r .transaction.status <<<"$R3")"
R4=$(reconcile "$TX4"); A4=$(jq -r .action <<<"$R4")
note "timeout -> reconcile action: $A4"
check "timeout resolves to" FAILED "$(jq -r .transaction.status <<<"$R4")"
note "reason: $(jq -r .transaction.outcomeReason <<<"$R4")"
check "second reconcile is a no-op" NOT_ELIGIBLE "$(reconcile "$TX3" | jq -r .action)"

# --- 6. Idempotent replay -------------------------------------------------------------------
section "6. Replay: same key, same body"
submit s6 "$K1" "$B1"
check "HTTP status" 200 "$(status_of s6)"
check "Idempotent-Replayed header" true "$(replayed_header s6)"
check "same transaction id" "$TX1" "$(field s6 .id)"
check "history unchanged" 5 "$(get_tx "$TX1" | jq '.history | length')"

# --- 7. Conflict ----------------------------------------------------------------------------
section "7. Conflict: same key, different body"
submit s7 "$K1" "$(body 2501)"
check "HTTP status" 409 "$(status_of s7)"
check "problem title" "Idempotency key reused with a different payload" "$(field s7 .title)"
check "original amount untouched" 2500 "$(get_tx "$TX1" | jq .amountMinor)"

# --- 8. Concurrent duplicates ---------------------------------------------------------------
section "8. $CONCURRENCY concurrent identical requests with one key"
K8=$(key 08); B8=$(body 3300)
for i in $(seq 1 "$CONCURRENCY"); do
    submit "c$i" "$K8" "$B8" &
done
wait
for i in $(seq 1 "$CONCURRENCY"); do status_of "c$i"; echo; done > "$WORKDIR/statuses"
for i in $(seq 1 "$CONCURRENCY"); do field "c$i" .id 2>/dev/null; done | sort -u > "$WORKDIR/ids"
created=$(grep -c '^201$' "$WORKDIR/statuses")
replays=$(grep -c '^200$' "$WORKDIR/statuses")
check "exactly one 201 Created" 1 "$created"
check "all others replayed (200)" "$((CONCURRENCY - 1))" "$replays"
check "distinct transaction ids returned" 1 "$(grep -c . "$WORKDIR/ids")"
TX8=$(head -1 "$WORKDIR/ids")
check "settled once" SETTLED "$(get_tx "$TX8" | jq -r .status)"
check "exactly one SETTLED history entry" 1 "$(get_tx "$TX8" | jq '[.history[] | select(.toState=="SETTLED")] | length')"

# --- 9. FAILED is final ---------------------------------------------------------------------
section "9. FAILED is final: repeating the key never starts a new attempt"
V2_BEFORE=$(get_tx "$TX2" | jq .version)
submit s9 "$K2" "$B2"
check "HTTP status" 200 "$(status_of s9)"
check "same transaction id" "$TX2" "$(field s9 .id)"
check "still FAILED" FAILED "$(field s9 .status)"
check "version unchanged (no new transition)" "$V2_BEFORE" "$(get_tx "$TX2" | jq .version)"

# --- 10. New attempt, new key ---------------------------------------------------------------
section "10. Trying again means a new request with a new key"
K10=$(key 10)
submit s10 "$K10" "$B2"
check "HTTP status" 201 "$(status_of s10)"
TX10=$(field s10 .id)
if [ "$TX10" != "$TX2" ] && [ -n "$TX10" ] && [ "$TX10" != "null" ]; then
    check "new, independent transaction id" new new
else
    check "new, independent transaction id" new "$TX10"
fi
note "the simulator is deterministic by amount, so this attempt ($(field s10 .status)) is declined again;"
note "with a real provider the client would decide what to change before retrying."
check "old transaction untouched" "$V2_BEFORE" "$(get_tx "$TX2" | jq .version)"

# --- 11 to 15: event delivery and reconciliation runs ---------------------------------------
# Submitted together, because the deliveries run in the background. The payee is new in every run,
# so its totals prove exactly what the receiving side applied.
PAYEE="acct_demo_$RUN_ID"
submit s11 "$(key 11)" "$(body 1121 "$PAYEE")"; TX11=$(field s11 .id)
submit s12 "$(key 12)" "$(body 1223 "$PAYEE")"; TX12=$(field s12 .id)
submit s13 "$(key 13)" "$(body 1322 "$PAYEE")"; TX13=$(field s13 .id)
submit s14 "$(key 14)" "$(body 1424 "$PAYEE")"; TX14=$(field s14 .id)
submit s15 "$(key 15)" "$(body 1579 "$PAYEE")"; TX15=$(field s15 .id)
ALL_DELIVERED='all(.status == "DELIVERED")'

section "11. Every event delivered twice (amount ending in 21)"
check "all 5 events delivered" true "$(wait_for 20 true events "$TX11" "length == 5 and $ALL_DELIVERED")"
check "events applied by the consumer" 5 "$(consumer "$TX11" .eventsProcessed)"
check "duplicates recognised and ignored" 5 "$(consumer "$TX11" .duplicatesIgnored)"

section "12. Consumer unreachable for two attempts (amount ending in 23)"
check "delivered by automatic retries" true "$(wait_for 30 true events "$TX12" "$ALL_DELIVERED")"
check "attempts per event" "[3]" "$(events "$TX12" '[.[].attempts] | unique')"
check "duplicates" 0 "$(consumer "$TX12" .duplicatesIgnored)"

section "13. Final event arrives before the earlier ones (amount ending in 22)"
check "all delivered in the end" true "$(wait_for 20 true events "$TX13" "$ALL_DELIVERED")"
check "SETTLED was delivered first" true \
    "$(events "$TX13" '[.[-1].deliveredAt, (.[:-1] | map(.deliveredAt) | min)] | .[0] < .[1]')"
check "older events did not overwrite the status" '"SETTLED"' "$(consumer "$TX13" .status)"

section "14. Consumer unreachable until an operator acts (amount ending in 24)"
note "waiting for five attempts with growing pauses (about 15 seconds)"
check "all events are dead letters" true "$(wait_for 45 true events "$TX14" 'all(.status == "DEAD")')"
check "attempts were bounded" "[5]" "$(events "$TX14" '[.[].attempts] | unique')"
check "the payment itself is unaffected" SETTLED "$(get_tx "$TX14" | jq -r .status)"
check "payee total without the undelivered payment" "[4,5245]" "$(wait_for 20 "[4,5245]" payee_total)"
for event in $(events "$TX14" '.[].eventId' | tr -d '"'); do
    curl -sS -o /dev/null -X POST "$V1/events/$event/replay"
done
check "delivered after the replay" true "$(wait_for 20 true events "$TX14" "$ALL_DELIVERED")"
check "payee total now complete" "[5,6669]" "$(payee_total)"
FIRST_EVENT=$(events "$TX14" '.[0].eventId' | tr -d '"')
check "a delivered event cannot be replayed" 409 \
    "$(curl -sS -o /dev/null -w '%{http_code}' -X POST "$V1/events/$FIRST_EVENT/replay")"

section "15. Reconciliation run finds a wrong amount (amount ending in 79)"
check "the engine believes it settled" SETTLED "$(field s15 .status)"
curl -sS -X POST "$V1/reconciliation-runs" > "$WORKDIR/run.json"
finding() { jq -c --arg id "$1" '[.findings[] | select(.transactionId == $id) | .finding]' "$WORKDIR/run.json"; }
check "finding" '["AMOUNT_MISMATCH"]' "$(finding "$TX15")"
check "engine and simulator amounts" "[1579,1580]" "$(jq -c --arg id "$TX15" \
    '.findings[] | select(.transactionId == $id) | [.engineAmountMinor, .simulatorAmountMinor]' "$WORKDIR/run.json")"
check "a consistent payment has no finding" "[]" "$(finding "$TX11")"
check "nothing was corrected silently" 1579 "$(get_tx "$TX15" | jq .amountMinor)"
RUN=$(jq -r .run.id "$WORKDIR/run.json")
check "the stored run can be read again" "$RUN" "$(curl -sS "$V1/reconciliation-runs/$RUN" | jq -r .run.id)"
note "$(jq -r '.run | "compared \(.comparedCount), matched \(.matchedCount), unresolved \(.unresolvedCount), discrepancies \(.discrepancyCount)"' "$WORKDIR/run.json")"

# --- Summary --------------------------------------------------------------------------------
section "Summary"
printf '   %d checks passed, %d failed\n' "$PASS" "$FAIL"
note "payments: settled=$TX1 declined=$TX2 lost-response=$TX3 timeout=$TX4 concurrent=$TX8 retry=$TX10"
note "          duplicated=$TX11 retried=$TX12 out-of-order=$TX13 dead-letter=$TX14 wrong-amount=$TX15"
note "inspect any of them with: curl -s $API/<id> | jq"
[ "$FAIL" -eq 0 ]
