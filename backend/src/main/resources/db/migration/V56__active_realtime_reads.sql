-- Settled rides and payment attempts do not belong in the operational working set.
CREATE INDEX booking_owner_realtime_active ON taxido.booking(owner_account_id,id)
    WHERE status IN ('SEARCHING','ASSIGNED','ARRIVED','IN_PROGRESS');
CREATE INDEX gopay_pending_finance ON taxido.gopay_payment(intent_id)
    WHERE disposition<>'OPEN' OR (authorized_at IS NOT NULL AND captured_at IS NULL AND voided_at IS NULL);
CREATE INDEX gopay_pending_operation ON taxido.gopay_operation(intent_id,kind)
    WHERE kind<>'STATUS' AND state IN ('READY','IN_FLIGHT','UNKNOWN','REVIEW');

-- A refund request can bring a settled ride back into the driver's recovery view
-- before there is a new payment_record or a REVIEW/UNKNOWN operation.
CREATE FUNCTION taxido.capture_realtime_refund_recovery() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,taxido,pg_temp AS $$
DECLARE
    booking uuid;
BEGIN
    IF EXISTS (SELECT 1 FROM taxido.realtime_policy WHERE singleton AND enabled) THEN
        SELECT booking_id INTO STRICT booking FROM taxido.payment_intent WHERE id=NEW.intent_id;
        IF booking IS NOT NULL THEN
            PERFORM taxido.capture_realtime_payment(booking,NEW.owner_account_id,clock_timestamp());
        END IF;
    END IF;
    RETURN NULL;
END $$;
REVOKE ALL ON FUNCTION taxido.capture_realtime_refund_recovery() FROM PUBLIC,taxido_app;
CREATE CONSTRAINT TRIGGER realtime_refund_recovery AFTER UPDATE ON taxido.gopay_payment
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
    WHEN ((OLD.disposition='REFUND_REQUIRED') <> (NEW.disposition='REFUND_REQUIRED'))
    EXECUTE FUNCTION taxido.capture_realtime_refund_recovery();
