-- RIDE-CANCELLATION-RECOVERY-01. An assignment can end before the ride starts without ending the booking:
-- the reservation is released, the booking returns to SEARCHING and waits for the customer's decision.
-- The same booking and the same card hold are reused; each release opens the next assignment attempt.

ALTER TABLE taxido.booking
    ADD COLUMN assignment_attempt integer NOT NULL DEFAULT 1 CHECK (assignment_attempt>=1),
    ADD COLUMN replacement_pending boolean NOT NULL DEFAULT false;
ALTER TABLE taxido.booking ADD CONSTRAINT booking_replacement_pending_check CHECK (
    NOT replacement_pending OR status IN ('SEARCHING','CANCELLED','EXPIRED'));

ALTER TABLE taxido.booking_transition_audit ADD COLUMN attempt integer NOT NULL DEFAULT 1 CHECK (attempt>=1);
CREATE FUNCTION taxido.stamp_assignment_attempt() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
    NEW.attempt := coalesce((SELECT assignment_attempt FROM taxido.booking WHERE id=NEW.booking_id),1);
    RETURN NEW;
END $$;
CREATE TRIGGER booking_audit_attempt BEFORE INSERT ON taxido.booking_transition_audit
    FOR EACH ROW EXECUTE FUNCTION taxido.stamp_assignment_attempt();

-- One receipt per operation and attempt. Completion and abort always belong to the current attempt.
ALTER TABLE taxido.booking DROP CONSTRAINT booking_completion_audit_fk, DROP CONSTRAINT booking_abort_audit_fk;
ALTER TABLE taxido.booking_transition_audit
    DROP CONSTRAINT booking_transition_audit_booking_id_operation_key,
    ADD CONSTRAINT booking_transition_audit_attempt_key UNIQUE(booking_id,operation,attempt);
ALTER TABLE taxido.booking
    ADD CONSTRAINT booking_completion_audit_fk
        FOREIGN KEY(completion_audit_booking_id,completion_audit_operation,assignment_attempt)
        REFERENCES taxido.booking_transition_audit(booking_id,operation,attempt) DEFERRABLE INITIALLY DEFERRED,
    ADD CONSTRAINT booking_abort_audit_fk
        FOREIGN KEY(abort_audit_booking_id,abort_audit_operation,assignment_attempt)
        REFERENCES taxido.booking_transition_audit(booking_id,operation,attempt) DEFERRABLE INITIALLY DEFERRED;
DROP INDEX taxido.booking_one_search_exit_idx;
CREATE UNIQUE INDEX booking_one_search_exit_idx ON taxido.booking_transition_audit(booking_id,attempt)
    WHERE previous_state='SEARCHING';
-- A released assignment keeps its accepted offer as history; the active reservation index stays authoritative.
DROP INDEX taxido.dispatch_offer_one_accepted_booking_idx;

