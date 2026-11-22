ALTER TABLE taxido.pricing_quote ADD CONSTRAINT pricing_quote_intent_binding_key
 UNIQUE(id,owner_account_id,tariff_version_id,gross_total,currency,expires_at);
CREATE TABLE taxido.payment_intent (
 id uuid PRIMARY KEY,
 owner_account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
 quote_id uuid NOT NULL UNIQUE,
 tariff_version_id uuid NOT NULL,
 method varchar(4) NOT NULL DEFAULT 'CARD' CHECK(method='CARD'),
 mode varchar(4) NOT NULL DEFAULT 'DEMO' CHECK(mode='DEMO'),
 amount numeric(18,2) NOT NULL CHECK(amount>0),
 currency varchar(3) NOT NULL CHECK(currency='EUR'),
 status varchar(24) NOT NULL CHECK(status IN ('PENDING_AUTHORIZATION','AUTHORIZED','REJECTED','UNKNOWN','EXPIRED','BOOKING_CREATED')),
 created_at timestamptz NOT NULL CHECK(isfinite(created_at)),
 expires_at timestamptz NOT NULL CHECK(isfinite(expires_at) AND expires_at>created_at),
 authorized_at timestamptz,
 booking_id uuid UNIQUE REFERENCES taxido.booking(id) ON DELETE RESTRICT,
 key_hash bytea NOT NULL CHECK(octet_length(key_hash)=32),
 adapter_reference uuid NOT NULL UNIQUE,
 revision integer NOT NULL DEFAULT 0 CHECK(revision>=0),
 claim_id uuid,
 claim_until timestamptz,
 UNIQUE(owner_account_id,key_hash),
 FOREIGN KEY(quote_id,owner_account_id,tariff_version_id,amount,currency,expires_at)
  REFERENCES taxido.pricing_quote(id,owner_account_id,tariff_version_id,gross_total,currency,expires_at) ON DELETE RESTRICT,
 CHECK(authorized_at IS NULL OR (isfinite(authorized_at) AND authorized_at>=created_at)),
 CHECK(status NOT IN ('AUTHORIZED','BOOKING_CREATED') OR authorized_at IS NOT NULL),
 CHECK(status<>'AUTHORIZED' OR authorized_at<expires_at),
 CHECK((status='BOOKING_CREATED')=(booking_id IS NOT NULL)),
 CHECK((claim_id IS NULL)=(claim_until IS NULL)),
 CHECK(claim_until IS NULL OR status='UNKNOWN' AND isfinite(claim_until) AND claim_until>created_at)
);
CREATE INDEX payment_intent_backlog_idx ON taxido.payment_intent(status,expires_at,id);
CREATE INDEX payment_intent_owner_created_idx ON taxido.payment_intent(owner_account_id,created_at,id);
CREATE TABLE taxido.payment_intent_event (
 id uuid PRIMARY KEY,
 intent_id uuid NOT NULL REFERENCES taxido.payment_intent(id) ON DELETE RESTRICT,
 revision integer NOT NULL CHECK(revision>=0),
 operation varchar(24) NOT NULL CHECK(operation IN ('CREATE','AUTHORIZE_STARTED','AUTHORIZE_RESULT','RECONCILE_STARTED','RECONCILE_RESULT','EXPIRE','BOOKING_CREATED')),
 status varchar(24) NOT NULL CHECK(status IN ('PENDING_AUTHORIZATION','AUTHORIZED','REJECTED','UNKNOWN','EXPIRED','BOOKING_CREATED')),
 outcome varchar(8) CHECK(outcome IN ('SUCCESS','REJECTED','UNKNOWN')),
 actor_account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
 occurred_at timestamptz NOT NULL CHECK(isfinite(occurred_at)),
 key_hash bytea NOT NULL CHECK(octet_length(key_hash)=32),
 adapter_reference uuid NOT NULL,
 CHECK((operation='CREATE')=(revision=0)),
 CHECK((operation IN ('AUTHORIZE_RESULT','RECONCILE_RESULT'))=(outcome IS NOT NULL)),
 CHECK(operation<>'CREATE' OR status='PENDING_AUTHORIZATION'),
 CHECK(operation NOT IN ('AUTHORIZE_STARTED','RECONCILE_STARTED') OR status='UNKNOWN'),
 CHECK(operation<>'BOOKING_CREATED' OR status='BOOKING_CREATED'),
 CHECK(operation<>'EXPIRE' OR status='EXPIRED'),
 CHECK(outcome IS NULL OR (outcome='SUCCESS' AND status IN ('AUTHORIZED','EXPIRED')) OR (outcome='REJECTED' AND status='REJECTED') OR (outcome='UNKNOWN' AND status='UNKNOWN')),
 UNIQUE(intent_id,revision),UNIQUE(intent_id,operation,key_hash)
);
CREATE INDEX payment_intent_reconcile_rate_idx ON taxido.payment_intent_event(actor_account_id,occurred_at) WHERE operation='RECONCILE_STARTED';
CREATE UNIQUE INDEX payment_intent_one_authorization_idx ON taxido.payment_intent_event(intent_id) WHERE operation='AUTHORIZE_STARTED';
CREATE UNIQUE INDEX payment_intent_one_booking_idx ON taxido.payment_intent_event(intent_id) WHERE operation='BOOKING_CREATED';
ALTER TABLE taxido.booking ADD COLUMN payment_intent_id uuid UNIQUE REFERENCES taxido.payment_intent(id) ON DELETE RESTRICT;
ALTER TABLE taxido.payment_record ADD COLUMN intent_id uuid UNIQUE REFERENCES taxido.payment_intent(id) ON DELETE RESTRICT;
-- An immutable registry distinguishes actual pre-V29 CARD history without rewriting Booking rows.
CREATE TABLE taxido.legacy_card_booking (
 booking_id uuid PRIMARY KEY REFERENCES taxido.booking(id) ON DELETE RESTRICT
);
INSERT INTO taxido.legacy_card_booking SELECT id FROM taxido.booking WHERE payment_method='CARD';
REVOKE ALL ON taxido.legacy_card_booking FROM taxido_app;
GRANT SELECT ON taxido.legacy_card_booking TO taxido_app;
ALTER TABLE taxido.payment_event DROP CONSTRAINT payment_event_source_check;
ALTER TABLE taxido.payment_event ADD CONSTRAINT payment_event_source_check CHECK(source IN ('DEMO_ADAPTER','INTERNAL_UAT','INTENT_BINDING'));

