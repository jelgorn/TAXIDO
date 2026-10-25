-- Completion and capacity release are one commit-time fact; preserve unknown pre-V16 history.
ALTER TABLE taxido.booking ADD COLUMN completed_at timestamptz;
ALTER TABLE taxido.booking ADD CONSTRAINT booking_completion_time_check CHECK (
    completed_at IS NULL OR (isfinite(completed_at) AND started_at IS NOT NULL
        AND completed_at>=started_at AND status='COMPLETED')
);
ALTER TABLE taxido.booking ADD CONSTRAINT booking_completion_receipt_key UNIQUE(id,status,completed_at);
ALTER TABLE taxido.booking ADD COLUMN completion_audit_booking_id uuid GENERATED ALWAYS AS
    (CASE WHEN completed_at IS NOT NULL THEN id END) STORED,
    ADD COLUMN completion_audit_operation varchar(16) GENERATED ALWAYS AS
    (CASE WHEN completed_at IS NOT NULL THEN 'COMPLETE'::varchar END) STORED;
ALTER TABLE taxido.booking ADD CONSTRAINT booking_completion_audit_fk
    FOREIGN KEY(completion_audit_booking_id,completion_audit_operation)
    REFERENCES taxido.booking_transition_audit(booking_id,operation) DEFERRABLE INITIALLY DEFERRED;
GRANT UPDATE(completed_at) ON taxido.booking TO taxido_app;

CREATE FUNCTION taxido.guard_booking_completion() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF current_user='taxido_app' AND NEW.status='COMPLETED' AND NEW.completed_at IS NULL THEN
        RAISE EXCEPTION 'Completion requires a server timestamp' USING ERRCODE='23514';
    END IF;
    IF TG_OP='UPDATE' THEN
        IF current_user='taxido_app' AND (
            (OLD.arrived_at IS NOT NULL AND NEW.arrived_at IS DISTINCT FROM OLD.arrived_at)
            OR (OLD.started_at IS NOT NULL AND NEW.started_at IS DISTINCT FROM OLD.started_at)
            OR (OLD.completed_at IS NULL AND NEW.completed_at IS NOT NULL AND OLD.status<>'IN_PROGRESS')) THEN
            RAISE EXCEPTION 'Confirmed lifecycle facts cannot be rewritten or skipped' USING ERRCODE='23514';
        END IF;
        IF OLD.completed_at IS NOT NULL AND
            ROW(NEW.status,NEW.created_at,NEW.arrived_at,NEW.started_at,NEW.completed_at)
            IS DISTINCT FROM ROW(OLD.status,OLD.created_at,OLD.arrived_at,OLD.started_at,OLD.completed_at) THEN
            RAISE EXCEPTION 'Completed ride times are immutable' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER booking_completion_guard BEFORE INSERT OR UPDATE ON taxido.booking
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_booking_completion();

ALTER TABLE taxido.dispatch_capacity_reservation ADD COLUMN release_reason varchar(48);
ALTER TABLE taxido.dispatch_capacity_reservation ADD CONSTRAINT dispatch_capacity_release_reason_check CHECK (
    (status='ACTIVE' AND release_reason IS NULL)
    OR (status='RELEASED' AND (release_reason IS NULL OR release_reason='RIDE_COMPLETED'))
);
ALTER TABLE taxido.dispatch_capacity_reservation ADD CONSTRAINT dispatch_capacity_release_receipt_key
    UNIQUE(id,booking_id,driver_id,status,released_at,release_reason);
CREATE FUNCTION taxido.guard_capacity_release() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP='INSERT' THEN
        IF NEW.status<>'ACTIVE' THEN
            RAISE EXCEPTION 'New reservations must be active' USING ERRCODE='23514';
        END IF;
    ELSE
        IF ROW(NEW.id,NEW.booking_id,NEW.driver_id,NEW.vehicle_id,NEW.accepted_offer_id,NEW.created_at)
            IS DISTINCT FROM ROW(OLD.id,OLD.booking_id,OLD.driver_id,OLD.vehicle_id,OLD.accepted_offer_id,OLD.created_at)
            OR OLD.status<>'ACTIVE' OR NEW.status<>'RELEASED' OR NEW.release_reason IS DISTINCT FROM 'RIDE_COMPLETED' THEN
            RAISE EXCEPTION 'Only an immutable active reservation can be released for completion' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER dispatch_capacity_release_guard BEFORE INSERT OR UPDATE ON taxido.dispatch_capacity_reservation
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_capacity_release();
GRANT UPDATE(status,released_at,release_reason) ON taxido.dispatch_capacity_reservation TO taxido_app;

