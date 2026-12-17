-- KnotPay settlement engine, schema version 1.
--
-- Everything here is SIMULATED. No row in this schema represents a real payment, a real account
-- or a real movement of funds.
--
-- Runs as the migration role (owner of schema "knotpay"). The runtime role, passed in as the
-- Flyway placeholder ${app_role}, receives only the privileges listed at the end of this file.
--
-- This is a transaction-state history, not a double-entry accounting ledger.

-- ---------------------------------------------------------------------------------------------
-- Reference data: states and allowed transitions (mirrors TransactionStateMachine.java)
-- ---------------------------------------------------------------------------------------------

CREATE TABLE transaction_state (
    code     varchar(32) PRIMARY KEY,
    terminal boolean     NOT NULL
);

INSERT INTO transaction_state (code, terminal) VALUES
    ('RECEIVED',                false),
    ('VALIDATED',               false),
    ('ACCEPTED',                false),
    ('PROCESSING',              false),
    ('SETTLED',                 true),
    ('REJECTED',                true),
    ('FAILED',                  true),
    ('RECONCILIATION_REQUIRED', false);

CREATE TABLE allowed_transition (
    from_state varchar(32) NOT NULL REFERENCES transaction_state (code),
    to_state   varchar(32) NOT NULL REFERENCES transaction_state (code),
    PRIMARY KEY (from_state, to_state),
    CHECK (from_state <> to_state)
);

INSERT INTO allowed_transition (from_state, to_state) VALUES
    ('RECEIVED',                'VALIDATED'),
    ('RECEIVED',                'REJECTED'),
    ('VALIDATED',               'ACCEPTED'),
    ('VALIDATED',               'REJECTED'),
    ('ACCEPTED',                'PROCESSING'),
    ('PROCESSING',              'SETTLED'),
    ('PROCESSING',              'FAILED'),
    ('PROCESSING',              'RECONCILIATION_REQUIRED'),
    ('RECONCILIATION_REQUIRED', 'SETTLED'),
    ('RECONCILIATION_REQUIRED', 'FAILED');

-- Reference data is fixed by migrations only.
CREATE FUNCTION reject_reference_data_change() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION 'reference table % is managed by migrations only', TG_TABLE_NAME
        USING ERRCODE = 'insufficient_privilege';
END;
$$;

CREATE TRIGGER transaction_state_immutable
    BEFORE INSERT OR UPDATE OR DELETE OR TRUNCATE ON transaction_state
    FOR EACH STATEMENT EXECUTE FUNCTION reject_reference_data_change();

CREATE TRIGGER allowed_transition_immutable
    BEFORE INSERT OR UPDATE OR DELETE OR TRUNCATE ON allowed_transition
    FOR EACH STATEMENT EXECUTE FUNCTION reject_reference_data_change();

-- ---------------------------------------------------------------------------------------------
-- Simulated transactions
-- ---------------------------------------------------------------------------------------------

