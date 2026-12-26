-- PAYMENT-INTEGRITY-01. GoPay can end an authorization TAXIDO never asked it to end (cancelled or expired).
-- That is a fact of its own: not our release, not an unknown result and never capturable again.
CREATE TABLE taxido.lost_reservation (
    intent_id uuid PRIMARY KEY REFERENCES taxido.gopay_payment(intent_id) ON DELETE RESTRICT,
    observation_id uuid NOT NULL REFERENCES taxido.gopay_observation(id) ON DELETE RESTRICT,
    -- The ride phase at detection: it says whether a ride was driven on money that no longer existed.
    booking_status varchar(24) NOT NULL,
    detected_at timestamptz NOT NULL CHECK (isfinite(detected_at))
);
CREATE FUNCTION taxido.guard_lost_reservation() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
    IF TG_OP<>'INSERT' THEN
        RAISE EXCEPTION 'A lost reservation is permanent' USING ERRCODE='23514';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM taxido.gopay_payment g JOIN taxido.gopay_observation o ON o.intent_id=g.intent_id
                   WHERE g.intent_id=NEW.intent_id AND o.id=NEW.observation_id AND o.provider_state IN ('CANCELED','TIMEOUTED')
                     AND g.authorized_at IS NOT NULL AND g.captured_at IS NULL AND g.voided_at IS NULL) THEN
        RAISE EXCEPTION 'A lost reservation requires a verified provider observation' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER lost_reservation_guard BEFORE INSERT OR UPDATE OR DELETE ON taxido.lost_reservation
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_lost_reservation();

CREATE FUNCTION taxido.guard_lost_capture() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM taxido.lost_reservation l WHERE l.intent_id=NEW.intent_id) THEN
        RAISE EXCEPTION 'A lost reservation cannot be captured' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER gopay_operation_lost_capture BEFORE INSERT ON taxido.gopay_operation
    FOR EACH ROW WHEN (NEW.kind='CAPTURE') EXECUTE FUNCTION taxido.guard_lost_capture();

-- As in V75, except that a hold GoPay ended itself also counts as released, once a ride can no longer be charged.
CREATE OR REPLACE FUNCTION taxido.guard_gopay_financial_facts() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
 IF NEW.authorized_at IS DISTINCT FROM OLD.authorized_at AND NOT EXISTS(SELECT 1 FROM taxido.gopay_observation o JOIN taxido.gopay_operation op ON op.id=o.operation_id WHERE o.id=NEW.last_observation_id AND op.kind='STATUS' AND o.provider_state='AUTHORIZED' AND o.observed_at=NEW.authorized_at) THEN
  RAISE EXCEPTION 'Authorization requires a verified status observation' USING ERRCODE='23514';
 END IF;
 IF NEW.captured_at IS DISTINCT FROM OLD.captured_at AND (NEW.provider_state<>'PAID' OR NOT EXISTS(SELECT 1 FROM taxido.gopay_operation op JOIN taxido.payment_intent i ON i.id=op.intent_id JOIN taxido.booking b ON b.id=i.booking_id WHERE op.intent_id=NEW.intent_id AND op.kind='CAPTURE' AND (op.state IN ('IN_FLIGHT','UNKNOWN','FINISHED') OR op.state='REVIEW' AND op.review_reason IS NOT NULL AND op.send_certainty IS DISTINCT FROM 'NOT_SENT') AND b.status='COMPLETED')) THEN
  RAISE EXCEPTION 'Capture requires provider PAID and completed Booking' USING ERRCODE='23514';
 END IF;
 IF NEW.voided_at IS DISTINCT FROM OLD.voided_at AND (NEW.captured_at IS NOT NULL
     OR NOT (NEW.provider_state='CANCELED' AND EXISTS(SELECT 1 FROM taxido.gopay_operation op WHERE op.intent_id=NEW.intent_id AND op.kind='VOID' AND (op.state IN ('IN_FLIGHT','UNKNOWN','FINISHED') OR op.state='REVIEW' AND op.review_reason IS NOT NULL AND op.send_certainty IS DISTINCT FROM 'NOT_SENT'))
          OR NEW.provider_state IN ('CANCELED','TIMEOUTED') AND EXISTS(SELECT 1 FROM taxido.lost_reservation l WHERE l.intent_id=NEW.intent_id))) THEN
  RAISE EXCEPTION 'Void requires verified cancellation of the original hold' USING ERRCODE='23514';
 END IF;
 IF NEW.refunded_cents IS DISTINCT FROM OLD.refunded_cents AND (NEW.refunded_cents<>NEW.amount_cents OR NEW.provider_state<>'REFUNDED' OR OLD.captured_at IS NULL) THEN
  RAISE EXCEPTION 'Refund requires a captured payment and verified full provider refund' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;

