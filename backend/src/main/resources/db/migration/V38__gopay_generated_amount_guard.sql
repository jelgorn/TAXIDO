-- PostgreSQL recomputes generated columns after BEFORE triggers. The amount itself remains immutable;
-- its exact generated cents and provider composite FK are checked after the trigger.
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
  IF (to_jsonb(NEW)-ARRAY['status','authorized_at','booking_id','revision','claim_id','claim_until','amount_cents']) IS DISTINCT FROM
     (to_jsonb(OLD)-ARRAY['status','authorized_at','booking_id','revision','claim_id','claim_until','amount_cents'])
   OR NEW.revision<>OLD.revision+1 OR OLD.status IN ('REJECTED','EXPIRED','BOOKING_CREATED')
   OR (OLD.authorized_at IS NOT NULL AND NEW.authorized_at IS DISTINCT FROM OLD.authorized_at)
   OR NOT ((OLD.status='PENDING_AUTHORIZATION' AND NEW.status IN ('UNKNOWN','EXPIRED'))
     OR (OLD.status='UNKNOWN' AND NEW.status IN ('UNKNOWN','AUTHORIZED','REJECTED','EXPIRED'))
     OR (OLD.status='AUTHORIZED' AND NEW.status IN ('BOOKING_CREATED','EXPIRED'))) THEN
   RAISE EXCEPTION 'Invalid intent transition' USING ERRCODE='23514'; END IF;
 END IF;
 RETURN NEW;
END $$;
