-- Explicit recovery metadata on the existing durable operation and immutable observations.
ALTER TABLE taxido.gopay_operation
 ADD COLUMN send_certainty varchar(16) CHECK(send_certainty IS NULL OR send_certainty IN ('NOT_SENT','POSSIBLY_SENT') AND kind<>'STATUS'),
 ADD COLUMN recovery_deadline timestamptz CHECK(recovery_deadline IS NULL OR isfinite(recovery_deadline) AND kind='STATUS'),
 ADD COLUMN recovery_attempts integer NOT NULL DEFAULT 0 CHECK(recovery_attempts>=0 AND (kind='STATUS' OR recovery_attempts=0)),
 ADD COLUMN review_reason varchar(32) CHECK(review_reason IN (
  'MISSING_PROVIDER_ID','STATUS_ATTEMPTS','STATUS_DEADLINE','STATUS_INCONCLUSIVE',
  'NOT_SENT_EXHAUSTED','PREFLIGHT_VALIDATION','INELIGIBLE','STAGING_NOT_APPROVED','EVIDENCE_UNVERIFIED'));
GRANT INSERT(next_attempt_at,recovery_deadline) ON taxido.gopay_operation TO taxido_app;
GRANT UPDATE(send_certainty,recovery_deadline,recovery_attempts,review_reason) ON taxido.gopay_operation TO taxido_app;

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
          AND OLD.lease_until>clock_timestamp() AND NEW.attempts<3)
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
 IF NEW.refunded_cents IS DISTINCT FROM OLD.refunded_cents AND (NEW.refunded_cents<>NEW.amount_cents OR NEW.provider_state<>'REFUNDED' OR NOT EXISTS(SELECT 1 FROM taxido.gopay_operation op WHERE op.intent_id=NEW.intent_id AND op.kind='REFUND' AND (op.state IN ('IN_FLIGHT','UNKNOWN','FINISHED') OR op.state='REVIEW' AND op.review_reason IS NOT NULL AND op.send_certainty IS DISTINCT FROM 'NOT_SENT'))) THEN
  RAISE EXCEPTION 'Refund requires an approved full refund and verified provider state' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;

-- An administrative submission documents a candidate. Only a fenced STATUS read produces evidence.
CREATE TABLE taxido.gopay_review_request (
 id uuid PRIMARY KEY,
 intent_id uuid NOT NULL,
 operation_id uuid NOT NULL,
 actor_account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
 key_hash bytea NOT NULL CHECK(octet_length(key_hash)=32),
 reason varchar(32) NOT NULL CHECK(reason IN ('LOST_CREATE_RESPONSE','STATUS_RECOVERY_EXHAUSTED','PROVIDER_SUPPORT_UPDATE')),
 evidence_reference varchar(150) NOT NULL CHECK(evidence_reference ~ '^[A-Za-z0-9_./:-]{8,150}$'),
 candidate_payment_id bigint NOT NULL CHECK(candidate_payment_id>0),
 requested_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 outcome varchar(12) NOT NULL DEFAULT 'QUEUED' CHECK(outcome IN ('QUEUED','VERIFIED','UNVERIFIED')),
 observation_id uuid,
 completed_at timestamptz,
 UNIQUE(actor_account_id,key_hash),
 FOREIGN KEY(intent_id,operation_id) REFERENCES taxido.gopay_operation(intent_id,id) ON DELETE RESTRICT,
 FOREIGN KEY(observation_id,intent_id) REFERENCES taxido.gopay_observation(id,intent_id) ON DELETE RESTRICT,
 CHECK((outcome='VERIFIED')=(observation_id IS NOT NULL)),
 CHECK((outcome='QUEUED')=(completed_at IS NULL))
);
CREATE UNIQUE INDEX gopay_one_pending_review ON taxido.gopay_review_request(intent_id) WHERE outcome='QUEUED';
CREATE INDEX gopay_review_intent_admission ON taxido.gopay_review_request(intent_id,requested_at);
CREATE INDEX gopay_review_actor_admission ON taxido.gopay_review_request(actor_account_id,requested_at);

