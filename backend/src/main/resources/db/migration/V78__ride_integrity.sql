-- RIDE-INTEGRITY-01. Where the server saw the Driver at each lifecycle step: distances only, never coordinates.
CREATE TABLE taxido.booking_ride_evidence (
    booking_id uuid NOT NULL REFERENCES taxido.booking(id) ON DELETE RESTRICT,
    step varchar(8) NOT NULL CHECK(step IN ('ACCEPT','ARRIVE','START','COMPLETE')),
    pickup_meters integer CHECK(pickup_meters>=0),
    dropoff_meters integer CHECK(dropoff_meters>=0),
    accuracy_meters integer NOT NULL CHECK(accuracy_meters>=0),
    age_seconds integer NOT NULL CHECK(age_seconds>=0),
    received_at timestamptz NOT NULL,
    PRIMARY KEY(booking_id,step)
);

-- A completed ride whose evidence does not support it keeps its card hold uncaptured until decided.
CREATE TABLE taxido.payment_capture_hold (
    intent_id uuid PRIMARY KEY REFERENCES taxido.gopay_payment(intent_id) ON DELETE RESTRICT,
    booking_id uuid NOT NULL UNIQUE REFERENCES taxido.booking(id) ON DELETE RESTRICT,
    reasons varchar(120) NOT NULL CHECK(reasons ~ '^[A-Z_]+(,[A-Z_]+)*$'),
    held_at timestamptz NOT NULL,
    void_after timestamptz NOT NULL CHECK(void_after>held_at),
    decision varchar(12) CHECK(decision IN ('CAPTURE','VOID','EXPIRED_VOID')),
    decided_at timestamptz,
    decided_by uuid REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    approval_reference varchar(150),
    CHECK((decision IS NULL)=(decided_at IS NULL)),
    CHECK((decision IS NOT DISTINCT FROM 'CAPTURE' OR decision IS NOT DISTINCT FROM 'VOID')
        =(decided_by IS NOT NULL AND approval_reference IS NOT NULL))
);
CREATE INDEX payment_capture_hold_open ON taxido.payment_capture_hold(void_after) WHERE decision IS NULL;

-- A decision is written once; a held payment cannot gain a CAPTURE operation without an explicit CAPTURE decision.
CREATE FUNCTION taxido.guard_payment_capture_hold() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
    IF TG_TABLE_NAME='gopay_operation' THEN
        IF NEW.kind='CAPTURE' AND EXISTS(SELECT 1 FROM taxido.payment_capture_hold h
                WHERE h.intent_id=NEW.intent_id AND h.decision IS DISTINCT FROM 'CAPTURE') THEN
            RAISE EXCEPTION 'A held ride payment cannot be captured' USING ERRCODE='23514';
        END IF;
    ELSIF TG_OP='DELETE' OR OLD.decision IS NOT NULL THEN
        RAISE EXCEPTION 'Capture hold decisions are immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER payment_capture_hold_immutable BEFORE UPDATE OR DELETE ON taxido.payment_capture_hold
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_payment_capture_hold();
CREATE TRIGGER gopay_operation_capture_hold BEFORE INSERT ON taxido.gopay_operation
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_payment_capture_hold();

REVOKE ALL ON FUNCTION taxido.guard_payment_capture_hold() FROM PUBLIC;
REVOKE ALL ON taxido.booking_ride_evidence,taxido.payment_capture_hold FROM PUBLIC,taxido_app;
GRANT SELECT,INSERT ON taxido.booking_ride_evidence,taxido.payment_capture_hold TO taxido_app;
GRANT UPDATE(decision,decided_at,decided_by,approval_reference) ON taxido.payment_capture_hold TO taxido_app;
