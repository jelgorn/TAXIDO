-- A CAPTURE, VOID or approved REFUND that provably never left TAXIDO may wait out a long provider outage.
-- CREATE keeps three claims: its consent ends with the quote.
CREATE OR REPLACE FUNCTION taxido.guard_gopay_operation() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
DECLARE p taxido.gopay_payment%ROWTYPE;
BEGIN
 IF TG_OP='DELETE' THEN RAISE EXCEPTION 'GoPay operations are durable' USING ERRCODE='23514'; END IF;
 IF TG_OP='INSERT' THEN
  SELECT * INTO p FROM taxido.gopay_payment WHERE intent_id=NEW.intent_id FOR UPDATE;
  IF NEW.state<>'READY' OR NEW.attempts<>0 OR NEW.revision<>0 OR NEW.lease_token IS NOT NULL OR NEW.send_certainty IS NOT NULL
    OR NEW.recovery_attempts<>0 OR NEW.review_reason IS NOT NULL
    OR NEW.amount_cents>p.amount_cents OR NEW.kind IN ('CREATE','CAPTURE','VOID') AND NEW.amount_cents<>p.amount_cents THEN
   RAISE EXCEPTION 'Invalid initial GoPay operation' USING ERRCODE='23514';
  END IF;
  IF NEW.kind='REFUND' AND (p.captured_at IS NULL OR NEW.amount_cents<>p.amount_cents
      OR EXISTS(SELECT 1 FROM taxido.gopay_operation o WHERE o.intent_id=NEW.intent_id AND o.kind='REFUND' AND o.state<>'FAILED')) THEN
   RAISE EXCEPTION 'Only one explicitly approved full refund is supported' USING ERRCODE='23514';
  END IF;
 ELSE
  IF (to_jsonb(NEW)-ARRAY['state','next_attempt_at','lease_token','lease_until','attempts','revision','send_certainty','recovery_deadline','recovery_attempts','review_reason']) IS DISTINCT FROM
     (to_jsonb(OLD)-ARRAY['state','next_attempt_at','lease_token','lease_until','attempts','revision','send_certainty','recovery_deadline','recovery_attempts','review_reason'])
    OR NEW.revision<>OLD.revision+1
    OR NOT ((OLD.state='READY' AND NEW.state IN ('IN_FLIGHT','FAILED','REVIEW'))
      OR (OLD.state='IN_FLIGHT' AND NEW.state IN ('UNKNOWN','FINISHED','FAILED','REVIEW'))
      OR (OLD.state='UNKNOWN' AND NEW.state IN ('FINISHED','FAILED','REVIEW'))
      OR (NEW.kind<>'STATUS' AND OLD.state='IN_FLIGHT' AND NEW.state='READY'
          AND NEW.send_certainty IS NOT DISTINCT FROM 'NOT_SENT'
          AND OLD.lease_until>clock_timestamp() AND NEW.attempts<CASE WHEN NEW.kind='CREATE' THEN 3 ELSE 200 END)
      OR (NEW.kind<>'STATUS' AND OLD.state='REVIEW' AND NEW.state='FINISHED'
          AND OLD.review_reason IS NOT NULL AND OLD.send_certainty IS DISTINCT FROM 'NOT_SENT')
      OR (NEW.kind='STATUS' AND NEW.state='READY'
          AND OLD.state IN ('READY','IN_FLIGHT','UNKNOWN','FINISHED','FAILED','REVIEW'))
      OR (NEW.kind='STATUS' AND OLD.state=NEW.state AND NEW.state='FINISHED'
          AND OLD.recovery_deadline IS NOT NULL AND NEW.recovery_deadline IS NULL))
    OR (NEW.state='IN_FLIGHT' AND (NEW.attempts<>OLD.attempts+1 OR NEW.lease_until<=clock_timestamp() OR NEW.lease_until>clock_timestamp()+interval '2 minutes'))
    OR (NEW.state<>'IN_FLIGHT' AND NEW.attempts<>OLD.attempts)
    OR (NEW.kind='STATUS' AND NEW.recovery_attempts<>0
        AND NEW.recovery_attempts<>OLD.recovery_attempts+CASE WHEN NEW.state='IN_FLIGHT' AND OLD.review_reason IS NULL THEN 1 ELSE 0 END) THEN
   RAISE EXCEPTION 'Unsafe GoPay operation transition or lease' USING ERRCODE='23514';
  END IF;
 END IF;
 RETURN NEW;
END $$;

-- A full refund made outside TAXIDO (GoPay portal or support) is a financial fact too. The payment guard still requires
-- the matching authenticated observation; an own REFUND operation is no longer the only possible origin.
CREATE OR REPLACE FUNCTION taxido.guard_gopay_financial_facts() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
 IF NEW.authorized_at IS DISTINCT FROM OLD.authorized_at AND NOT EXISTS(SELECT 1 FROM taxido.gopay_observation o JOIN taxido.gopay_operation op ON op.id=o.operation_id WHERE o.id=NEW.last_observation_id AND op.kind='STATUS' AND o.provider_state='AUTHORIZED' AND o.observed_at=NEW.authorized_at) THEN
  RAISE EXCEPTION 'Authorization requires a verified status observation' USING ERRCODE='23514';
 END IF;
 IF NEW.captured_at IS DISTINCT FROM OLD.captured_at AND (NEW.provider_state<>'PAID' OR NOT EXISTS(SELECT 1 FROM taxido.gopay_operation op JOIN taxido.payment_intent i ON i.id=op.intent_id JOIN taxido.booking b ON b.id=i.booking_id WHERE op.intent_id=NEW.intent_id AND op.kind='CAPTURE' AND (op.state IN ('IN_FLIGHT','UNKNOWN','FINISHED') OR op.state='REVIEW' AND op.review_reason IS NOT NULL AND op.send_certainty IS DISTINCT FROM 'NOT_SENT') AND b.status='COMPLETED')) THEN
  RAISE EXCEPTION 'Capture requires provider PAID and completed Booking' USING ERRCODE='23514';
 END IF;
 IF NEW.voided_at IS DISTINCT FROM OLD.voided_at AND (NEW.provider_state<>'CANCELED' OR NEW.captured_at IS NOT NULL OR NOT EXISTS(SELECT 1 FROM taxido.gopay_operation op WHERE op.intent_id=NEW.intent_id AND op.kind='VOID' AND (op.state IN ('IN_FLIGHT','UNKNOWN','FINISHED') OR op.state='REVIEW' AND op.review_reason IS NOT NULL AND op.send_certainty IS DISTINCT FROM 'NOT_SENT'))) THEN
  RAISE EXCEPTION 'Void requires verified cancellation of the original hold' USING ERRCODE='23514';
 END IF;
 IF NEW.refunded_cents IS DISTINCT FROM OLD.refunded_cents AND (NEW.refunded_cents<>NEW.amount_cents OR NEW.provider_state<>'REFUNDED' OR OLD.captured_at IS NULL) THEN
  RAISE EXCEPTION 'Refund requires a captured payment and verified full provider refund' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;

-- Slow automatic status reads: unresolved payments and the daily check of captured ones.
CREATE INDEX gopay_late_status ON taxido.gopay_operation(next_attempt_at,id) WHERE kind='STATUS' AND state IN ('REVIEW','FINISHED');
