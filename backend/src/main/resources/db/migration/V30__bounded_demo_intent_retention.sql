CREATE TABLE taxido.payment_intent_retention_policy (
 id integer PRIMARY KEY CHECK(id=1),
 enabled boolean NOT NULL DEFAULT false,
 retain_days integer NOT NULL DEFAULT 7 CHECK(retain_days BETWEEN 7 AND 3650),
 batch_size integer NOT NULL DEFAULT 50 CHECK(batch_size BETWEEN 1 AND 100),
 approval_reference varchar(100),
 CHECK(NOT enabled OR approval_reference IS NOT NULL AND length(btrim(approval_reference)) BETWEEN 1 AND 100)
);
INSERT INTO taxido.payment_intent_retention_policy(id) VALUES(1);
CREATE TABLE taxido.payment_intent_cleanup_audit (
 id uuid PRIMARY KEY,
 actor_account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
 key_hash bytea NOT NULL CHECK(octet_length(key_hash)=32),
 occurred_at timestamptz NOT NULL,
 cutoff timestamptz NOT NULL,
 approval_reference varchar(100) NOT NULL,
 removed_count integer NOT NULL CHECK(removed_count BETWEEN 0 AND 100),
 intent_ids uuid[] NOT NULL,
 CHECK(cardinality(intent_ids)=removed_count),
 UNIQUE(actor_account_id,key_hash)
);
CREATE FUNCTION taxido.guard_intent_retention_history() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN RAISE EXCEPTION 'Retention audit is immutable' USING ERRCODE='23514'; END $$;
CREATE TRIGGER intent_cleanup_audit_immutable BEFORE UPDATE OR DELETE ON taxido.payment_intent_cleanup_audit FOR EACH ROW EXECUTE FUNCTION taxido.guard_intent_retention_history();

CREATE OR REPLACE FUNCTION taxido.guard_payment_intent() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
 IF TG_OP='DELETE' THEN
  IF current_user=pg_get_userbyid((SELECT relowner FROM pg_class WHERE oid='taxido.payment_intent'::regclass))
    AND current_setting('taxido.intent_retention',true)='approved' THEN RETURN OLD; END IF;
  RAISE EXCEPTION 'Intent history is immutable outside approved retention' USING ERRCODE='23514';
 END IF;
 IF TG_TABLE_NAME='payment_intent_event' THEN RAISE EXCEPTION 'Intent events are immutable' USING ERRCODE='23514'; END IF;
 IF TG_OP='INSERT' THEN
  IF NEW.status<>'PENDING_AUTHORIZATION' OR NEW.revision<>0 OR NEW.authorized_at IS NOT NULL OR NEW.booking_id IS NOT NULL OR NEW.claim_id IS NOT NULL THEN
   RAISE EXCEPTION 'Invalid initial intent' USING ERRCODE='23514'; END IF;
 ELSE
  IF (to_jsonb(NEW)-ARRAY['status','authorized_at','booking_id','revision','claim_id','claim_until']) IS DISTINCT FROM
     (to_jsonb(OLD)-ARRAY['status','authorized_at','booking_id','revision','claim_id','claim_until'])
   OR NEW.revision<>OLD.revision+1 OR OLD.status IN ('REJECTED','EXPIRED','BOOKING_CREATED')
   OR (OLD.authorized_at IS NOT NULL AND NEW.authorized_at IS DISTINCT FROM OLD.authorized_at)
   OR NOT ((OLD.status='PENDING_AUTHORIZATION' AND NEW.status IN ('UNKNOWN','EXPIRED'))
     OR (OLD.status='UNKNOWN' AND NEW.status IN ('UNKNOWN','AUTHORIZED','REJECTED','EXPIRED'))
     OR (OLD.status='AUTHORIZED' AND NEW.status IN ('BOOKING_CREATED','EXPIRED'))) THEN
   RAISE EXCEPTION 'Invalid intent transition' USING ERRCODE='23514'; END IF;
 END IF;
 RETURN NEW;
