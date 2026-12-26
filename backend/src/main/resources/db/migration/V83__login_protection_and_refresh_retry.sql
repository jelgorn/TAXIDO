-- Wrong passwords are counted apart from request frequency; retry_at is the progressive delay.
ALTER TABLE taxido.identity_rate_limit ADD COLUMN retry_at timestamptz;
ALTER TABLE taxido.identity_rate_limit DROP CONSTRAINT identity_rate_limit_scope_check;
ALTER TABLE taxido.identity_rate_limit ADD CONSTRAINT identity_rate_limit_scope_check CHECK (scope IN (
    'REGISTER_IP','REGISTER_EMAIL','LOGIN_IP','LOGIN_EMAIL','VERIFY_IP','VERIFY_EMAIL','REFRESH_IP',
    'RESET_REQUEST_IP','RESET_REQUEST_EMAIL','RESET_CONFIRM_IP','RESET_CONFIRM_TOKEN',
    'REAUTH_IP','REAUTH_EMAIL','GOOGLE_IP','GOOGLE_QUOTE_ACCOUNT',
    'REGISTER_SOURCE','VERIFY_SOURCE','RESET_REQUEST_SOURCE',
    'LOGIN_FAILED_IP','LOGIN_FAILED_SOURCE','LOGIN_FAILED_DEVICE','LOGIN_FAILED_ACCOUNT','REFRESH_FAILED_IP'));
GRANT UPDATE(retry_at) ON taxido.identity_rate_limit TO taxido_app;

-- A device that has already signed in keeps its own attempt budget (OWASP device cookies).
-- Only the hash is stored, and it never authenticates anything by itself.
CREATE TABLE taxido.identity_known_device (
    token_hash bytea PRIMARY KEY CHECK (octet_length(token_hash) = 32),
    account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE CASCADE,
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    CHECK (expires_at > created_at)
);
CREATE INDEX identity_known_device_account_idx ON taxido.identity_known_device(account_id, expires_at);
CREATE INDEX identity_known_device_expiry_idx ON taxido.identity_known_device(expires_at);
GRANT SELECT, INSERT, DELETE ON taxido.identity_known_device TO taxido_app;
GRANT UPDATE(expires_at) ON taxido.identity_known_device TO taxido_app;

-- The client's secret for one rotation attempt. It proves that a repeated refresh comes from the
-- device whose response was lost, so that replay of a stolen refresh token still ends the session.
ALTER TABLE taxido.identity_refresh_credential
    ADD COLUMN attempt_hash bytea CHECK (octet_length(attempt_hash) = 32),
    ADD COLUMN successor_id uuid REFERENCES taxido.identity_refresh_credential(id),
    ADD CONSTRAINT identity_refresh_attempt_consumed CHECK (attempt_hash IS NULL OR consumed_at IS NOT NULL);
CREATE INDEX identity_refresh_successor_idx ON taxido.identity_refresh_credential(successor_id)
    WHERE successor_id IS NOT NULL;
GRANT UPDATE(attempt_hash, successor_id) ON taxido.identity_refresh_credential TO taxido_app;

-- One source may still try five codes, but it can no longer use up the code for its owner.
ALTER TABLE taxido.identity_email_verification DROP CONSTRAINT identity_email_verification_failed_attempts_check;
ALTER TABLE taxido.identity_email_verification ADD CONSTRAINT identity_email_verification_failed_attempts_check
    CHECK (failed_attempts BETWEEN 0 AND 10);
