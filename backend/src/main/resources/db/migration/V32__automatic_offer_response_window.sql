ALTER TABLE taxido.dispatch_offer ADD COLUMN automatic boolean NOT NULL DEFAULT false;
ALTER TABLE taxido.dispatch_offer ADD CONSTRAINT automatic_offer_response_window
    CHECK (NOT automatic OR expires_at = created_at + interval '15 seconds');

CREATE UNIQUE INDEX dispatch_offer_pending_automatic_booking_idx ON taxido.dispatch_offer(booking_id)
    WHERE automatic AND status='OFFERED';
CREATE UNIQUE INDEX dispatch_offer_pending_automatic_driver_idx ON taxido.dispatch_offer(driver_id)
    WHERE automatic AND status='OFFERED';
CREATE UNIQUE INDEX dispatch_offer_pending_automatic_vehicle_idx ON taxido.dispatch_offer(vehicle_id)
    WHERE automatic AND status='OFFERED';

CREATE FUNCTION taxido.guard_automatic_offer_response_commit() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, taxido AS $$
BEGIN
    IF clock_timestamp() >= NEW.expires_at THEN
        RAISE EXCEPTION 'Automatic offer expired before response commit' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION taxido.guard_automatic_offer_response_commit() FROM PUBLIC;
CREATE CONSTRAINT TRIGGER automatic_offer_response_commit_guard AFTER UPDATE ON taxido.dispatch_offer
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
    WHEN (OLD.status='OFFERED' AND NEW.automatic AND NEW.status IN ('ACCEPTED','DECLINED'))
    EXECUTE FUNCTION taxido.guard_automatic_offer_response_commit();
