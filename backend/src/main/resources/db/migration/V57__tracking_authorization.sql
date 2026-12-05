-- RT-02B: authority persists independently of the disposable current point.
CREATE TABLE taxido.tracking_authority (
    booking_id uuid PRIMARY KEY REFERENCES taxido.booking(id) ON DELETE CASCADE,
    generation bigint NOT NULL DEFAULT 0 CHECK (generation >= 0),
    ticket uuid,
    attempt_id uuid,
    reservation_id uuid,
    driver_id uuid,
    account_id uuid,
    session_id uuid,
    expires_at timestamptz,
    started_at timestamptz,
    CHECK (
        (num_nonnulls(ticket,attempt_id,reservation_id,driver_id,account_id,session_id,expires_at) = 0 AND started_at IS NULL)
        OR (num_nonnulls(ticket,attempt_id,reservation_id,driver_id,account_id,session_id,expires_at) = 7
            AND (started_at IS NULL OR (generation > 0 AND started_at < expires_at)))
    )
);
CREATE INDEX tracking_authority_account_idx ON taxido.tracking_authority(account_id,booking_id) WHERE ticket IS NOT NULL;
CREATE INDEX tracking_authority_session_idx ON taxido.tracking_authority(session_id,booking_id) WHERE ticket IS NOT NULL;
CREATE INDEX tracking_authority_driver_idx ON taxido.tracking_authority(driver_id,booking_id) WHERE ticket IS NOT NULL;
CREATE INDEX tracking_authority_expiry_idx ON taxido.tracking_authority(expires_at,booking_id) WHERE ticket IS NOT NULL;

-- N-1 only reads ride_current_location. Protected points never enter that table.
CREATE TABLE taxido.tracking_current_location (
    LIKE taxido.ride_current_location INCLUDING CONSTRAINTS,
    generation bigint NOT NULL CHECK (generation > 0),
    PRIMARY KEY (booking_id),
    FOREIGN KEY (booking_id) REFERENCES taxido.tracking_authority(booking_id) ON DELETE CASCADE
);
CREATE INDEX tracking_current_location_retention_idx ON taxido.tracking_current_location(received_at,booking_id);
CREATE TRIGGER tracking_location_order_guard BEFORE UPDATE ON taxido.tracking_current_location
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_ride_location_order();

CREATE FUNCTION taxido.guard_legacy_tracking_write() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
    PERFORM 1 FROM taxido.booking WHERE id=NEW.booking_id FOR NO KEY UPDATE;
    IF EXISTS (SELECT 1 FROM taxido.tracking_authority WHERE booking_id=NEW.booking_id AND generation>0) THEN
        RAISE EXCEPTION 'This booking requires tracking authorization' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER legacy_tracking_authority_guard BEFORE INSERT OR UPDATE ON taxido.ride_current_location
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_legacy_tracking_write();

CREATE FUNCTION taxido.clear_tracking_point() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
    IF NEW.generation <> OLD.generation THEN
        DELETE FROM taxido.tracking_current_location WHERE booking_id=NEW.booking_id;
        IF OLD.generation=0 THEN
            DELETE FROM taxido.ride_current_location WHERE booking_id=NEW.booking_id;
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER clear_tracking_point AFTER UPDATE OF generation ON taxido.tracking_authority
    FOR EACH ROW EXECUTE FUNCTION taxido.clear_tracking_point();

-- Domain mutations hold their existing locks. Only authority rows are acquired here,
-- in booking order. Direct session and role mutations share the Account lock with SSE receipts
-- and serialize with grant issuance, which uses FOR NO KEY UPDATE.
CREATE FUNCTION taxido.invalidate_tracking_source() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
DECLARE
    affected uuid;
    source_id uuid;
    reservation_booking uuid;
