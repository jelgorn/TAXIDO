ALTER TABLE taxido.pricing_quote DROP CONSTRAINT pricing_quote_confirmed_inputs_check,
    ADD CONSTRAINT pricing_quote_confirmed_inputs_check CHECK (
        confirmed_inputs IS NULL OR (
            jsonb_typeof(confirmed_inputs->'request'->'pickup') IS NOT DISTINCT FROM 'object'
            AND jsonb_typeof(confirmed_inputs->'request'->'dropoff') IS NOT DISTINCT FROM 'object'
            AND jsonb_typeof(confirmed_inputs->'request'->'stops') IS NOT DISTINCT FROM 'array'
            AND jsonb_typeof(confirmed_inputs->'labels') IS NOT DISTINCT FROM 'array'
            AND jsonb_array_length(confirmed_inputs->'request'->'stops') BETWEEN 0 AND 8
            AND jsonb_array_length(confirmed_inputs->'labels')=2+jsonb_array_length(confirmed_inputs->'request'->'stops')
            AND NOT jsonb_path_exists(confirmed_inputs->'labels',
                '$[*] ? (@.source == "PLACES_UI_KIT" || @.placeId != null || (@.source == "PLACES" && (@.name != null || @.formattedAddress != null)))')
            AND (NOT jsonb_path_exists(confirmed_inputs->'labels', '$[*] ? (@.source == "PLACES")')
                OR jsonb_typeof(confirmed_inputs->'transientRoute') IS NOT DISTINCT FROM 'object')
        ));

ALTER TABLE taxido.booking_stop DROP CONSTRAINT booking_stop_confirmed_point_check,
    ADD CONSTRAINT booking_stop_confirmed_point_check CHECK (
        (latitude IS NULL)=(longitude IS NULL) AND place_id IS NULL
        AND (source<>'PLACES' OR (name IS NULL AND formatted_address IS NULL))
        AND (latitude IS NOT NULL OR (name IS NULL AND formatted_address IS NULL AND source IN ('UNKNOWN','PLACES'))));

CREATE FUNCTION taxido.clear_terminal_places() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog AS $$
BEGIN
    UPDATE taxido.booking_stop SET latitude=NULL, longitude=NULL
    WHERE booking_id=NEW.id AND source='PLACES' AND latitude IS NOT NULL;
    RETURN NEW;
END;
$$;

CREATE TRIGGER booking_clear_terminal_places AFTER UPDATE OF status ON taxido.booking
    FOR EACH ROW WHEN (OLD.status IS DISTINCT FROM NEW.status
        AND NEW.status IN ('COMPLETED','CANCELLED','EXPIRED','ABORTED'))
    EXECUTE FUNCTION taxido.clear_terminal_places();

CREATE INDEX pricing_quote_temporary_places ON taxido.pricing_quote(expires_at,id)
    WHERE jsonb_path_exists(confirmed_inputs->'labels', '$[*] ? (@.source == "PLACES")');

CREATE FUNCTION taxido.expire_temporary_places() RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog AS $$
DECLARE
    removed integer;
BEGIN
    WITH expired AS MATERIALIZED (
        SELECT id FROM taxido.pricing_quote
        WHERE expires_at<=statement_timestamp()
          AND jsonb_path_exists(confirmed_inputs->'labels', '$[*] ? (@.source == "PLACES")')
        ORDER BY expires_at,id LIMIT 500
    )
    UPDATE taxido.pricing_quote q SET confirmed_inputs=NULL FROM expired e
    WHERE q.id=e.id AND q.confirmed_inputs IS NOT NULL
      -- Match the lock taken by PricingRepository.lockQuote during checkout.
      AND pg_try_advisory_xact_lock(
        ('x'||substr(replace(q.id::text,'-',''),1,16))::bit(64)::bigint #
        ('x'||substr(replace(q.id::text,'-',''),17,16))::bit(64)::bigint);
    GET DIAGNOSTICS removed = ROW_COUNT;
    RETURN removed;
END;
$$;

REVOKE ALL ON FUNCTION taxido.clear_terminal_places(),taxido.expire_temporary_places() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION taxido.expire_temporary_places() TO taxido_app;
