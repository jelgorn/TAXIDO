-- Legacy 43-character proofs cannot be upgraded to keyed six-digit codes. Pending accounts remain intact.
DELETE FROM taxido.identity_email_verification;

ALTER TABLE taxido.identity_email_verification
    ADD COLUMN issued_at timestamptz,
    ADD COLUMN last_requested_at timestamptz NOT NULL,
    ADD COLUMN window_expires_at timestamptz NOT NULL,
    ADD COLUMN issued_hashes bytea[] NOT NULL DEFAULT '{}'::bytea[],
    ADD CONSTRAINT identity_verification_window CHECK (window_expires_at>created_at),
    ADD CONSTRAINT identity_verification_history CHECK (cardinality(issued_hashes)<=4 AND array_position(issued_hashes,NULL) IS NULL),
    ADD CONSTRAINT identity_verification_ttl CHECK (issued_at IS NULL OR expires_at=issued_at+interval '10 minutes');

GRANT INSERT(last_requested_at,window_expires_at),
    UPDATE(issued_at,last_requested_at,window_expires_at,issued_hashes)
    ON taxido.identity_email_verification TO taxido_app;