CREATE TABLE taxido.dispatch_capacity_release_audit (
    id uuid PRIMARY KEY,
    reservation_id uuid NOT NULL UNIQUE,
    booking_id uuid NOT NULL,
    driver_id uuid NOT NULL,
    actor_account_id uuid NOT NULL,
    occurred_at timestamptz NOT NULL CHECK (isfinite(occurred_at)),
    reason_code varchar(48) NOT NULL CHECK (reason_code='RIDE_COMPLETED'),
    reservation_status varchar(16) GENERATED ALWAYS AS ('RELEASED'::varchar) STORED,
    booking_status varchar(24) GENERATED ALWAYS AS ('COMPLETED'::varchar) STORED,
    FOREIGN KEY(driver_id,actor_account_id) REFERENCES taxido.driver_profile(id,account_id) ON DELETE RESTRICT,
    FOREIGN KEY(reservation_id,booking_id,driver_id,reservation_status,occurred_at,reason_code)
        REFERENCES taxido.dispatch_capacity_reservation(id,booking_id,driver_id,status,released_at,release_reason)
        DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY(booking_id,booking_status,occurred_at) REFERENCES taxido.booking(id,status,completed_at)
        DEFERRABLE INITIALLY DEFERRED
);
GRANT SELECT,INSERT ON taxido.dispatch_capacity_release_audit TO taxido_app;
ALTER TABLE taxido.dispatch_capacity_reservation ADD COLUMN release_audit_reservation_id uuid GENERATED ALWAYS AS
    (CASE WHEN release_reason='RIDE_COMPLETED' THEN id END) STORED;
ALTER TABLE taxido.dispatch_capacity_reservation ADD CONSTRAINT dispatch_capacity_release_audit_fk
    FOREIGN KEY(release_audit_reservation_id) REFERENCES taxido.dispatch_capacity_release_audit(reservation_id)
    DEFERRABLE INITIALLY DEFERRED;

ALTER TABLE taxido.booking_transition_audit DROP CONSTRAINT booking_transition_audit_transition_check;
ALTER TABLE taxido.booking_transition_audit ADD CONSTRAINT booking_transition_audit_transition_check CHECK (
    (operation='CREATE' AND previous_state IS NULL AND new_state='SEARCHING' AND actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code='BOOKING_CREATED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
    OR (operation='CANCEL' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='CANCELLED' AND actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code='CUSTOMER_CANCELLED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
    OR (operation='EXPIRE' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='EXPIRED' AND actor_type='SYSTEM' AND actor_account_id IS NULL AND reason_code='SEARCH_DEADLINE_ELAPSED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
    OR (operation='ASSIGN' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='ASSIGNED' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_ACCEPTED' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
    OR (operation='ARRIVE' AND previous_state IS NOT DISTINCT FROM 'ASSIGNED' AND new_state='ARRIVED' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_ARRIVED' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
    OR (operation='START' AND previous_state IS NOT DISTINCT FROM 'ARRIVED' AND new_state='IN_PROGRESS' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_STARTED_RIDE' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
    OR (operation='COMPLETE' AND previous_state IS NOT DISTINCT FROM 'IN_PROGRESS' AND new_state='COMPLETED' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_COMPLETED_RIDE' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
);

ALTER TABLE taxido.booking_transition_audit ADD COLUMN completion_reservation_status varchar(16) GENERATED ALWAYS AS
    (CASE WHEN operation='COMPLETE' THEN 'RELEASED'::varchar END) STORED,
    ADD COLUMN completion_release_reason varchar(48) GENERATED ALWAYS AS
    (CASE WHEN operation='COMPLETE' THEN 'RIDE_COMPLETED'::varchar END) STORED;
ALTER TABLE taxido.booking_transition_audit ADD CONSTRAINT booking_completion_release_fk
    FOREIGN KEY(reservation_id,booking_id,actor_driver_id,completion_reservation_status,occurred_at,completion_release_reason)
    REFERENCES taxido.dispatch_capacity_reservation(id,booking_id,driver_id,status,released_at,release_reason)
    DEFERRABLE INITIALLY DEFERRED;
-- No runtime DDL, DELETE, audit UPDATE, snapshot UPDATE, trigger control or general release endpoint.
REVOKE ALL ON FUNCTION taxido.guard_booking_completion(),taxido.guard_capacity_release() FROM PUBLIC;
