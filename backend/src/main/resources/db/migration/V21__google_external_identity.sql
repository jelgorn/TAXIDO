CREATE TABLE taxido.identity_external_identity (
    provider varchar(16) NOT NULL CHECK (provider='GOOGLE'),
    subject varchar(255) COLLATE "C" NOT NULL CHECK (subject ~ '^[!-~]{1,255}$'),
    account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE CASCADE,
    created_at timestamptz NOT NULL,
    last_authenticated_at timestamptz NOT NULL,
    PRIMARY KEY (provider,subject),
    UNIQUE (account_id,provider),
    CHECK (last_authenticated_at >= created_at)
);

CREATE TABLE taxido.identity_auth_method_audit (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES taxido.identity_account(id),
    provider varchar(16) NOT NULL CHECK (provider='GOOGLE'),
    subject_hash bytea NOT NULL CHECK (octet_length(subject_hash)=32),
    event varchar(24) NOT NULL CHECK (event IN ('ACCOUNT_CREATED','LOGIN','LINKED','UNLINKED')),
    occurred_at timestamptz NOT NULL
);
CREATE INDEX identity_auth_method_audit_account_idx ON taxido.identity_auth_method_audit(account_id,occurred_at);

-- Short-lived server-side Spring authorization requests, not Google access/refresh tokens.
-- Browser binding/start ticket and the state lookup key are hashes; the ephemeral Spring request also contains state.
-- Callback claims the row atomically; completion clears the request and expiry removes the ledger.
CREATE TABLE taxido.identity_oauth_transaction (
    id uuid PRIMARY KEY,
    ticket_hash bytea NOT NULL UNIQUE CHECK (octet_length(ticket_hash)=32),
    browser_hash bytea NOT NULL CHECK (octet_length(browser_hash)=32),
    intent varchar(8) NOT NULL CHECK (intent IN ('LOGIN','LINK')),
    account_id uuid REFERENCES taxido.identity_account(id) ON DELETE CASCADE,
    session_id uuid REFERENCES taxido.identity_session(id) ON DELETE CASCADE,
    return_to varchar(256) NOT NULL,
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    started_at timestamptz,
    consumed_at timestamptz,
    completed_at timestamptz,
    issued_session_id uuid REFERENCES taxido.identity_session(id) ON DELETE CASCADE,
    state_hash bytea UNIQUE CHECK (octet_length(state_hash)=32),
    authorization_request jsonb,
    CHECK (expires_at>created_at AND expires_at<=created_at+interval '5 minutes'),
    CHECK ((intent='LOGIN' AND account_id IS NULL AND session_id IS NULL)
        OR (intent='LINK' AND account_id IS NOT NULL AND session_id IS NOT NULL)),
    CHECK (authorization_request IS NULL OR state_hash IS NOT NULL),
    CHECK (completed_at IS NULL OR consumed_at IS NOT NULL)
);
CREATE INDEX identity_oauth_expiry_idx ON taxido.identity_oauth_transaction(expires_at);

GRANT SELECT,DELETE ON taxido.identity_external_identity TO taxido_app;
GRANT INSERT(provider,subject,account_id,created_at,last_authenticated_at),UPDATE(last_authenticated_at)
    ON taxido.identity_external_identity TO taxido_app;
GRANT SELECT,INSERT ON taxido.identity_auth_method_audit TO taxido_app;
GRANT SELECT,DELETE ON taxido.identity_oauth_transaction TO taxido_app;
GRANT INSERT(id,ticket_hash,browser_hash,intent,account_id,session_id,return_to,created_at,expires_at),
    UPDATE(started_at,state_hash,authorization_request,consumed_at,completed_at,issued_session_id)
    ON taxido.identity_oauth_transaction TO taxido_app;

ALTER TABLE taxido.identity_rate_limit DROP CONSTRAINT identity_rate_limit_scope_check;
ALTER TABLE taxido.identity_rate_limit ADD CONSTRAINT identity_rate_limit_scope_check CHECK (scope IN (
    'REGISTER_IP','REGISTER_EMAIL','LOGIN_IP','LOGIN_EMAIL','VERIFY_IP','VERIFY_EMAIL','REFRESH_IP',
    'RESET_REQUEST_IP','RESET_REQUEST_EMAIL','RESET_CONFIRM_IP','RESET_CONFIRM_TOKEN',
    'REAUTH_IP','REAUTH_EMAIL','GOOGLE_IP'));
