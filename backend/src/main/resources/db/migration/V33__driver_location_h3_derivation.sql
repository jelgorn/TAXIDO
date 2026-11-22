ALTER TABLE taxido.driver_current_location ADD COLUMN h3_cell bigint CHECK (h3_cell>0);
ALTER TABLE taxido.driver_current_location ADD COLUMN h3_observed_at timestamptz;
ALTER TABLE taxido.driver_current_location ADD CONSTRAINT driver_location_h3_sample_check
    CHECK ((h3_cell IS NULL AND h3_observed_at IS NULL)
        OR (h3_cell IS NOT NULL AND h3_observed_at IS NOT NULL AND h3_observed_at=observed_at));
GRANT INSERT(h3_cell,h3_observed_at),UPDATE(h3_cell,h3_observed_at) ON taxido.driver_current_location TO taxido_app;

-- An older writer advances observed_at without an H3 stamp. Clear its obsolete derived cell.
CREATE FUNCTION taxido.guard_driver_location_h3() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.h3_observed_at IS DISTINCT FROM NEW.observed_at THEN
        NEW.h3_cell=NULL;
        NEW.h3_observed_at=NULL;
    END IF;
    RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION taxido.guard_driver_location_h3() FROM PUBLIC;
CREATE TRIGGER driver_location_h3_guard BEFORE INSERT OR UPDATE ON taxido.driver_current_location
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_driver_location_h3();

CREATE OR REPLACE FUNCTION taxido.guard_driver_location_order() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    -- A migration-only backfill may change the derived cell, never the accepted sample.
    IF current_user='taxido_migration'
       AND to_jsonb(NEW)-ARRAY['h3_cell','h3_observed_at','geo_point'] IS NOT DISTINCT FROM to_jsonb(OLD)-ARRAY['h3_cell','h3_observed_at','geo_point'] THEN
        RETURN NEW;
    END IF;
    IF NEW.driver_id IS DISTINCT FROM OLD.driver_id OR NEW.observed_at<=OLD.observed_at OR NEW.received_at<OLD.received_at THEN
        RAISE EXCEPTION 'Location ordering conflict' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
