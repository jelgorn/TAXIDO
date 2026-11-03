-- Preserve all historical CASH snapshots; CARD gains its own immutable payment binding.
ALTER TABLE taxido.booking DROP CONSTRAINT booking_payment_method_check;
ALTER TABLE taxido.booking ADD CONSTRAINT booking_payment_method_check CHECK(payment_method IN ('CASH','CARD'));
ALTER TABLE taxido.booking ADD CONSTRAINT booking_payment_snapshot_key UNIQUE(id,payment_method,quote_id,tariff_version_id,gross_total,currency);
DO $$ DECLARE c record;
BEGIN
 FOR c IN SELECT conname FROM pg_constraint WHERE conrelid='taxido.booking_creation_idempotency'::regclass
   AND contype='c' AND pg_get_constraintdef(oid) LIKE '%paymentMethod%' LOOP
  EXECUTE format('ALTER TABLE taxido.booking_creation_idempotency DROP CONSTRAINT %I',c.conname);
 END LOOP;
END $$;
ALTER TABLE taxido.booking_creation_idempotency ADD CONSTRAINT booking_receipt_payment_method_check
 CHECK(response_snapshot->>'paymentMethod' IN ('CASH','CARD'));

CREATE TABLE taxido.payment_record (
 id uuid PRIMARY KEY,
 booking_id uuid NOT NULL UNIQUE,
 method varchar(4) NOT NULL CHECK(method IN ('CASH','CARD')),
 mode varchar(4) NOT NULL CHECK(mode='DEMO'),
 quote_id uuid NOT NULL,
 tariff_version_id uuid NOT NULL,
 amount numeric(18,2) NOT NULL CHECK(amount>0),
 currency varchar(3) NOT NULL CHECK(currency='EUR'),
 status varchar(24) NOT NULL CHECK(status IN ('UNSETTLED','DEMO_AUTHORIZED','DEMO_SUCCEEDED','DEMO_REJECTED','UNKNOWN')),
 created_at timestamptz NOT NULL CHECK(isfinite(created_at)),
 authorized_at timestamptz,
 settled_at timestamptz,
 revision integer NOT NULL DEFAULT 0 CHECK(revision>=0),
 FOREIGN KEY(booking_id,method,quote_id,tariff_version_id,amount,currency)
  REFERENCES taxido.booking(id,payment_method,quote_id,tariff_version_id,gross_total,currency) ON DELETE RESTRICT,
 CHECK(authorized_at IS NULL OR (method='CARD' AND isfinite(authorized_at) AND authorized_at>=created_at)),
 CHECK(settled_at IS NULL OR (isfinite(settled_at) AND settled_at>=created_at)),
 CHECK((status='DEMO_SUCCEEDED')=(settled_at IS NOT NULL)),
 CHECK(status<>'DEMO_AUTHORIZED' OR authorized_at IS NOT NULL),
 CHECK(method<>'CARD' OR settled_at IS NULL OR authorized_at<=settled_at AND authorized_at IS NOT NULL)
);
CREATE TABLE taxido.payment_event (
 id uuid PRIMARY KEY,
 payment_id uuid NOT NULL REFERENCES taxido.payment_record(id) ON DELETE RESTRICT,
 revision integer NOT NULL CHECK(revision>=0),
 operation varchar(16) NOT NULL CHECK(operation IN ('CREATE','AUTHORIZE','SETTLE','RECONCILE')),
 status varchar(24) NOT NULL CHECK(status IN ('UNSETTLED','DEMO_AUTHORIZED','DEMO_SUCCEEDED','DEMO_REJECTED','UNKNOWN')),
 actor_account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
 source varchar(24) NOT NULL CHECK(source IN ('DEMO_ADAPTER','INTERNAL_UAT')),
 key_hash bytea NOT NULL CHECK(octet_length(key_hash)=32),
 occurred_at timestamptz NOT NULL CHECK(isfinite(occurred_at)),
 adapter_reference uuid NOT NULL,
 UNIQUE(payment_id,revision),
 UNIQUE(actor_account_id,key_hash)
);
CREATE INDEX payment_event_lookup_idx ON taxido.payment_event(payment_id,occurred_at,id);
CREATE FUNCTION taxido.guard_payment_change() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
 IF TG_OP='INSERT' THEN
  IF NEW.status<>'UNSETTLED' OR NEW.authorized_at IS NOT NULL OR NEW.settled_at IS NOT NULL OR NEW.revision<>0
    OR NOT EXISTS(SELECT 1 FROM taxido.booking b WHERE b.id=NEW.booking_id AND b.created_at<=NEW.created_at) THEN RAISE EXCEPTION 'Payment must start unsettled after its booking' USING ERRCODE='23514'; END IF;
  RETURN NEW;
 END IF;
 IF TG_OP='DELETE' OR TG_TABLE_NAME='payment_event' THEN
  RAISE EXCEPTION 'Payment history is immutable' USING ERRCODE='23514';
 END IF;
 IF (to_jsonb(NEW)-ARRAY['status','authorized_at','settled_at','revision']) IS DISTINCT FROM
    (to_jsonb(OLD)-ARRAY['status','authorized_at','settled_at','revision'])
  OR OLD.settled_at IS NOT NULL OR NEW.revision<>OLD.revision+1
  OR NEW.status='UNSETTLED'
  OR (OLD.authorized_at IS NULL AND NEW.authorized_at IS NOT NULL AND NEW.status<>'DEMO_AUTHORIZED')
  OR (OLD.authorized_at IS NOT NULL AND NEW.status='DEMO_AUTHORIZED')
  OR (NEW.settled_at IS NOT NULL AND NEW.method='CARD' AND OLD.authorized_at IS NULL)
  OR (OLD.authorized_at IS NOT NULL AND NEW.authorized_at IS DISTINCT FROM OLD.authorized_at)
  OR (NEW.settled_at IS NOT NULL AND NOT EXISTS(SELECT 1 FROM taxido.booking b WHERE b.id=NEW.booking_id AND b.status='COMPLETED' AND b.completed_at IS NOT NULL AND b.completed_at<=NEW.settled_at))
  OR (NEW.authorized_at IS DISTINCT FROM OLD.authorized_at AND NOT EXISTS(SELECT 1 FROM taxido.booking b WHERE b.id=NEW.booking_id AND b.status='SEARCHING')) THEN
  RAISE EXCEPTION 'Invalid payment transition' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER payment_record_guard BEFORE INSERT OR UPDATE OR DELETE ON taxido.payment_record FOR EACH ROW EXECUTE FUNCTION taxido.guard_payment_change();
