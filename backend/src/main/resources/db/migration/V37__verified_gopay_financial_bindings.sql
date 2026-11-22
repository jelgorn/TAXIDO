-- Real-provider financial states remain distinct from immutable DEMO history.
ALTER TABLE taxido.payment_record DROP CONSTRAINT payment_record_mode_check;
ALTER TABLE taxido.payment_record ALTER COLUMN mode TYPE varchar(5);
ALTER TABLE taxido.payment_record ADD CONSTRAINT payment_record_mode_check CHECK(mode IN ('DEMO','GOPAY'));
DO $$ DECLARE c record; BEGIN
 FOR c IN SELECT conname FROM pg_constraint WHERE conrelid='taxido.payment_record'::regclass AND contype='c' AND pg_get_constraintdef(oid) LIKE '%DEMO_SUCCEEDED%' LOOP
  EXECUTE format('ALTER TABLE taxido.payment_record DROP CONSTRAINT %I',c.conname);
 END LOOP;
END $$;
ALTER TABLE taxido.payment_record ADD CONSTRAINT payment_record_state_check CHECK(status IN ('UNSETTLED','DEMO_AUTHORIZED','DEMO_SUCCEEDED','DEMO_REJECTED','UNKNOWN','AUTHORIZED','CAPTURED','VOIDED','REFUNDED','RECONCILIATION_REQUIRED'));
ALTER TABLE taxido.payment_record ADD CONSTRAINT payment_record_settlement_check CHECK((settled_at IS NOT NULL)=(status IN ('DEMO_SUCCEEDED','CAPTURED','REFUNDED') OR mode='GOPAY' AND status='RECONCILIATION_REQUIRED' AND settled_at IS NOT NULL));
ALTER TABLE taxido.payment_event DROP CONSTRAINT payment_event_status_check;
ALTER TABLE taxido.payment_event ADD CONSTRAINT payment_event_status_check CHECK(status IN ('UNSETTLED','DEMO_AUTHORIZED','DEMO_SUCCEEDED','DEMO_REJECTED','UNKNOWN','AUTHORIZED','CAPTURED','VOIDED','REFUNDED','RECONCILIATION_REQUIRED'));
ALTER TABLE taxido.payment_event DROP CONSTRAINT payment_event_source_check;
ALTER TABLE taxido.payment_event ADD CONSTRAINT payment_event_source_check CHECK(source IN ('DEMO_ADAPTER','INTERNAL_UAT','INTENT_BINDING','GOPAY'));
ALTER TABLE taxido.payment_event DROP CONSTRAINT payment_event_operation_check;
ALTER TABLE taxido.payment_event ADD CONSTRAINT payment_event_operation_check CHECK(operation IN ('CREATE','AUTHORIZE','SETTLE','RECONCILE','CAPTURE','VOID','REFUND'));
CREATE OR REPLACE FUNCTION taxido.guard_payment_change() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
 IF TG_TABLE_NAME='payment_record' THEN
 IF TG_OP<>'DELETE' AND NEW.mode<>'GOPAY' THEN RAISE EXCEPTION 'Historical DEMO financial records are read only' USING ERRCODE='23514'; END IF;
 IF TG_OP<>'DELETE' AND NEW.mode='GOPAY' THEN
  IF TG_OP='INSERT' THEN
   IF NEW.status<>'UNSETTLED' OR NEW.authorized_at IS NOT NULL OR NEW.settled_at IS NOT NULL OR NEW.revision<>0 OR NEW.intent_id IS NULL THEN RAISE EXCEPTION 'Invalid initial GoPay record' USING ERRCODE='23514'; END IF;
  ELSE
   IF (to_jsonb(NEW)-ARRAY['status','authorized_at','settled_at','revision']) IS DISTINCT FROM (to_jsonb(OLD)-ARRAY['status','authorized_at','settled_at','revision'])
    OR NEW.revision<>OLD.revision+1 OR OLD.authorized_at IS NOT NULL AND NEW.authorized_at IS DISTINCT FROM OLD.authorized_at
    OR OLD.settled_at IS NOT NULL AND NEW.settled_at IS DISTINCT FROM OLD.settled_at
    OR NOT ((OLD.status='UNSETTLED' AND NEW.status='AUTHORIZED') OR (OLD.status='AUTHORIZED' AND NEW.status IN ('CAPTURED','VOIDED','RECONCILIATION_REQUIRED'))
     OR (OLD.status='CAPTURED' AND NEW.status IN ('REFUNDED','RECONCILIATION_REQUIRED')) OR (OLD.status='RECONCILIATION_REQUIRED' AND NEW.status IN ('CAPTURED','VOIDED','REFUNDED'))) THEN
    RAISE EXCEPTION 'Invalid GoPay record transition' USING ERRCODE='23514';
   END IF;
  END IF;
  RETURN NEW;
 END IF;
 END IF;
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
CREATE OR REPLACE FUNCTION taxido.check_payment_receipt() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
DECLARE p taxido.payment_record%ROWTYPE;
BEGIN
 IF TG_TABLE_NAME='payment_record' THEN SELECT * INTO p FROM taxido.payment_record WHERE id=NEW.id;
 ELSE SELECT * INTO p FROM taxido.payment_record WHERE id=NEW.payment_id; END IF;
 IF p.mode='GOPAY' THEN
  IF NOT EXISTS(SELECT 1 FROM taxido.payment_event e WHERE e.payment_id=p.id AND e.revision=0 AND e.operation='CREATE' AND e.status='UNSETTLED' AND e.source='GOPAY')
   OR NOT EXISTS(SELECT 1 FROM taxido.payment_event e WHERE e.payment_id=p.id AND e.revision=p.revision AND e.status=p.status AND e.source='GOPAY')
   OR (SELECT count(*) FROM taxido.payment_event e WHERE e.payment_id=p.id)<>p.revision+1
   OR NOT EXISTS(SELECT 1 FROM taxido.gopay_payment g WHERE g.intent_id=p.intent_id AND g.authorized_at IS NOT NULL AND g.amount_cents=(p.amount*100)::bigint)
   OR p.authorized_at IS NULL
   OR NOT EXISTS(SELECT 1 FROM taxido.payment_event e WHERE e.payment_id=p.id AND e.status='AUTHORIZED' AND e.occurred_at=p.authorized_at)
   OR p.settled_at IS NOT NULL AND (NOT EXISTS(SELECT 1 FROM taxido.gopay_payment g WHERE g.intent_id=p.intent_id AND g.captured_at IS NOT NULL)
     OR NOT EXISTS(SELECT 1 FROM taxido.booking b WHERE b.id=p.booking_id AND b.status='COMPLETED' AND b.completed_at<=p.settled_at))
   OR p.status='VOIDED' AND NOT EXISTS(SELECT 1 FROM taxido.gopay_payment g WHERE g.intent_id=p.intent_id AND g.voided_at IS NOT NULL AND g.captured_at IS NULL)
   OR p.status='REFUNDED' AND NOT EXISTS(SELECT 1 FROM taxido.gopay_payment g WHERE g.intent_id=p.intent_id AND g.refunded_cents=g.amount_cents AND g.provider_state='REFUNDED') THEN
   RAISE EXCEPTION 'Verified GoPay financial receipt required' USING ERRCODE='23514';
  END IF;
  RETURN NULL;
 END IF;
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
CREATE OR REPLACE FUNCTION taxido.check_authorized_intent_binding() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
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
 IF i.mode='GOPAY' THEN
  IF i.status<>'BOOKING_CREATED' OR i.authorized_at IS NULL OR b.id IS NULL OR b.payment_method<>'CARD'
   OR b.payment_intent_id IS DISTINCT FROM i.id OR b.owner_account_id<>i.owner_account_id OR b.quote_id<>i.quote_id
   OR b.gross_total<>i.amount OR b.currency<>i.currency OR b.tariff_version_id<>i.tariff_version_id
   OR b.created_at<i.authorized_at OR b.created_at>=i.expires_at
   OR NOT EXISTS(SELECT 1 FROM taxido.gopay_payment g JOIN taxido.gopay_observation o ON o.intent_id=g.intent_id
     JOIN taxido.gopay_operation op ON op.id=o.operation_id WHERE g.intent_id=i.id AND g.authorized_at=i.authorized_at
     AND o.provider_state='AUTHORIZED' AND op.kind='STATUS')
   OR NOT EXISTS(SELECT 1 FROM taxido.payment_record p WHERE p.booking_id=b.id AND p.intent_id=i.id AND p.mode='GOPAY' AND p.authorized_at IS NOT NULL)
   OR NOT EXISTS(SELECT 1 FROM taxido.payment_event e JOIN taxido.payment_record p ON p.id=e.payment_id WHERE p.intent_id=i.id AND e.operation='AUTHORIZE' AND e.status='AUTHORIZED' AND e.source='GOPAY') THEN
   RAISE EXCEPTION 'Verified GoPay intent/Booking binding mismatch' USING ERRCODE='23514';
  END IF;
  RETURN NULL;
 END IF;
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

