-- Pre-production cutover. Use a fresh database for legacy synthetic snapshots.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM taxido.pricing_quote WHERE snapshot_schema_version<>2)
        OR EXISTS (SELECT 1 FROM taxido.booking WHERE quote_snapshot_schema_version<>2)
        OR EXISTS (SELECT 1 FROM taxido.booking_creation_idempotency WHERE response_snapshot_schema_version<>2)
        OR EXISTS (SELECT 1 FROM taxido.pricing_quote_place) THEN
        RAISE EXCEPTION 'V62 requires V2 snapshots. Initialize a fresh database for legacy synthetic data.';
    END IF;
END $$;

ALTER TABLE taxido.pricing_quote
    ALTER COLUMN snapshot_schema_version SET DEFAULT 2,
    DROP CONSTRAINT pricing_quote_snapshot_schema_check,
    ADD CONSTRAINT pricing_quote_snapshot_schema_check CHECK (
        snapshot_schema_version=2 AND NOT (snapshot ? 'route'));

ALTER TABLE taxido.booking
    ALTER COLUMN quote_snapshot_schema_version SET DEFAULT 2,
    DROP CONSTRAINT booking_quote_snapshot_schema_check,
    ADD CONSTRAINT booking_quote_snapshot_schema_check CHECK (
        quote_snapshot_schema_version=2 AND NOT (quote_snapshot ? 'route'));

ALTER TABLE taxido.booking_creation_idempotency
    ALTER COLUMN response_snapshot_schema_version SET DEFAULT 2,
    DROP CONSTRAINT booking_response_snapshot_schema_check,
    ADD CONSTRAINT booking_response_snapshot_schema_check CHECK (
        response_snapshot_schema_version=2 AND (response_snapshot->'stops') IS NOT DISTINCT FROM '[]'::jsonb);

DROP VIEW taxido.current_booking_stop;
CREATE VIEW taxido.current_booking_stop AS
    SELECT s.id,s.booking_id,s.position,s.kind,
        (p.point->>'latitude')::numeric AS latitude,
        (p.point->>'longitude')::numeric AS longitude,
        p.label->>'name' AS name,
        p.label->>'formattedAddress' AS formatted_address,
        NULL::text AS place_id,
        coalesce(p.label->>'source','UNKNOWN') AS source,s.verification,r.expires_at AS route_expires_at
    FROM taxido.booking_stop s JOIN taxido.booking b ON b.id=s.booking_id
    LEFT JOIN taxido.current_pricing_quote_route r ON r.quote_id=b.quote_id
    LEFT JOIN LATERAL (
        SELECT CASE s.kind WHEN 'PICKUP' THEN r.route#>'{request,pickup}'
            WHEN 'DROPOFF' THEN r.route#>'{request,dropoff}'
            ELSE r.route->'request'->'stops'->(s.position-1) END AS point,
            r.point_labels->s.position AS label
    ) p ON true;
GRANT SELECT ON taxido.current_booking_stop TO taxido_app;

DROP TRIGGER booking_stop_route_copy ON taxido.booking_stop;
DROP TRIGGER dispatch_offer_route_copy ON taxido.dispatch_offer;
DROP FUNCTION taxido.guard_operational_route_copies();
ALTER TABLE taxido.booking_stop DROP CONSTRAINT booking_stop_location_pair,
    ADD CONSTRAINT booking_stop_without_location CHECK (
        latitude IS NULL AND longitude IS NULL AND name IS NULL AND formatted_address IS NULL AND place_id IS NULL
        AND source='UNKNOWN');
ALTER TABLE taxido.dispatch_offer
    ALTER COLUMN route_preview SET DEFAULT '[]'::jsonb,
    DROP CONSTRAINT dispatch_offer_route_preview_check,
    ADD CONSTRAINT dispatch_offer_route_preview_check CHECK (route_preview='[]'::jsonb);
DROP TABLE taxido.pricing_quote_place;
