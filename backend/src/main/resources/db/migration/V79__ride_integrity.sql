-- What the server itself saw of a ride's movement. Distances only, never coordinates.
CREATE TABLE taxido.ride_evidence (
    booking_id uuid PRIMARY KEY REFERENCES taxido.booking(id) ON DELETE CASCADE,
    pickup_proximity_meters double precision,
    destination_proximity_meters double precision,
    moved_meters double precision,
    observed_after_start_at timestamptz
);

-- A completed ride whose evidence does not support an automatic capture. One decision, never rewritten.
CREATE TABLE taxido.payment_hold (
    booking_id uuid PRIMARY KEY REFERENCES taxido.booking(id) ON DELETE CASCADE,
    reason varchar(32) NOT NULL CHECK (reason IN ('PICKUP_NOT_CONFIRMED','NO_MOVEMENT')),
    held_at timestamptz NOT NULL,
    review_deadline timestamptz NOT NULL CHECK (review_deadline > held_at),
    decision varchar(8) CHECK (decision IN ('CAPTURE','RELEASE')),
    decided_at timestamptz,
    decided_by uuid REFERENCES taxido.identity_account(id),
    note varchar(500),
    CHECK ((decision IS NULL) = (decided_at IS NULL)),
    CHECK (decision IS DISTINCT FROM 'CAPTURE' OR decided_by IS NOT NULL)
);
CREATE INDEX payment_hold_open_idx ON taxido.payment_hold(review_deadline) WHERE decision IS NULL;

CREATE FUNCTION taxido.guard_payment_hold() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
    IF OLD.decision IS NOT NULL THEN
        RAISE EXCEPTION 'A payment hold decision is final' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER payment_hold_final BEFORE UPDATE ON taxido.payment_hold
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_payment_hold();

CREATE FUNCTION taxido.guard_held_capture() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM taxido.payment_intent i JOIN taxido.payment_hold h ON h.booking_id=i.booking_id
               WHERE i.id=NEW.intent_id AND h.decision IS DISTINCT FROM 'CAPTURE') THEN
        RAISE EXCEPTION 'A held ride payment cannot be captured' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER gopay_operation_held_capture BEFORE INSERT ON taxido.gopay_operation
    FOR EACH ROW WHEN (NEW.kind='CAPTURE') EXECUTE FUNCTION taxido.guard_held_capture();

REVOKE ALL ON FUNCTION taxido.guard_payment_hold(),taxido.guard_held_capture() FROM PUBLIC;
REVOKE ALL ON taxido.ride_evidence,taxido.payment_hold FROM PUBLIC,taxido_app;
GRANT SELECT,INSERT ON taxido.ride_evidence TO taxido_app;
GRANT UPDATE(pickup_proximity_meters,destination_proximity_meters,moved_meters,observed_after_start_at) ON taxido.ride_evidence TO taxido_app;
GRANT SELECT,INSERT ON taxido.payment_hold TO taxido_app;
GRANT UPDATE(decision,decided_at,decided_by,note) ON taxido.payment_hold TO taxido_app;
