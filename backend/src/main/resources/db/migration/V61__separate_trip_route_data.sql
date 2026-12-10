-- Prepare the snapshot constraints and store permitted route data separately from financial facts.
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

CREATE TABLE taxido.pricing_quote_route (
    quote_id uuid PRIMARY KEY REFERENCES taxido.pricing_quote(id) ON DELETE RESTRICT,
    provider text NOT NULL CHECK (provider ~ '^[A-Za-z0-9_-]{1,64}$' AND provider !~* '^google'),
    route jsonb NOT NULL CHECK (jsonb_typeof(route)='object' AND (route->>'provider') IS NOT DISTINCT FROM provider),
    point_labels jsonb NOT NULL CHECK (jsonb_typeof(point_labels)='array'
        AND NOT jsonb_path_exists(point_labels, '$[*] ? (@.source == "PLACES" || @.source == "PLACES_UI_KIT" || @.placeId != null)'))
);

REVOKE ALL ON taxido.pricing_quote_route FROM PUBLIC,taxido_app;
GRANT SELECT, INSERT ON taxido.pricing_quote_route TO taxido_app;
