-- KnotPay settlement engine, schema version 2.
--
-- Adds: transactional outbox and delivery state, the demo consumer with its inbox, a record of
-- every reconciliation attempt, and reconciliation runs. Everything is still SIMULATED.
--
-- Additive: no existing row is changed or removed. Existing history receives its events.

-- ---------------------------------------------------------------------------------------------
-- History timestamps: the time of the change, not the start of the database transaction
-- ---------------------------------------------------------------------------------------------
-- updated_at already uses clock_timestamp(). With now(), an entry written after waiting for a row
-- lock could carry an earlier time than the entry before it. Existing rows keep their value.
ALTER TABLE transaction_state_history ALTER COLUMN recorded_at SET DEFAULT clock_timestamp();

-- ---------------------------------------------------------------------------------------------
-- Transactional outbox: one immutable event per history entry
-- ---------------------------------------------------------------------------------------------

CREATE TABLE transaction_event (
    event_id       uuid        PRIMARY KEY,
    transaction_id uuid        NOT NULL,
    sequence_no    integer     NOT NULL,
    event_type     varchar(64) NOT NULL,
    schema_version integer     NOT NULL,
    payload        jsonb       NOT NULL,
    created_at     timestamptz NOT NULL DEFAULT clock_timestamp(),

    CONSTRAINT transaction_event_history_uq UNIQUE (transaction_id, sequence_no),
    CONSTRAINT transaction_event_history_fk FOREIGN KEY (transaction_id, sequence_no)
        REFERENCES transaction_state_history (transaction_id, sequence_no),
    CONSTRAINT transaction_event_version_ck CHECK (schema_version >= 1),
    CONSTRAINT transaction_event_payload_ck CHECK (jsonb_typeof(payload) = 'object')
);

CREATE TRIGGER transaction_event_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON transaction_event
    FOR EACH STATEMENT EXECUTE FUNCTION reject_append_only_change();

-- Delivery state is separate from the event, so the event itself never changes.
CREATE TABLE event_delivery (
    event_id         uuid         PRIMARY KEY REFERENCES transaction_event (event_id),
    status           varchar(16)  NOT NULL DEFAULT 'PENDING',
    -- Counted when a dispatcher claims the event, so a crash during delivery also counts.
    attempts         integer      NOT NULL DEFAULT 0,
    next_attempt_at  timestamptz  NOT NULL DEFAULT clock_timestamp(),
    lease_token      uuid,
    lease_until      timestamptz,
    last_error       varchar(200),
    delivered_at     timestamptz,
    replay_count     integer      NOT NULL DEFAULT 0,
    last_replayed_at timestamptz,

    CONSTRAINT event_delivery_status_ck CHECK (status IN ('PENDING', 'DELIVERED', 'DEAD')),
    CONSTRAINT event_delivery_attempts_ck CHECK (attempts >= 0 AND replay_count >= 0),
    CONSTRAINT event_delivery_delivered_ck CHECK ((status = 'DELIVERED') = (delivered_at IS NOT NULL)),
    CONSTRAINT event_delivery_replayed_ck CHECK ((replay_count > 0) = (last_replayed_at IS NOT NULL)),
    CONSTRAINT event_delivery_lease_ck CHECK (
        (lease_token IS NULL) = (lease_until IS NULL)
        AND (lease_token IS NULL OR status = 'PENDING'))
);

CREATE INDEX event_delivery_due_idx ON event_delivery (next_attempt_at) WHERE status = 'PENDING';
CREATE INDEX event_delivery_dead_idx ON event_delivery (event_id) WHERE status = 'DEAD';

-- DELIVERED is final, and a dead letter may only return to PENDING as a counted replay.
CREATE FUNCTION guard_event_delivery_update() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF NEW.event_id <> OLD.event_id THEN
        RAISE EXCEPTION 'event_id of a delivery cannot change'
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    IF OLD.status = 'DELIVERED' THEN
        RAISE EXCEPTION 'event % is already delivered', OLD.event_id
            USING ERRCODE = 'check_violation';
    END IF;
    IF OLD.status = 'DEAD' AND NOT (NEW.status = 'PENDING' AND NEW.replay_count = OLD.replay_count + 1) THEN
        RAISE EXCEPTION 'dead letter % can only be replayed', OLD.event_id
            USING ERRCODE = 'check_violation';
    END IF;
    IF OLD.status = 'PENDING' AND NEW.replay_count <> OLD.replay_count THEN
        RAISE EXCEPTION 'event % is not a dead letter', OLD.event_id
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER event_delivery_guard_update
    BEFORE UPDATE ON event_delivery
    FOR EACH ROW EXECUTE FUNCTION guard_event_delivery_update();

