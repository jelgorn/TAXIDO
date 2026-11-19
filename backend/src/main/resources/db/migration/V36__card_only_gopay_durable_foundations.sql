-- Historical CASH/DEMO data is retained verbatim. New business writes are card-only.
CREATE TABLE taxido.legacy_cash_booking (
 booking_id uuid PRIMARY KEY REFERENCES taxido.booking(id) ON DELETE RESTRICT
);
INSERT INTO taxido.legacy_cash_booking SELECT id FROM taxido.booking WHERE payment_method='CASH';
REVOKE ALL ON taxido.legacy_cash_booking FROM PUBLIC,taxido_app;
GRANT SELECT ON taxido.legacy_cash_booking TO taxido_app;

CREATE FUNCTION taxido.guard_card_only_booking() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
 IF TG_OP='INSERT' AND NEW.payment_method<>'CARD' THEN
  RAISE EXCEPTION 'New bookings require CARD' USING ERRCODE='23514';
 END IF;
 IF TG_OP='UPDATE' AND OLD.payment_method='CASH' AND to_jsonb(NEW) IS DISTINCT FROM to_jsonb(OLD) THEN
  RAISE EXCEPTION 'Historical CASH bookings are read only' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER booking_card_only BEFORE INSERT OR UPDATE ON taxido.booking
 FOR EACH ROW EXECUTE FUNCTION taxido.guard_card_only_booking();
REVOKE ALL ON FUNCTION taxido.guard_card_only_booking() FROM PUBLIC;

ALTER TABLE taxido.payment_intent DROP CONSTRAINT payment_intent_mode_check;
ALTER TABLE taxido.payment_intent ALTER COLUMN mode TYPE varchar(5);
ALTER TABLE taxido.payment_intent ADD CONSTRAINT payment_intent_mode_check CHECK(mode IN ('DEMO','GOPAY'));
ALTER TABLE taxido.payment_intent ADD COLUMN amount_cents bigint GENERATED ALWAYS AS ((amount*100)::bigint) STORED;
ALTER TABLE taxido.payment_intent ADD CONSTRAINT payment_intent_provider_snapshot
 UNIQUE(id,owner_account_id,quote_id,tariff_version_id,amount_cents,currency,expires_at);

CREATE FUNCTION taxido.guard_new_payment_provider() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
 IF TG_TABLE_NAME='payment_intent' THEN
  IF NEW.mode<>'GOPAY' THEN RAISE EXCEPTION 'Synthetic payment writes are retired' USING ERRCODE='23514'; END IF;
 ELSE
  IF NOT EXISTS(SELECT 1 FROM taxido.payment_intent i WHERE i.id=NEW.intent_id AND i.mode='GOPAY') THEN
   RAISE EXCEPTION 'Historical intent events are read only' USING ERRCODE='23514';
  END IF;
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER payment_intent_provider_only BEFORE INSERT ON taxido.payment_intent
 FOR EACH ROW EXECUTE FUNCTION taxido.guard_new_payment_provider();
CREATE TRIGGER payment_intent_event_provider_only BEFORE INSERT ON taxido.payment_intent_event
 FOR EACH ROW EXECUTE FUNCTION taxido.guard_new_payment_provider();
REVOKE ALL ON FUNCTION taxido.guard_new_payment_provider() FROM PUBLIC;
-- No runtime synthetic financial receipts. A verified GoPay binding migration must grant its narrow writes.
REVOKE INSERT,UPDATE ON taxido.payment_record,taxido.payment_event FROM taxido_app;

