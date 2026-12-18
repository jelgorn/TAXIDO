CREATE FUNCTION taxido.expire_booking_places() RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog AS $$
DECLARE
    removed integer;
BEGIN
    WITH expired AS (
        SELECT s.id FROM taxido.booking_stop s JOIN taxido.booking b ON b.id=s.booking_id
        WHERE s.source='PLACES' AND s.latitude IS NOT NULL
          AND b.created_at<=statement_timestamp()-interval '24 hours'
        ORDER BY b.created_at,s.id LIMIT 500 FOR UPDATE OF s SKIP LOCKED
    )
    UPDATE taxido.booking_stop s SET latitude=NULL, longitude=NULL FROM expired e WHERE s.id=e.id;
    GET DIAGNOSTICS removed = ROW_COUNT;
    RETURN removed;
END;
$$;

REVOKE ALL ON FUNCTION taxido.expire_booking_places() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION taxido.expire_booking_places() TO taxido_app;