ALTER TABLE taxido.booking_transition_audit DROP CONSTRAINT booking_transition_audit_transition_check;
ALTER TABLE taxido.booking_transition_audit ADD CONSTRAINT booking_transition_audit_transition_check CHECK (
    (operation='CREATE' AND previous_state IS NULL AND new_state='SEARCHING' AND actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code='BOOKING_CREATED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
    OR (operation='CANCEL' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='CANCELLED' AND actor_driver_id IS NULL AND reservation_id IS NULL
        AND actor_account_id IS NOT NULL AND ((actor_type='CUSTOMER' AND reason_code='CUSTOMER_CANCELLED') OR (actor_type='ADMIN' AND reason_code='OPERATOR_CANCELLED')))
    OR (operation='EXPIRE' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='EXPIRED' AND actor_type='SYSTEM' AND actor_account_id IS NULL AND reason_code='SEARCH_DEADLINE_ELAPSED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
    OR (operation='ASSIGN' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='ASSIGNED' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_ACCEPTED' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
    OR (operation='ARRIVE' AND previous_state IS NOT DISTINCT FROM 'ASSIGNED' AND new_state='ARRIVED' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_ARRIVED' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
    OR (operation='START' AND previous_state IS NOT DISTINCT FROM 'ARRIVED' AND new_state='IN_PROGRESS' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_STARTED_RIDE' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
    OR (operation='COMPLETE' AND previous_state IS NOT DISTINCT FROM 'IN_PROGRESS' AND new_state='COMPLETED' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_COMPLETED_RIDE' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
    OR (operation='ABORT' AND previous_state IS NOT NULL AND previous_state IN ('ASSIGNED','ARRIVED','IN_PROGRESS') AND new_state='ABORTED'
        AND actor_account_id IS NOT NULL AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL
        AND ((actor_type='ADMIN'
                AND reason_code IN ('DRIVER_UNAVAILABLE','VEHICLE_BREAKDOWN','SAFETY_INCIDENT','OPERATIONAL_FAILURE','OTHER'))
             OR (actor_type='DRIVER' AND note IS NULL
                AND reason_code IN ('DRIVER_UNAVAILABLE','VEHICLE_BREAKDOWN','SAFETY_INCIDENT'))))
    OR (operation='RELEASE' AND previous_state IS NOT NULL AND previous_state IN ('ASSIGNED','ARRIVED') AND new_state='SEARCHING'
        AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL
        AND ((actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code IN ('CUSTOMER_CANCELLED','CUSTOMER_REPLACEMENT'))
             OR (actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code IN
                    ('CUSTOMER_NO_SHOW','VEHICLE_BREAKDOWN','PICKUP_UNREACHABLE','SAFETY_INCIDENT','DRIVER_UNAVAILABLE','OTHER'))
             OR (actor_type='ADMIN' AND actor_account_id IS NOT NULL AND reason_code IN ('OPERATOR_CANCELLED','OPERATOR_RELEASED'))
             OR (actor_type='SYSTEM' AND actor_account_id IS NULL AND reason_code IN ('DRIVER_CONNECTION_LOST','DRIVER_SUSPENDED'))))
    OR (operation='RESUME' AND previous_state IS NULL AND new_state='SEARCHING' AND actor_driver_id IS NULL AND reservation_id IS NULL
        AND actor_account_id IS NOT NULL AND actor_type IN ('CUSTOMER','ADMIN') AND reason_code='REPLACEMENT_REQUESTED')
);
-- The generated CUSTOMER-owner reference already covers RELEASE, CANCEL and RESUME by the owner.

CREATE OR REPLACE FUNCTION taxido.guard_historical_admin_abort() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, taxido AS $$
BEGIN
    IF current_user='taxido_app' AND NEW.actor_type='ADMIN'
        AND ((NEW.operation='ABORT' AND NEW.note IS NULL) OR NOT EXISTS (
            SELECT 1 FROM taxido.identity_account_role r JOIN taxido.identity_account a ON a.id=r.account_id
            WHERE r.account_id=NEW.actor_account_id AND r.role='ADMIN' AND a.state='ACTIVE')) THEN
        RAISE EXCEPTION 'Administrative ride action requires an active administrator' USING ERRCODE='42501';
    END IF;
    RETURN NEW;
END $$;

ALTER TABLE taxido.dispatch_capacity_reservation DROP CONSTRAINT dispatch_capacity_release_reason_check;
ALTER TABLE taxido.dispatch_capacity_reservation ADD CONSTRAINT dispatch_capacity_release_reason_check CHECK (
    (status='ACTIVE' AND release_reason IS NULL)
    OR (status='RELEASED' AND (release_reason IS NULL OR release_reason IN ('RIDE_COMPLETED','RIDE_ABORTED','ASSIGNMENT_RELEASED')))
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
            OR OLD.status<>'ACTIVE' OR NEW.status<>'RELEASED' OR (NEW.release_reason IS NULL
                OR NEW.release_reason NOT IN ('RIDE_COMPLETED','RIDE_ABORTED','ASSIGNMENT_RELEASED')) THEN
            RAISE EXCEPTION 'Only an immutable active reservation can be released' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END $$;

CREATE OR REPLACE FUNCTION taxido.guard_booking_lifecycle_edge() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, taxido AS $$
BEGIN
    IF TG_OP='INSERT' THEN
        IF NEW.status<>'SEARCHING' OR NEW.arrived_at IS NOT NULL OR NEW.started_at IS NOT NULL
            OR NEW.completed_at IS NOT NULL OR NEW.aborted_at IS NOT NULL THEN
            RAISE EXCEPTION 'New bookings must start searching without execution facts' USING ERRCODE='23514';
        END IF;
    ELSE
        IF (OLD.arrived_at IS NULL AND NEW.arrived_at IS NOT NULL AND NOT (OLD.status='ASSIGNED' AND NEW.status='ARRIVED'))
            OR (OLD.started_at IS NULL AND NEW.started_at IS NOT NULL AND NOT (OLD.status='ARRIVED' AND NEW.status='IN_PROGRESS')) THEN
            RAISE EXCEPTION 'Execution timestamps require their corresponding lifecycle edge' USING ERRCODE='23514';
        END IF;
        IF OLD.status IN ('WAITING_PAYMENT','CANCELLED','EXPIRED','COMPLETED','ABORTED') AND
            ROW(NEW.status,NEW.arrived_at,NEW.started_at,NEW.completed_at,NEW.aborted_at)
            IS DISTINCT FROM ROW(OLD.status,OLD.arrived_at,OLD.started_at,OLD.completed_at,OLD.aborted_at) THEN
            RAISE EXCEPTION 'Terminal or unimplemented booking phases cannot be reactivated or rewritten' USING ERRCODE='23514';
        END IF;
        IF NEW.status IS DISTINCT FROM OLD.status AND NOT (
            (OLD.status='SEARCHING' AND NEW.status IN ('ASSIGNED','CANCELLED','EXPIRED'))
            OR (OLD.status='ASSIGNED' AND NEW.status IN ('ARRIVED','SEARCHING'))
            OR (OLD.status='ARRIVED' AND NEW.status IN ('IN_PROGRESS','SEARCHING'))
            OR (OLD.status='IN_PROGRESS' AND NEW.status='COMPLETED')
            OR (OLD.status IN ('ASSIGNED','ARRIVED','IN_PROGRESS') AND NEW.status='ABORTED')) THEN
            RAISE EXCEPTION 'Booking transition is not implemented' USING ERRCODE='23514';
        END IF;
        IF NEW.status IS DISTINCT FROM OLD.status AND
            ((NEW.status='COMPLETED' AND NEW.completed_at IS NULL) OR (NEW.status='ABORTED' AND NEW.aborted_at IS NULL)) THEN
            RAISE EXCEPTION 'New terminal transitions require their server timestamp' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END $$;

CREATE OR REPLACE FUNCTION taxido.booking_lifecycle_violation(booking_uuid uuid) RETURNS text
LANGUAGE plpgsql SET search_path = pg_catalog, taxido AS $$
DECLARE
    b taxido.booking%ROWTYPE;
    r taxido.dispatch_capacity_reservation%ROWTYPE;
    assigned taxido.booking_transition_audit%ROWTYPE;
    a taxido.booking_transition_audit%ROWTYPE;
    expected_ops text[];
    phase text;
BEGIN
    SELECT * INTO b FROM taxido.booking WHERE id=booking_uuid;
    IF NOT FOUND THEN RETURN NULL; END IF;
    -- Explicit, immutable pre-V16/V17 exceptions: do not invent receipts or release old capacity.
    IF (b.status='COMPLETED' AND b.completed_at IS NULL) OR (b.status='ABORTED' AND b.aborted_at IS NULL)
        OR b.status='WAITING_PAYMENT' THEN RETURN NULL; END IF;

    IF NOT EXISTS (SELECT 1 FROM taxido.booking_transition_audit
        WHERE booking_id=b.id AND operation='CREATE' AND occurred_at=b.created_at AND actor_account_id=b.owner_account_id) THEN
        RETURN 'CREATE_RECEIPT';
    END IF;
    -- Every earlier attempt ended by releasing exactly its own reservation.
    IF (SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id=b.id AND operation='RELEASE')<>b.assignment_attempt-1
        OR (SELECT count(*) FROM taxido.dispatch_capacity_reservation
            WHERE booking_id=b.id AND release_reason='ASSIGNMENT_RELEASED')<>b.assignment_attempt-1
        OR EXISTS (SELECT 1 FROM taxido.dispatch_capacity_reservation c
            WHERE c.booking_id=b.id AND c.release_reason='ASSIGNMENT_RELEASED' AND NOT EXISTS (
                SELECT 1 FROM taxido.booking_transition_audit s JOIN taxido.booking_transition_audit e
                    ON e.booking_id=s.booking_id AND e.attempt=s.attempt AND e.reservation_id=s.reservation_id
                WHERE s.booking_id=b.id AND s.operation='ASSIGN' AND e.operation='RELEASE' AND s.reservation_id=c.id
                    AND e.actor_driver_id=c.driver_id AND e.occurred_at=c.released_at)) THEN
        RETURN 'RELEASE_RECEIPT';
    END IF;
    IF b.status IN ('SEARCHING','CANCELLED','EXPIRED') THEN
        IF b.arrived_at IS NOT NULL OR b.started_at IS NOT NULL THEN RETURN 'UNASSIGNED_EXECUTION_FACTS'; END IF;
        IF EXISTS (SELECT 1 FROM taxido.dispatch_capacity_reservation
            WHERE booking_id=b.id AND release_reason IS DISTINCT FROM 'ASSIGNMENT_RELEASED') THEN RETURN 'UNASSIGNED_CAPACITY'; END IF;
        expected_ops:=ARRAY[]::text[];
        IF b.status<>'SEARCHING' THEN
            phase:=CASE b.status WHEN 'CANCELLED' THEN 'CANCEL' ELSE 'EXPIRE' END;
            IF NOT EXISTS (SELECT 1 FROM taxido.booking_transition_audit WHERE booking_id=b.id
                AND operation=phase AND attempt=b.assignment_attempt AND occurred_at>=b.created_at) THEN RETURN 'SEARCH_EXIT_RECEIPT'; END IF;
            expected_ops:=array_append(expected_ops,phase);
        END IF;
    ELSE
        IF (SELECT count(*) FROM taxido.dispatch_capacity_reservation
            WHERE booking_id=b.id AND release_reason IS DISTINCT FROM 'ASSIGNMENT_RELEASED')<>1 THEN RETURN 'RESERVATION_COUNT'; END IF;
        SELECT * INTO r FROM taxido.dispatch_capacity_reservation
            WHERE booking_id=b.id AND release_reason IS DISTINCT FROM 'ASSIGNMENT_RELEASED';
        IF b.status IN ('ASSIGNED','ARRIVED','IN_PROGRESS') AND r.status<>'ACTIVE' THEN RETURN 'ACTIVE_RESERVATION'; END IF;
        SELECT * INTO assigned FROM taxido.booking_transition_audit
            WHERE booking_id=b.id AND operation='ASSIGN' AND attempt=b.assignment_attempt;
        IF NOT FOUND OR assigned.reservation_id IS DISTINCT FROM r.id OR assigned.actor_driver_id IS DISTINCT FROM r.driver_id
            OR assigned.occurred_at IS DISTINCT FROM r.created_at OR r.created_at<b.created_at THEN RETURN 'ASSIGN_RECEIPT'; END IF;
        IF NOT EXISTS (SELECT 1 FROM taxido.dispatch_offer o JOIN taxido.dispatch_offer_audit oa ON oa.offer_id=o.id
            WHERE o.id=r.accepted_offer_id AND o.booking_id=b.id AND o.driver_id=r.driver_id AND o.vehicle_id=r.vehicle_id
                AND o.status='ACCEPTED' AND o.responded_at=r.created_at AND oa.new_state='ACCEPTED'
                AND oa.actor_driver_id=r.driver_id AND oa.occurred_at=r.created_at) THEN RETURN 'ACCEPTED_OFFER_RECEIPT'; END IF;
        expected_ops:=ARRAY['ASSIGN'];
        IF b.arrived_at IS NOT NULL THEN
            IF b.arrived_at<assigned.occurred_at OR NOT EXISTS (SELECT 1 FROM taxido.booking_transition_audit
                WHERE booking_id=b.id AND operation='ARRIVE' AND reservation_id=r.id AND actor_driver_id=r.driver_id
                    AND occurred_at=b.arrived_at) THEN RETURN 'ARRIVE_RECEIPT'; END IF;
            expected_ops:=array_append(expected_ops,'ARRIVE');
        END IF;
        IF b.started_at IS NOT NULL THEN
            IF b.arrived_at IS NULL OR b.started_at<b.arrived_at OR NOT EXISTS (SELECT 1 FROM taxido.booking_transition_audit
                WHERE booking_id=b.id AND operation='START' AND reservation_id=r.id AND actor_driver_id=r.driver_id
                    AND occurred_at=b.started_at) THEN RETURN 'START_RECEIPT'; END IF;
            expected_ops:=array_append(expected_ops,'START');
        END IF;
        IF (b.status='ASSIGNED' AND (b.arrived_at IS NOT NULL OR b.started_at IS NOT NULL))
            OR (b.status='ARRIVED' AND (b.arrived_at IS NULL OR b.started_at IS NOT NULL))
            OR (b.status IN ('IN_PROGRESS','COMPLETED') AND (b.arrived_at IS NULL OR b.started_at IS NULL)) THEN
            RETURN 'PHASE_TIMESTAMPS';
        END IF;
        IF b.status IN ('COMPLETED','ABORTED') THEN
            phase:=CASE b.status WHEN 'COMPLETED' THEN 'COMPLETE' ELSE 'ABORT' END;
            SELECT * INTO a FROM taxido.booking_transition_audit WHERE booking_id=b.id AND operation=phase;
            IF NOT FOUND OR a.reservation_id IS DISTINCT FROM r.id OR a.actor_driver_id IS DISTINCT FROM r.driver_id
                OR a.occurred_at IS DISTINCT FROM coalesce(b.completed_at,b.aborted_at)
                OR r.status<>'RELEASED' OR r.released_at IS DISTINCT FROM a.occurred_at
                OR r.release_reason IS DISTINCT FROM (CASE b.status WHEN 'COMPLETED' THEN 'RIDE_COMPLETED' ELSE 'RIDE_ABORTED' END)
                OR a.previous_state IS DISTINCT FROM (CASE WHEN b.started_at IS NOT NULL THEN 'IN_PROGRESS'
                    WHEN b.arrived_at IS NOT NULL THEN 'ARRIVED' ELSE 'ASSIGNED' END)
                OR a.occurred_at<coalesce(b.started_at,b.arrived_at,assigned.occurred_at) THEN RETURN 'TERMINAL_RECEIPT'; END IF;
            expected_ops:=array_append(expected_ops,phase);
        END IF;
    END IF;
    IF EXISTS (SELECT 1 FROM taxido.booking_transition_audit WHERE booking_id=b.id
        AND operation NOT IN ('CREATE','RESUME')
        AND NOT (attempt<b.assignment_attempt AND operation IN ('ASSIGN','ARRIVE','RELEASE'))
        AND NOT (attempt=b.assignment_attempt AND operation=ANY(expected_ops))) THEN
        RETURN 'UNEXPECTED_RECEIPT';
    END IF;
    RETURN NULL;
END $$;

-- Dispatch may be re-armed only for a later assignment attempt.
ALTER TABLE taxido.automatic_dispatch_state ADD COLUMN attempt integer NOT NULL DEFAULT 1;
CREATE OR REPLACE FUNCTION taxido.guard_automatic_dispatch_state() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.booking_id IS DISTINCT FROM OLD.booking_id OR NEW.generation<OLD.generation OR NEW.attempt<OLD.attempt
       OR (OLD.mode='MANUAL_TAKEOVER' AND NEW.mode<>OLD.mode)
       OR (NEW.attempt=OLD.attempt AND (NEW.created_at IS DISTINCT FROM OLD.created_at OR NEW.evaluations<OLD.evaluations
            OR NEW.offered_count<OLD.offered_count OR NEW.eta_rounds<OLD.eta_rounds OR NEW.eta_requests<OLD.eta_requests
            OR NEW.eta_elements<OLD.eta_elements OR (OLD.mode='TERMINAL' AND NEW.mode NOT IN ('TERMINAL','MANUAL_TAKEOVER')))) THEN
        RAISE EXCEPTION 'Automatic dispatch history conflict' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;

-- The caller has locked the booking, written the RELEASE receipt and released the reservation.
CREATE FUNCTION taxido.release_assignment(booking_uuid uuid, reservation_uuid uuid, deadline timestamptz)
RETURNS boolean LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, taxido, pg_temp AS $$
BEGIN
    UPDATE taxido.booking b SET status='SEARCHING',arrived_at=NULL,replacement_pending=true,
        assignment_attempt=b.assignment_attempt+1,search_deadline=deadline
    WHERE b.id=booking_uuid AND b.status IN ('ASSIGNED','ARRIVED') AND b.started_at IS NULL
      AND EXISTS (SELECT 1 FROM taxido.dispatch_capacity_reservation r
                  WHERE r.id=reservation_uuid AND r.booking_id=b.id AND r.release_reason='ASSIGNMENT_RELEASED');
    IF NOT FOUND THEN RETURN false; END IF;
    -- What was seen of the released Driver says nothing about the next one (ride integrity, V79).
    DELETE FROM taxido.ride_evidence WHERE booking_id=booking_uuid;
    UPDATE taxido.automatic_dispatch_state SET mode='TERMINAL',claim_owner=NULL,lease_until=NULL,active_offer_id=NULL,
        last_outcome='ASSIGNMENT_RELEASED',updated_at=clock_timestamp()
    WHERE booking_id=booking_uuid AND mode='AUTO';
    RETURN true;
END $$;

-- The customer (or an operator on their behalf) asked for a replacement: one new, bounded search.
CREATE FUNCTION taxido.resume_replacement_search(booking_uuid uuid, deadline timestamptz)
RETURNS boolean LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, taxido, pg_temp AS $$
DECLARE next_attempt integer;
BEGIN
    UPDATE taxido.booking SET replacement_pending=false,search_deadline=deadline
    WHERE id=booking_uuid AND status='SEARCHING' AND replacement_pending
    RETURNING assignment_attempt INTO next_attempt;
    IF NOT FOUND THEN RETURN false; END IF;
    UPDATE taxido.automatic_dispatch_state SET attempt=next_attempt,mode='AUTO',evaluations=0,active_offer_id=NULL,
        claim_owner=NULL,lease_until=NULL,next_attempt_at=clock_timestamp(),created_at=clock_timestamp(),
        updated_at=clock_timestamp(),last_outcome='ENQUEUED'
    WHERE booking_id=booking_uuid AND mode IN ('AUTO','TERMINAL');
    RETURN true;
END $$;

-- Problems that need attention. A flag beside the booking state, never a state of its own.
CREATE TABLE taxido.ride_incident (
    id uuid PRIMARY KEY,
    booking_id uuid NOT NULL REFERENCES taxido.booking(id) ON DELETE RESTRICT,
    attempt integer NOT NULL,
    kind varchar(40) NOT NULL CHECK (kind IN ('CUSTOMER_END_REQUESTED','CUSTOMER_PROBLEM','DRIVER_UNREACHABLE','DRIVER_SUSPENDED',
        'PICKUP_OVERDUE','RIDE_OVERDUE','DRIVER_SIGNAL_LOST','PAYMENT_MISMATCH','DRIVER_SAFETY','MANUAL_REVIEW')),
    status varchar(12) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','REVIEW','RESOLVED')),
    source varchar(8) NOT NULL CHECK (source IN ('SYSTEM','CUSTOMER','DRIVER','ADMIN')),
    detail varchar(500) CHECK (detail IS NULL OR detail !~ '[[:cntrl:]]'),
    detected_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    resolved_at timestamptz,
    resolved_by varchar(8) CHECK (resolved_by IN ('SYSTEM','ADMIN')),
    CHECK ((status='RESOLVED')=(resolved_at IS NOT NULL) AND (resolved_at IS NULL)=(resolved_by IS NULL))
);
CREATE UNIQUE INDEX ride_incident_one_open_idx ON taxido.ride_incident(booking_id,kind) WHERE status<>'RESOLVED';
CREATE INDEX ride_incident_queue_idx ON taxido.ride_incident(detected_at DESC,id) WHERE status<>'RESOLVED';
CREATE INDEX ride_incident_booking_idx ON taxido.ride_incident(booking_id,kind,attempt);
GRANT SELECT,INSERT ON taxido.ride_incident TO taxido_app;
GRANT UPDATE(status,updated_at,resolved_at,resolved_by) ON taxido.ride_incident TO taxido_app;
-- A flag changes what the customer and the driver are shown, so it travels over the existing outbox.
CREATE FUNCTION taxido.capture_realtime_incident() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,taxido,pg_temp AS $$
DECLARE recipient uuid; occurred timestamptz;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM taxido.realtime_policy WHERE singleton AND enabled) THEN RETURN NULL; END IF;
    occurred := clock_timestamp();
    SELECT owner_account_id INTO STRICT recipient FROM taxido.booking WHERE id=NEW.booking_id;
    PERFORM taxido.append_realtime_event(recipient,'CUSTOMER','booking.changed',NEW.booking_id,occurred,occurred+interval '5 minutes');
    SELECT d.account_id INTO recipient FROM taxido.dispatch_capacity_reservation r
        JOIN taxido.driver_profile d ON d.id=r.driver_id WHERE r.booking_id=NEW.booking_id AND r.status='ACTIVE';
    IF FOUND THEN
        PERFORM taxido.append_realtime_event(recipient,'DRIVER','ride.changed',NEW.booking_id,occurred,occurred+interval '5 minutes');
    END IF;
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER realtime_incident_change AFTER INSERT OR UPDATE ON taxido.ride_incident
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.capture_realtime_incident();
REVOKE ALL ON FUNCTION taxido.capture_realtime_incident() FROM PUBLIC;

-- Append-only record of every operator action, successful or refused.
CREATE TABLE taxido.operations_audit (
    id uuid PRIMARY KEY,
    actor_account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    occurred_at timestamptz NOT NULL,
    booking_id uuid NOT NULL,
    incident_id uuid REFERENCES taxido.ride_incident(id) ON DELETE RESTRICT,
    action varchar(32) NOT NULL,
    previous_state varchar(32),
    result_state varchar(32),
    reason varchar(500) NOT NULL CHECK (char_length(reason) BETWEEN 1 AND 500 AND reason !~ '[[:cntrl:]]'),
    outcome varchar(8) NOT NULL CHECK (outcome IN ('SUCCESS','REFUSED')),
    error_code varchar(64),
    correlation_id uuid NOT NULL,
    key_hash bytea NOT NULL CHECK (octet_length(key_hash)=32),
    request_hash bytea NOT NULL CHECK (octet_length(request_hash)=32)
);
CREATE UNIQUE INDEX operations_audit_key_idx ON taxido.operations_audit(actor_account_id,key_hash) WHERE outcome='SUCCESS';
CREATE INDEX operations_audit_time_idx ON taxido.operations_audit(occurred_at DESC,id);
CREATE INDEX operations_audit_booking_idx ON taxido.operations_audit(booking_id,occurred_at);
CREATE FUNCTION taxido.guard_operations_audit() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Operations audit is immutable' USING ERRCODE='23514'; END $$;
CREATE TRIGGER operations_audit_guard BEFORE UPDATE OR DELETE ON taxido.operations_audit
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_operations_audit();
GRANT SELECT,INSERT ON taxido.operations_audit TO taxido_app;

-- Read models for recovery detection and the operations panel. No contact details beyond what support needs.
CREATE VIEW taxido.operations_ride AS
SELECT b.id AS booking_id,b.status,b.vehicle_category,b.gross_total,b.currency,b.created_at,b.search_deadline,
    b.arrived_at,b.started_at,b.completed_at,b.aborted_at,b.assignment_attempt,b.replacement_pending,
    CASE WHEN b.status IN ('COMPLETED','CANCELLED','EXPIRED','ABORTED') THEN (SELECT max(a.occurred_at)
        FROM taxido.booking_transition_audit a WHERE a.booking_id=b.id AND a.new_state=b.status) END AS ended_at,
    b.customer_id,b.owner_account_id AS customer_account_id,b.contact_name AS customer_name,b.contact_phone AS customer_phone,
    (SELECT a.state FROM taxido.identity_account a WHERE a.id=b.owner_account_id) AS customer_account_state,
    r.driver_id,r.vehicle_id,r.created_at AS assigned_at,d.account_id AS driver_account_id,d.display_name AS driver_name,
    d.approval_status AS driver_approval,d.online AS driver_online,v.registration_number,
    greatest(l.received_at,t.received_at,o.received_at) AS driver_seen_at,
    g.provider_state,g.disposition AS payment_disposition,g.authorized_at,g.captured_at,g.voided_at,g.refunded_cents,
    g.environment AS payment_environment,
    EXISTS (SELECT 1 FROM taxido.payment_hold h WHERE h.booking_id=b.id AND h.decision IS NULL
        AND h.review_deadline>now()) AS payment_held,
    (SELECT p.kind||' '||p.state FROM taxido.gopay_operation p WHERE p.intent_id=g.intent_id AND p.kind<>'STATUS'
        AND p.state IN ('READY','IN_FLIGHT','UNKNOWN','FAILED','REVIEW') ORDER BY p.created_at DESC,p.id LIMIT 1) AS open_payment_operation,
    (SELECT count(*) FROM taxido.ride_incident n WHERE n.booking_id=b.id AND n.status<>'RESOLVED') AS open_incidents
FROM taxido.booking b
LEFT JOIN taxido.dispatch_capacity_reservation r ON r.booking_id=b.id AND r.release_reason IS DISTINCT FROM 'ASSIGNMENT_RELEASED'
LEFT JOIN taxido.driver_profile d ON d.id=r.driver_id
LEFT JOIN taxido.vehicle v ON v.id=r.vehicle_id
LEFT JOIN taxido.driver_current_location l ON l.driver_id=r.driver_id
LEFT JOIN taxido.tracking_current_location t ON t.booking_id=b.id AND r.status='ACTIVE'
LEFT JOIN taxido.ride_current_location o ON o.booking_id=b.id AND r.status='ACTIVE'
LEFT JOIN taxido.payment_intent i ON i.booking_id=b.id
LEFT JOIN taxido.gopay_payment g ON g.intent_id=i.id;

CREATE VIEW taxido.operations_timeline AS
SELECT booking_id,occurred_at,operation AS event,previous_state,new_state,actor_type,reason_code,note AS detail,attempt
FROM taxido.booking_transition_audit
UNION ALL
SELECT o.booking_id,a.occurred_at,'OFFER',a.previous_state,a.new_state,a.actor_type,a.reason_code,NULL,NULL
FROM taxido.dispatch_offer_audit a JOIN taxido.dispatch_offer o ON o.id=a.offer_id
UNION ALL
SELECT i.booking_id,g.occurred_at,'PAYMENT',NULL,g.state,NULL,g.disposition,NULL,NULL
FROM taxido.gopay_audit g JOIN taxido.payment_intent i ON i.id=g.intent_id WHERE i.booking_id IS NOT NULL
UNION ALL
SELECT booking_id,detected_at,'INCIDENT',NULL,status,source,kind,detail,attempt FROM taxido.ride_incident;
GRANT SELECT ON taxido.operations_ride,taxido.operations_timeline TO taxido_app;

REVOKE ALL ON FUNCTION taxido.stamp_assignment_attempt(),taxido.guard_operations_audit(),
    taxido.release_assignment(uuid,uuid,timestamptz),taxido.resume_replacement_search(uuid,timestamptz) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION taxido.release_assignment(uuid,uuid,timestamptz),
    taxido.resume_replacement_search(uuid,timestamptz) TO taxido_app;
