-- Defense in depth for the already implemented Booking lifecycle. No new payment edges.
CREATE FUNCTION taxido.guard_booking_lifecycle_edge() RETURNS trigger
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
            OR (OLD.status='ASSIGNED' AND NEW.status='ARRIVED')
            OR (OLD.status='ARRIVED' AND NEW.status='IN_PROGRESS')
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

-- Read-only diagnostic shared by commit checks and migration preflight. Runtime cannot rewrite
-- the referenced receipt identities or DELETE reservations/audits. No late resource locks here.
CREATE FUNCTION taxido.booking_lifecycle_violation(booking_uuid uuid) RETURNS text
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
    IF b.status IN ('SEARCHING','CANCELLED','EXPIRED') THEN
        IF b.arrived_at IS NOT NULL OR b.started_at IS NOT NULL THEN RETURN 'UNASSIGNED_EXECUTION_FACTS'; END IF;
        IF EXISTS (SELECT 1 FROM taxido.dispatch_capacity_reservation WHERE booking_id=b.id) THEN RETURN 'UNASSIGNED_CAPACITY'; END IF;
        expected_ops:=ARRAY['CREATE'];
        IF b.status<>'SEARCHING' THEN
            phase:=CASE b.status WHEN 'CANCELLED' THEN 'CANCEL' ELSE 'EXPIRE' END;
            IF NOT EXISTS (SELECT 1 FROM taxido.booking_transition_audit WHERE booking_id=b.id
                AND operation=phase AND occurred_at>=b.created_at) THEN RETURN 'SEARCH_EXIT_RECEIPT'; END IF;
            expected_ops:=array_append(expected_ops,phase);
        END IF;
    ELSE
        IF (SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=b.id)<>1 THEN RETURN 'RESERVATION_COUNT'; END IF;
        SELECT * INTO r FROM taxido.dispatch_capacity_reservation WHERE booking_id=b.id;
        IF b.status IN ('ASSIGNED','ARRIVED','IN_PROGRESS') AND r.status<>'ACTIVE' THEN RETURN 'ACTIVE_RESERVATION'; END IF;
        SELECT * INTO assigned FROM taxido.booking_transition_audit WHERE booking_id=b.id AND operation='ASSIGN';
        IF NOT FOUND OR assigned.reservation_id IS DISTINCT FROM r.id OR assigned.actor_driver_id IS DISTINCT FROM r.driver_id
            OR assigned.occurred_at IS DISTINCT FROM r.created_at OR r.created_at<b.created_at THEN RETURN 'ASSIGN_RECEIPT'; END IF;
        IF NOT EXISTS (SELECT 1 FROM taxido.dispatch_offer o JOIN taxido.dispatch_offer_audit oa ON oa.offer_id=o.id
            WHERE o.id=r.accepted_offer_id AND o.booking_id=b.id AND o.driver_id=r.driver_id AND o.vehicle_id=r.vehicle_id
                AND o.status='ACCEPTED' AND o.responded_at=r.created_at AND oa.new_state='ACCEPTED'
                AND oa.actor_driver_id=r.driver_id AND oa.occurred_at=r.created_at) THEN RETURN 'ACCEPTED_OFFER_RECEIPT'; END IF;
        expected_ops:=ARRAY['CREATE','ASSIGN'];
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
    IF EXISTS (SELECT 1 FROM taxido.booking_transition_audit WHERE booking_id=b.id AND operation<>ALL(expected_ops)) THEN
        RETURN 'UNEXPECTED_RECEIPT';
    END IF;
    RETURN NULL;
END $$;

CREATE FUNCTION taxido.check_booking_lifecycle_receipts() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, taxido AS $$
DECLARE target_booking uuid; violation text;
BEGIN
    IF TG_TABLE_NAME='booking' THEN target_booking:=NEW.id;
    ELSE target_booking:=NEW.booking_id; END IF;
    IF TG_TABLE_NAME='dispatch_capacity_reservation' AND EXISTS (
        SELECT 1 FROM taxido.dispatch_capacity_reservation r JOIN taxido.booking b ON b.id=r.booking_id
        WHERE r.id=NEW.id AND r.status='ACTIVE' AND b.status NOT IN ('ASSIGNED','ARRIVED','IN_PROGRESS')) THEN
        RAISE EXCEPTION 'Active capacity requires an active assigned booking' USING ERRCODE='23514';
    END IF;
    violation:=taxido.booking_lifecycle_violation(target_booking);
    IF violation IS NOT NULL THEN
        RAISE EXCEPTION 'Booking lifecycle receipt integrity violation: %',violation USING ERRCODE='23514';
    END IF;
    RETURN NULL;
END $$;

CREATE TRIGGER booking_lifecycle_edge_guard BEFORE INSERT OR UPDATE ON taxido.booking
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_booking_lifecycle_edge();
CREATE CONSTRAINT TRIGGER booking_lifecycle_receipts AFTER INSERT OR UPDATE ON taxido.booking
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.check_booking_lifecycle_receipts();
CREATE CONSTRAINT TRIGGER reservation_booking_receipts AFTER INSERT OR UPDATE ON taxido.dispatch_capacity_reservation
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.check_booking_lifecycle_receipts();
CREATE CONSTRAINT TRIGGER audit_booking_receipts AFTER INSERT ON taxido.booking_transition_audit
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.check_booking_lifecycle_receipts();

-- DDL trigger locks are held before the scan, so an unchecked concurrent writer cannot slip
-- between migration preflight and installing enforcement. Nothing rewrites historical facts.
DO $$ DECLARE invalid_booking uuid; violation text;
BEGIN
    SELECT b.id,taxido.booking_lifecycle_violation(b.id) INTO invalid_booking,violation
    FROM taxido.booking b WHERE taxido.booking_lifecycle_violation(b.id) IS NOT NULL ORDER BY b.id LIMIT 1;
    IF FOUND THEN
        RAISE EXCEPTION 'V18 preflight rejected booking %: %',invalid_booking,violation USING ERRCODE='23514';
    END IF;
END $$;

REVOKE ALL ON FUNCTION taxido.guard_booking_lifecycle_edge(),taxido.booking_lifecycle_violation(uuid),
    taxido.check_booking_lifecycle_receipts() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION taxido.booking_lifecycle_violation(uuid) TO taxido_app;