CREATE FUNCTION taxido.guard_payment_intent() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
 IF TG_OP='DELETE' OR TG_TABLE_NAME='payment_intent_event' THEN
  RAISE EXCEPTION 'Intent history is immutable outside approved retention' USING ERRCODE='23514';
 END IF;
 IF TG_OP='INSERT' THEN
  IF NEW.status<>'PENDING_AUTHORIZATION' OR NEW.revision<>0 OR NEW.authorized_at IS NOT NULL OR NEW.booking_id IS NOT NULL OR NEW.claim_id IS NOT NULL THEN
   RAISE EXCEPTION 'Invalid initial intent' USING ERRCODE='23514';
  END IF;
 ELSE
  IF (to_jsonb(NEW)-ARRAY['status','authorized_at','booking_id','revision','claim_id','claim_until']) IS DISTINCT FROM
     (to_jsonb(OLD)-ARRAY['status','authorized_at','booking_id','revision','claim_id','claim_until'])
   OR NEW.revision<>OLD.revision+1 OR OLD.status IN ('REJECTED','EXPIRED','BOOKING_CREATED')
   OR (OLD.authorized_at IS NOT NULL AND NEW.authorized_at IS DISTINCT FROM OLD.authorized_at)
   OR NOT ((OLD.status='PENDING_AUTHORIZATION' AND NEW.status IN ('UNKNOWN','EXPIRED'))
     OR (OLD.status='UNKNOWN' AND NEW.status IN ('UNKNOWN','AUTHORIZED','REJECTED','EXPIRED'))
     OR (OLD.status='AUTHORIZED' AND NEW.status IN ('BOOKING_CREATED','EXPIRED'))) THEN
   RAISE EXCEPTION 'Invalid intent transition' USING ERRCODE='23514';
  END IF;
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER payment_intent_guard BEFORE INSERT OR UPDATE OR DELETE ON taxido.payment_intent FOR EACH ROW EXECUTE FUNCTION taxido.guard_payment_intent();
CREATE TRIGGER payment_intent_event_guard BEFORE UPDATE OR DELETE ON taxido.payment_intent_event FOR EACH ROW EXECUTE FUNCTION taxido.guard_payment_intent();
CREATE FUNCTION taxido.check_payment_intent_receipt() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
DECLARE i taxido.payment_intent%ROWTYPE;
BEGIN
 IF TG_TABLE_NAME='payment_intent' THEN SELECT * INTO i FROM taxido.payment_intent WHERE id=NEW.id;
 ELSE SELECT * INTO i FROM taxido.payment_intent WHERE id=NEW.intent_id; END IF;
 IF i.created_at<(SELECT q.created_at FROM taxido.pricing_quote q WHERE q.id=i.quote_id)
  OR NOT EXISTS(SELECT 1 FROM taxido.payment_intent_event e WHERE e.intent_id=i.id AND e.revision=0 AND e.operation='CREATE' AND e.status='PENDING_AUTHORIZATION')
  OR NOT EXISTS(SELECT 1 FROM taxido.payment_intent_event e WHERE e.intent_id=i.id AND e.revision=i.revision AND e.status=i.status)
  OR (SELECT count(*) FROM taxido.payment_intent_event e WHERE e.intent_id=i.id)<>i.revision+1
  OR (SELECT max(revision) FROM taxido.payment_intent_event e WHERE e.intent_id=i.id)<>i.revision
  OR EXISTS(SELECT 1 FROM taxido.payment_intent_event e WHERE e.intent_id=i.id AND (e.adapter_reference<>i.adapter_reference OR e.actor_account_id<>i.owner_account_id OR e.occurred_at<i.created_at))
  OR ((i.authorized_at IS NOT NULL) IS DISTINCT FROM EXISTS(SELECT 1 FROM taxido.payment_intent_event e WHERE e.intent_id=i.id AND e.outcome='SUCCESS'))
  OR EXISTS(SELECT 1 FROM taxido.payment_intent_event e JOIN taxido.payment_intent_event previous ON previous.intent_id=e.intent_id AND previous.revision=e.revision-1 WHERE e.intent_id=i.id AND e.occurred_at<previous.occurred_at)
  OR (i.authorized_at IS NOT NULL AND NOT EXISTS(SELECT 1 FROM taxido.payment_intent_event e WHERE e.intent_id=i.id AND e.operation='AUTHORIZE_STARTED'))
  OR (i.status NOT IN ('PENDING_AUTHORIZATION','EXPIRED') AND NOT EXISTS(SELECT 1 FROM taxido.payment_intent_event e WHERE e.intent_id=i.id AND e.operation='AUTHORIZE_STARTED'))
  OR (i.authorized_at IS NOT NULL AND NOT EXISTS(SELECT 1 FROM taxido.payment_intent_event e WHERE e.intent_id=i.id AND e.outcome='SUCCESS' AND e.occurred_at=i.authorized_at AND e.operation IN ('AUTHORIZE_RESULT','RECONCILE_RESULT'))) THEN
  RAISE EXCEPTION 'Intent receipt integrity failure' USING ERRCODE='23514';
 END IF;
 RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER payment_intent_receipt AFTER INSERT OR UPDATE ON taxido.payment_intent DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.check_payment_intent_receipt();
