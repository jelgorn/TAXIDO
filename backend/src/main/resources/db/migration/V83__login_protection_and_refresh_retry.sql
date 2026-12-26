-- Wrong passwords are counted apart from request frequency; retry_at is the progressive delay.
ALTER TABLE taxido.identity_rate_limit ADD COLUMN retry_at timestamptz;
ALTER TABLE taxido.identity_rate_limit DROP CONSTRAINT identity_rate_limit_scope_check;
ALTER TABLE taxido.identity_rate_limit ADD CONSTRAINT identity_rate_limit_scope_check CHECK (scope IN (
    'REGISTER_IP','REGISTER_EMAIL','LOGIN_IP','LOGIN_EMAIL','VERIFY_IP','VERIFY_EMAIL','REFRESH_IP',
    'RESET_REQUEST_IP','RESET_REQUEST_EMAIL','RESET_CONFIRM_IP','RESET_CONFIRM_TOKEN',
    'REAUTH_IP','REAUTH_EMAIL','GOOGLE_IP','GOOGLE_QUOTE_ACCOUNT',
    'REGISTER_SOURCE','VERIFY_SOURCE','RESET_REQUEST_SOURCE',
    'LOGIN_FAILED_IP','LOGIN_FAILED_SOURCE','LOGIN_FAILED_DEVICE','LOGIN_FAILED_ACCOUNT','REFRESH_FAILED_IP',
    'REGISTER_ADDRESS_HOUR','REGISTER_ADDRESS_DAY','REGISTER_ALL','REGISTER_NOTICE','COMPLETE_IP','COMPLETE_SOURCE','RESET_MAIL_ALL'));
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

-- Registration: the e-mail address is proved first and the account is created last. A registration belongs to
-- whoever started it, so a stranger's attempt for the same address has its own code and cannot touch this one.
-- Neither the code nor the two secrets are stored in the clear, and a row never authenticates anybody.
CREATE TABLE taxido.identity_registration (
    id uuid PRIMARY KEY,
    email_normalized varchar(254) NOT NULL
        CHECK (email_normalized = lower(btrim(email_normalized)) AND email_normalized <> ''),
    session_hash bytea NOT NULL UNIQUE CHECK (octet_length(session_hash) = 32),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    requested_at timestamptz NOT NULL,
    next_attempt_at timestamptz,
    send_attempts integer NOT NULL DEFAULT 0 CHECK (send_attempts BETWEEN 0 AND 5),
    code_hash bytea CHECK (octet_length(code_hash) = 32),
    code_expires_at timestamptz,
    failed_attempts integer NOT NULL DEFAULT 0 CHECK (failed_attempts BETWEEN 0 AND 5),
    grant_hash bytea UNIQUE CHECK (octet_length(grant_hash) = 32),
    grant_expires_at timestamptz,
    completed_at timestamptz,
    CHECK (expires_at > created_at),
    CHECK ((code_hash IS NULL) = (code_expires_at IS NULL)),
    CHECK ((grant_hash IS NULL) = (grant_expires_at IS NULL)),
    CHECK (code_hash IS NULL OR grant_hash IS NULL),
    CHECK (completed_at IS NULL OR grant_hash IS NULL AND code_hash IS NULL AND next_attempt_at IS NULL)
);
CREATE INDEX identity_registration_delivery_idx ON taxido.identity_registration(next_attempt_at)
    WHERE next_attempt_at IS NOT NULL;
CREATE INDEX identity_registration_expiry_idx ON taxido.identity_registration(expires_at);
GRANT SELECT, DELETE, INSERT(id, email_normalized, session_hash, created_at, expires_at, requested_at, next_attempt_at),
    UPDATE(requested_at, next_attempt_at, send_attempts, code_hash, code_expires_at, failed_attempts,
        grant_hash, grant_expires_at, completed_at)
    ON taxido.identity_registration TO taxido_app;

-- Accounts that never proved their address were created by the old registration with a password anybody could choose.
-- They never had a session, a ride or a payment; their credentials, roles and tokens go with them.
DELETE FROM taxido.driver_registration WHERE account_id IN
    (SELECT id FROM taxido.identity_account WHERE state = 'PENDING_VERIFICATION' AND email_verified_at IS NULL)
    AND account_id NOT IN (SELECT account_id FROM taxido.driver_registration_file);
DELETE FROM taxido.identity_account a WHERE a.state = 'PENDING_VERIFICATION' AND a.email_verified_at IS NULL
    AND NOT EXISTS (SELECT 1 FROM taxido.identity_account_role r WHERE r.account_id = a.id AND r.role <> 'CUSTOMER')
    AND NOT EXISTS (SELECT 1 FROM taxido.customer_profile p WHERE p.account_id = a.id)
    AND NOT EXISTS (SELECT 1 FROM taxido.driver_registration d WHERE d.account_id = a.id);
-- Anything else in that state is unexpected: keep the row for its history, but nobody can sign in to it.
DELETE FROM taxido.identity_credentials WHERE account_id IN
    (SELECT id FROM taxido.identity_account WHERE state = 'PENDING_VERIFICATION');
DELETE FROM taxido.identity_session WHERE account_id IN
    (SELECT id FROM taxido.identity_account WHERE state = 'PENDING_VERIFICATION');
DELETE FROM taxido.identity_refresh_family WHERE account_id IN
    (SELECT id FROM taxido.identity_account WHERE state = 'PENDING_VERIFICATION');
UPDATE taxido.identity_account SET state = 'DISABLED' WHERE state = 'PENDING_VERIFICATION';

DROP FUNCTION taxido.correct_pending_email(uuid, text);
DROP TABLE taxido.identity_email_verification;
ALTER TABLE taxido.identity_account DROP CONSTRAINT identity_account_state_check;
ALTER TABLE taxido.identity_account ADD CONSTRAINT identity_account_state_check CHECK (state IN ('ACTIVE', 'DISABLED'));
GRANT INSERT(email_verified_at) ON taxido.identity_account TO taxido_app;
