-- Administrative termination is distinct from completion and has no financial side effects.
ALTER TABLE taxido.booking ADD COLUMN aborted_at timestamptz,
    ADD COLUMN capacity_released_at timestamptz GENERATED ALWAYS AS (COALESCE(completed_at,aborted_at)) STORED,
    ADD COLUMN abort_audit_booking_id uuid GENERATED ALWAYS AS (CASE WHEN aborted_at IS NOT NULL THEN id END) STORED,
    ADD COLUMN abort_audit_operation varchar(16) GENERATED ALWAYS AS (CASE WHEN aborted_at IS NOT NULL THEN 'ABORT'::varchar END) STORED;
ALTER TABLE taxido.booking ADD CONSTRAINT booking_abort_time_check CHECK (
    aborted_at IS NULL OR (isfinite(aborted_at) AND status='ABORTED' AND completed_at IS NULL
        AND aborted_at>=COALESCE(started_at,arrived_at,created_at))
), ADD CONSTRAINT booking_terminal_release_key UNIQUE(id,status,capacity_released_at),
    ADD CONSTRAINT booking_abort_audit_fk FOREIGN KEY(abort_audit_booking_id,abort_audit_operation)
        REFERENCES taxido.booking_transition_audit(booking_id,operation) DEFERRABLE INITIALLY DEFERRED;
GRANT UPDATE(aborted_at) ON taxido.booking TO taxido_app;

CREATE OR REPLACE FUNCTION taxido.guard_booking_completion() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF current_user='taxido_app' AND NEW.status='COMPLETED' AND NEW.completed_at IS NULL THEN
        RAISE EXCEPTION 'Completion requires a server timestamp' USING ERRCODE='23514';
    END IF;
    IF current_user='taxido_app' AND NEW.status='ABORTED' AND NEW.aborted_at IS NULL THEN
        RAISE EXCEPTION 'Abort requires a server timestamp' USING ERRCODE='23514';
    END IF;
    IF TG_OP='UPDATE' THEN
        IF current_user='taxido_app' AND (
            (OLD.arrived_at IS NOT NULL AND NEW.arrived_at IS DISTINCT FROM OLD.arrived_at)
            OR (OLD.started_at IS NOT NULL AND NEW.started_at IS DISTINCT FROM OLD.started_at)
            OR (OLD.completed_at IS NULL AND NEW.completed_at IS NOT NULL AND OLD.status<>'IN_PROGRESS')) THEN
            RAISE EXCEPTION 'Confirmed lifecycle facts cannot be rewritten or skipped' USING ERRCODE='23514';
        END IF;
        IF current_user='taxido_app' AND OLD.aborted_at IS NULL AND NEW.aborted_at IS NOT NULL
            AND OLD.status NOT IN ('ASSIGNED','ARRIVED','IN_PROGRESS') THEN
            RAISE EXCEPTION 'Abort cannot skip an active assigned phase' USING ERRCODE='23514';
        END IF;
        IF OLD.aborted_at IS NOT NULL AND
            ROW(NEW.status,NEW.created_at,NEW.arrived_at,NEW.started_at,NEW.completed_at,NEW.aborted_at)
            IS DISTINCT FROM ROW(OLD.status,OLD.created_at,OLD.arrived_at,OLD.started_at,OLD.completed_at,OLD.aborted_at) THEN
            RAISE EXCEPTION 'Aborted ride facts are immutable' USING ERRCODE='23514';
        END IF;
        IF OLD.completed_at IS NOT NULL AND
            ROW(NEW.status,NEW.created_at,NEW.arrived_at,NEW.started_at,NEW.completed_at)
            IS DISTINCT FROM ROW(OLD.status,OLD.created_at,OLD.arrived_at,OLD.started_at,OLD.completed_at) THEN
            RAISE EXCEPTION 'Completed ride times are immutable' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END $$;

