CREATE TABLE taxido.realtime_policy (
    singleton boolean PRIMARY KEY CHECK (singleton),
    enabled boolean NOT NULL DEFAULT false,
    epoch uuid NOT NULL DEFAULT gen_random_uuid()
);
INSERT INTO taxido.realtime_policy(singleton) VALUES (true);

CREATE TABLE taxido.realtime_head (
    account_id uuid NOT NULL,
    recipient_role text NOT NULL CHECK (recipient_role IN ('CUSTOMER','DRIVER')),
    position bigint NOT NULL CHECK (position > 0),
    PRIMARY KEY (account_id,recipient_role)
);

CREATE TABLE taxido.realtime_revision (
    account_id uuid NOT NULL,
    recipient_role text NOT NULL,
    event_type text NOT NULL,
    aggregate_id uuid NOT NULL,
    revision bigint NOT NULL CHECK (revision BETWEEN 1 AND 9007199254740991),
    PRIMARY KEY (account_id,recipient_role,event_type,aggregate_id)
);

CREATE TABLE taxido.realtime_event (
    account_id uuid NOT NULL,
    recipient_role text NOT NULL,
    position bigint NOT NULL CHECK (position > 0),
    event_id uuid NOT NULL UNIQUE DEFAULT gen_random_uuid(),
    epoch uuid NOT NULL,
    schema_version integer NOT NULL CHECK (schema_version = 1),
    event_type text NOT NULL,
    aggregate_id uuid NOT NULL,
    aggregate_revision bigint NOT NULL CHECK (aggregate_revision BETWEEN 1 AND 9007199254740991),
    occurred_at timestamptz NOT NULL CHECK (isfinite(occurred_at)),
    expires_at timestamptz NOT NULL CHECK (isfinite(expires_at) AND expires_at > occurred_at),
    PRIMARY KEY (account_id,recipient_role,position),
    UNIQUE (account_id,recipient_role,event_type,aggregate_id,aggregate_revision),
    CHECK ((recipient_role = 'CUSTOMER' AND event_type IN ('booking.changed','payment.changed','payment-intent.changed'))
        OR (recipient_role = 'DRIVER' AND event_type IN ('offer.changed','ride.changed','readiness.changed','payment.changed')))
);
CREATE INDEX realtime_event_expiry_idx ON taxido.realtime_event(expires_at);

GRANT SELECT ON taxido.realtime_policy,taxido.realtime_head,taxido.realtime_revision,taxido.realtime_event TO taxido_app;

CREATE FUNCTION taxido.realtime_policy_epoch() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,taxido,pg_temp AS $$
BEGIN
    IF NEW.enabled IS DISTINCT FROM OLD.enabled THEN
        NEW.epoch := gen_random_uuid();
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER realtime_policy_epoch BEFORE UPDATE ON taxido.realtime_policy
    FOR EACH ROW EXECUTE FUNCTION taxido.realtime_policy_epoch();

CREATE FUNCTION taxido.append_realtime_event(
    recipient uuid, role_name text, kind text, aggregate uuid, occurred timestamptz, expires timestamptz
) RETURNS void LANGUAGE plpgsql SET search_path=pg_catalog,taxido,pg_temp AS $$
DECLARE
    stream_epoch uuid;
    event_position bigint;
    event_revision bigint;
BEGIN
    -- Deferred producers finish business writes before taking this transaction-held lock.
    SELECT epoch INTO stream_epoch FROM taxido.realtime_policy WHERE singleton AND enabled FOR NO KEY UPDATE;
    IF NOT FOUND THEN RETURN; END IF;

    INSERT INTO taxido.realtime_head AS head VALUES (recipient,role_name,1)
        ON CONFLICT (account_id,recipient_role) DO UPDATE SET position=head.position+1
        RETURNING position INTO event_position;
    INSERT INTO taxido.realtime_revision AS rev VALUES (recipient,role_name,kind,aggregate,1)
        ON CONFLICT (account_id,recipient_role,event_type,aggregate_id) DO UPDATE SET revision=rev.revision+1
        RETURNING revision INTO event_revision;
    INSERT INTO taxido.realtime_event(account_id,recipient_role,position,epoch,schema_version,event_type,
                                      aggregate_id,aggregate_revision,occurred_at,expires_at)
        VALUES (recipient,role_name,event_position,stream_epoch,1,kind,aggregate,event_revision,occurred,expires);
END $$;

CREATE FUNCTION taxido.capture_realtime_payment(booking uuid, recipient uuid, occurred timestamptz)
RETURNS void LANGUAGE plpgsql SET search_path=pg_catalog,taxido,pg_temp AS $$
DECLARE
    driver_account uuid;
