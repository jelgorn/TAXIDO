CREATE TABLE taxido.sandbox_quote_approval (
    quote_id uuid PRIMARY KEY,
    budget_id uuid NOT NULL REFERENCES taxido.sandbox_financial_budget(id),
    owner_account_id uuid NOT NULL REFERENCES taxido.identity_account(id),
    amount_cents bigint NOT NULL CHECK (amount_cents>0),
    approval_reference varchar(80) NOT NULL UNIQUE CHECK (approval_reference ~ '^[A-Za-z0-9_./:-]{8,80}$'),
    expires_at timestamptz NOT NULL CHECK (isfinite(expires_at)),
    allow_capture boolean NOT NULL,
    -- Every admission preauthorizes safe VOID. A void-only approval cannot create a booking.
    intent_id uuid UNIQUE REFERENCES taxido.sandbox_financial_reservation(intent_id)
);

CREATE FUNCTION taxido.guard_sandbox_quote_approval() RETURNS trigger LANGUAGE plpgsql
SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP='UPDATE' AND OLD.intent_id IS NULL AND NEW.intent_id IS NOT NULL
       AND (to_jsonb(NEW)-'intent_id')=(to_jsonb(OLD)-'intent_id') THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'Sandbox quote approval terms and consumption are immutable';
END;
$$;
CREATE TRIGGER sandbox_quote_approval_immutable BEFORE UPDATE OR DELETE ON taxido.sandbox_quote_approval
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_sandbox_quote_approval();

CREATE FUNCTION taxido.reserve_staging_sandbox_quote(budget uuid, approval text, intent uuid)
RETURNS boolean LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    authorized_quote taxido.sandbox_quote_approval%ROWTYPE;
    quote_deadline timestamptz;
BEGIN
    SELECT a.* INTO authorized_quote FROM taxido.sandbox_quote_approval a
        JOIN taxido.gopay_payment p ON p.quote_id=a.quote_id AND p.owner_account_id=a.owner_account_id
            AND p.amount_cents=a.amount_cents AND p.currency='EUR' AND p.environment='SANDBOX'
        WHERE p.intent_id=intent AND a.budget_id=budget AND a.intent_id IS NULL
            AND clock_timestamp()<p.quote_expires_at
        FOR UPDATE OF a;
    IF NOT FOUND OR clock_timestamp()>=authorized_quote.expires_at THEN RETURN false; END IF;
    SELECT p.quote_expires_at INTO STRICT quote_deadline FROM taxido.gopay_payment p WHERE p.intent_id=intent;
    IF NOT taxido.reserve_sandbox_financial_budget(budget,approval,intent) THEN RETURN false; END IF;
    IF clock_timestamp()>=least(authorized_quote.expires_at,quote_deadline) THEN
        -- Roll back the V46 reservation as well if waiting for the budget crossed the deadline.
        RAISE SQLSTATE 'P4701';
    END IF;
    UPDATE taxido.sandbox_quote_approval SET intent_id=intent WHERE quote_id=authorized_quote.quote_id;
    RETURN true;
EXCEPTION WHEN SQLSTATE 'P4701' THEN
    RETURN false;
END;
$$;

REVOKE ALL ON taxido.sandbox_quote_approval FROM PUBLIC,taxido_app;
GRANT SELECT ON taxido.sandbox_quote_approval TO taxido_app;
REVOKE ALL ON FUNCTION taxido.guard_sandbox_quote_approval(),taxido.reserve_staging_sandbox_quote(uuid,text,uuid) FROM PUBLIC,taxido_app;
GRANT EXECUTE ON FUNCTION taxido.reserve_staging_sandbox_quote(uuid,text,uuid) TO taxido_app;