CREATE TABLE simulated_transaction (
    id                  uuid         PRIMARY KEY,
    -- Idempotency lives on the transaction itself: one key = one logical submission.
    idempotency_key     varchar(128) NOT NULL,
    request_fingerprint char(64)     NOT NULL,
    -- Always true. Exists so that every row, export and API response is visibly simulated.
    simulated           boolean      NOT NULL DEFAULT true,
    payer_ref           varchar(64)  NOT NULL,
    payee_ref           varchar(64)  NOT NULL,
    amount_minor        bigint       NOT NULL,
    currency            char(3)      NOT NULL,
    reference           varchar(140),
    status              varchar(32)  NOT NULL REFERENCES transaction_state (code),
    -- Incremented by exactly one on every state change; equals the latest history sequence_no.
    version             integer      NOT NULL,
    -- Identifier of the simulated settlement attempt, assigned when processing starts.
    simulation_id       uuid,
    outcome_reason      varchar(200),
    created_at          timestamptz  NOT NULL DEFAULT now(),
    updated_at          timestamptz  NOT NULL DEFAULT now(),

    CONSTRAINT simulated_transaction_idempotency_key_uq UNIQUE (idempotency_key),
    CONSTRAINT simulated_transaction_simulation_id_uq UNIQUE (simulation_id),
    CONSTRAINT simulated_transaction_is_simulated_ck CHECK (simulated),
    CONSTRAINT simulated_transaction_key_format_ck CHECK (idempotency_key ~ '^[!-~]{8,128}$'),
    CONSTRAINT simulated_transaction_fingerprint_ck CHECK (request_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT simulated_transaction_amount_ck CHECK (amount_minor > 0),
    CONSTRAINT simulated_transaction_currency_ck CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT simulated_transaction_parties_ck CHECK (
        payer_ref ~ '^[A-Za-z0-9_-]{1,64}$' AND payee_ref ~ '^[A-Za-z0-9_-]{1,64}$'),
    CONSTRAINT simulated_transaction_version_ck CHECK (version >= 1),
    CONSTRAINT simulated_transaction_simulation_id_ck CHECK (
        status NOT IN ('PROCESSING', 'SETTLED', 'FAILED', 'RECONCILIATION_REQUIRED')
        OR simulation_id IS NOT NULL)
);

-- Used by the reconciliation sweep.
CREATE INDEX simulated_transaction_pending_idx
    ON simulated_transaction (updated_at)
    WHERE status IN ('PROCESSING', 'RECONCILIATION_REQUIRED');

-- Guards on UPDATE: immutable business fields, valid transitions, version discipline.
CREATE FUNCTION guard_simulated_transaction_update() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF NEW.id <> OLD.id
       OR NEW.idempotency_key <> OLD.idempotency_key
       OR NEW.request_fingerprint <> OLD.request_fingerprint
       OR NEW.simulated <> OLD.simulated
       OR NEW.payer_ref <> OLD.payer_ref
       OR NEW.payee_ref <> OLD.payee_ref
       OR NEW.amount_minor <> OLD.amount_minor
       OR NEW.currency <> OLD.currency
       OR NEW.reference IS DISTINCT FROM OLD.reference
       OR NEW.created_at <> OLD.created_at THEN
        RAISE EXCEPTION 'immutable column changed on simulated_transaction %', OLD.id
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;

    IF OLD.simulation_id IS NOT NULL AND NEW.simulation_id IS DISTINCT FROM OLD.simulation_id THEN
        RAISE EXCEPTION 'simulation_id of transaction % cannot be reassigned', OLD.id
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;

    IF NEW.status = OLD.status THEN
        IF NEW.version <> OLD.version THEN
            RAISE EXCEPTION 'version of transaction % changed without a state transition', OLD.id
                USING ERRCODE = 'integrity_constraint_violation';
        END IF;
        RETURN NEW;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM allowed_transition
                   WHERE from_state = OLD.status AND to_state = NEW.status) THEN
        RAISE EXCEPTION 'invalid transition % -> % for transaction %', OLD.status, NEW.status, OLD.id
            USING ERRCODE = 'check_violation';
    END IF;

    IF NEW.version <> OLD.version + 1 THEN
        RAISE EXCEPTION 'transition of transaction % must increment version by exactly 1', OLD.id
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER simulated_transaction_guard_update
    BEFORE UPDATE ON simulated_transaction
    FOR EACH ROW EXECUTE FUNCTION guard_simulated_transaction_update();

-- Guards on INSERT: every transaction is born RECEIVED at version 1, with no simulation or outcome.
-- Without this, a writer could insert a row directly in a later or terminal state.
CREATE FUNCTION guard_simulated_transaction_insert() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF NEW.status <> 'RECEIVED' OR NEW.version <> 1
       OR NEW.simulation_id IS NOT NULL OR NEW.outcome_reason IS NOT NULL THEN
        RAISE EXCEPTION 'new simulated transactions must start as RECEIVED, version 1, without simulation id or outcome'
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER simulated_transaction_guard_insert
    BEFORE INSERT ON simulated_transaction
    FOR EACH ROW EXECUTE FUNCTION guard_simulated_transaction_insert();

CREATE FUNCTION reject_simulated_transaction_delete() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION 'simulated transactions are never deleted'
        USING ERRCODE = 'insufficient_privilege';
END;
$$;

CREATE TRIGGER simulated_transaction_no_delete
    BEFORE DELETE OR TRUNCATE ON simulated_transaction
    FOR EACH STATEMENT EXECUTE FUNCTION reject_simulated_transaction_delete();

-- ---------------------------------------------------------------------------------------------
-- Append-only state history (audit trail of transitions)
-- ---------------------------------------------------------------------------------------------

CREATE TABLE transaction_state_history (
    id             bigint       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    transaction_id uuid         NOT NULL REFERENCES simulated_transaction (id),
    sequence_no    integer      NOT NULL,
    from_state     varchar(32),
    to_state       varchar(32)  NOT NULL REFERENCES transaction_state (code),
    reason         varchar(200),
    actor          varchar(64)  NOT NULL,
    recorded_at    timestamptz  NOT NULL DEFAULT now(),

    CONSTRAINT transaction_state_history_seq_uq UNIQUE (transaction_id, sequence_no),
    -- Every non-initial entry must be an allowed transition.
    CONSTRAINT transaction_state_history_transition_fk
        FOREIGN KEY (from_state, to_state) REFERENCES allowed_transition (from_state, to_state),
    -- The first entry is always the creation (NULL -> RECEIVED).
    CONSTRAINT transaction_state_history_initial_ck CHECK (
        (sequence_no = 1 AND from_state IS NULL AND to_state = 'RECEIVED')
        OR (sequence_no > 1 AND from_state IS NOT NULL)),
    CONSTRAINT transaction_state_history_actor_ck CHECK (actor ~ '^[a-z][a-z0-9_-]{0,63}$')
);

-- A transaction can reach SETTLED at most once, ever.
CREATE UNIQUE INDEX transaction_state_history_single_settlement_uq
    ON transaction_state_history (transaction_id)
    WHERE to_state = 'SETTLED';

CREATE FUNCTION reject_append_only_change() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME
        USING ERRCODE = 'insufficient_privilege';
