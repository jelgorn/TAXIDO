-- Keep temporary relations last for the privileged append-only audit trigger.
ALTER FUNCTION taxido.audit_gopay_change() SET search_path=pg_catalog,taxido,pg_temp;
