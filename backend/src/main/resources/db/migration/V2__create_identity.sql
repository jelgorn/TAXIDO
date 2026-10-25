CREATE TABLE taxido.identity_account (
    id uuid PRIMARY KEY,
    email_normalized varchar(254) NOT NULL UNIQUE,
    state varchar(24) NOT NULL CHECK (state IN ('PENDING_VERIFICATION', 'ACTIVE', 'DISABLED')),
    created_at timestamptz NOT NULL,
    email_verified_at timestamptz,
    CHECK (email_normalized = lower(btrim(email_normalized)) AND email_normalized <> ''),
    CHECK (state <> 'ACTIVE' OR email_verified_at IS NOT NULL)
);

CREATE TABLE taxido.identity_credentials (
    account_id uuid PRIMARY KEY REFERENCES taxido.identity_account(id) ON DELETE CASCADE,
    password_hash varchar(255) NOT NULL CHECK (password_hash LIKE '{pbkdf2@SpringSecurity_v5_8}%')
);

CREATE TABLE taxido.identity_account_role (
    account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE CASCADE,
    role varchar(16) NOT NULL CHECK (role IN ('CUSTOMER', 'DRIVER', 'ADMIN')),
    PRIMARY KEY (account_id, role)
);

CREATE TABLE taxido.identity_session (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE CASCADE,
    token_hash bytea NOT NULL UNIQUE CHECK (octet_length(token_hash) = 32),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz,
    CHECK (expires_at > created_at),
    CHECK (revoked_at IS NULL OR revoked_at >= created_at)
);
CREATE INDEX identity_session_account_idx ON taxido.identity_session(account_id);
CREATE INDEX identity_session_expiry_idx ON taxido.identity_session(expires_at);

-- One current challenge per account. Queue fields persist a bounded delivery job,
-- never an email body or a plaintext verification token.
CREATE TABLE taxido.identity_email_verification (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL UNIQUE REFERENCES taxido.identity_account(id) ON DELETE CASCADE,
    token_hash bytea NOT NULL UNIQUE CHECK (octet_length(token_hash) = 32),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    consumed_at timestamptz,
    failed_attempts integer NOT NULL DEFAULT 0 CHECK (failed_attempts BETWEEN 0 AND 5),
    send_attempts integer NOT NULL DEFAULT 0 CHECK (send_attempts BETWEEN 0 AND 3),
    next_attempt_at timestamptz,
    last_sent_at timestamptz,
    CHECK (expires_at > created_at),
    CHECK (consumed_at IS NULL OR consumed_at >= created_at)
);
CREATE INDEX identity_email_delivery_idx ON taxido.identity_email_verification(next_attempt_at)
    WHERE consumed_at IS NULL AND next_attempt_at IS NOT NULL;

CREATE TABLE taxido.identity_rate_limit (
    scope varchar(32) NOT NULL CHECK (scope IN (
        'REGISTER_IP', 'REGISTER_EMAIL', 'LOGIN_IP', 'LOGIN_EMAIL', 'VERIFY_IP', 'VERIFY_EMAIL')),
    subject_hash bytea NOT NULL CHECK (octet_length(subject_hash) = 32),
    attempts integer NOT NULL CHECK (attempts BETWEEN 1 AND 10000),
    expires_at timestamptz NOT NULL,
    PRIMARY KEY (scope, subject_hash)
);
CREATE INDEX identity_rate_limit_expiry_idx ON taxido.identity_rate_limit(expires_at);

GRANT SELECT, INSERT, UPDATE ON taxido.identity_account TO taxido_app;
GRANT SELECT, INSERT ON taxido.identity_credentials, taxido.identity_account_role TO taxido_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON taxido.identity_session,
    taxido.identity_email_verification, taxido.identity_rate_limit TO taxido_app;
