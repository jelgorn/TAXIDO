CREATE FUNCTION taxido.capture_realtime_rating() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,taxido,pg_temp AS $$
BEGIN
    PERFORM taxido.append_realtime_event(NEW.owner_account_id,'CUSTOMER','booking.changed',NEW.booking_id,
                                         NEW.created_at,NEW.created_at+interval '5 minutes');
    RETURN NULL;
END $$;

CREATE FUNCTION taxido.capture_realtime_offer_dependency() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,taxido,pg_temp AS $$
DECLARE
    affected_booking uuid;
    affected_driver uuid;
    affected_vehicle uuid;
    target record;
    occurred timestamptz;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM taxido.realtime_policy WHERE singleton AND enabled) THEN RETURN NULL; END IF;

    CASE TG_TABLE_NAME
    WHEN 'booking_transition_audit' THEN
        affected_booking := NEW.booking_id;
    WHEN 'driver_profile' THEN
        affected_driver := NEW.id;
    WHEN 'vehicle' THEN
        affected_vehicle := NEW.id;
    WHEN 'driver_vehicle_assignment' THEN
        affected_driver := NEW.driver_id;
    WHEN 'fleet_driver_affiliation' THEN
        affected_driver := NEW.driver_id;
    WHEN 'fleet_vehicle_affiliation' THEN
        affected_vehicle := NEW.vehicle_id;
    WHEN 'dispatch_capacity_reservation' THEN
        affected_driver := NEW.driver_id;
        affected_vehicle := NEW.vehicle_id;
    WHEN 'payment_record' THEN
        SELECT id INTO affected_booking FROM taxido.booking WHERE id=NEW.booking_id AND status='SEARCHING';
    WHEN 'gopay_payment' THEN
        SELECT b.id INTO affected_booking FROM taxido.payment_intent i
        JOIN taxido.booking b ON b.id=i.booking_id WHERE i.id=NEW.intent_id AND b.status='SEARCHING';
    END CASE;

    IF affected_booking IS NULL AND affected_driver IS NULL AND affected_vehicle IS NULL THEN RETURN NULL; END IF;
    occurred := clock_timestamp();
    -- Read committed offer ownership without acquiring business row locks under the allocator.
    FOR target IN
        SELECT o.id,d.account_id
        FROM taxido.dispatch_offer o JOIN taxido.driver_profile d ON d.id=o.driver_id
        WHERE o.automatic AND o.status='OFFERED'
          AND (o.booking_id=affected_booking OR o.driver_id=affected_driver OR o.vehicle_id=affected_vehicle)
    LOOP
        PERFORM taxido.append_realtime_event(target.account_id,'DRIVER','offer.changed',target.id,
                                             occurred,occurred+interval '5 minutes');
    END LOOP;
    RETURN NULL;
END $$;

REVOKE ALL ON FUNCTION taxido.capture_realtime_rating(),taxido.capture_realtime_offer_dependency() FROM PUBLIC;

CREATE CONSTRAINT TRIGGER realtime_rating_change AFTER INSERT ON taxido.booking_driver_rating
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.capture_realtime_rating();
CREATE CONSTRAINT TRIGGER realtime_offer_booking_eligibility AFTER INSERT ON taxido.booking_transition_audit
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW WHEN (NEW.operation IN ('CANCEL','EXPIRE'))
    EXECUTE FUNCTION taxido.capture_realtime_offer_dependency();
CREATE CONSTRAINT TRIGGER realtime_offer_driver_eligibility AFTER UPDATE ON taxido.driver_profile
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
    WHEN ((OLD.approval_status,OLD.online) IS DISTINCT FROM (NEW.approval_status,NEW.online))
    EXECUTE FUNCTION taxido.capture_realtime_offer_dependency();
CREATE CONSTRAINT TRIGGER realtime_offer_vehicle_eligibility AFTER UPDATE ON taxido.vehicle
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
    WHEN ((OLD.approval_status,OLD.active,OLD.category) IS DISTINCT FROM (NEW.approval_status,NEW.active,NEW.category))
    EXECUTE FUNCTION taxido.capture_realtime_offer_dependency();
CREATE CONSTRAINT TRIGGER realtime_offer_assignment_eligibility AFTER INSERT OR UPDATE ON taxido.driver_vehicle_assignment
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.capture_realtime_offer_dependency();
CREATE CONSTRAINT TRIGGER realtime_offer_driver_affiliation AFTER INSERT OR UPDATE ON taxido.fleet_driver_affiliation
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.capture_realtime_offer_dependency();
CREATE CONSTRAINT TRIGGER realtime_offer_vehicle_affiliation AFTER INSERT OR UPDATE ON taxido.fleet_vehicle_affiliation
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.capture_realtime_offer_dependency();
CREATE CONSTRAINT TRIGGER realtime_offer_capacity_eligibility AFTER INSERT OR UPDATE ON taxido.dispatch_capacity_reservation
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.capture_realtime_offer_dependency();
CREATE CONSTRAINT TRIGGER realtime_offer_payment_eligibility AFTER UPDATE ON taxido.payment_record
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
    WHEN ((OLD.status='AUTHORIZED') <> (NEW.status='AUTHORIZED') AND NEW.mode='GOPAY')
    EXECUTE FUNCTION taxido.capture_realtime_offer_dependency();
CREATE CONSTRAINT TRIGGER realtime_offer_provider_eligibility AFTER UPDATE ON taxido.gopay_payment
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
    WHEN ((OLD.provider_state,OLD.disposition,OLD.authorized_at,OLD.captured_at,OLD.voided_at)
          IS DISTINCT FROM (NEW.provider_state,NEW.disposition,NEW.authorized_at,NEW.captured_at,NEW.voided_at))
    EXECUTE FUNCTION taxido.capture_realtime_offer_dependency();
