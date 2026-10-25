CREATE TABLE taxido.identity_refresh_family (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE CASCADE,
    transport varchar(8) NOT NULL CHECK (transport IN ('MOBILE', 'WEB')),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz,
    UNIQUE (id, account_id),
    CHECK (expires_at > created_at),
    CHECK (revoked_at IS NULL OR revoked_at >= created_at)
);
CREATE INDEX identity_refresh_family_account_idx ON taxido.identity_refresh_family(account_id);
CREATE INDEX identity_refresh_family_expiry_idx ON taxido.identity_refresh_family(expires_at);

CREATE TABLE taxido.identity_refresh_credential (
    id uuid PRIMARY KEY,
    family_id uuid NOT NULL REFERENCES taxido.identity_refresh_family(id) ON DELETE CASCADE,
    token_hash bytea NOT NULL UNIQUE CHECK (octet_length(token_hash) = 32),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    consumed_at timestamptz,
    CHECK (expires_at > created_at),
    CHECK (consumed_at IS NULL OR consumed_at >= created_at)
);
-- Consumed verifiers remain until family retention ends, to detect replay.
CREATE UNIQUE INDEX identity_refresh_one_current_idx ON taxido.identity_refresh_credential(family_id)
    WHERE consumed_at IS NULL;

ALTER TABLE taxido.identity_session ADD COLUMN family_id uuid;
ALTER TABLE taxido.identity_session ADD CONSTRAINT identity_session_family_fk
    FOREIGN KEY (family_id, account_id) REFERENCES taxido.identity_refresh_family(id, account_id) ON DELETE CASCADE;
CREATE INDEX identity_session_family_idx ON taxido.identity_session(family_id);

ALTER TABLE taxido.identity_rate_limit DROP CONSTRAINT identity_rate_limit_scope_check;
ALTER TABLE taxido.identity_rate_limit ADD CONSTRAINT identity_rate_limit_scope_check CHECK (scope IN (
    'REGISTER_IP', 'REGISTER_EMAIL', 'LOGIN_IP', 'LOGIN_EMAIL', 'VERIFY_IP', 'VERIFY_EMAIL', 'REFRESH_IP'));

GRANT SELECT, INSERT, UPDATE, DELETE ON taxido.identity_refresh_family TO taxido_app;
GRANT SELECT, INSERT, UPDATE ON taxido.identity_refresh_credential TO taxido_app;
