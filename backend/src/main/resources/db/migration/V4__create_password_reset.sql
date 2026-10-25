CREATE TABLE taxido.identity_password_reset (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL UNIQUE REFERENCES taxido.identity_account(id) ON DELETE CASCADE,
    purpose varchar(24) NOT NULL DEFAULT 'PASSWORD_RESET' CHECK (purpose = 'PASSWORD_RESET'),
    token_hash bytea NOT NULL UNIQUE CHECK (octet_length(token_hash) = 32),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    consumed_at timestamptz,
    failed_attempts integer NOT NULL DEFAULT 0 CHECK (failed_attempts BETWEEN 0 AND 5),
    send_attempts integer NOT NULL DEFAULT 0 CHECK (send_attempts BETWEEN 0 AND 3),
    next_attempt_at timestamptz,
    CHECK (expires_at > created_at),
    CHECK (consumed_at IS NULL OR consumed_at >= created_at)
);
CREATE INDEX identity_password_reset_delivery_idx ON taxido.identity_password_reset(next_attempt_at)
    WHERE consumed_at IS NULL AND next_attempt_at IS NOT NULL;
CREATE INDEX identity_password_reset_expiry_idx ON taxido.identity_password_reset(expires_at);

-- A durable security notice, created in the password-change transaction; no secret/body stored.
CREATE TABLE taxido.identity_password_reset_notice (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE CASCADE,
    created_at timestamptz NOT NULL,
    send_attempts integer NOT NULL DEFAULT 0 CHECK (send_attempts BETWEEN 0 AND 3),
    next_attempt_at timestamptz NOT NULL,
    delivered_at timestamptz
);
CREATE INDEX identity_password_reset_notice_delivery_idx ON taxido.identity_password_reset_notice(next_attempt_at)
    WHERE delivered_at IS NULL;

GRANT SELECT, INSERT, UPDATE, DELETE ON taxido.identity_password_reset,
    taxido.identity_password_reset_notice TO taxido_app;
GRANT UPDATE (password_hash) ON taxido.identity_credentials TO taxido_app;

ALTER TABLE taxido.identity_rate_limit DROP CONSTRAINT identity_rate_limit_scope_check;
ALTER TABLE taxido.identity_rate_limit ADD CONSTRAINT identity_rate_limit_scope_check CHECK (scope IN (
    'REGISTER_IP', 'REGISTER_EMAIL', 'LOGIN_IP', 'LOGIN_EMAIL', 'VERIFY_IP', 'VERIFY_EMAIL', 'REFRESH_IP',
    'RESET_REQUEST_IP', 'RESET_REQUEST_EMAIL', 'RESET_CONFIRM_IP', 'RESET_CONFIRM_TOKEN'));