CREATE TRIGGER event_delivery_no_delete
    BEFORE DELETE OR TRUNCATE ON event_delivery
    FOR EACH STATEMENT EXECUTE FUNCTION reject_append_only_change();

-- Events for history written before this version, so that consumers can catch up. The payload has
-- the same shape as the one written by EventRepository.append.
INSERT INTO transaction_event (event_id, transaction_id, sequence_no, event_type, schema_version, payload, created_at)
SELECT gen_random_uuid(), h.transaction_id, h.sequence_no, 'simulated-transaction.state-changed', 1,
       jsonb_build_object(
           'simulated', true,
           'transactionId', h.transaction_id,
           'sequenceNo', h.sequence_no,
           'fromState', h.from_state,
           'toState', h.to_state,
           'payeeRef', t.payee_ref,
           'amountMinor', t.amount_minor,
           'currency', t.currency),
       h.recorded_at
FROM transaction_state_history h
JOIN simulated_transaction t ON t.id = h.transaction_id
ORDER BY h.id;

INSERT INTO event_delivery (event_id) SELECT event_id FROM transaction_event;

-- Checked at COMMIT: no history entry without its event, no event without its delivery. Events and
-- deliveries are never deleted, so checking on insert is enough.
CREATE FUNCTION check_history_has_event() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM transaction_event
                   WHERE transaction_id = NEW.transaction_id AND sequence_no = NEW.sequence_no) THEN
        RAISE EXCEPTION 'history entry % of transaction % has no event', NEW.sequence_no, NEW.transaction_id
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER transaction_state_history_has_event
    AFTER INSERT ON transaction_state_history
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION check_history_has_event();

ALTER TABLE transaction_event
    ADD CONSTRAINT transaction_event_delivery_fk FOREIGN KEY (event_id)
        REFERENCES event_delivery (event_id) DEFERRABLE INITIALLY DEFERRED;

-- ---------------------------------------------------------------------------------------------
-- Demo consumer ("another system"): inbox plus the two views it maintains
-- ---------------------------------------------------------------------------------------------

CREATE TABLE consumer_inbox (
    consumer         varchar(64) NOT NULL,
    event_id         uuid        NOT NULL,
    transaction_id   uuid        NOT NULL,
    -- 1 = received once. Higher values are duplicates that were recognised and ignored.
    times_received   integer     NOT NULL DEFAULT 1,
    processed_at     timestamptz NOT NULL DEFAULT clock_timestamp(),
    last_received_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (consumer, event_id),
    CONSTRAINT consumer_inbox_times_ck CHECK (times_received >= 1)
);

CREATE INDEX consumer_inbox_transaction_idx ON consumer_inbox (transaction_id);

CREATE TABLE consumer_transaction_view (
    transaction_id uuid        PRIMARY KEY,
    status         varchar(32) NOT NULL,
    last_sequence  integer     NOT NULL,
    updated_at     timestamptz NOT NULL DEFAULT clock_timestamp()
);

-- Not idempotent by nature (it adds), which is what makes the inbox necessary.
CREATE TABLE consumer_payee_total (
    payee_ref            varchar(64)    NOT NULL,
    currency             char(3)        NOT NULL,
    settled_count        bigint         NOT NULL,
    settled_amount_minor numeric(38, 0) NOT NULL,
    updated_at           timestamptz    NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (payee_ref, currency),
    CONSTRAINT consumer_payee_total_ck CHECK (settled_count > 0 AND settled_amount_minor > 0)
);

-- ---------------------------------------------------------------------------------------------
-- Every attempt to establish an unknown outcome
-- ---------------------------------------------------------------------------------------------