CREATE FUNCTION taxido.guard_gopay_observation() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
 IF NOT EXISTS(SELECT 1 FROM taxido.gopay_operation op WHERE op.id=NEW.operation_id AND op.intent_id=NEW.intent_id AND op.state='IN_FLIGHT' AND op.lease_token=NEW.lease_token AND op.lease_until>clock_timestamp()) THEN
  RAISE EXCEPTION 'GoPay observation requires a current fenced lease' USING ERRCODE='23514';
 END IF;
 IF EXISTS(SELECT 1 FROM taxido.gopay_payment g WHERE g.intent_id=NEW.intent_id AND g.provider_payment_id IS NOT NULL AND g.provider_payment_id<>NEW.provider_payment_id) THEN
  RAISE EXCEPTION 'GoPay payment identity changed' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER gopay_observation_lease BEFORE INSERT ON taxido.gopay_observation FOR EACH ROW EXECUTE FUNCTION taxido.guard_gopay_observation();
REVOKE ALL ON FUNCTION taxido.guard_gopay_observation() FROM PUBLIC;
GRANT INSERT(id,booking_id,method,mode,quote_id,tariff_version_id,amount,currency,status,created_at,intent_id) ON taxido.payment_record TO taxido_app;
GRANT UPDATE(status,authorized_at,settled_at,revision) ON taxido.payment_record TO taxido_app;
GRANT INSERT ON taxido.payment_event TO taxido_app;

