-- Preserve the V30 entry point, owner and ACL. Only the eligibility of future batches changes.
CREATE OR REPLACE FUNCTION taxido.cleanup_payment_intents(actor_uuid uuid,session_uuid uuid,request_key bytea)
 RETURNS TABLE(batch_id uuid,removed integer) LANGUAGE plpgsql SECURITY DEFINER
 SET search_path=pg_catalog,taxido,pg_temp AS $$
DECLARE p taxido.payment_intent_retention_policy%ROWTYPE; old_batch taxido.payment_intent_cleanup_audit%ROWTYPE;
 candidate record; ids uuid[]:=ARRAY[]::uuid[]; selected_at timestamptz; cutoff_at timestamptz; batch_uuid uuid:=gen_random_uuid();
BEGIN
 -- An older snapshot can miss an approval even after we have excluded concurrent writers.
 IF current_setting('transaction_isolation')<>'read committed' THEN
  RAISE EXCEPTION 'Payment intent retention requires READ COMMITTED' USING ERRCODE='0A000'; END IF;
 IF request_key IS NULL OR octet_length(request_key)<>32 OR NOT EXISTS(
  SELECT 1 FROM taxido.identity_account a JOIN taxido.identity_account_role r ON r.account_id=a.id
   JOIN taxido.identity_session s ON s.account_id=a.id
  WHERE a.id=actor_uuid AND a.state='ACTIVE' AND r.role='ADMIN' AND s.id=session_uuid AND s.revoked_at IS NULL AND s.expires_at>clock_timestamp()) THEN
  RAISE EXCEPTION 'Live administrator required' USING ERRCODE='42501'; END IF;
 SELECT * INTO p FROM taxido.payment_intent_retention_policy WHERE id=1 FOR UPDATE;
 IF NOT p.enabled THEN RAISE EXCEPTION 'Retention is not approved' USING ERRCODE='42501'; END IF;
 SELECT * INTO old_batch FROM taxido.payment_intent_cleanup_audit WHERE actor_account_id=actor_uuid AND key_hash=request_key;
 IF FOUND THEN RETURN QUERY SELECT old_batch.id,old_batch.removed_count; RETURN; END IF;
 selected_at:=clock_timestamp();
 cutoff_at:=selected_at-make_interval(days=>p.retain_days);
 -- V47's quote approval has no FK to the quote or legacy intent.
 LOCK TABLE taxido.sandbox_quote_approval IN SHARE MODE NOWAIT;
 FOR candidate IN SELECT i.id FROM taxido.payment_intent i
   WHERE i.mode='DEMO' AND i.status IN ('REJECTED','EXPIRED')
   AND i.booking_id IS NULL AND i.authorized_at IS NULL
   AND i.claim_id IS NULL AND i.claim_until IS NULL AND i.expires_at<cutoff_at
   AND NOT EXISTS(SELECT 1 FROM taxido.booking b WHERE b.payment_intent_id=i.id OR b.quote_id=i.quote_id)
   AND NOT EXISTS(SELECT 1 FROM taxido.payment_record r WHERE r.intent_id=i.id)
   -- The provider parent protects operations, observations, provider audit and V46 reservations.
   AND NOT EXISTS(SELECT 1 FROM taxido.gopay_payment g WHERE g.intent_id=i.id)
   AND NOT EXISTS(SELECT 1 FROM taxido.gopay_reconcile_request r WHERE r.owner_account_id=i.owner_account_id AND r.intent_id=i.id)
   AND NOT EXISTS(SELECT 1 FROM taxido.sandbox_quote_approval a WHERE a.quote_id=i.quote_id OR a.intent_id=i.id)
   AND EXISTS(
     SELECT 1 FROM (
       SELECT e.*, row_number() OVER history AS position,
              lag(e.operation) OVER history AS prior_operation,
              lag(e.outcome) OVER history AS prior_outcome,
              lag(e.key_hash) OVER history AS prior_key,
              lag(e.occurred_at) OVER history AS prior_at
       FROM taxido.payment_intent_event e WHERE e.intent_id=i.id
       WINDOW history AS (ORDER BY e.revision)
     ) e
     HAVING count(*)=i.revision::bigint+1 AND i.revision>0
       AND bool_and((e.revision=e.position-1 AND e.actor_account_id=i.owner_account_id
         AND e.adapter_reference=i.adapter_reference AND e.occurred_at BETWEEN i.created_at AND selected_at
         AND (e.prior_at IS NULL OR e.occurred_at>=e.prior_at)
         AND CASE
           WHEN e.operation='CREATE' THEN e.revision=0 AND e.status='PENDING_AUTHORIZATION' AND e.outcome IS NULL AND e.key_hash=i.key_hash
           WHEN e.operation='EXPIRE' THEN i.status='EXPIRED' AND i.revision=1 AND e.revision=1 AND e.status='EXPIRED'
             AND e.outcome IS NULL AND e.key_hash=i.key_hash AND e.occurred_at>=i.expires_at
           WHEN e.operation='AUTHORIZE_STARTED' THEN i.status='REJECTED' AND e.revision=1 AND e.revision<i.revision
             AND e.status='UNKNOWN' AND e.outcome IS NULL AND e.key_hash=i.key_hash AND e.occurred_at<i.expires_at
           WHEN e.operation='RECONCILE_STARTED' THEN i.status='REJECTED' AND e.revision<i.revision AND e.status='UNKNOWN'
             AND e.outcome IS NULL AND (
               (e.prior_operation IN ('AUTHORIZE_RESULT','RECONCILE_RESULT') AND e.prior_outcome='UNKNOWN')
               -- A later reconcile could take over the same adapter reference after the legacy 30 s claim expired.
               OR (e.prior_operation IN ('AUTHORIZE_STARTED','RECONCILE_STARTED') AND e.occurred_at>=e.prior_at+interval '30 seconds'))
           WHEN e.operation IN ('AUTHORIZE_RESULT','RECONCILE_RESULT') THEN i.status='REJECTED'
             AND e.prior_operation=replace(e.operation,'_RESULT','_STARTED') AND e.key_hash=e.prior_key
             AND ((e.revision=i.revision AND e.status='REJECTED' AND e.outcome='REJECTED')
               OR (e.revision<i.revision AND e.status='UNKNOWN' AND e.outcome='UNKNOWN'))
           ELSE false
         END) IS TRUE)
   )
   ORDER BY i.expires_at,i.id LIMIT p.batch_size FOR UPDATE OF i SKIP LOCKED LOOP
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

