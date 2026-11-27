-- Runtime may correct only an unverified account; verified identities remain immutable.
CREATE FUNCTION taxido.correct_pending_email(account_uuid uuid, replacement text) RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, taxido, pg_temp AS $$
BEGIN
    UPDATE taxido.identity_account SET email_normalized=replacement
        WHERE id=account_uuid AND state='PENDING_VERIFICATION' AND email_verified_at IS NULL;
    RETURN FOUND;
EXCEPTION WHEN unique_violation THEN
    RETURN false;
END;
$$;
REVOKE ALL ON FUNCTION taxido.correct_pending_email(uuid,text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION taxido.correct_pending_email(uuid,text) TO taxido_app;

ALTER TABLE taxido.identity_password_reset ADD COLUMN last_requested_at timestamptz;
UPDATE taxido.identity_password_reset SET last_requested_at=created_at;
ALTER TABLE taxido.identity_password_reset ALTER COLUMN last_requested_at SET NOT NULL;
-- Existing explicit-column insert clients remain compatible during rolling upgrades.
ALTER TABLE taxido.identity_password_reset ALTER COLUMN last_requested_at SET DEFAULT CURRENT_TIMESTAMP;
GRANT INSERT(last_requested_at), UPDATE(last_requested_at) ON taxido.identity_password_reset TO taxido_app;
