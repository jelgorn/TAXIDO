ALTER TABLE taxido.sandbox_financial_budget ADD COLUMN max_intents_per_utc_day integer
    CHECK (max_intents_per_utc_day BETWEEN 1 AND max_intents);

CREATE FUNCTION taxido.guard_sandbox_daily_limit() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog AS $$
BEGIN
    IF NEW.max_intents_per_utc_day IS DISTINCT FROM OLD.max_intents_per_utc_day THEN
        RAISE EXCEPTION 'Sandbox approval terms are immutable';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER sandbox_daily_limit_immutable BEFORE UPDATE OF max_intents_per_utc_day
    ON taxido.sandbox_financial_budget FOR EACH ROW EXECUTE FUNCTION taxido.guard_sandbox_daily_limit();

CREATE INDEX sandbox_reservation_budget_time ON taxido.sandbox_financial_reservation(budget_id,reserved_at);

CREATE FUNCTION taxido.check_sandbox_daily_limit() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog AS $$
DECLARE
    daily_limit integer;
    utc_start timestamptz := date_trunc('day',NEW.reserved_at,'UTC');
BEGIN
    SELECT max_intents_per_utc_day INTO daily_limit FROM taxido.sandbox_financial_budget
        WHERE id=NEW.budget_id FOR UPDATE;
    IF daily_limit IS NOT NULL AND (SELECT count(*) FROM taxido.sandbox_financial_reservation
          WHERE budget_id=NEW.budget_id AND reserved_at>=utc_start AND reserved_at<utc_start+interval '24 hours')>=daily_limit THEN
        RETURN NULL;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER sandbox_reservation_daily_limit BEFORE INSERT ON taxido.sandbox_financial_reservation
    FOR EACH ROW EXECUTE FUNCTION taxido.check_sandbox_daily_limit();
