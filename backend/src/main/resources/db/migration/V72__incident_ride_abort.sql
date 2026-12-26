-- ADR-003 incident exception: a started ride may end as ABORTED, by its own Driver or by an operator.
ALTER TABLE taxido.booking_transition_audit DROP CONSTRAINT booking_transition_audit_transition_check;
ALTER TABLE taxido.booking_transition_audit ADD CONSTRAINT booking_transition_audit_transition_check CHECK (
    (operation='CREATE' AND previous_state IS NULL AND new_state='SEARCHING' AND actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code='BOOKING_CREATED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
    OR (operation='CANCEL' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='CANCELLED' AND actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code='CUSTOMER_CANCELLED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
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
);

-- An operator abort needs a written reason and a live ADMIN account; V44 refused every runtime ADMIN abort.
CREATE OR REPLACE FUNCTION taxido.guard_historical_admin_abort() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, taxido AS $$
BEGIN
    IF current_user='taxido_app' AND NEW.operation='ABORT' AND NEW.actor_type='ADMIN'
        AND (NEW.note IS NULL OR NOT EXISTS (
            SELECT 1 FROM taxido.identity_account_role r JOIN taxido.identity_account a ON a.id=r.account_id
            WHERE r.account_id=NEW.actor_account_id AND r.role='ADMIN' AND a.state='ACTIVE')) THEN
        RAISE EXCEPTION 'Administrative abort requires an active administrator and a reason' USING ERRCODE='42501';
    END IF;
    RETURN NEW;
END $$;

-- A started ride can end only while its card hold is a GoPay SANDBOX hold: no settlement policy for incidents
-- on really paid rides has been approved, so they stay IN_PROGRESS until one is.
CREATE OR REPLACE FUNCTION taxido.abort_assigned_booking(booking_uuid uuid, driver_uuid uuid, reservation_uuid uuid, at_time timestamptz)
RETURNS boolean LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, taxido, pg_temp AS $$
    WITH changed AS (
        UPDATE taxido.booking b SET status='ABORTED',aborted_at=at_time
        WHERE b.id=booking_uuid AND b.aborted_at IS NULL
          AND (b.status IN ('ASSIGNED','ARRIVED') AND b.started_at IS NULL
               OR b.status='IN_PROGRESS' AND b.started_at<=at_time AND EXISTS (
                    SELECT 1 FROM taxido.payment_intent i JOIN taxido.gopay_payment g ON g.intent_id=i.id
                    WHERE i.booking_id=b.id AND g.environment='SANDBOX'))
          AND EXISTS (SELECT 1 FROM taxido.dispatch_capacity_reservation r
                      WHERE r.id=reservation_uuid AND r.booking_id=b.id AND r.driver_id=driver_uuid
                        AND r.status='ACTIVE' AND coalesce(b.arrived_at,r.created_at)<=at_time)
        RETURNING 1
    ) SELECT EXISTS (SELECT 1 FROM changed)
$$;