BEGIN
    IF TG_TABLE_NAME='identity_session' THEN
        IF OLD.revoked_at IS NULL AND OLD.expires_at>clock_timestamp() THEN
            PERFORM 1 FROM taxido.identity_account WHERE id=OLD.account_id FOR SHARE;
        END IF;
    ELSIF TG_TABLE_NAME='identity_account_role' THEN
        PERFORM 1 FROM taxido.identity_account WHERE id=OLD.account_id FOR SHARE;
    END IF;
    IF TG_TABLE_NAME='identity_account_role' THEN
        source_id := OLD.account_id;
    ELSE
        source_id := OLD.id;
    END IF;
    IF TG_TABLE_NAME='dispatch_capacity_reservation' THEN
        reservation_booking := OLD.booking_id;
    END IF;
    FOR affected IN
        SELECT g.booking_id FROM taxido.tracking_authority g
        WHERE g.ticket IS NOT NULL AND CASE TG_TABLE_NAME
            WHEN 'identity_account' THEN g.account_id=source_id
            WHEN 'identity_account_role' THEN g.account_id=source_id
            WHEN 'identity_session' THEN g.session_id=source_id
            WHEN 'driver_profile' THEN g.driver_id=source_id
            WHEN 'booking' THEN g.booking_id=source_id
            WHEN 'dispatch_capacity_reservation' THEN g.reservation_id=source_id AND g.booking_id=reservation_booking
            ELSE false END
        ORDER BY g.booking_id FOR UPDATE
    LOOP
        UPDATE taxido.tracking_authority SET generation=generation+(started_at IS NOT NULL)::int,
            ticket=NULL,attempt_id=NULL,reservation_id=NULL,driver_id=NULL,account_id=NULL,session_id=NULL,expires_at=NULL,started_at=NULL
        WHERE booking_id=affected;
    END LOOP;
    RETURN NULL;
END $$;
CREATE TRIGGER tracking_account_loss AFTER UPDATE OF state ON taxido.identity_account
    FOR EACH ROW WHEN (OLD.state='ACTIVE' AND NEW.state<>'ACTIVE') EXECUTE FUNCTION taxido.invalidate_tracking_source();
CREATE TRIGGER tracking_role_loss AFTER DELETE ON taxido.identity_account_role
    FOR EACH ROW WHEN (OLD.role='DRIVER') EXECUTE FUNCTION taxido.invalidate_tracking_source();
CREATE TRIGGER tracking_role_change AFTER UPDATE ON taxido.identity_account_role
    FOR EACH ROW WHEN (OLD.role='DRIVER' AND (OLD.role,OLD.account_id) IS DISTINCT FROM (NEW.role,NEW.account_id))
    EXECUTE FUNCTION taxido.invalidate_tracking_source();
CREATE TRIGGER tracking_session_loss AFTER DELETE ON taxido.identity_session
    FOR EACH ROW EXECUTE FUNCTION taxido.invalidate_tracking_source();
CREATE TRIGGER tracking_session_change AFTER UPDATE ON taxido.identity_session
    FOR EACH ROW WHEN (OLD.revoked_at IS DISTINCT FROM NEW.revoked_at OR OLD.expires_at IS DISTINCT FROM NEW.expires_at
        OR OLD.account_id IS DISTINCT FROM NEW.account_id) EXECUTE FUNCTION taxido.invalidate_tracking_source();
CREATE TRIGGER tracking_driver_loss AFTER UPDATE ON taxido.driver_profile
    FOR EACH ROW WHEN ((OLD.approval_status,OLD.account_id) IS DISTINCT FROM (NEW.approval_status,NEW.account_id))
    EXECUTE FUNCTION taxido.invalidate_tracking_source();
CREATE TRIGGER tracking_booking_loss AFTER UPDATE ON taxido.booking
    FOR EACH ROW WHEN ((OLD.status IS DISTINCT FROM NEW.status AND NEW.status NOT IN ('ASSIGNED','ARRIVED','IN_PROGRESS'))
        OR OLD.owner_account_id IS DISTINCT FROM NEW.owner_account_id) EXECUTE FUNCTION taxido.invalidate_tracking_source();
CREATE TRIGGER tracking_reservation_loss AFTER UPDATE ON taxido.dispatch_capacity_reservation
    FOR EACH ROW WHEN ((OLD.status,OLD.driver_id,OLD.booking_id) IS DISTINCT FROM (NEW.status,NEW.driver_id,NEW.booking_id))
    EXECUTE FUNCTION taxido.invalidate_tracking_source();

REVOKE ALL ON FUNCTION taxido.guard_legacy_tracking_write(),taxido.clear_tracking_point(),taxido.invalidate_tracking_source() FROM PUBLIC;
GRANT SELECT,INSERT ON taxido.tracking_authority TO taxido_app;
GRANT UPDATE(generation,ticket,attempt_id,reservation_id,driver_id,account_id,session_id,expires_at,started_at)
    ON taxido.tracking_authority TO taxido_app;
GRANT SELECT,INSERT,DELETE ON taxido.tracking_current_location TO taxido_app;
GRANT UPDATE(source_session_id,latitude,longitude,accuracy_meters,observed_at,received_at)
    ON taxido.tracking_current_location TO taxido_app;