-- The server ends an unstarted ride whose money is gone: it releases the Driver and closes the booking.
ALTER TABLE taxido.booking_transition_audit DROP CONSTRAINT booking_transition_audit_transition_check;
ALTER TABLE taxido.booking_transition_audit ADD CONSTRAINT booking_transition_audit_transition_check CHECK (
    (operation='CREATE' AND previous_state IS NULL AND new_state='SEARCHING' AND actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code='BOOKING_CREATED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
    OR (operation='CANCEL' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='CANCELLED' AND actor_driver_id IS NULL AND reservation_id IS NULL
        AND ((actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code='CUSTOMER_CANCELLED')
             OR (actor_type='ADMIN' AND actor_account_id IS NOT NULL AND reason_code='OPERATOR_CANCELLED')
             OR (actor_type='SYSTEM' AND actor_account_id IS NULL AND reason_code='PAYMENT_RESERVATION_LOST')))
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
             OR (actor_type='SYSTEM' AND actor_account_id IS NULL AND reason_code IN ('DRIVER_CONNECTION_LOST','DRIVER_SUSPENDED','PAYMENT_RESERVATION_LOST'))))
    OR (operation='RESUME' AND previous_state IS NULL AND new_state='SEARCHING' AND actor_driver_id IS NULL AND reservation_id IS NULL
        AND actor_account_id IS NOT NULL AND actor_type IN ('CUSTOMER','ADMIN') AND reason_code='REPLACEMENT_REQUESTED')
);

CREATE OR REPLACE VIEW taxido.operations_ride AS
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
    (SELECT count(*) FROM taxido.ride_incident n WHERE n.booking_id=b.id AND n.status<>'RESOLVED') AS open_incidents,
    lost.detected_at AS reservation_lost_at
FROM taxido.booking b
LEFT JOIN taxido.dispatch_capacity_reservation r ON r.booking_id=b.id AND r.release_reason IS DISTINCT FROM 'ASSIGNMENT_RELEASED'
LEFT JOIN taxido.driver_profile d ON d.id=r.driver_id
LEFT JOIN taxido.vehicle v ON v.id=r.vehicle_id
LEFT JOIN taxido.driver_current_location l ON l.driver_id=r.driver_id
LEFT JOIN taxido.tracking_current_location t ON t.booking_id=b.id AND r.status='ACTIVE'
LEFT JOIN taxido.ride_current_location o ON o.booking_id=b.id AND r.status='ACTIVE'
LEFT JOIN taxido.payment_intent i ON i.booking_id=b.id
LEFT JOIN taxido.gopay_payment g ON g.intent_id=i.id
LEFT JOIN taxido.lost_reservation lost ON lost.intent_id=g.intent_id;

REVOKE ALL ON FUNCTION taxido.guard_lost_reservation(),taxido.guard_lost_capture() FROM PUBLIC;
REVOKE ALL ON taxido.lost_reservation FROM PUBLIC,taxido_app;
GRANT SELECT,INSERT ON taxido.lost_reservation TO taxido_app;