-- Preserve the V47 entry point and ACL. Hold the write lock before taking an approval row or budget lock.
CREATE OR REPLACE FUNCTION taxido.reserve_staging_sandbox_quote(budget uuid, approval text, intent uuid)
RETURNS boolean LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    authorized_quote taxido.sandbox_quote_approval%ROWTYPE;
    quote_deadline timestamptz;
    budget_deadline timestamptz;
BEGIN
    LOCK TABLE taxido.sandbox_quote_approval IN ROW EXCLUSIVE MODE;
    SELECT a.* INTO authorized_quote FROM taxido.sandbox_quote_approval a
        JOIN taxido.gopay_payment p ON p.quote_id=a.quote_id AND p.owner_account_id=a.owner_account_id
            AND p.amount_cents=a.amount_cents AND p.currency='EUR' AND p.environment='SANDBOX'
        WHERE p.intent_id=intent AND a.budget_id=budget AND a.intent_id IS NULL
            AND clock_timestamp()<p.quote_expires_at
        FOR UPDATE OF a;
    IF NOT FOUND OR clock_timestamp()>=authorized_quote.expires_at THEN RETURN false; END IF;
    SELECT p.quote_expires_at INTO STRICT quote_deadline FROM taxido.gopay_payment p WHERE p.intent_id=intent;
    IF NOT taxido.reserve_sandbox_financial_budget(budget,approval,intent) THEN RETURN false; END IF;
    SELECT b.closes_at INTO STRICT budget_deadline FROM taxido.sandbox_financial_budget b WHERE b.id=budget;
    UPDATE taxido.sandbox_quote_approval SET intent_id=intent WHERE quote_id=authorized_quote.quote_id;
    IF clock_timestamp()>=least(authorized_quote.expires_at,quote_deadline,budget_deadline) THEN
        -- Undo consumption and reservation together. The checkout transaction rolls back CREATE on false.
        RAISE SQLSTATE 'P4701';
    END IF;
    RETURN true;
EXCEPTION WHEN SQLSTATE 'P4701' THEN
    RETURN false;
END;
$$;
