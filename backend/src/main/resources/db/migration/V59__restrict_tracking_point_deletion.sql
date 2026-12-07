-- Generation transitions already hold the authority row lock. Delete only that booking's point.
ALTER FUNCTION taxido.clear_tracking_point() SECURITY DEFINER;
ALTER FUNCTION taxido.clear_tracking_point() SET search_path = pg_catalog, pg_temp;
REVOKE ALL ON FUNCTION taxido.clear_tracking_point()
    FROM PUBLIC, taxido_app, taxido_role_writer, taxido_admin_provisioner;

CREATE FUNCTION taxido.remove_expired_tracking_points(cutoff timestamptz) RETURNS integer
LANGUAGE sql VOLATILE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
BEGIN ATOMIC
    -- Five seconds is the minimum retention accepted by the application's location policy.
    WITH expired AS (
        SELECT booking_id FROM taxido.tracking_current_location
        WHERE received_at < cutoff
          AND received_at < statement_timestamp() - interval '5 seconds'
        ORDER BY received_at, booking_id
        LIMIT 500 FOR UPDATE SKIP LOCKED
    ), removed AS (
        DELETE FROM taxido.tracking_current_location point USING expired
        WHERE point.booking_id = expired.booking_id
        RETURNING 1
    )
    SELECT count(*)::integer FROM removed;
END;

ALTER FUNCTION taxido.clear_tracking_point() OWNER TO taxido_migration;
ALTER FUNCTION taxido.remove_expired_tracking_points(timestamptz) OWNER TO taxido_migration;
REVOKE ALL ON FUNCTION taxido.remove_expired_tracking_points(timestamptz)
    FROM PUBLIC, taxido_role_writer, taxido_admin_provisioner;
GRANT EXECUTE ON FUNCTION taxido.remove_expired_tracking_points(timestamptz) TO taxido_app;
REVOKE DELETE ON taxido.tracking_current_location FROM taxido_app;
