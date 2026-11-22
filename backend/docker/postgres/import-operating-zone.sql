-- psql variables: id, code, city_code, purpose, geometry (GeoJSON geometry only).
-- Import is always inactive DRAFT. Only the migration role owns zone writes.
\set ON_ERROR_STOP on
INSERT INTO taxido.dispatch_operating_zone(id,code,city_code,purpose,boundary)
VALUES (:'id'::uuid,:'code',:'city_code',:'purpose',
    taxido_geo.ST_Multi(taxido_geo.ST_SetSRID(taxido_geo.ST_GeomFromGeoJSON(:'geometry'),4326)));
