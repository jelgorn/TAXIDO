-- Freeze historical facts without changing first-close workflows or taking late resource locks.
CREATE FUNCTION taxido.guard_historical_interval_closure() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, taxido AS $$
BEGIN
    IF (OLD.ended_at IS NOT NULL AND NEW IS DISTINCT FROM OLD)
        OR (to_jsonb(NEW)-ARRAY['ended_at','ended_by'] IS DISTINCT FROM to_jsonb(OLD)-ARRAY['ended_at','ended_by']) THEN
        RAISE EXCEPTION 'Historical interval identity and closed facts are immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;

CREATE FUNCTION taxido.guard_dispatch_offer_history() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, taxido AS $$
BEGIN
    IF (OLD.status<>'OFFERED' AND NEW IS DISTINCT FROM OLD)
        OR (to_jsonb(NEW)-ARRAY['status','responded_at','closed_at','reason_code','last_checked_at'] IS DISTINCT FROM
            to_jsonb(OLD)-ARRAY['status','responded_at','closed_at','reason_code','last_checked_at']) THEN
        RAISE EXCEPTION 'Terminal offer and original offer context are immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER assignment_history_guard BEFORE UPDATE ON taxido.driver_vehicle_assignment
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_historical_interval_closure();
CREATE TRIGGER membership_history_guard BEFORE UPDATE ON taxido.fleet_membership
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_historical_interval_closure();
CREATE TRIGGER driver_affiliation_history_guard BEFORE UPDATE ON taxido.fleet_driver_affiliation
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_historical_interval_closure();
CREATE TRIGGER vehicle_affiliation_history_guard BEFORE UPDATE ON taxido.fleet_vehicle_affiliation
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_historical_interval_closure();
CREATE TRIGGER dispatch_offer_history_guard BEFORE UPDATE ON taxido.dispatch_offer
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_dispatch_offer_history();

-- Hold normal trigger-installation DDL locks before scanning. Never repair historical receipts.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM taxido.dispatch_offer o WHERE o.status='ACCEPTED' AND (
        (SELECT count(*) FROM taxido.dispatch_capacity_reservation r WHERE r.accepted_offer_id=o.id)<>1
        OR NOT EXISTS (SELECT 1 FROM taxido.dispatch_capacity_reservation r
            JOIN taxido.dispatch_offer_audit a ON a.offer_id=o.id AND a.new_state='ACCEPTED'
            WHERE r.accepted_offer_id=o.id AND r.booking_id=o.booking_id AND r.driver_id=o.driver_id
                AND r.vehicle_id=o.vehicle_id AND r.created_at=o.responded_at
                AND a.actor_driver_id=o.driver_id AND a.occurred_at=o.responded_at)))
        OR EXISTS (SELECT 1 FROM taxido.dispatch_offer o JOIN taxido.dispatch_offer_audit a
            ON a.offer_id=o.id AND a.previous_state='OFFERED'
            WHERE o.status IS DISTINCT FROM a.new_state OR o.closed_at IS DISTINCT FROM a.occurred_at
                OR o.reason_code IS DISTINCT FROM a.reason_code)
        OR EXISTS (SELECT 1 FROM taxido.driver_vehicle_assignment d JOIN taxido.driver_administration_audit a
            ON a.assignment_id=d.id AND a.operation='END_ASSIGNMENT'
            WHERE d.ended_at IS DISTINCT FROM a.occurred_at OR d.ended_by IS DISTINCT FROM a.actor_account_id
                OR d.driver_id IS DISTINCT FROM a.driver_id OR d.vehicle_id IS DISTINCT FROM a.vehicle_id) THEN
        RAISE EXCEPTION 'V19 preflight rejected inconsistent historical closure receipts; run the read-only F03 preflight'
            USING ERRCODE='23514';
    END IF;
END $$;

REVOKE ALL ON FUNCTION taxido.guard_historical_interval_closure(),taxido.guard_dispatch_offer_history() FROM PUBLIC;
