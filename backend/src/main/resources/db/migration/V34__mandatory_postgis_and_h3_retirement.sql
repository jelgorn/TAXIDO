-- Historical V33 and optional histories remain immutable. Provision PostGIS as bootstrap owner first.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_extension e JOIN pg_namespace n ON n.oid=e.extnamespace
                   WHERE e.extname='postgis' AND n.nspname='taxido_geo') THEN
        RAISE EXCEPTION 'PostGIS prerequisite missing: bootstrap owner must provision postgis in taxido_geo before V34';
    END IF;
END $$;

ALTER TABLE taxido.driver_current_location ADD COLUMN IF NOT EXISTS geo_point taxido_geo.geography(Point,4326)
    GENERATED ALWAYS AS (taxido_geo.ST_SetSRID(taxido_geo.ST_MakePoint(longitude,latitude),4326)::taxido_geo.geography) STORED;
CREATE INDEX IF NOT EXISTS driver_current_location_geo_idx ON taxido.driver_current_location USING gist(geo_point);

CREATE TABLE IF NOT EXISTS taxido.dispatch_operating_zone (
    id uuid PRIMARY KEY,
    code varchar(48) NOT NULL UNIQUE CHECK (code ~ '^[A-Z][A-Z0-9_]{0,47}$'),
    city_code varchar(48) NOT NULL CHECK (city_code ~ '^[A-Z][A-Z0-9_]{0,47}$'),
    purpose varchar(8) NOT NULL CHECK (purpose IN ('CUSTOMER','DRIVER')),
    status varchar(8) NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','APPROVED')),
    boundary taxido_geo.geometry(MultiPolygon,4326) NOT NULL,
    active boolean NOT NULL DEFAULT false,
    approval_reference varchar(160),
    CHECK (taxido_geo.ST_IsValid(boundary) AND NOT taxido_geo.ST_IsEmpty(boundary)),
    CHECK (taxido_geo.ST_CoveredBy(boundary,taxido_geo.ST_MakeEnvelope(-180,-90,180,90,4326))),
    CHECK (NOT active OR (status='APPROVED' AND approval_reference IS NOT NULL AND btrim(approval_reference)<>''))
);
CREATE INDEX IF NOT EXISTS dispatch_operating_zone_boundary_idx ON taxido.dispatch_operating_zone USING gist(boundary) WHERE active;
GRANT SELECT ON taxido.dispatch_operating_zone TO taxido_app;

DROP TRIGGER driver_location_h3_guard ON taxido.driver_current_location;
DROP FUNCTION taxido.guard_driver_location_h3();
-- No CASCADE: an unexpected dependency must stop and roll back this migration.
DROP INDEX IF EXISTS taxido.driver_current_location_h3_idx;
ALTER TABLE taxido.driver_current_location DROP CONSTRAINT driver_location_h3_sample_check;
ALTER TABLE taxido.driver_current_location DROP COLUMN h3_cell, DROP COLUMN h3_observed_at;
CREATE OR REPLACE FUNCTION taxido.guard_driver_location_order() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.driver_id IS DISTINCT FROM OLD.driver_id OR NEW.observed_at<=OLD.observed_at OR NEW.received_at<OLD.received_at THEN
        RAISE EXCEPTION 'Location ordering conflict' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
