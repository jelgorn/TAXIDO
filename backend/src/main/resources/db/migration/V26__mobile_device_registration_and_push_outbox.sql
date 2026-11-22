-- Routing secrets are AES-GCM ciphertext; hashes support equality without plaintext indexes.
ALTER TABLE taxido.driver_profile ADD CONSTRAINT driver_device_account_key UNIQUE(id,account_id);
CREATE TABLE taxido.mobile_device_registration (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES taxido.identity_account(id),
    driver_id uuid NOT NULL REFERENCES taxido.driver_profile(id),
    family_id uuid REFERENCES taxido.identity_refresh_family(id) ON DELETE SET NULL,
    application_id varchar(80) NOT NULL CHECK (application_id IN ('eu.taxido.mobile','eu.taxido.mobile.debug')),
    environment varchar(16) NOT NULL CHECK (environment IN ('test','staging','production')),
    platform varchar(8) NOT NULL DEFAULT 'ANDROID' CHECK (platform='ANDROID'),
    installation_id uuid NOT NULL,
    installation_secret_hash varchar(64) NOT NULL CHECK (installation_secret_hash ~ '^[a-f0-9]{64}$'),
    context_id uuid NOT NULL,
    notifications_enabled boolean NOT NULL,
    generation bigint NOT NULL CHECK (generation>0),
    token_hash varchar(64) NOT NULL CHECK (token_hash ~ '^[a-f0-9]{64}$'),
    token_ciphertext bytea NOT NULL CHECK (octet_length(token_ciphertext) BETWEEN 30 AND 8192),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    last_seen_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    revoked_at timestamptz,
    FOREIGN KEY(driver_id,account_id) REFERENCES taxido.driver_profile(id,account_id),
    CHECK (isfinite(created_at) AND isfinite(updated_at) AND isfinite(last_seen_at) AND (revoked_at IS NULL OR isfinite(revoked_at)))
);
CREATE UNIQUE INDEX mobile_device_installation ON taxido.mobile_device_registration(application_id,environment,installation_id);
CREATE UNIQUE INDEX mobile_device_active_token ON taxido.mobile_device_registration(token_hash) WHERE revoked_at IS NULL;
CREATE INDEX mobile_device_owner ON taxido.mobile_device_registration(account_id) WHERE revoked_at IS NULL;
CREATE TABLE taxido.push_event (
    id uuid PRIMARY KEY,
    offer_id uuid NOT NULL UNIQUE REFERENCES taxido.dispatch_offer(id),
    driver_id uuid NOT NULL REFERENCES taxido.driver_profile(id),
    event_type varchar(24) NOT NULL DEFAULT 'OFFER_AVAILABLE' CHECK (event_type='OFFER_AVAILABLE'),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    expires_at timestamptz NOT NULL CHECK (isfinite(expires_at)),
    FOREIGN KEY(offer_id,driver_id) REFERENCES taxido.dispatch_offer(id,driver_id)
);
CREATE TABLE taxido.push_delivery (
    id uuid PRIMARY KEY,
    event_id uuid NOT NULL REFERENCES taxido.push_event(id) ON DELETE CASCADE,
    registration_id uuid NOT NULL REFERENCES taxido.mobile_device_registration(id),
    registration_generation bigint NOT NULL,
    status varchar(24) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','CLAIMED','ACCEPTED','STALE','EXPIRED','TERMINAL','EXHAUSTED')),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 10),
    next_attempt_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    claim_owner uuid,
    generation bigint NOT NULL DEFAULT 0,
    lease_until timestamptz,
    outcome varchar(32) CHECK (outcome ~ '^[A-Z_]{1,32}$'),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE(event_id,registration_id),
    CHECK ((claim_owner IS NULL)=(lease_until IS NULL)),
    CHECK ((status='CLAIMED')=(claim_owner IS NOT NULL))
);
CREATE INDEX push_delivery_due ON taxido.push_delivery(next_attempt_at) WHERE status IN ('PENDING','CLAIMED');
-- One shared pacing/circuit row bounds egress across JVMs, including provider cooldowns.
CREATE TABLE taxido.push_pacing (id smallint PRIMARY KEY CHECK (id=1),next_send_at timestamptz NOT NULL DEFAULT clock_timestamp());
INSERT INTO taxido.push_pacing(id) VALUES (1);
GRANT SELECT ON taxido.mobile_device_registration,taxido.push_event,taxido.push_delivery TO taxido_app;
GRANT INSERT(id,account_id,driver_id,family_id,application_id,environment,installation_id,context_id,generation,token_hash,token_ciphertext,notifications_enabled,installation_secret_hash) ON taxido.mobile_device_registration TO taxido_app;
GRANT INSERT(id,offer_id,driver_id,expires_at) ON taxido.push_event TO taxido_app;
GRANT INSERT(id,event_id,registration_id,registration_generation) ON taxido.push_delivery TO taxido_app;
GRANT UPDATE(account_id,driver_id,family_id,context_id,notifications_enabled,generation,token_hash,token_ciphertext,updated_at,last_seen_at,revoked_at) ON taxido.mobile_device_registration TO taxido_app;
GRANT UPDATE(status,attempts,next_attempt_at,claim_owner,generation,lease_until,outcome,updated_at) ON taxido.push_delivery TO taxido_app;
GRANT SELECT,UPDATE(next_send_at) ON taxido.push_pacing TO taxido_app;
-- Fixed SQL, fixed search_path, bounded batches. Runtime has no general DELETE privilege.
CREATE FUNCTION taxido.cleanup_mobile_push() RETURNS integer LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,taxido,pg_temp AS $$
DECLARE removed integer;
BEGIN
    DELETE FROM taxido.push_event WHERE id IN (SELECT id FROM taxido.push_event WHERE expires_at<clock_timestamp()-interval '7 days' ORDER BY expires_at LIMIT 500);
    GET DIAGNOSTICS removed=ROW_COUNT;
    UPDATE taxido.mobile_device_registration SET revoked_at=clock_timestamp(),token_ciphertext=decode(repeat('00',30),'hex'),updated_at=clock_timestamp()
      WHERE id IN (SELECT id FROM taxido.mobile_device_registration WHERE revoked_at IS NULL AND last_seen_at<clock_timestamp()-interval '30 days' LIMIT 500);
    DELETE FROM taxido.mobile_device_registration WHERE id IN (SELECT d.id FROM taxido.mobile_device_registration d WHERE d.revoked_at<clock_timestamp()-interval '30 days' AND NOT EXISTS (SELECT 1 FROM taxido.push_delivery p WHERE p.registration_id=d.id) LIMIT 500);
    RETURN removed;
END $$;
REVOKE ALL ON FUNCTION taxido.cleanup_mobile_push() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION taxido.cleanup_mobile_push() TO taxido_app;