END $$;

-- Only this bounded, audited entry point may delete attempt data. Application cannot change policy.
CREATE FUNCTION taxido.cleanup_payment_intents(actor_uuid uuid,session_uuid uuid,request_key bytea)
 RETURNS TABLE(batch_id uuid,removed integer) LANGUAGE plpgsql SECURITY DEFINER
 SET search_path=pg_catalog,taxido,pg_temp AS $$
DECLARE p taxido.payment_intent_retention_policy%ROWTYPE; old_batch taxido.payment_intent_cleanup_audit%ROWTYPE;
 candidate record; ids uuid[]:=ARRAY[]::uuid[]; cutoff_at timestamptz; batch_uuid uuid:=gen_random_uuid();
BEGIN
 IF request_key IS NULL OR octet_length(request_key)<>32 OR NOT EXISTS(
  SELECT 1 FROM taxido.identity_account a JOIN taxido.identity_account_role r ON r.account_id=a.id
   JOIN taxido.identity_session s ON s.account_id=a.id
  WHERE a.id=actor_uuid AND a.state='ACTIVE' AND r.role='ADMIN' AND s.id=session_uuid AND s.revoked_at IS NULL AND s.expires_at>clock_timestamp()) THEN
  RAISE EXCEPTION 'Live administrator required' USING ERRCODE='42501'; END IF;
 SELECT * INTO p FROM taxido.payment_intent_retention_policy WHERE id=1 FOR UPDATE;
 IF NOT p.enabled THEN RAISE EXCEPTION 'Retention is not approved' USING ERRCODE='42501'; END IF;
 SELECT * INTO old_batch FROM taxido.payment_intent_cleanup_audit WHERE actor_account_id=actor_uuid AND key_hash=request_key;
 IF FOUND THEN RETURN QUERY SELECT old_batch.id,old_batch.removed_count; RETURN; END IF;
 cutoff_at:=clock_timestamp()-make_interval(days=>p.retain_days);
 FOR candidate IN SELECT i.id FROM taxido.payment_intent i WHERE i.status IN ('REJECTED','EXPIRED')
   AND i.booking_id IS NULL AND i.authorized_at IS NULL AND i.claim_id IS NULL AND i.expires_at<cutoff_at
   AND NOT EXISTS(SELECT 1 FROM taxido.payment_record r WHERE r.intent_id=i.id)
   ORDER BY i.expires_at,i.id LIMIT p.batch_size FOR UPDATE SKIP LOCKED LOOP
  ids:=array_append(ids,candidate.id);
 END LOOP;
 PERFORM set_config('taxido.intent_retention','approved',true);
 DELETE FROM taxido.payment_intent_event WHERE intent_id=ANY(ids);
 DELETE FROM taxido.payment_intent WHERE id=ANY(ids);
 PERFORM set_config('taxido.intent_retention','',true);
 INSERT INTO taxido.payment_intent_cleanup_audit(id,actor_account_id,key_hash,occurred_at,cutoff,approval_reference,removed_count,intent_ids)
 VALUES(batch_uuid,actor_uuid,request_key,clock_timestamp(),cutoff_at,p.approval_reference,cardinality(ids),ids);
 RETURN QUERY SELECT batch_uuid,cardinality(ids);
END $$;
REVOKE ALL ON FUNCTION taxido.guard_intent_retention_history(),taxido.cleanup_payment_intents(uuid,uuid,bytea) FROM PUBLIC;
REVOKE ALL ON taxido.payment_intent_retention_policy,taxido.payment_intent_cleanup_audit FROM taxido_app;
GRANT SELECT ON taxido.payment_intent_retention_policy,taxido.payment_intent_cleanup_audit TO taxido_app;
GRANT EXECUTE ON FUNCTION taxido.cleanup_payment_intents(uuid,uuid,bytea) TO taxido_app;