CREATE TABLE reconciliation_attempt (
    transaction_id uuid        NOT NULL REFERENCES simulated_transaction (id),
    attempt_no     integer     NOT NULL,
    action         varchar(40) NOT NULL,
    initiated_by   varchar(16) NOT NULL,
    error          varchar(200),
    attempted_at   timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (transaction_id, attempt_no),
    CONSTRAINT reconciliation_attempt_no_ck CHECK (attempt_no >= 1),
    CONSTRAINT reconciliation_attempt_action_ck CHECK (
        action IN ('RESOLVED', 'MARKED_RECONCILIATION_REQUIRED', 'STILL_UNKNOWN')),
    CONSTRAINT reconciliation_attempt_initiated_ck CHECK (initiated_by IN ('API', 'SWEEP'))
);

CREATE TRIGGER reconciliation_attempt_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON reconciliation_attempt
    FOR EACH STATEMENT EXECUTE FUNCTION reject_append_only_change();

-- ---------------------------------------------------------------------------------------------
-- Reconciliation runs: engine records against simulator records
-- ---------------------------------------------------------------------------------------------

CREATE TABLE reconciliation_run (
    id               uuid        PRIMARY KEY,
    -- Instant of the snapshot that was compared.
    snapshot_at      timestamptz NOT NULL,
    compared_count   bigint      NOT NULL,
    matched_count    bigint      NOT NULL,
    unresolved_count bigint      NOT NULL,
    discrepancy_count bigint     NOT NULL,
    CONSTRAINT reconciliation_run_counts_ck CHECK (
        matched_count >= 0 AND unresolved_count >= 0 AND discrepancy_count >= 0
        AND compared_count = matched_count + unresolved_count + discrepancy_count)
);

CREATE TABLE reconciliation_run_total (
    run_id                 uuid           NOT NULL REFERENCES reconciliation_run (id),
    currency               char(3)        NOT NULL,
    engine_count           bigint         NOT NULL,
    engine_amount_minor    numeric(38, 0) NOT NULL,
    simulator_count        bigint         NOT NULL,
    simulator_amount_minor numeric(38, 0) NOT NULL,
    PRIMARY KEY (run_id, currency)
);

CREATE TABLE reconciliation_finding (
    run_id                 uuid        NOT NULL REFERENCES reconciliation_run (id),
    transaction_id         uuid        NOT NULL,
    finding                varchar(32) NOT NULL,
    engine_status          varchar(32),
    simulator_outcome      varchar(16),
    engine_amount_minor    bigint,
    simulator_amount_minor bigint,
    engine_currency        char(3),
    simulator_currency     char(3),
    PRIMARY KEY (run_id, transaction_id),
    CONSTRAINT reconciliation_finding_ck CHECK (finding IN (
        'MISSING_IN_ENGINE', 'MISSING_IN_SIMULATOR', 'IDENTIFIER_MISMATCH', 'STATUS_MISMATCH',
        'CURRENCY_MISMATCH', 'AMOUNT_MISMATCH', 'UNRESOLVED'))
);

CREATE TRIGGER reconciliation_run_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON reconciliation_run
    FOR EACH STATEMENT EXECUTE FUNCTION reject_append_only_change();
CREATE TRIGGER reconciliation_run_total_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON reconciliation_run_total
    FOR EACH STATEMENT EXECUTE FUNCTION reject_append_only_change();
CREATE TRIGGER reconciliation_finding_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON reconciliation_finding
    FOR EACH STATEMENT EXECUTE FUNCTION reject_append_only_change();

-- ---------------------------------------------------------------------------------------------
-- Least-privilege grants for the runtime role: no DELETE anywhere, UPDATE only where state moves
-- ---------------------------------------------------------------------------------------------

GRANT SELECT, INSERT ON transaction_event, event_delivery, consumer_inbox, consumer_transaction_view,
    consumer_payee_total, reconciliation_attempt, reconciliation_run, reconciliation_run_total,
    reconciliation_finding TO ${app_role};

GRANT UPDATE (status, attempts, next_attempt_at, lease_token, lease_until, last_error, delivered_at,
              replay_count, last_replayed_at) ON event_delivery TO ${app_role};
GRANT UPDATE (times_received, last_received_at) ON consumer_inbox TO ${app_role};
GRANT UPDATE (status, last_sequence, updated_at) ON consumer_transaction_view TO ${app_role};
GRANT UPDATE (settled_count, settled_amount_minor, updated_at) ON consumer_payee_total TO ${app_role};