ALTER TABLE taxido.dispatch_capacity_reservation DROP CONSTRAINT dispatch_capacity_release_reason_check;
ALTER TABLE taxido.dispatch_capacity_reservation ADD CONSTRAINT dispatch_capacity_release_reason_check CHECK (
    (status='ACTIVE' AND release_reason IS NULL)
    OR (status='RELEASED' AND (release_reason IS NULL OR release_reason IN ('RIDE_COMPLETED','RIDE_ABORTED')))
);
CREATE OR REPLACE FUNCTION taxido.guard_capacity_release() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP='INSERT' THEN
        IF NEW.status<>'ACTIVE' THEN
            RAISE EXCEPTION 'New reservations must be active' USING ERRCODE='23514';
        END IF;
    ELSE
        IF ROW(NEW.id,NEW.booking_id,NEW.driver_id,NEW.vehicle_id,NEW.accepted_offer_id,NEW.created_at)
            IS DISTINCT FROM ROW(OLD.id,OLD.booking_id,OLD.driver_id,OLD.vehicle_id,OLD.accepted_offer_id,OLD.created_at)
            OR OLD.status<>'ACTIVE' OR NEW.status<>'RELEASED' OR (NEW.release_reason IS NULL OR NEW.release_reason NOT IN ('RIDE_COMPLETED','RIDE_ABORTED')) THEN
            RAISE EXCEPTION 'Only an immutable active reservation can be released for completion' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END $$;

-- ADMIN is the actor; the original Driver remains the reserved resource, not the admin's profile.
ALTER TABLE taxido.booking_transition_audit DROP CONSTRAINT booking_transition_audit_actor_driver_id_actor_account_id_fkey;
ALTER TABLE taxido.booking_transition_audit ADD COLUMN driver_actor_account_id uuid GENERATED ALWAYS AS
    (CASE WHEN actor_type='DRIVER' THEN actor_account_id END) STORED,
    ADD COLUMN note varchar(500), ADD COLUMN idempotency_key_hash bytea, ADD COLUMN request_hash bytea,
    ADD COLUMN abort_reservation_status varchar(16) GENERATED ALWAYS AS (CASE WHEN operation='ABORT' THEN 'RELEASED'::varchar END) STORED,
    ADD COLUMN abort_release_reason varchar(48) GENERATED ALWAYS AS (CASE WHEN operation='ABORT' THEN 'RIDE_ABORTED'::varchar END) STORED;
ALTER TABLE taxido.booking_transition_audit ADD FOREIGN KEY(actor_driver_id,driver_actor_account_id)
    REFERENCES taxido.driver_profile(id,account_id) ON DELETE RESTRICT,
    ADD CONSTRAINT booking_abort_decision_key UNIQUE(id,booking_id,reservation_id,actor_driver_id,actor_account_id,occurred_at),
    ADD CONSTRAINT booking_abort_release_fk FOREIGN KEY(reservation_id,booking_id,actor_driver_id,abort_reservation_status,occurred_at,abort_release_reason)
        REFERENCES taxido.dispatch_capacity_reservation(id,booking_id,driver_id,status,released_at,release_reason) DEFERRABLE INITIALLY DEFERRED,
    ADD CONSTRAINT booking_abort_request_check CHECK (
        (operation='ABORT' AND idempotency_key_hash IS NOT NULL AND octet_length(idempotency_key_hash)=32
            AND request_hash IS NOT NULL AND octet_length(request_hash)=32
            AND (note IS NULL OR (char_length(note) BETWEEN 1 AND 500 AND note=btrim(note) AND note !~ '[[:cntrl:]]')))
        OR (operation<>'ABORT' AND note IS NULL AND idempotency_key_hash IS NULL AND request_hash IS NULL)
    );