CREATE TRIGGER payment_event_immutable BEFORE UPDATE OR DELETE ON taxido.payment_event FOR EACH ROW EXECUTE FUNCTION taxido.guard_payment_change();

CREATE FUNCTION taxido.check_payment_receipt() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
DECLARE p taxido.payment_record%ROWTYPE;
BEGIN
 IF TG_TABLE_NAME='payment_record' THEN SELECT * INTO p FROM taxido.payment_record WHERE id=NEW.id;
 ELSE SELECT * INTO p FROM taxido.payment_record WHERE id=NEW.payment_id; END IF;
 IF NOT EXISTS(SELECT 1 FROM taxido.payment_event e WHERE e.payment_id=p.id AND e.revision=0 AND e.operation='CREATE' AND e.status='UNSETTLED')
  OR (SELECT max(e.revision) FROM taxido.payment_event e WHERE e.payment_id=p.id)<>p.revision
  OR NOT EXISTS(SELECT 1 FROM taxido.payment_event e WHERE e.payment_id=p.id AND e.revision=p.revision AND e.status=p.status)
  OR (SELECT count(*) FROM taxido.payment_event e WHERE e.payment_id=p.id)<>p.revision+1 THEN
  RAISE EXCEPTION 'Payment requires immutable contiguous receipts' USING ERRCODE='23514';
 END IF;
 IF (p.authorized_at IS NOT NULL AND NOT EXISTS(SELECT 1 FROM taxido.payment_event e WHERE e.payment_id=p.id AND e.status='DEMO_AUTHORIZED' AND e.occurred_at=p.authorized_at))
   OR EXISTS(SELECT 1 FROM taxido.payment_event e WHERE e.payment_id=p.id AND e.occurred_at<p.created_at) THEN
  RAISE EXCEPTION 'Payment timestamps require matching receipts' USING ERRCODE='23514';
 END IF;
 IF EXISTS(SELECT 1 FROM taxido.payment_event e LEFT JOIN taxido.payment_event previous
    ON previous.payment_id=e.payment_id AND previous.revision=e.revision-1
    WHERE e.payment_id=p.id AND (
      (e.revision>0 AND (e.operation='CREATE' OR previous.status='DEMO_SUCCEEDED'
        OR (previous.status='UNKNOWN' AND (e.operation<>'RECONCILE' OR e.adapter_reference IS DISTINCT FROM previous.adapter_reference))
        OR (previous.status<>'UNKNOWN' AND e.operation='RECONCILE')))
      OR (e.status='DEMO_AUTHORIZED' AND (p.method<>'CARD' OR e.operation NOT IN ('AUTHORIZE','RECONCILE') OR e.occurred_at IS DISTINCT FROM p.authorized_at))
      OR (e.status='DEMO_SUCCEEDED' AND (e.operation NOT IN ('SETTLE','RECONCILE') OR e.occurred_at IS DISTINCT FROM p.settled_at)))) THEN
  RAISE EXCEPTION 'Invalid payment event sequence' USING ERRCODE='23514';
 END IF;
 RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER payment_record_receipt AFTER INSERT OR UPDATE ON taxido.payment_record DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.check_payment_receipt();
