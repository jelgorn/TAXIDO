-- Historical ADMIN facts remain valid. Runtime can create only assigned Driver aborts.
ALTER TABLE taxido.booking_transition_audit DROP CONSTRAINT booking_transition_audit_transition_check;
ALTER TABLE taxido.booking_transition_audit ADD CONSTRAINT booking_transition_audit_transition_check CHECK (
    (operation='CREATE' AND previous_state IS NULL AND new_state='SEARCHING' AND actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code='BOOKING_CREATED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
    OR (operation='CANCEL' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='CANCELLED' AND actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code='CUSTOMER_CANCELLED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
    OR (operation='EXPIRE' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='EXPIRED' AND actor_type='SYSTEM' AND actor_account_id IS NULL AND reason_code='SEARCH_DEADLINE_ELAPSED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
    OR (operation='ASSIGN' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='ASSIGNED' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_ACCEPTED' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
    OR (operation='ARRIVE' AND previous_state IS NOT DISTINCT FROM 'ASSIGNED' AND new_state='ARRIVED' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_ARRIVED' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
    OR (operation='START' AND previous_state IS NOT DISTINCT FROM 'ARRIVED' AND new_state='IN_PROGRESS' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_STARTED_RIDE' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
    OR (operation='COMPLETE' AND previous_state IS NOT DISTINCT FROM 'IN_PROGRESS' AND new_state='COMPLETED' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_COMPLETED_RIDE' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
    OR (operation='ABORT' AND previous_state IS NOT NULL AND new_state='ABORTED'
        AND actor_account_id IS NOT NULL AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL
        AND ((actor_type='ADMIN' AND previous_state IN ('ASSIGNED','ARRIVED','IN_PROGRESS')
                AND reason_code IN ('DRIVER_UNAVAILABLE','VEHICLE_BREAKDOWN','SAFETY_INCIDENT','OPERATIONAL_FAILURE','OTHER'))
             OR (actor_type='DRIVER' AND previous_state IN ('ASSIGNED','ARRIVED') AND note IS NULL
                AND reason_code IN ('DRIVER_UNAVAILABLE','VEHICLE_BREAKDOWN','SAFETY_INCIDENT'))))
), ADD CONSTRAINT booking_abort_actor_key UNIQUE(id,actor_type);

ALTER TABLE taxido.dispatch_capacity_release_audit
    ADD COLUMN driver_abort boolean NOT NULL DEFAULT false;
ALTER TABLE taxido.dispatch_capacity_release_audit
    ALTER COLUMN actor_type SET EXPRESSION AS
        (CASE WHEN reason_code='RIDE_COMPLETED' OR driver_abort THEN 'DRIVER'::varchar ELSE 'ADMIN'::varchar END),
    ALTER COLUMN driver_actor_account_id SET EXPRESSION AS
        (CASE WHEN reason_code='RIDE_COMPLETED' OR driver_abort THEN actor_account_id END);
ALTER TABLE taxido.dispatch_capacity_release_audit
    ADD CONSTRAINT dispatch_driver_abort_reason_check CHECK (NOT driver_abort OR reason_code='RIDE_ABORTED'),
    ADD CONSTRAINT dispatch_abort_actor_fk FOREIGN KEY(decision_id,actor_type)
        REFERENCES taxido.booking_transition_audit(id,actor_type) DEFERRABLE INITIALLY DEFERRED;

CREATE FUNCTION taxido.guard_historical_admin_abort() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, taxido AS $$
BEGIN
    IF current_user='taxido_app' AND NEW.operation='ABORT' AND NEW.actor_type='ADMIN' THEN
        RAISE EXCEPTION 'Administrative abort is historical' USING ERRCODE='42501';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER booking_no_new_admin_abort BEFORE INSERT ON taxido.booking_transition_audit
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_historical_admin_abort();
REVOKE ALL ON FUNCTION taxido.guard_historical_admin_abort() FROM PUBLIC;

-- V35's direct column revoke stays in force. Existing deferred checks require both matching receipts.
CREATE FUNCTION taxido.abort_assigned_booking(booking_uuid uuid, driver_uuid uuid, reservation_uuid uuid, at_time timestamptz)
RETURNS boolean LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, taxido, pg_temp AS $$
    WITH changed AS (
        UPDATE taxido.booking b SET status='ABORTED',aborted_at=at_time
        WHERE b.id=booking_uuid AND b.status IN ('ASSIGNED','ARRIVED') AND b.started_at IS NULL AND b.aborted_at IS NULL
          AND EXISTS (SELECT 1 FROM taxido.dispatch_capacity_reservation r
                      WHERE r.id=reservation_uuid AND r.booking_id=b.id AND r.driver_id=driver_uuid
                        AND r.status='ACTIVE' AND coalesce(b.arrived_at,r.created_at)<=at_time)
        RETURNING 1
    ) SELECT EXISTS (SELECT 1 FROM changed)
$$;
REVOKE ALL ON FUNCTION taxido.abort_assigned_booking(uuid,uuid,uuid,timestamptz) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION taxido.abort_assigned_booking(uuid,uuid,uuid,timestamptz) TO taxido_app;
