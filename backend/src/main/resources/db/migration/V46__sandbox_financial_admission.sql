CREATE TABLE taxido.sandbox_financial_budget (
    id uuid PRIMARY KEY,
    merchant_goid bigint NOT NULL CHECK (merchant_goid BETWEEN 1 AND 999999999999999999),
    approval_reference varchar(80) NOT NULL UNIQUE CHECK (approval_reference ~ '^[A-Za-z0-9_./:-]{8,80}$'),
    accounts uuid[] NOT NULL CHECK (cardinality(accounts)>0 AND array_ndims(accounts)=1 AND array_position(accounts,NULL) IS NULL),
    opens_at timestamptz NOT NULL CHECK (isfinite(opens_at)),
    closes_at timestamptz NOT NULL CHECK (isfinite(closes_at) AND opens_at<closes_at),
    closed_at timestamptz CHECK (isfinite(closed_at)),
    max_intent_cents bigint NOT NULL CHECK (max_intent_cents>0),
    max_intents_per_account integer NOT NULL CHECK (max_intents_per_account>0),
    max_intents integer NOT NULL CHECK (max_intents>0),
    max_total_cents bigint NOT NULL CHECK (max_total_cents>=max_intent_cents),
    reserved_intents integer NOT NULL DEFAULT 0 CHECK (reserved_intents BETWEEN 0 AND max_intents),
    reserved_cents bigint NOT NULL DEFAULT 0 CHECK (reserved_cents BETWEEN 0 AND max_total_cents)
);
CREATE UNIQUE INDEX sandbox_budget_one_unclosed_per_merchant
    ON taxido.sandbox_financial_budget(merchant_goid) WHERE closed_at IS NULL;

CREATE TABLE taxido.sandbox_financial_reservation (
    intent_id uuid PRIMARY KEY,
    operation_id uuid NOT NULL UNIQUE,
    budget_id uuid NOT NULL REFERENCES taxido.sandbox_financial_budget(id),
    owner_account_id uuid NOT NULL REFERENCES taxido.identity_account(id),
    amount_cents bigint NOT NULL CHECK (amount_cents>0),
    reserved_at timestamptz NOT NULL CHECK (isfinite(reserved_at)),
    FOREIGN KEY (intent_id,operation_id) REFERENCES taxido.gopay_operation(intent_id,id)
);
CREATE INDEX sandbox_reservation_account ON taxido.sandbox_financial_reservation(budget_id,owner_account_id);

-- Changes to terms require a new explicitly approved budget. Closing a budget is permanent.
CREATE FUNCTION taxido.guard_sandbox_budget_terms() RETURNS trigger LANGUAGE plpgsql
SET search_path = pg_catalog AS $$
BEGIN
    IF (NEW.id,NEW.merchant_goid,NEW.approval_reference,NEW.accounts,NEW.opens_at,NEW.closes_at,
        NEW.max_intent_cents,NEW.max_intents_per_account,NEW.max_intents,NEW.max_total_cents)
        IS DISTINCT FROM
       (OLD.id,OLD.merchant_goid,OLD.approval_reference,OLD.accounts,OLD.opens_at,OLD.closes_at,
        OLD.max_intent_cents,OLD.max_intents_per_account,OLD.max_intents,OLD.max_total_cents)
        OR OLD.closed_at IS NOT NULL
        OR NEW.reserved_intents<OLD.reserved_intents OR NEW.reserved_cents<OLD.reserved_cents THEN
        RAISE EXCEPTION 'Sandbox approval terms and prior reservations are immutable';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER sandbox_budget_terms BEFORE UPDATE ON taxido.sandbox_financial_budget
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_sandbox_budget_terms();

CREATE FUNCTION taxido.reserve_sandbox_financial_budget(budget uuid, approval text, intent uuid)
RETURNS boolean LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    terms taxido.sandbox_financial_budget%ROWTYPE;
    payment taxido.gopay_payment%ROWTYPE;
    work_id uuid;
    reserved_time timestamptz;
BEGIN
    -- The caller already holds account and quote locks and has inserted the durable CREATE.
    SELECT * INTO terms FROM taxido.sandbox_financial_budget b
        WHERE b.id=budget AND b.approval_reference=approval FOR UPDATE;
    IF NOT FOUND THEN RETURN false; END IF;
    reserved_time := clock_timestamp();
    IF terms.closed_at IS NOT NULL OR reserved_time<terms.opens_at OR reserved_time>=terms.closes_at
        OR terms.reserved_intents>=terms.max_intents THEN RETURN false; END IF;

    SELECT * INTO payment FROM taxido.gopay_payment p WHERE p.intent_id=intent
        AND p.environment='SANDBOX' AND p.merchant_goid=terms.merchant_goid AND p.currency='EUR';
    IF NOT FOUND THEN RETURN false; END IF;
    IF NOT (payment.owner_account_id=ANY(terms.accounts)) OR payment.amount_cents>terms.max_intent_cents
        OR payment.amount_cents>terms.max_total_cents-terms.reserved_cents
        OR (SELECT count(*) FROM taxido.sandbox_financial_reservation r
            WHERE r.budget_id=budget AND r.owner_account_id=payment.owner_account_id)>=terms.max_intents_per_account
        THEN RETURN false; END IF;

    SELECT o.id INTO work_id FROM taxido.gopay_operation o WHERE o.intent_id=intent AND o.kind='CREATE'
        AND o.state='READY' AND o.attempts=0 AND o.amount_cents=payment.amount_cents
        AND o.requested_by=payment.owner_account_id AND o.approval_reference=approval;
    IF NOT FOUND THEN RETURN false; END IF;
    INSERT INTO taxido.sandbox_financial_reservation(intent_id,operation_id,budget_id,owner_account_id,amount_cents,reserved_at)
        VALUES (intent,work_id,budget,payment.owner_account_id,payment.amount_cents,reserved_time)
        ON CONFLICT (intent_id) DO NOTHING;
    IF NOT FOUND THEN RETURN false; END IF;
    UPDATE taxido.sandbox_financial_budget
        SET reserved_intents=reserved_intents+1, reserved_cents=reserved_cents+payment.amount_cents
        WHERE id=budget;
    RETURN true;
END;
$$;

REVOKE ALL ON taxido.sandbox_financial_budget,taxido.sandbox_financial_reservation FROM PUBLIC,taxido_app;
GRANT SELECT ON taxido.sandbox_financial_budget,taxido.sandbox_financial_reservation TO taxido_app;
REVOKE ALL ON FUNCTION taxido.guard_sandbox_budget_terms(),taxido.reserve_sandbox_financial_budget(uuid,text,uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION taxido.reserve_sandbox_financial_budget(uuid,text,uuid) TO taxido_app;