CREATE CONSTRAINT TRIGGER payment_event_receipt AFTER INSERT ON taxido.payment_event DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.check_payment_receipt();

CREATE FUNCTION taxido.check_card_booking_payment() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
DECLARE b taxido.booking%ROWTYPE;
BEGIN
 IF TG_TABLE_NAME='booking' THEN SELECT * INTO b FROM taxido.booking WHERE id=NEW.id;
 ELSE
  SELECT * INTO b FROM taxido.booking WHERE id=NEW.booking_id;
  IF NEW.response_snapshot->>'paymentMethod' IS DISTINCT FROM b.payment_method THEN
   RAISE EXCEPTION 'Booking receipt method mismatch' USING ERRCODE='23514';
  END IF;
 END IF;
 IF b.payment_method='CARD' AND NOT EXISTS(SELECT 1 FROM taxido.payment_record p WHERE p.booking_id=b.id AND p.method='CARD'
  AND (b.status NOT IN ('ASSIGNED','ARRIVED','IN_PROGRESS','COMPLETED','ABORTED') OR p.authorized_at IS NOT NULL)) THEN
  RAISE EXCEPTION 'CARD requires a bound demo payment; dispatch requires authorization' USING ERRCODE='23514';
 END IF;
 RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER card_booking_payment AFTER INSERT OR UPDATE ON taxido.booking DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.check_card_booking_payment();
CREATE CONSTRAINT TRIGGER booking_receipt_method AFTER INSERT ON taxido.booking_creation_idempotency DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.check_card_booking_payment();
REVOKE ALL ON FUNCTION taxido.guard_payment_change(),taxido.check_payment_receipt(),taxido.check_card_booking_payment() FROM PUBLIC;
GRANT SELECT,INSERT ON taxido.payment_record,taxido.payment_event TO taxido_app;
GRANT UPDATE(status,authorized_at,settled_at,revision) ON taxido.payment_record TO taxido_app;
