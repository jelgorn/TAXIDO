-- Expand the readers first. Existing snapshots and default V0 inserts remain valid.
ALTER TABLE taxido.pricing_quote
    DROP CONSTRAINT pricing_quote_snapshot_schema_check,
    ADD CONSTRAINT pricing_quote_snapshot_schema_check CHECK (
        snapshot_schema_version IN (0,1) OR snapshot_schema_version=2 AND NOT (snapshot ? 'route'));

ALTER TABLE taxido.booking
    DROP CONSTRAINT booking_quote_snapshot_schema_check,
    ADD CONSTRAINT booking_quote_snapshot_schema_check CHECK (
        quote_snapshot_schema_version IN (0,1) OR quote_snapshot_schema_version=2 AND NOT (quote_snapshot ? 'route'));

ALTER TABLE taxido.booking_creation_idempotency
    DROP CONSTRAINT booking_response_snapshot_schema_check,
    ADD CONSTRAINT booking_response_snapshot_schema_check CHECK (
        response_snapshot_schema_version IN (0,1) OR response_snapshot_schema_version=2
        AND (response_snapshot->'stops') IS NOT DISTINCT FROM '[]'::jsonb);

ALTER TABLE taxido.booking_stop
    ALTER COLUMN latitude DROP NOT NULL,
    ALTER COLUMN longitude DROP NOT NULL,
    ADD CONSTRAINT booking_stop_location_pair CHECK (
        (latitude IS NULL)=(longitude IS NULL)
        AND (latitude IS NOT NULL OR (name IS NULL AND formatted_address IS NULL AND place_id IS NULL)));

ALTER TABLE taxido.dispatch_offer
    DROP CONSTRAINT dispatch_offer_route_preview_check,
    ADD CONSTRAINT dispatch_offer_route_preview_check CHECK (
        jsonb_typeof(route_preview)='array' AND
        (jsonb_array_length(route_preview)=0 OR jsonb_array_length(route_preview) BETWEEN 2 AND 10));

CREATE FUNCTION taxido.guard_operational_route_copies() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,pg_temp AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM taxido.booking b WHERE b.id=NEW.booking_id AND b.quote_snapshot_schema_version=2) THEN
        IF TG_TABLE_NAME='booking_stop' THEN
            IF NEW.latitude IS NULL AND NEW.source='UNKNOWN' THEN RETURN NEW; END IF;
        ELSIF NEW.route_preview='[]'::jsonb THEN
            RETURN NEW;
        END IF;
        RAISE EXCEPTION 'Unexpected operational route copy' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER booking_stop_route_copy BEFORE INSERT ON taxido.booking_stop
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_operational_route_copies();
CREATE TRIGGER dispatch_offer_route_copy BEFORE INSERT ON taxido.dispatch_offer
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_operational_route_copies();
REVOKE ALL ON FUNCTION taxido.guard_operational_route_copies() FROM PUBLIC;

CREATE TABLE taxido.pricing_quote_route (
    quote_id uuid PRIMARY KEY REFERENCES taxido.pricing_quote(id) ON DELETE RESTRICT,
    acquired_at timestamptz NOT NULL CHECK (isfinite(acquired_at)),
    expires_at timestamptz NOT NULL CHECK (expires_at=acquired_at + interval '696 hours'),
    retention_class text NOT NULL CHECK (retention_class='OPERATIONAL_ROUTE'),
    provider text NOT NULL CHECK (provider ~ '^[A-Za-z0-9_-]{1,64}$' AND provider !~* '^google'),
    route jsonb NOT NULL CHECK (jsonb_typeof(route)='object' AND (route->>'provider') IS NOT DISTINCT FROM provider),
    point_labels jsonb NOT NULL CHECK (jsonb_typeof(point_labels)='array'
        AND NOT jsonb_path_exists(point_labels, '$[*] ? (@.source == "PLACES" || @.source == "PLACES_UI_KIT" || @.placeId != null)'))
);
CREATE INDEX pricing_quote_route_expiry_idx ON taxido.pricing_quote_route(expires_at,quote_id);

CREATE FUNCTION taxido.guard_operational_route_insert() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,pg_temp AS $$
BEGIN
    IF NEW.expires_at <= statement_timestamp() OR NOT EXISTS (
        SELECT 1 FROM taxido.pricing_quote q WHERE q.id=NEW.quote_id AND q.snapshot_schema_version=2
            AND NEW.acquired_at<=q.created_at AND NEW.expires_at>q.expires_at
    ) THEN
        RAISE EXCEPTION 'Invalid operational route acquisition' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER pricing_quote_route_insert BEFORE INSERT ON taxido.pricing_quote_route
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_operational_route_insert();
REVOKE ALL ON FUNCTION taxido.guard_operational_route_insert() FROM PUBLIC;

CREATE VIEW taxido.current_pricing_quote_route AS
    SELECT * FROM taxido.pricing_quote_route WHERE expires_at>statement_timestamp();

-- Bookings reads a projection. The original acquisition and expiration survive quote-to-booking transfer.
CREATE VIEW taxido.current_booking_stop AS
    SELECT s.id,s.booking_id,s.position,s.kind,
        coalesce(s.latitude,(p.point->>'latitude')::numeric) AS latitude,
        coalesce(s.longitude,(p.point->>'longitude')::numeric) AS longitude,
        coalesce(s.name,p.label->>'name') AS name,
        coalesce(s.formatted_address,p.label->>'formattedAddress') AS formatted_address,
        coalesce(s.place_id,p.label->>'placeId') AS place_id,
        coalesce(p.label->>'source',s.source) AS source,s.verification,r.expires_at AS route_expires_at
    FROM taxido.booking_stop s JOIN taxido.booking b ON b.id=s.booking_id
    LEFT JOIN taxido.current_pricing_quote_route r ON r.quote_id=b.quote_id AND b.quote_snapshot_schema_version=2
    LEFT JOIN LATERAL (
        SELECT CASE s.kind WHEN 'PICKUP' THEN r.route#>'{request,pickup}'
            WHEN 'DROPOFF' THEN r.route#>'{request,dropoff}'
            ELSE r.route->'request'->'stops'->(s.position-1) END AS point,
            r.point_labels->s.position AS label
    ) p ON true;

CREATE FUNCTION taxido.remove_expired_operational_routes() RETURNS integer
LANGUAGE sql VOLATILE SECURITY DEFINER SET search_path=pg_catalog,pg_temp
BEGIN ATOMIC
    WITH expired AS (
        SELECT quote_id FROM taxido.pricing_quote_route WHERE expires_at<=statement_timestamp()
        ORDER BY expires_at,quote_id LIMIT 500 FOR UPDATE SKIP LOCKED
    ), removed AS (
        DELETE FROM taxido.pricing_quote_route r USING expired WHERE r.quote_id=expired.quote_id RETURNING 1
    )
    SELECT count(*)::integer FROM removed;
END;

ALTER FUNCTION taxido.remove_expired_operational_routes() OWNER TO taxido_migration;
REVOKE ALL ON FUNCTION taxido.remove_expired_operational_routes() FROM PUBLIC,taxido_role_writer,taxido_admin_provisioner;
GRANT EXECUTE ON FUNCTION taxido.remove_expired_operational_routes() TO taxido_app;
REVOKE ALL ON taxido.pricing_quote_route FROM PUBLIC,taxido_app;
GRANT INSERT ON taxido.pricing_quote_route TO taxido_app;
GRANT SELECT ON taxido.current_pricing_quote_route,taxido.current_booking_stop TO taxido_app;
