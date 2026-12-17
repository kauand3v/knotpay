#!/usr/bin/env bash
# Sets the KnotPay role passwords from the container environment (see ../../../.env.example).
# Executed by the official postgres image from /docker-entrypoint-initdb.d on first start only.
set -euo pipefail

: "${KNOTPAY_MIGRATOR_DB_PASSWORD:?KNOTPAY_MIGRATOR_DB_PASSWORD must be set}"
: "${KNOTPAY_APP_DB_PASSWORD:?KNOTPAY_APP_DB_PASSWORD must be set}"

# psql variables with :'name' are quoted by psql, so passwords are never spliced into SQL text.
psql -v ON_ERROR_STOP=1 \
     --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
     -v migrator_pw="$KNOTPAY_MIGRATOR_DB_PASSWORD" \
     -v app_pw="$KNOTPAY_APP_DB_PASSWORD" <<'SQL'
ALTER ROLE knotpay_migrator PASSWORD :'migrator_pw';
ALTER ROLE knotpay_app PASSWORD :'app_pw';
SQL