CREATE FUNCTION taxido.guard_gopay_review_request() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
 IF TG_OP='DELETE' THEN
  RAISE EXCEPTION 'GoPay review history is immutable' USING ERRCODE='23514';
 ELSIF TG_OP='UPDATE' THEN
  IF OLD.outcome<>'QUEUED' OR NEW.outcome='QUEUED'
     OR (to_jsonb(NEW)-ARRAY['outcome','observation_id','completed_at']) IS DISTINCT FROM
        (to_jsonb(OLD)-ARRAY['outcome','observation_id','completed_at'])
     OR NEW.outcome='VERIFIED' AND NOT EXISTS (
      SELECT 1 FROM taxido.gopay_observation e JOIN taxido.gopay_operation o ON o.id=e.operation_id
      WHERE e.id=NEW.observation_id AND e.intent_id=NEW.intent_id AND e.provider_payment_id=NEW.candidate_payment_id
        AND o.kind='STATUS' AND o.state='IN_FLIGHT' AND o.lease_token=e.lease_token) THEN
   RAISE EXCEPTION 'GoPay review outcome requires current STATUS evidence' USING ERRCODE='23514';
  END IF;
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER gopay_review_request_guard BEFORE UPDATE OR DELETE ON taxido.gopay_review_request
 FOR EACH ROW EXECUTE FUNCTION taxido.guard_gopay_review_request();
REVOKE ALL ON FUNCTION taxido.guard_gopay_review_request() FROM PUBLIC;
REVOKE ALL ON taxido.gopay_review_request FROM PUBLIC,taxido_app;
GRANT SELECT ON taxido.gopay_review_request TO taxido_app;
GRANT INSERT(id,intent_id,operation_id,actor_account_id,key_hash,reason,evidence_reference,candidate_payment_id)
 ON taxido.gopay_review_request TO taxido_app;
GRANT UPDATE(outcome,observation_id,completed_at) ON taxido.gopay_review_request TO taxido_app;

-- V63 UNKNOWN means possible send. A known binding gets a fresh STATUS-only budget;
-- a missing binding waits for operator correlation. Existing in-flight mutations keep their lease.
UPDATE taxido.gopay_operation o SET state='REVIEW',send_certainty='POSSIBLY_SENT',
 review_reason='MISSING_PROVIDER_ID',revision=o.revision+1
 FROM taxido.gopay_payment p WHERE o.intent_id=p.intent_id AND p.provider_payment_id IS NULL
 AND o.kind='CREATE' AND o.state='UNKNOWN';
UPDATE taxido.gopay_payment p SET disposition='REVIEW',revision=p.revision+1
 WHERE disposition<>'REVIEW' AND EXISTS (SELECT 1 FROM taxido.gopay_operation o
 WHERE o.intent_id=p.intent_id AND o.kind='CREATE' AND o.review_reason='MISSING_PROVIDER_ID');
INSERT INTO taxido.gopay_operation(id,intent_id,kind,amount_cents,key_hash,recovery_deadline)
 SELECT gen_random_uuid(),p.intent_id,'STATUS',0,decode(repeat('00',32),'hex'),clock_timestamp()+interval '3 minutes'
 FROM taxido.gopay_payment p WHERE p.provider_payment_id IS NOT NULL AND EXISTS (
 SELECT 1 FROM taxido.gopay_operation o WHERE o.intent_id=p.intent_id AND o.state='UNKNOWN')
 ON CONFLICT DO NOTHING;
UPDATE taxido.gopay_operation s SET state='READY',next_attempt_at=clock_timestamp(),
 recovery_deadline=clock_timestamp()+interval '3 minutes',revision=s.revision+1
 FROM taxido.gopay_payment p WHERE p.intent_id=s.intent_id AND p.provider_payment_id IS NOT NULL
 AND s.kind='STATUS' AND s.recovery_deadline IS NULL AND (s.state IN ('READY','UNKNOWN')
 OR s.state IN ('FINISHED','FAILED') AND EXISTS (
 SELECT 1 FROM taxido.gopay_operation o WHERE o.intent_id=s.intent_id AND o.state='UNKNOWN'));
UPDATE taxido.gopay_operation s SET state='REVIEW',review_reason='MISSING_PROVIDER_ID',revision=s.revision+1
 FROM taxido.gopay_payment p WHERE p.intent_id=s.intent_id AND p.provider_payment_id IS NULL
 AND s.kind='STATUS' AND s.state IN ('READY','UNKNOWN');