CREATE UNIQUE INDEX booking_abort_admin_key_idx ON taxido.booking_transition_audit(actor_account_id,idempotency_key_hash) WHERE operation='ABORT';
ALTER TABLE taxido.booking_transition_audit DROP CONSTRAINT booking_transition_audit_transition_check;
ALTER TABLE taxido.booking_transition_audit ADD CONSTRAINT booking_transition_audit_transition_check CHECK (
    (operation='CREATE' AND previous_state IS NULL AND new_state='SEARCHING' AND actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code='BOOKING_CREATED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
    OR (operation='CANCEL' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='CANCELLED' AND actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code='CUSTOMER_CANCELLED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
    OR (operation='EXPIRE' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='EXPIRED' AND actor_type='SYSTEM' AND actor_account_id IS NULL AND reason_code='SEARCH_DEADLINE_ELAPSED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
    OR (operation='ASSIGN' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='ASSIGNED' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_ACCEPTED' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
    OR (operation='ARRIVE' AND previous_state IS NOT DISTINCT FROM 'ASSIGNED' AND new_state='ARRIVED' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_ARRIVED' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
    OR (operation='START' AND previous_state IS NOT DISTINCT FROM 'ARRIVED' AND new_state='IN_PROGRESS' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_STARTED_RIDE' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
    OR (operation='COMPLETE' AND previous_state IS NOT DISTINCT FROM 'IN_PROGRESS' AND new_state='COMPLETED' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_COMPLETED_RIDE' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
    OR (operation='ABORT' AND previous_state IS NOT NULL AND previous_state IN ('ASSIGNED','ARRIVED','IN_PROGRESS') AND new_state='ABORTED' AND actor_type='ADMIN' AND actor_account_id IS NOT NULL AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL AND reason_code IN ('DRIVER_UNAVAILABLE','VEHICLE_BREAKDOWN','SAFETY_INCIDENT','OPERATIONAL_FAILURE','OTHER'))
);


-- Preserve completion evidence, extend only the terminal release receipt to ABORTED.
DO $$ DECLARE constraint_name text;
BEGIN
    FOR constraint_name IN SELECT conname FROM pg_constraint
        WHERE conrelid='taxido.dispatch_capacity_release_audit'::regclass AND contype='f'
            AND confrelid IN ('taxido.booking'::regclass,'taxido.driver_profile'::regclass)
    LOOP EXECUTE format('ALTER TABLE taxido.dispatch_capacity_release_audit DROP CONSTRAINT %I',constraint_name); END LOOP;
END $$;
ALTER TABLE taxido.dispatch_capacity_release_audit DROP CONSTRAINT dispatch_capacity_release_audit_reason_code_check,
    DROP COLUMN booking_status;
ALTER TABLE taxido.dispatch_capacity_release_audit ADD COLUMN booking_status varchar(24) GENERATED ALWAYS AS
    (CASE reason_code WHEN 'RIDE_COMPLETED' THEN 'COMPLETED'::varchar WHEN 'RIDE_ABORTED' THEN 'ABORTED'::varchar END) STORED,
    ADD COLUMN driver_actor_account_id uuid GENERATED ALWAYS AS (CASE WHEN reason_code='RIDE_COMPLETED' THEN actor_account_id END) STORED,
    ADD COLUMN actor_type varchar(16) GENERATED ALWAYS AS (CASE reason_code WHEN 'RIDE_COMPLETED' THEN 'DRIVER'::varchar WHEN 'RIDE_ABORTED' THEN 'ADMIN'::varchar END) STORED,
    ADD COLUMN decision_id uuid;
ALTER TABLE taxido.dispatch_capacity_release_audit ADD CONSTRAINT dispatch_release_reason_check CHECK (
    (reason_code='RIDE_COMPLETED' AND decision_id IS NULL) OR (reason_code='RIDE_ABORTED' AND decision_id IS NOT NULL)
), ADD FOREIGN KEY(driver_id,driver_actor_account_id) REFERENCES taxido.driver_profile(id,account_id) ON DELETE RESTRICT,
    ADD FOREIGN KEY(actor_account_id) REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    ADD CONSTRAINT dispatch_terminal_booking_fk FOREIGN KEY(booking_id,booking_status,occurred_at)
        REFERENCES taxido.booking(id,status,capacity_released_at) DEFERRABLE INITIALLY DEFERRED,
    ADD CONSTRAINT dispatch_abort_decision_fk FOREIGN KEY(decision_id,booking_id,reservation_id,driver_id,actor_account_id,occurred_at)
        REFERENCES taxido.booking_transition_audit(id,booking_id,reservation_id,actor_driver_id,actor_account_id,occurred_at)
        DEFERRABLE INITIALLY DEFERRED;
ALTER TABLE taxido.dispatch_capacity_reservation DROP CONSTRAINT dispatch_capacity_release_audit_fk,
    DROP COLUMN release_audit_reservation_id;
ALTER TABLE taxido.dispatch_capacity_reservation ADD COLUMN release_audit_reservation_id uuid GENERATED ALWAYS AS
    (CASE WHEN release_reason IN ('RIDE_COMPLETED','RIDE_ABORTED') THEN id END) STORED;
ALTER TABLE taxido.dispatch_capacity_reservation ADD CONSTRAINT dispatch_capacity_release_audit_fk
    FOREIGN KEY(release_audit_reservation_id) REFERENCES taxido.dispatch_capacity_release_audit(reservation_id) DEFERRABLE INITIALLY DEFERRED;
-- The decision/audit row is the immutable idempotency record; no separate copy, no runtime UPDATE/DELETE.