END;
$$;

CREATE TRIGGER transaction_state_history_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON transaction_state_history
    FOR EACH STATEMENT EXECUTE FUNCTION reject_append_only_change();

-- ---------------------------------------------------------------------------------------------
-- Commit-time consistency: current state must equal the latest history entry
-- ---------------------------------------------------------------------------------------------

CREATE FUNCTION check_transaction_history_consistency(p_transaction_id uuid) RETURNS void
    LANGUAGE plpgsql AS
$$
DECLARE
    t_status  varchar(32);
    t_version integer;
    h_count   integer;
    h_max     integer;
    h_last    varchar(32);
BEGIN
    SELECT status, version INTO t_status, t_version
    FROM simulated_transaction WHERE id = p_transaction_id;

    SELECT count(*), max(sequence_no) INTO h_count, h_max
    FROM transaction_state_history WHERE transaction_id = p_transaction_id;

    SELECT to_state INTO h_last
    FROM transaction_state_history
    WHERE transaction_id = p_transaction_id AND sequence_no = t_version;

    -- Every entry after the first must start where the previous entry ended.
    IF EXISTS (
        SELECT 1
        FROM transaction_state_history cur
        JOIN transaction_state_history prev
          ON prev.transaction_id = cur.transaction_id
         AND prev.sequence_no = cur.sequence_no - 1
        WHERE cur.transaction_id = p_transaction_id
          AND cur.from_state IS DISTINCT FROM prev.to_state) THEN
        RAISE EXCEPTION 'state history of transaction % is inconsistent (broken transition chain)', p_transaction_id
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;

    IF h_count <> t_version OR h_max <> t_version OR h_last IS DISTINCT FROM t_status THEN
        RAISE EXCEPTION 'state history of transaction % is inconsistent (status %, version %, history entries %, latest history state %)',
            p_transaction_id, t_status, t_version, h_count, h_last
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
END;
$$;

CREATE FUNCTION check_consistency_from_transaction() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    PERFORM check_transaction_history_consistency(NEW.id);
    RETURN NULL;
END;
$$;

CREATE FUNCTION check_consistency_from_history() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    PERFORM check_transaction_history_consistency(NEW.transaction_id);
    RETURN NULL;
END;
$$;

-- Deferred to COMMIT so a transition (UPDATE + history INSERT) can be written in either order
-- inside one database transaction, but can never be committed half-done.
CREATE CONSTRAINT TRIGGER simulated_transaction_history_consistent
    AFTER INSERT OR UPDATE ON simulated_transaction
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION check_consistency_from_transaction();

CREATE CONSTRAINT TRIGGER transaction_state_history_consistent
    AFTER INSERT ON transaction_state_history
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION check_consistency_from_history();

-- ---------------------------------------------------------------------------------------------
-- Settlement simulator's own records ("counterparty side")
-- ---------------------------------------------------------------------------------------------
-- Stands in for an external settlement system. It is written by the simulator in its own
-- database transactions, never inside the engine's transactions, so lost responses and unknown
-- outcomes can be reproduced faithfully.

CREATE TABLE simulator_settlement (
    simulation_id  uuid        PRIMARY KEY,
    transaction_id uuid        NOT NULL,
    outcome        varchar(16) NOT NULL,
    amount_minor   bigint      NOT NULL,
    currency       char(3)     NOT NULL,
    detail         varchar(200),
    recorded_at    timestamptz NOT NULL DEFAULT now(),

    -- At most one simulated settlement record per transaction: no duplicate settlements.
    CONSTRAINT simulator_settlement_transaction_uq UNIQUE (transaction_id),
    CONSTRAINT simulator_settlement_outcome_ck CHECK (outcome IN ('SETTLED', 'DECLINED', 'VOIDED')),
    CONSTRAINT simulator_settlement_amount_ck CHECK (amount_minor > 0),
    CONSTRAINT simulator_settlement_currency_ck CHECK (currency ~ '^[A-Z]{3}$')
);

CREATE TRIGGER simulator_settlement_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON simulator_settlement
    FOR EACH STATEMENT EXECUTE FUNCTION reject_append_only_change();

-- ---------------------------------------------------------------------------------------------
-- Least-privilege grants for the runtime role
-- ---------------------------------------------------------------------------------------------

REVOKE ALL ON ALL TABLES IN SCHEMA knotpay FROM PUBLIC;

GRANT USAGE ON SCHEMA knotpay TO ${app_role};

GRANT SELECT ON transaction_state, allowed_transition TO ${app_role};

GRANT SELECT, INSERT ON simulated_transaction TO ${app_role};
-- Only lifecycle columns may be updated at runtime; business fields stay immutable.
GRANT UPDATE (status, version, simulation_id, outcome_reason, updated_at)
    ON simulated_transaction TO ${app_role};

-- History and simulator records: append-only for the runtime role (no UPDATE, DELETE, TRUNCATE).
GRANT SELECT, INSERT ON transaction_state_history TO ${app_role};
GRANT SELECT, INSERT ON simulator_settlement TO ${app_role};