CREATE TABLE taxido.gopay_payment (
 intent_id uuid PRIMARY KEY REFERENCES taxido.payment_intent(id) ON DELETE RESTRICT,
 provider varchar(5) NOT NULL DEFAULT 'GOPAY' CHECK(provider='GOPAY'),
 environment varchar(10) NOT NULL CHECK(environment IN ('SANDBOX','PRODUCTION')),
 merchant_goid bigint NOT NULL CHECK(merchant_goid>0),
 provider_payment_id bigint CHECK(provider_payment_id>0),
 order_reference uuid NOT NULL UNIQUE CHECK(order_reference=intent_id),
 owner_account_id uuid NOT NULL,
 quote_id uuid NOT NULL,
 tariff_version_id uuid NOT NULL,
 amount_cents bigint NOT NULL CHECK(amount_cents>0),
 currency varchar(3) NOT NULL CHECK(currency='EUR'),
 quote_expires_at timestamptz NOT NULL CHECK(isfinite(quote_expires_at)),
 provider_state varchar(24) CHECK(provider_state IN ('CREATED','PAYMENT_METHOD_CHOSEN','AUTHORIZED','PAID','CANCELED','TIMEOUTED','REFUNDED','PARTIALLY_REFUNDED')),
 disposition varchar(16) NOT NULL DEFAULT 'OPEN' CHECK(disposition IN ('OPEN','VOID_REQUIRED','CAPTURE_REQUIRED','REFUND_REQUIRED','REVIEW')),
 checkout_url text CHECK(octet_length(checkout_url)<=4096),
 authorized_at timestamptz CHECK(isfinite(authorized_at)),
 captured_at timestamptz CHECK(isfinite(captured_at)),
 voided_at timestamptz CHECK(isfinite(voided_at)),
 refunded_cents bigint NOT NULL DEFAULT 0 CHECK(refunded_cents>=0 AND refunded_cents<=amount_cents),
 last_verified_at timestamptz CHECK(isfinite(last_verified_at)),
 last_observation_id uuid,
 revision integer NOT NULL DEFAULT 0 CHECK(revision>=0),
 UNIQUE(environment,merchant_goid,provider_payment_id),
 UNIQUE(intent_id,environment,merchant_goid,order_reference,amount_cents,currency),
 FOREIGN KEY(intent_id,owner_account_id,quote_id,tariff_version_id,amount_cents,currency,quote_expires_at)
  REFERENCES taxido.payment_intent(id,owner_account_id,quote_id,tariff_version_id,amount_cents,currency,expires_at) ON DELETE RESTRICT,
 CHECK(provider_state IS NULL OR provider_payment_id IS NOT NULL),
 CHECK(checkout_url IS NULL OR
  (environment='SANDBOX' AND checkout_url ~ '^https://gw\.sandbox\.gopay\.com/') OR
  (environment='PRODUCTION' AND checkout_url ~ '^https://gate\.gopay\.cz/')),
 CHECK(captured_at IS NULL OR authorized_at IS NOT NULL AND captured_at>=authorized_at),
 CHECK(voided_at IS NULL OR authorized_at IS NOT NULL AND captured_at IS NULL),
 CHECK(refunded_cents=0 OR captured_at IS NOT NULL)
);

CREATE TABLE taxido.gopay_operation (
 id uuid PRIMARY KEY,
 intent_id uuid NOT NULL REFERENCES taxido.gopay_payment(intent_id) ON DELETE RESTRICT,
 kind varchar(8) NOT NULL CHECK(kind IN ('CREATE','STATUS','CAPTURE','VOID','REFUND')),
 amount_cents bigint NOT NULL CHECK(amount_cents>=0 AND (kind='STATUS')=(amount_cents=0)),
 state varchar(12) NOT NULL DEFAULT 'READY' CHECK(state IN ('READY','IN_FLIGHT','UNKNOWN','FINISHED','FAILED','REVIEW')),
 requested_by uuid REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
 key_hash bytea NOT NULL CHECK(octet_length(key_hash)=32),
 approval_reference varchar(150),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp() CHECK(isfinite(created_at)),
 next_attempt_at timestamptz NOT NULL DEFAULT clock_timestamp() CHECK(isfinite(next_attempt_at)),
 lease_token uuid,
 lease_until timestamptz,
 attempts integer NOT NULL DEFAULT 0 CHECK(attempts>=0),
 revision integer NOT NULL DEFAULT 0 CHECK(revision>=0),
 UNIQUE(intent_id,id),
 UNIQUE(requested_by,key_hash),
 CHECK((lease_token IS NULL)=(lease_until IS NULL)),
 CHECK((state='IN_FLIGHT')=(lease_token IS NOT NULL)),
 CHECK(lease_until IS NULL OR isfinite(lease_until) AND lease_until>created_at),
 CHECK(kind<>'REFUND' OR requested_by IS NOT NULL AND approval_reference ~ '^[A-Za-z0-9_./:-]{8,150}$')
);
CREATE UNIQUE INDEX gopay_single_operation ON taxido.gopay_operation(intent_id,kind) WHERE kind<>'REFUND';
CREATE INDEX gopay_work_due ON taxido.gopay_operation(next_attempt_at,id) WHERE state IN ('READY','IN_FLIGHT','UNKNOWN');

