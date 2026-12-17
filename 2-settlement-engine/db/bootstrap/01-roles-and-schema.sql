-- KnotPay settlement engine: one-time database bootstrap.
--
-- Run ONCE per database as a PostgreSQL superuser (or a role with CREATEROLE), BEFORE the
-- application starts. It is passwordless on purpose: passwords are set separately
-- (02-set-passwords.sh for Docker, or the integration-test harness), so no secret lives in Git.
--
-- Roles (least privilege):
--   knotpay_migrator  owns schema "knotpay"; used only by Flyway to apply migrations.
--   knotpay_app       runtime role; gets table privileges from migration V1 only
--                     (no DDL, no DELETE, no UPDATE on history, column-limited UPDATE on transactions).

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'knotpay_migrator') THEN
        CREATE ROLE knotpay_migrator LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'knotpay_app') THEN
        CREATE ROLE knotpay_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOINHERIT;
    END IF;
    EXECUTE format('REVOKE ALL ON DATABASE %I FROM PUBLIC', current_database());
    EXECUTE format('GRANT CONNECT, TEMPORARY ON DATABASE %I TO knotpay_migrator', current_database());
    EXECUTE format('GRANT CONNECT ON DATABASE %I TO knotpay_app', current_database());
END
$$;

REVOKE ALL ON SCHEMA public FROM PUBLIC;

CREATE SCHEMA IF NOT EXISTS knotpay AUTHORIZATION knotpay_migrator;
REVOKE ALL ON SCHEMA knotpay FROM PUBLIC;
