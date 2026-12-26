-- Google spending quotas and budgets are managed only in Google Cloud Console.
-- These objects held technical reservation counters, not billing or audit records.
DROP VIEW taxido.google_usage_period;
DROP FUNCTION taxido.reserve_google_usage(text,text,text,bigint,bigint,bigint,bigint,bigint);
DROP FUNCTION taxido.google_billing_month(timestamptz);
DROP TABLE taxido.google_billing_policy;
DROP FUNCTION taxido.keep_google_billing_scope();
DROP TABLE taxido.google_usage_counter;
-- Global per-minute Matrix ledger.
DROP TABLE taxido.automatic_dispatch_quota_slot;
DROP TABLE taxido.automatic_dispatch_quota;