BEGIN
    PERFORM taxido.append_realtime_event(recipient,'CUSTOMER','payment.changed',booking,
                                         occurred,occurred+interval '5 minutes');
    FOR driver_account IN
        SELECT DISTINCT d.account_id
        FROM taxido.dispatch_capacity_reservation r
        JOIN taxido.driver_profile d ON d.id=r.driver_id
        JOIN taxido.dispatch_offer a ON a.id=r.accepted_offer_id AND a.status='ACCEPTED'
        WHERE r.booking_id=booking AND r.status='RELEASED' AND r.release_reason IN ('RIDE_COMPLETED','RIDE_ABORTED')
    LOOP
        PERFORM taxido.append_realtime_event(driver_account,'DRIVER','payment.changed',booking,
                                             occurred,occurred+interval '5 minutes');
    END LOOP;
END $$;

CREATE FUNCTION taxido.capture_realtime_change() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,taxido,pg_temp AS $$
DECLARE
    recipient uuid;
    driver uuid;
    booking uuid;
    occurred timestamptz;
    offer_expiry timestamptz;
    intent_status text;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM taxido.realtime_policy WHERE singleton AND enabled) THEN RETURN NULL; END IF;

    CASE TG_TABLE_NAME
    WHEN 'booking_transition_audit' THEN
        SELECT owner_account_id INTO STRICT recipient FROM taxido.booking WHERE id=NEW.booking_id;
        PERFORM taxido.append_realtime_event(recipient,'CUSTOMER','booking.changed',NEW.booking_id,
                                             NEW.occurred_at,NEW.occurred_at+interval '5 minutes');
        IF NEW.reservation_id IS NOT NULL THEN
            SELECT d.account_id INTO STRICT recipient
              FROM taxido.dispatch_capacity_reservation r JOIN taxido.driver_profile d ON d.id=r.driver_id
              WHERE r.id=NEW.reservation_id AND r.booking_id=NEW.booking_id;
            PERFORM taxido.append_realtime_event(recipient,'DRIVER','ride.changed',NEW.booking_id,
                                                 NEW.occurred_at,NEW.occurred_at+interval '5 minutes');
        END IF;
    WHEN 'dispatch_offer_audit' THEN
        SELECT d.account_id,o.expires_at INTO STRICT recipient,offer_expiry
          FROM taxido.dispatch_offer o JOIN taxido.driver_profile d ON d.id=o.driver_id
          WHERE o.id=NEW.offer_id AND o.driver_id=NEW.driver_id;
        PERFORM taxido.append_realtime_event(recipient,'DRIVER','offer.changed',NEW.offer_id,NEW.occurred_at,
            CASE WHEN NEW.new_state='OFFERED' THEN offer_expiry ELSE NEW.occurred_at+interval '5 minutes' END);
    WHEN 'payment_intent_event' THEN
        SELECT owner_account_id INTO STRICT recipient FROM taxido.payment_intent WHERE id=NEW.intent_id;
        PERFORM taxido.append_realtime_event(recipient,'CUSTOMER','payment-intent.changed',NEW.intent_id,
                                             NEW.occurred_at,NEW.occurred_at+interval '5 minutes');
    WHEN 'payment_event' THEN
        SELECT b.owner_account_id,b.id INTO STRICT recipient,booking
          FROM taxido.payment_record p JOIN taxido.booking b ON b.id=p.booking_id WHERE p.id=NEW.payment_id;
        PERFORM taxido.capture_realtime_payment(booking,recipient,NEW.occurred_at);
    WHEN 'gopay_payment' THEN
        IF (OLD.provider_state,OLD.checkout_url,OLD.disposition,OLD.authorized_at,OLD.captured_at,OLD.voided_at)
            IS NOT DISTINCT FROM
           (NEW.provider_state,NEW.checkout_url,NEW.disposition,NEW.authorized_at,NEW.captured_at,NEW.voided_at) THEN
            RETURN NULL;
        END IF;
        occurred := clock_timestamp();
        PERFORM taxido.append_realtime_event(NEW.owner_account_id,'CUSTOMER','payment-intent.changed',NEW.intent_id,
                                             occurred,occurred+interval '5 minutes');
        IF (OLD.disposition='REVIEW') <> (NEW.disposition='REVIEW') THEN
            SELECT booking_id INTO STRICT booking FROM taxido.payment_intent WHERE id=NEW.intent_id;
            IF booking IS NOT NULL THEN
                PERFORM taxido.capture_realtime_payment(booking,NEW.owner_account_id,occurred);
            END IF;
        END IF;
    WHEN 'gopay_operation' THEN
        IF NEW.kind='STATUS' OR (TG_OP='UPDATE' AND OLD.state=NEW.state) THEN RETURN NULL; END IF;
        SELECT owner_account_id,status,booking_id INTO STRICT recipient,intent_status,booking
          FROM taxido.payment_intent WHERE id=NEW.intent_id;
        occurred := clock_timestamp();
        IF intent_status IN ('REJECTED','EXPIRED')
            AND coalesce(OLD.state IN ('READY','IN_FLIGHT','UNKNOWN','REVIEW'),false)
                <> (NEW.state IN ('READY','IN_FLIGHT','UNKNOWN','REVIEW')) THEN
            PERFORM taxido.append_realtime_event(recipient,'CUSTOMER','payment-intent.changed',NEW.intent_id,
                                                 occurred,occurred+interval '5 minutes');
        END IF;
        IF booking IS NOT NULL AND NEW.kind IN ('CAPTURE','VOID','REFUND')
            AND (CASE WHEN OLD.state IN ('UNKNOWN','REVIEW') THEN OLD.state END)
                IS DISTINCT FROM (CASE WHEN NEW.state IN ('UNKNOWN','REVIEW') THEN NEW.state END) THEN
            PERFORM taxido.capture_realtime_payment(booking,recipient,occurred);
        END IF;
    WHEN 'driver_profile' THEN
        IF TG_OP='UPDATE' AND (OLD.approval_status,OLD.online,OLD.display_name,OLD.image_id)
            IS NOT DISTINCT FROM (NEW.approval_status,NEW.online,NEW.display_name,NEW.image_id) THEN RETURN NULL; END IF;
        PERFORM taxido.append_realtime_event(NEW.account_id,'DRIVER','readiness.changed',NEW.id,
                                             NEW.updated_at,NEW.updated_at+interval '5 minutes');
    WHEN 'driver_vehicle_assignment' THEN
        IF TG_OP='UPDATE' AND OLD.ended_at IS NOT DISTINCT FROM NEW.ended_at THEN RETURN NULL; END IF;
        SELECT account_id INTO STRICT recipient FROM taxido.driver_profile WHERE id=NEW.driver_id;
        occurred := coalesce(NEW.ended_at,NEW.assigned_at);
        PERFORM taxido.append_realtime_event(recipient,'DRIVER','readiness.changed',NEW.driver_id,
                                             occurred,occurred+interval '5 minutes');
    WHEN 'vehicle' THEN
        IF (OLD.approval_status,OLD.active) IS NOT DISTINCT FROM (NEW.approval_status,NEW.active) THEN RETURN NULL; END IF;
        SELECT d.account_id,d.id INTO recipient,driver
          FROM taxido.driver_vehicle_assignment a JOIN taxido.driver_profile d ON d.id=a.driver_id
          WHERE a.vehicle_id=NEW.id AND a.ended_at IS NULL;
        IF FOUND THEN
            PERFORM taxido.append_realtime_event(recipient,'DRIVER','readiness.changed',driver,
                                                 NEW.updated_at,NEW.updated_at+interval '5 minutes');
        END IF;
    END CASE;
    RETURN NULL;
