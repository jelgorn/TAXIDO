-- Latest GPS sample only; no route/history/audit payload. Drivers owns this record.
CREATE TABLE taxido.driver_current_location (
    driver_id uuid PRIMARY KEY REFERENCES taxido.driver_profile(id) ON DELETE RESTRICT,
    latitude double precision NOT NULL CHECK (latitude BETWEEN -90 AND 90),
    longitude double precision NOT NULL CHECK (longitude BETWEEN -180 AND 180),
    accuracy_meters double precision NOT NULL CHECK (accuracy_meters>0 AND accuracy_meters<=10000),
    observed_at timestamptz NOT NULL CHECK (isfinite(observed_at)),
    received_at timestamptz NOT NULL CHECK (isfinite(received_at)),
    -- Technical ceilings; the configurable application policy is deliberately tighter.
    CHECK (observed_at>=received_at-interval '5 minutes' AND observed_at<=received_at+interval '1 minute')
);
CREATE INDEX driver_current_location_retention_idx ON taxido.driver_current_location(received_at);
CREATE FUNCTION taxido.guard_driver_location_order() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.driver_id IS DISTINCT FROM OLD.driver_id OR NEW.observed_at<=OLD.observed_at OR NEW.received_at<OLD.received_at THEN
        RAISE EXCEPTION 'Location ordering conflict' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION taxido.guard_driver_location_order() FROM PUBLIC;
CREATE TRIGGER driver_location_order_guard BEFORE UPDATE ON taxido.driver_current_location
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_driver_location_order();
GRANT SELECT,DELETE ON taxido.driver_current_location TO taxido_app;
GRANT INSERT(driver_id,latitude,longitude,accuracy_meters,observed_at,received_at),
    UPDATE(latitude,longitude,accuracy_meters,observed_at,received_at) ON taxido.driver_current_location TO taxido_app;
