-- Callback/recovery cannot bind a Booking from an authorization that is now definitively canceled.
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
  IF TG_TABLE_NAME='booking' AND TG_OP='INSERT' AND NOT EXISTS(SELECT 1 FROM taxido.gopay_payment g JOIN taxido.gopay_observation o ON o.id=g.last_observation_id JOIN taxido.gopay_operation op ON op.id=o.operation_id WHERE g.intent_id=i.id AND g.provider_state='AUTHORIZED' AND g.disposition='OPEN' AND g.captured_at IS NULL AND g.voided_at IS NULL AND o.provider_state='AUTHORIZED' AND op.kind='STATUS') THEN
   RAISE EXCEPTION 'New Booking requires current verified authorization' USING ERRCODE='23514';
  END IF;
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
ALTER TABLE taxido.payment_intent ADD CONSTRAINT payment_intent_owned_identity UNIQUE(id,owner_account_id);
CREATE TABLE taxido.gopay_reconcile_request (
 owner_account_id uuid NOT NULL,
 intent_id uuid NOT NULL,
 key_hash bytea NOT NULL CHECK(octet_length(key_hash)=32),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp() CHECK(isfinite(created_at)),
 PRIMARY KEY(owner_account_id,key_hash),
 FOREIGN KEY(intent_id,owner_account_id) REFERENCES taxido.payment_intent(id,owner_account_id) ON DELETE RESTRICT
);
CREATE INDEX gopay_request_admission ON taxido.gopay_reconcile_request(owner_account_id,created_at);
CREATE TRIGGER gopay_reconcile_request_immutable BEFORE UPDATE OR DELETE ON taxido.gopay_reconcile_request FOR EACH ROW EXECUTE FUNCTION taxido.guard_gopay_history();
REVOKE ALL ON taxido.gopay_reconcile_request FROM PUBLIC,taxido_app;
GRANT SELECT ON taxido.gopay_reconcile_request TO taxido_app;
GRANT INSERT(owner_account_id,intent_id,key_hash) ON taxido.gopay_reconcile_request TO taxido_app;
