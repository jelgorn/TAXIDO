-- Explicit opt-in, separate Flyway history. PostGIS is provisioned by the bootstrap owner first.
ALTER TABLE taxido.driver_current_location ADD COLUMN geo_point taxido_geo.geography(Point,4326)
    GENERATED ALWAYS AS (taxido_geo.ST_SetSRID(taxido_geo.ST_MakePoint(longitude,latitude),4326)::taxido_geo.geography) STORED;
CREATE INDEX driver_current_location_geo_idx ON taxido.driver_current_location USING gist(geo_point);

CREATE TABLE taxido.dispatch_operating_zone (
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
CREATE INDEX dispatch_operating_zone_boundary_idx ON taxido.dispatch_operating_zone USING gist(boundary) WHERE active;
GRANT SELECT ON taxido.dispatch_operating_zone TO taxido_app;