CREATE CONSTRAINT TRIGGER payment_intent_event_receipt AFTER INSERT ON taxido.payment_intent_event DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.check_payment_intent_receipt();

CREATE FUNCTION taxido.check_authorized_intent_binding() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
DECLARE i taxido.payment_intent%ROWTYPE; b taxido.booking%ROWTYPE; intent_uuid uuid;
BEGIN
 IF TG_TABLE_NAME='booking' THEN
  IF NEW.payment_method<>'CARD' THEN
   IF NEW.payment_intent_id IS NOT NULL THEN RAISE EXCEPTION 'CASH cannot bind a card intent' USING ERRCODE='23514'; END IF;
   RETURN NULL;
  END IF;
  IF NEW.payment_intent_id IS NULL THEN
   IF NOT EXISTS(SELECT 1 FROM taxido.legacy_card_booking WHERE booking_id=NEW.id) THEN RAISE EXCEPTION 'New CARD requires an authorized intent' USING ERRCODE='23514'; END IF;
   RETURN NULL;
  END IF;
  intent_uuid:=NEW.payment_intent_id;
 ELSIF TG_TABLE_NAME='payment_record' THEN
  IF NEW.intent_id IS NULL THEN RETURN NULL; END IF;
  intent_uuid:=NEW.intent_id;
 ELSE
  IF NEW.booking_id IS NULL THEN RETURN NULL; END IF;
  intent_uuid:=NEW.id;
 END IF;
 SELECT * INTO i FROM taxido.payment_intent WHERE id=intent_uuid;
 SELECT * INTO b FROM taxido.booking WHERE id=i.booking_id;
 IF i.status<>'BOOKING_CREATED' OR i.authorized_at IS NULL OR b.id IS NULL OR b.payment_method<>'CARD'
  OR b.payment_intent_id IS DISTINCT FROM i.id OR b.owner_account_id<>i.owner_account_id OR b.quote_id<>i.quote_id
  OR b.gross_total<>i.amount OR b.currency<>i.currency OR b.tariff_version_id<>i.tariff_version_id
  OR b.created_at<i.authorized_at OR b.created_at>=i.expires_at
  OR NOT EXISTS(SELECT 1 FROM taxido.payment_record p WHERE p.booking_id=b.id AND p.intent_id=i.id AND p.authorized_at IS NOT NULL)
  OR NOT EXISTS(SELECT 1 FROM taxido.payment_event e JOIN taxido.payment_record p ON p.id=e.payment_id WHERE p.intent_id=i.id AND e.operation='AUTHORIZE' AND e.source='INTENT_BINDING' AND e.adapter_reference=i.adapter_reference AND e.status='DEMO_AUTHORIZED') THEN
  RAISE EXCEPTION 'Authorized intent/Booking/payment binding mismatch' USING ERRCODE='23514';
 END IF;
 RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER booking_authorized_intent AFTER INSERT OR UPDATE ON taxido.booking DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.check_authorized_intent_binding();
CREATE CONSTRAINT TRIGGER payment_authorized_intent AFTER INSERT OR UPDATE ON taxido.payment_record DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.check_authorized_intent_binding();
CREATE CONSTRAINT TRIGGER intent_booking_binding AFTER INSERT OR UPDATE ON taxido.payment_intent DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.check_authorized_intent_binding();
REVOKE ALL ON FUNCTION taxido.guard_payment_intent(),taxido.check_payment_intent_receipt(),taxido.check_authorized_intent_binding() FROM PUBLIC;
GRANT SELECT ON taxido.payment_intent,taxido.payment_intent_event TO taxido_app;
GRANT INSERT(id,owner_account_id,quote_id,tariff_version_id,method,mode,amount,currency,status,created_at,expires_at,key_hash,adapter_reference) ON taxido.payment_intent TO taxido_app;
GRANT UPDATE(status,authorized_at,booking_id,revision,claim_id,claim_until) ON taxido.payment_intent TO taxido_app;
GRANT INSERT ON taxido.payment_intent_event TO taxido_app;
GRANT INSERT(payment_intent_id) ON taxido.booking TO taxido_app;
GRANT INSERT(intent_id) ON taxido.payment_record TO taxido_app;