END $$;

REVOKE ALL ON FUNCTION taxido.realtime_policy_epoch(),
    taxido.append_realtime_event(uuid,text,text,uuid,timestamptz,timestamptz),
    taxido.capture_realtime_payment(uuid,uuid,timestamptz),
    taxido.capture_realtime_change() FROM PUBLIC;

CREATE CONSTRAINT TRIGGER realtime_booking_change AFTER INSERT ON taxido.booking_transition_audit
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.capture_realtime_change();
CREATE CONSTRAINT TRIGGER realtime_offer_change AFTER INSERT ON taxido.dispatch_offer_audit
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.capture_realtime_change();
CREATE CONSTRAINT TRIGGER realtime_payment_intent_change AFTER INSERT ON taxido.payment_intent_event
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.capture_realtime_change();
CREATE CONSTRAINT TRIGGER realtime_payment_change AFTER INSERT ON taxido.payment_event
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.capture_realtime_change();
CREATE CONSTRAINT TRIGGER realtime_checkout_change AFTER UPDATE ON taxido.gopay_payment
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.capture_realtime_change();
CREATE CONSTRAINT TRIGGER realtime_checkout_resolution AFTER INSERT OR UPDATE ON taxido.gopay_operation
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.capture_realtime_change();
CREATE CONSTRAINT TRIGGER realtime_driver_change AFTER INSERT OR UPDATE ON taxido.driver_profile
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.capture_realtime_change();
CREATE CONSTRAINT TRIGGER realtime_assignment_change AFTER INSERT OR UPDATE ON taxido.driver_vehicle_assignment
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.capture_realtime_change();
CREATE CONSTRAINT TRIGGER realtime_vehicle_change AFTER UPDATE ON taxido.vehicle
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.capture_realtime_change();
