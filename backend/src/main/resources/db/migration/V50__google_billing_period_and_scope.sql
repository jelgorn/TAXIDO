CREATE TABLE taxido.google_billing_policy (
    id integer PRIMARY KEY CHECK (id = 1),
    approved_scope text CHECK (approved_scope ~ '^[a-z][a-z0-9-]{0,62}$'),
    blocked_month date,
    blocked_utc_day date
);

CREATE FUNCTION taxido.keep_google_billing_scope() RETURNS trigger
LANGUAGE plpgsql
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    IF TG_OP <> 'UPDATE' OR (OLD.approved_scope IS NOT NULL AND OLD.approved_scope IS DISTINCT FROM NEW.approved_scope) THEN
        RAISE EXCEPTION USING ERRCODE = 'P4802', MESSAGE = 'Google billing scope is already pinned';
    END IF;
    RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION taxido.keep_google_billing_scope() FROM PUBLIC;
CREATE TRIGGER keep_google_billing_scope
BEFORE UPDATE OF approved_scope OR DELETE ON taxido.google_billing_policy
FOR EACH ROW EXECUTE FUNCTION taxido.keep_google_billing_scope();

CREATE FUNCTION taxido.google_billing_month(p_at timestamptz) RETURNS date
LANGUAGE sql IMMUTABLE STRICT
SET search_path = pg_catalog, pg_temp
AS $$
    SELECT date_trunc('month', p_at AT TIME ZONE 'America/Los_Angeles')::date
$$;

-- Legacy UTC aggregates cannot identify which requests fell in the Pacific month.
-- Preserve all rows and deny the open Pacific month if legacy usage may overlap it.
WITH cutover AS (SELECT taxido.google_billing_month(statement_timestamp()) AS month,
                        (statement_timestamp() AT TIME ZONE 'UTC')::date AS utc_day)
INSERT INTO taxido.google_billing_policy (id, blocked_month, blocked_utc_day)
SELECT 1, CASE WHEN EXISTS (
    SELECT FROM taxido.google_usage_counter
    WHERE period_start >= cutover.month AND reserved_units > 0
) THEN cutover.month END, CASE WHEN EXISTS (
    SELECT FROM taxido.google_usage_counter
    WHERE period_kind = 'DAY' AND period_start = cutover.utc_day AND reserved_units > 0
) THEN cutover.utc_day END
FROM cutover;

CREATE VIEW taxido.google_usage_period AS
WITH sample AS MATERIALIZED (SELECT clock_timestamp() AS observed_at)
SELECT sample.observed_at, (sample.observed_at AT TIME ZONE 'UTC')::date AS utc_day,
       taxido.google_billing_month(sample.observed_at) AS billing_month,
       policy.approved_scope, policy.blocked_month,
       policy.blocked_month IS NOT DISTINCT FROM taxido.google_billing_month(sample.observed_at)
           OR policy.blocked_utc_day IS NOT DISTINCT FROM (sample.observed_at AT TIME ZONE 'UTC')::date AS cutover_pending,
       taxido.google_billing_month(sample.observed_at) =
           taxido.google_billing_month(sample.observed_at + interval '1 second') AS dispatch_window_open
FROM sample CROSS JOIN taxido.google_billing_policy policy
WHERE policy.id = 1;

REVOKE ALL ON taxido.google_billing_policy, taxido.google_usage_period FROM PUBLIC;
REVOKE ALL ON FUNCTION taxido.google_billing_month(timestamptz) FROM PUBLIC;
GRANT SELECT ON taxido.google_usage_period TO taxido_app;
GRANT EXECUTE ON FUNCTION taxido.google_billing_month(timestamptz) TO taxido_app;

DROP FUNCTION taxido.reserve_google_usage(text,text,text,bigint,bigint,bigint,bigint,bigint);