CREATE TABLE taxido.gopay_observation (
 id uuid PRIMARY KEY,
 intent_id uuid NOT NULL,
 operation_id uuid NOT NULL,
 lease_token uuid NOT NULL,
 environment varchar(10) NOT NULL,
 merchant_goid bigint NOT NULL,
 provider_payment_id bigint NOT NULL CHECK(provider_payment_id>0),
 order_reference uuid NOT NULL,
 amount_cents bigint NOT NULL,
 currency varchar(3) NOT NULL,
 provider_state varchar(24) NOT NULL CHECK(provider_state IN ('CREATED','PAYMENT_METHOD_CHOSEN','AUTHORIZED','PAID','CANCELED','TIMEOUTED','REFUNDED','PARTIALLY_REFUNDED')),
 observed_at timestamptz NOT NULL DEFAULT clock_timestamp() CHECK(isfinite(observed_at)),
 FOREIGN KEY(intent_id,operation_id) REFERENCES taxido.gopay_operation(intent_id,id) ON DELETE RESTRICT,
 FOREIGN KEY(intent_id,environment,merchant_goid,order_reference,amount_cents,currency)
  REFERENCES taxido.gopay_payment(intent_id,environment,merchant_goid,order_reference,amount_cents,currency) ON DELETE RESTRICT,
 UNIQUE(id,intent_id),UNIQUE(operation_id,lease_token)
);
ALTER TABLE taxido.gopay_payment ADD CONSTRAINT gopay_last_observation
 FOREIGN KEY(last_observation_id,intent_id) REFERENCES taxido.gopay_observation(id,intent_id) ON DELETE RESTRICT;

CREATE TABLE taxido.gopay_audit (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
 intent_id uuid NOT NULL REFERENCES taxido.gopay_payment(intent_id) ON DELETE RESTRICT,
 operation_id uuid REFERENCES taxido.gopay_operation(id) ON DELETE RESTRICT,
 revision integer NOT NULL CHECK(revision>=0),
 state varchar(24) NOT NULL,
 disposition varchar(16),
 actor_account_id uuid REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
 occurred_at timestamptz NOT NULL DEFAULT clock_timestamp() CHECK(isfinite(occurred_at))
);
CREATE UNIQUE INDEX gopay_payment_audit_revision ON taxido.gopay_audit(intent_id,revision) WHERE operation_id IS NULL;
CREATE UNIQUE INDEX gopay_operation_audit_revision ON taxido.gopay_audit(operation_id,revision) WHERE operation_id IS NOT NULL;

CREATE FUNCTION taxido.guard_gopay_history() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
 RAISE EXCEPTION 'GoPay financial evidence is immutable' USING ERRCODE='23514';
END $$;
CREATE TRIGGER gopay_observation_immutable BEFORE UPDATE OR DELETE ON taxido.gopay_observation FOR EACH ROW EXECUTE FUNCTION taxido.guard_gopay_history();
CREATE TRIGGER gopay_audit_immutable BEFORE UPDATE OR DELETE ON taxido.gopay_audit FOR EACH ROW EXECUTE FUNCTION taxido.guard_gopay_history();

