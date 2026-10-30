-- One current point per accepted ride; source session is authorization provenance, never a token.
CREATE TABLE taxido.ride_current_location (
    booking_id uuid PRIMARY KEY REFERENCES taxido.booking(id) ON DELETE RESTRICT,
    reservation_id uuid NOT NULL,
    driver_id uuid NOT NULL,
    source_session_id uuid NOT NULL REFERENCES taxido.identity_session(id) ON DELETE CASCADE,
    latitude double precision NOT NULL CHECK (latitude BETWEEN -90 AND 90),
    longitude double precision NOT NULL CHECK (longitude BETWEEN -180 AND 180),
    accuracy_meters double precision NOT NULL CHECK (accuracy_meters>0 AND accuracy_meters<=10000),
    observed_at timestamptz NOT NULL CHECK (isfinite(observed_at)),
    received_at timestamptz NOT NULL CHECK (isfinite(received_at)),
    FOREIGN KEY(reservation_id,booking_id,driver_id) REFERENCES taxido.dispatch_capacity_reservation(id,booking_id,driver_id) ON DELETE RESTRICT,
    CHECK (observed_at>=received_at-interval '5 minutes' AND observed_at<=received_at+interval '1 minute')
);
CREATE INDEX ride_current_location_retention_idx ON taxido.ride_current_location(received_at,booking_id);
CREATE INDEX ride_current_location_session_idx ON taxido.ride_current_location(source_session_id);
CREATE FUNCTION taxido.guard_ride_location_order() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
    IF ROW(NEW.booking_id,NEW.reservation_id,NEW.driver_id) IS DISTINCT FROM ROW(OLD.booking_id,OLD.reservation_id,OLD.driver_id)
        OR NEW.observed_at<=OLD.observed_at OR NEW.received_at<OLD.received_at THEN
        RAISE EXCEPTION 'Location ordering conflict' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION taxido.guard_ride_location_order() FROM PUBLIC;
CREATE TRIGGER ride_location_order_guard BEFORE UPDATE ON taxido.ride_current_location
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_ride_location_order();
GRANT SELECT,DELETE ON taxido.ride_current_location TO taxido_app;
GRANT INSERT(booking_id,reservation_id,driver_id,source_session_id,latitude,longitude,accuracy_meters,observed_at,received_at),
    UPDATE(source_session_id,latitude,longitude,accuracy_meters,observed_at,received_at) ON taxido.ride_current_location TO taxido_app;