CREATE FUNCTION taxido.reserve_google_usage(
    p_scope text, p_unit text, p_purpose text, p_units bigint,
    p_daily bigint, p_monthly bigint, p_daily_nonowned bigint, p_monthly_nonowned bigint
) RETURNS date
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    policy taxido.google_usage_period%ROWTYPE;
    window_kind text;
    window_start date;
    total_limit bigint;
    nonowned_limit bigint;
    nonowned_charge bigint;
    usage_row taxido.google_usage_counter%ROWTYPE;
BEGIN
    IF p_scope IS NULL OR p_scope !~ '^[a-z][a-z0-9-]{0,62}$'
        OR p_unit IS NULL OR p_purpose IS NULL OR p_units IS NULL OR p_units <= 0
        OR p_daily IS NULL OR p_monthly IS NULL OR p_daily_nonowned IS NULL OR p_monthly_nonowned IS NULL
        OR p_daily_nonowned NOT BETWEEN 0 AND p_daily OR p_monthly_nonowned NOT BETWEEN 0 AND p_monthly
        OR NOT (
            (p_unit = 'ROUTES_HTTP_ATTEMPT' AND p_purpose IN ('OWNED', 'PUBLIC', 'DEMO') AND p_units = 1)
            OR (p_unit = 'MATRIX_ELEMENT' AND p_purpose = 'DISPATCH' AND p_daily_nonowned = 0 AND p_monthly_nonowned = 0)
        )
    THEN
        RAISE EXCEPTION USING ERRCODE = '22023', MESSAGE = 'Invalid Google usage reservation';
    END IF;

    SELECT * INTO STRICT policy FROM taxido.google_usage_period;
    IF policy.approved_scope IS DISTINCT FROM p_scope OR policy.cutover_pending THEN
        RAISE EXCEPTION USING ERRCODE = 'P4802', MESSAGE = 'Google usage policy mismatch';
    END IF;

    nonowned_charge := CASE WHEN p_purpose IN ('PUBLIC', 'DEMO') THEN p_units ELSE 0 END;
    -- Every caller locks the month before the day. An exception rolls back both updates.
    FOREACH window_kind IN ARRAY ARRAY['MONTH', 'DAY'] LOOP
        IF window_kind = 'MONTH' THEN
            window_start := policy.billing_month;
            total_limit := p_monthly;
            nonowned_limit := p_monthly_nonowned;
        ELSE
            window_start := policy.utc_day;
            total_limit := p_daily;
            nonowned_limit := p_daily_nonowned;
        END IF;
        INSERT INTO taxido.google_usage_counter
            (billing_scope, unit_kind, period_kind, period_start, limit_units, nonowned_limit_units)
        VALUES (p_scope, p_unit, window_kind, window_start, total_limit, nonowned_limit)
        ON CONFLICT (billing_scope, unit_kind, period_kind, period_start) DO NOTHING;

        SELECT * INTO STRICT usage_row FROM taxido.google_usage_counter
        WHERE billing_scope = p_scope AND unit_kind = p_unit AND period_kind = window_kind AND period_start = window_start
        FOR UPDATE;

        IF usage_row.limit_units <> total_limit OR usage_row.nonowned_limit_units <> nonowned_limit THEN
            RAISE EXCEPTION USING ERRCODE = 'P4802', MESSAGE = 'Google usage policy mismatch';
        END IF;
        IF p_units > total_limit - usage_row.reserved_units
            OR nonowned_charge > nonowned_limit - usage_row.nonowned_units THEN
            RAISE EXCEPTION USING ERRCODE = 'P4801', MESSAGE = 'Google usage limit reached';
        END IF;

        UPDATE taxido.google_usage_counter
        SET reserved_units = reserved_units + p_units, nonowned_units = nonowned_units + nonowned_charge
        WHERE billing_scope = p_scope AND unit_kind = p_unit AND period_kind = window_kind AND period_start = window_start;
    END LOOP;
    RETURN policy.billing_month;
END;
$$;

REVOKE ALL ON FUNCTION taxido.reserve_google_usage(text,text,text,bigint,bigint,bigint,bigint,bigint) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION taxido.reserve_google_usage(text,text,text,bigint,bigint,bigint,bigint,bigint) TO taxido_app;
