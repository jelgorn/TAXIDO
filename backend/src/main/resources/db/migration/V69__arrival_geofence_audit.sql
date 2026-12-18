ALTER TABLE taxido.booking_transition_audit
    ADD COLUMN arrival_mode varchar(8),
    ADD COLUMN arrival_geography varchar(20),
    ADD COLUMN arrival_radius_meters integer,
    ADD CONSTRAINT booking_arrival_geofence_audit_check CHECK (
        (arrival_mode IS NULL AND arrival_geography IS NULL AND arrival_radius_meters IS NULL)
        OR (
            operation='ARRIVE' AND arrival_mode IS NOT NULL AND arrival_geography IS NOT NULL
            AND arrival_radius_meters IS NOT NULL AND arrival_radius_meters BETWEEN 50 AND 150
            AND arrival_mode IN ('STANDARD','MANUAL')
            AND arrival_geography IN ('INSIDE_ZONE','OUTSIDE_ZONE','GPS_STALE','GPS_INACCURATE','GPS_UNAVAILABLE','PICKUP_UNAVAILABLE')
            AND (arrival_mode='MANUAL' OR arrival_geography='INSIDE_ZONE')
        )
    );

-- Serialize expiry with ARRIVE and terminal cleanup on the booking. Keep the existing cutoff and batch.
CREATE OR REPLACE FUNCTION taxido.expire_booking_places() RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog AS $$
DECLARE
    removed integer;
BEGIN
    WITH expired AS (
        SELECT s.id FROM taxido.booking_stop s JOIN taxido.booking b ON b.id=s.booking_id
        WHERE s.source='PLACES' AND s.latitude IS NOT NULL
          AND b.created_at<=statement_timestamp()-interval '24 hours'
        ORDER BY b.created_at,s.id LIMIT 500 FOR UPDATE OF b SKIP LOCKED
    )
    UPDATE taxido.booking_stop s SET latitude=NULL, longitude=NULL FROM expired e WHERE s.id=e.id;
    GET DIAGNOSTICS removed = ROW_COUNT;
    RETURN removed;
END;
$$;
