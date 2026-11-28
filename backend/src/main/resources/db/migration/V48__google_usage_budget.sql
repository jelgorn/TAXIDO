CREATE TABLE taxido.google_usage_counter (
    billing_scope text NOT NULL CHECK (billing_scope ~ '^[a-z][a-z0-9-]{0,62}$'),
    unit_kind text NOT NULL CHECK (unit_kind IN ('ROUTES_HTTP_ATTEMPT', 'MATRIX_ELEMENT')),
    period_kind text NOT NULL CHECK (period_kind IN ('MONTH', 'DAY')),
    period_start date NOT NULL CHECK (isfinite(period_start) AND (period_kind = 'DAY' OR extract(day FROM period_start) = 1)),
    reserved_units bigint NOT NULL DEFAULT 0 CHECK (reserved_units >= 0 AND reserved_units <= limit_units),
    nonowned_units bigint NOT NULL DEFAULT 0 CHECK (nonowned_units >= 0 AND nonowned_units <= reserved_units AND nonowned_units <= nonowned_limit_units),
    limit_units bigint NOT NULL CHECK (limit_units >= 0),
    nonowned_limit_units bigint NOT NULL CHECK (nonowned_limit_units BETWEEN 0 AND limit_units),
    PRIMARY KEY (billing_scope, unit_kind, period_kind, period_start),
    CHECK (unit_kind = 'ROUTES_HTTP_ATTEMPT' OR (nonowned_units = 0 AND nonowned_limit_units = 0))
);

CREATE FUNCTION taxido.reserve_google_usage(
    p_scope text, p_unit text, p_purpose text, p_units bigint,
    p_daily bigint, p_monthly bigint, p_daily_nonowned bigint, p_monthly_nonowned bigint
) RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    utc_day date := (clock_timestamp() AT TIME ZONE 'UTC')::date;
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

    nonowned_charge := CASE WHEN p_purpose IN ('PUBLIC', 'DEMO') THEN p_units ELSE 0 END;
    -- Every caller locks the month before the day. An exception rolls back both updates.
    FOREACH window_kind IN ARRAY ARRAY['MONTH', 'DAY'] LOOP
        IF window_kind = 'MONTH' THEN
            window_start := date_trunc('month', utc_day::timestamp)::date;
            total_limit := p_monthly;
            nonowned_limit := p_monthly_nonowned;
        ELSE
            window_start := utc_day;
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
    RETURN true;
END;
$$;

REVOKE ALL ON TABLE taxido.google_usage_counter FROM PUBLIC;
REVOKE ALL ON FUNCTION taxido.reserve_google_usage(text,text,text,bigint,bigint,bigint,bigint,bigint) FROM PUBLIC;
GRANT SELECT ON taxido.google_usage_counter TO taxido_app;
GRANT EXECUTE ON FUNCTION taxido.reserve_google_usage(text,text,text,bigint,bigint,bigint,bigint,bigint) TO taxido_app;
