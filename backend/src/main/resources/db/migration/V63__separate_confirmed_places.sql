-- Quote inputs remain bound to the quote even when its routing result is retired.
ALTER TABLE taxido.pricing_quote ADD COLUMN confirmed_inputs jsonb;

UPDATE taxido.pricing_quote q
SET confirmed_inputs=jsonb_build_object('request',r.route->'request','labels',r.point_labels)
FROM taxido.pricing_quote_route r WHERE q.id=r.quote_id;

ALTER TABLE taxido.pricing_quote ADD CONSTRAINT pricing_quote_confirmed_inputs_check CHECK (
    confirmed_inputs IS NULL OR (
        jsonb_typeof(confirmed_inputs->'request'->'pickup') IS NOT DISTINCT FROM 'object'
        AND jsonb_typeof(confirmed_inputs->'request'->'dropoff') IS NOT DISTINCT FROM 'object'
        AND jsonb_typeof(confirmed_inputs->'request'->'stops') IS NOT DISTINCT FROM 'array'
        AND jsonb_typeof(confirmed_inputs->'labels') IS NOT DISTINCT FROM 'array'
        AND jsonb_array_length(confirmed_inputs->'request'->'stops') BETWEEN 0 AND 8
        AND jsonb_array_length(confirmed_inputs->'labels')=2+jsonb_array_length(confirmed_inputs->'request'->'stops')
        AND NOT jsonb_path_exists(confirmed_inputs->'labels', '$[*] ? (@.source == "PLACES" || @.source == "PLACES_UI_KIT" || @.placeId != null)')
    ));

-- A routed V62 booking must have the complete ordered stop set before moving any data.
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM taxido.booking b JOIN taxido.pricing_quote q ON q.id=b.quote_id
        CROSS JOIN LATERAL (
            SELECT count(*) AS stop_count, bool_and(
                s.latitude IS NOT NULL AND s.longitude IS NOT NULL
                AND s.latitude=round(s.latitude,7) AND s.longitude=round(s.longitude,7)
                AND s.kind=CASE WHEN s.position=0 THEN 'PICKUP'
                    WHEN s.position=1+jsonb_array_length(q.confirmed_inputs->'request'->'stops') THEN 'DROPOFF'
                    ELSE 'VIA' END
                AND s.position<=1+jsonb_array_length(q.confirmed_inputs->'request'->'stops')
            ) AS valid_stops
            FROM taxido.booking_route_stop s WHERE s.booking_id=b.id
        ) stops
        WHERE q.confirmed_inputs IS NOT NULL AND (
            stops.stop_count<>2+jsonb_array_length(q.confirmed_inputs->'request'->'stops')
            OR stops.valid_stops IS DISTINCT FROM true)
    ) THEN
        RAISE EXCEPTION 'V63: routed V62 booking has inconsistent confirmed stops';
    END IF;
END $$;

ALTER TABLE taxido.booking_stop DROP CONSTRAINT booking_stop_without_location,
    ADD CONSTRAINT booking_stop_confirmed_point_check CHECK (
        (latitude IS NULL)=(longitude IS NULL) AND place_id IS NULL AND source<>'PLACES'
        AND (latitude IS NOT NULL OR (name IS NULL AND formatted_address IS NULL AND source='UNKNOWN')));

UPDATE taxido.booking_stop s
SET latitude=v.latitude,longitude=v.longitude,name=v.name,formatted_address=v.formatted_address,source=v.source
FROM taxido.booking_route_stop v WHERE s.id=v.id AND v.latitude IS NOT NULL;

CREATE OR REPLACE VIEW taxido.booking_route_stop AS
    SELECT id,booking_id,position,kind,latitude::numeric AS latitude,longitude::numeric AS longitude,
        name::text AS name,formatted_address::text AS formatted_address,place_id::text AS place_id,
        source::text AS source,verification
    FROM taxido.booking_stop;

UPDATE taxido.pricing_quote_route SET route=route-'request';
ALTER TABLE taxido.pricing_quote_route DROP COLUMN point_labels,
    ADD COLUMN acquired_at timestamptz,
    ADD COLUMN routing_service text GENERATED ALWAYS AS (
        CASE WHEN starts_with(provider,'fixture_google_') THEN 'GOOGLE_ROUTES'
             WHEN starts_with(provider,'osrm_') THEN 'OSRM_ROUTE'
             ELSE 'UNSPECIFIED' END
    ) STORED,
    ADD CONSTRAINT pricing_quote_route_result_check CHECK (NOT (route ? 'request'));