CREATE FUNCTION taxido.guard_gopay_payment() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
 IF TG_OP='DELETE' THEN RAISE EXCEPTION 'GoPay payments are immutable' USING ERRCODE='23514'; END IF;
 IF TG_OP='INSERT' THEN
  IF NEW.provider_payment_id IS NOT NULL OR NEW.provider_state IS NOT NULL OR NEW.checkout_url IS NOT NULL
    OR NEW.authorized_at IS NOT NULL OR NEW.captured_at IS NOT NULL OR NEW.voided_at IS NOT NULL
    OR NEW.refunded_cents<>0 OR NEW.last_observation_id IS NOT NULL OR NEW.revision<>0 OR NEW.disposition<>'OPEN'
    OR NOT EXISTS(SELECT 1 FROM taxido.payment_intent i WHERE i.id=NEW.intent_id AND i.mode='GOPAY') THEN
   RAISE EXCEPTION 'Invalid initial GoPay payment' USING ERRCODE='23514';
  END IF;
 ELSE
  IF (to_jsonb(NEW)-ARRAY['provider_payment_id','provider_state','disposition','checkout_url','authorized_at','captured_at','voided_at','refunded_cents','last_verified_at','last_observation_id','revision']) IS DISTINCT FROM
     (to_jsonb(OLD)-ARRAY['provider_payment_id','provider_state','disposition','checkout_url','authorized_at','captured_at','voided_at','refunded_cents','last_verified_at','last_observation_id','revision'])
    OR NEW.revision<>OLD.revision+1
    OR OLD.provider_payment_id IS NOT NULL AND NEW.provider_payment_id IS DISTINCT FROM OLD.provider_payment_id
    OR OLD.authorized_at IS NOT NULL AND NEW.authorized_at IS DISTINCT FROM OLD.authorized_at
    OR OLD.captured_at IS NOT NULL AND NEW.captured_at IS DISTINCT FROM OLD.captured_at
    OR OLD.voided_at IS NOT NULL AND NEW.voided_at IS DISTINCT FROM OLD.voided_at
    OR NEW.refunded_cents<OLD.refunded_cents THEN
   RAISE EXCEPTION 'GoPay immutable binding or monotonic fact changed' USING ERRCODE='23514';
  END IF;
  IF (NEW.provider_payment_id IS DISTINCT FROM OLD.provider_payment_id OR NEW.provider_state IS DISTINCT FROM OLD.provider_state
      OR NEW.authorized_at IS DISTINCT FROM OLD.authorized_at OR NEW.captured_at IS DISTINCT FROM OLD.captured_at
      OR NEW.voided_at IS DISTINCT FROM OLD.voided_at OR NEW.refunded_cents IS DISTINCT FROM OLD.refunded_cents)
    AND NOT EXISTS(SELECT 1 FROM taxido.gopay_observation o WHERE o.id=NEW.last_observation_id AND o.intent_id=NEW.intent_id
     AND o.provider_payment_id=NEW.provider_payment_id AND o.provider_state=NEW.provider_state AND o.observed_at=NEW.last_verified_at) THEN
   RAISE EXCEPTION 'GoPay financial facts require a matching observation' USING ERRCODE='23514';
  END IF;
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER gopay_payment_guard BEFORE INSERT OR UPDATE OR DELETE ON taxido.gopay_payment FOR EACH ROW EXECUTE FUNCTION taxido.guard_gopay_payment();

CREATE FUNCTION taxido.guard_gopay_operation() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
DECLARE p taxido.gopay_payment%ROWTYPE;
BEGIN
 IF TG_OP='DELETE' THEN RAISE EXCEPTION 'GoPay operations are durable' USING ERRCODE='23514'; END IF;
 IF TG_OP='INSERT' THEN
  SELECT * INTO p FROM taxido.gopay_payment WHERE intent_id=NEW.intent_id FOR UPDATE;
  IF NEW.state<>'READY' OR NEW.attempts<>0 OR NEW.revision<>0 OR NEW.lease_token IS NOT NULL
    OR NEW.amount_cents>p.amount_cents OR NEW.kind IN ('CREATE','CAPTURE','VOID') AND NEW.amount_cents<>p.amount_cents THEN
   RAISE EXCEPTION 'Invalid initial GoPay operation' USING ERRCODE='23514';
  END IF;
  IF NEW.kind='REFUND' AND (p.captured_at IS NULL OR NEW.amount_cents<>p.amount_cents
      OR EXISTS(SELECT 1 FROM taxido.gopay_operation o WHERE o.intent_id=NEW.intent_id AND o.kind='REFUND' AND o.state<>'FAILED')) THEN
   RAISE EXCEPTION 'Only one explicitly approved full refund is supported' USING ERRCODE='23514';
  END IF;
 ELSE
  IF (to_jsonb(NEW)-ARRAY['state','next_attempt_at','lease_token','lease_until','attempts','revision']) IS DISTINCT FROM
     (to_jsonb(OLD)-ARRAY['state','next_attempt_at','lease_token','lease_until','attempts','revision'])
    OR NEW.revision<>OLD.revision+1
    OR NOT ((OLD.state='READY' AND NEW.state IN ('IN_FLIGHT','FAILED','REVIEW'))
      OR (OLD.state='IN_FLIGHT' AND NEW.state IN ('UNKNOWN','FINISHED','FAILED','REVIEW'))
      OR (OLD.state='UNKNOWN' AND NEW.state IN ('FINISHED','FAILED','REVIEW'))
      OR (NEW.kind='STATUS' AND OLD.state IN ('UNKNOWN','FINISHED','FAILED') AND NEW.state='READY'))
    OR (NEW.state='IN_FLIGHT' AND (NEW.attempts<>OLD.attempts+1 OR NEW.lease_until<=clock_timestamp() OR NEW.lease_until>clock_timestamp()+interval '2 minutes'))
    OR (NEW.state<>'IN_FLIGHT' AND NEW.attempts<>OLD.attempts) THEN
   RAISE EXCEPTION 'Unsafe GoPay operation transition or lease' USING ERRCODE='23514';
  END IF;
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER gopay_operation_guard BEFORE INSERT OR UPDATE OR DELETE ON taxido.gopay_operation FOR EACH ROW EXECUTE FUNCTION taxido.guard_gopay_operation();