CREATE FUNCTION taxido.guard_gopay_financial_event() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
 IF NEW.source<>'GOPAY' OR NOT EXISTS(SELECT 1 FROM taxido.payment_record p JOIN taxido.payment_intent i ON i.id=p.intent_id WHERE p.id=NEW.payment_id AND p.mode='GOPAY' AND NEW.actor_account_id=i.owner_account_id) THEN
  RAISE EXCEPTION 'New financial events require owned GoPay evidence' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER payment_event_gopay_only BEFORE INSERT ON taxido.payment_event FOR EACH ROW EXECUTE FUNCTION taxido.guard_gopay_financial_event();
CREATE FUNCTION taxido.guard_gopay_financial_facts() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
 IF NEW.authorized_at IS DISTINCT FROM OLD.authorized_at AND NOT EXISTS(SELECT 1 FROM taxido.gopay_observation o JOIN taxido.gopay_operation op ON op.id=o.operation_id WHERE o.id=NEW.last_observation_id AND op.kind='STATUS' AND o.provider_state='AUTHORIZED' AND o.observed_at=NEW.authorized_at) THEN
  RAISE EXCEPTION 'Authorization requires a verified status observation' USING ERRCODE='23514';
 END IF;
 IF NEW.captured_at IS DISTINCT FROM OLD.captured_at AND (NEW.provider_state<>'PAID' OR NOT EXISTS(SELECT 1 FROM taxido.gopay_operation op JOIN taxido.payment_intent i ON i.id=op.intent_id JOIN taxido.booking b ON b.id=i.booking_id WHERE op.intent_id=NEW.intent_id AND op.kind='CAPTURE' AND op.state IN ('IN_FLIGHT','UNKNOWN','FINISHED') AND b.status='COMPLETED')) THEN
  RAISE EXCEPTION 'Capture requires provider PAID and completed Booking' USING ERRCODE='23514';
 END IF;
 IF NEW.voided_at IS DISTINCT FROM OLD.voided_at AND (NEW.provider_state<>'CANCELED' OR NEW.captured_at IS NOT NULL OR NOT EXISTS(SELECT 1 FROM taxido.gopay_operation op WHERE op.intent_id=NEW.intent_id AND op.kind='VOID' AND op.state IN ('IN_FLIGHT','UNKNOWN','FINISHED'))) THEN
  RAISE EXCEPTION 'Void requires verified cancellation of the original hold' USING ERRCODE='23514';
 END IF;
 IF NEW.refunded_cents IS DISTINCT FROM OLD.refunded_cents AND (NEW.refunded_cents<>NEW.amount_cents OR NEW.provider_state<>'REFUNDED' OR NOT EXISTS(SELECT 1 FROM taxido.gopay_operation op WHERE op.intent_id=NEW.intent_id AND op.kind='REFUND' AND op.state IN ('IN_FLIGHT','UNKNOWN','FINISHED'))) THEN
  RAISE EXCEPTION 'Refund requires an approved full refund and verified provider state' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER gopay_financial_facts BEFORE UPDATE ON taxido.gopay_payment FOR EACH ROW EXECUTE FUNCTION taxido.guard_gopay_financial_facts();
REVOKE ALL ON FUNCTION taxido.guard_gopay_financial_event(),taxido.guard_gopay_financial_facts() FROM PUBLIC;