CREATE FUNCTION taxido.audit_gopay_change() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,taxido AS $$
BEGIN
 IF TG_TABLE_NAME='gopay_payment' THEN
  INSERT INTO taxido.gopay_audit(intent_id,revision,state,disposition)
   VALUES(NEW.intent_id,NEW.revision,coalesce(NEW.provider_state,'NOT_CREATED'),NEW.disposition);
 ELSE
  INSERT INTO taxido.gopay_audit(intent_id,operation_id,revision,state,actor_account_id)
   VALUES(NEW.intent_id,NEW.id,NEW.revision,NEW.state,NEW.requested_by);
 END IF;
 RETURN NULL;
END $$;
CREATE TRIGGER gopay_payment_audit AFTER INSERT OR UPDATE ON taxido.gopay_payment FOR EACH ROW EXECUTE FUNCTION taxido.audit_gopay_change();
CREATE TRIGGER gopay_operation_audit AFTER INSERT OR UPDATE ON taxido.gopay_operation FOR EACH ROW EXECUTE FUNCTION taxido.audit_gopay_change();

CREATE TABLE taxido.gopay_notification (
 environment varchar(10) NOT NULL,
 merchant_goid bigint NOT NULL,
 provider_payment_id bigint NOT NULL,
 minute_bucket timestamptz NOT NULL CHECK(isfinite(minute_bucket)),
 received_count integer NOT NULL DEFAULT 1 CHECK(received_count BETWEEN 1 AND 100),
 PRIMARY KEY(environment,merchant_goid,provider_payment_id,minute_bucket),
 FOREIGN KEY(environment,merchant_goid,provider_payment_id)
  REFERENCES taxido.gopay_payment(environment,merchant_goid,provider_payment_id) ON DELETE RESTRICT
);
REVOKE ALL ON FUNCTION taxido.guard_gopay_history(),taxido.guard_gopay_payment(),taxido.guard_gopay_operation(),taxido.audit_gopay_change() FROM PUBLIC;
REVOKE ALL ON taxido.gopay_payment,taxido.gopay_operation,taxido.gopay_observation,taxido.gopay_audit,taxido.gopay_notification FROM PUBLIC,taxido_app;
GRANT SELECT ON taxido.gopay_payment,taxido.gopay_operation,taxido.gopay_observation,taxido.gopay_audit,taxido.gopay_notification TO taxido_app;
GRANT INSERT(intent_id,environment,merchant_goid,order_reference,owner_account_id,quote_id,tariff_version_id,amount_cents,currency,quote_expires_at) ON taxido.gopay_payment TO taxido_app;
GRANT UPDATE(provider_payment_id,provider_state,disposition,checkout_url,authorized_at,captured_at,voided_at,refunded_cents,last_verified_at,last_observation_id,revision) ON taxido.gopay_payment TO taxido_app;
GRANT INSERT(id,intent_id,kind,amount_cents,requested_by,key_hash,approval_reference) ON taxido.gopay_operation TO taxido_app;
GRANT UPDATE(state,next_attempt_at,lease_token,lease_until,attempts,revision) ON taxido.gopay_operation TO taxido_app;
GRANT INSERT ON taxido.gopay_observation,taxido.gopay_notification TO taxido_app;
GRANT UPDATE(received_count) ON taxido.gopay_notification TO taxido_app;
