-- Role creation is an explicit bootstrap-owner prerequisite; migration is not CREATEROLE.
DO $$ BEGIN
    IF (SELECT count(*) FROM pg_roles WHERE rolname IN ('taxido_role_writer','taxido_admin_provisioner'))<>2 THEN
        RAISE EXCEPTION 'Run prepare-v20-roles.sql with the bootstrap owner before V20';
    END IF;
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname IN ('taxido_role_writer','taxido_admin_provisioner')
        AND (rolcanlogin OR rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls))
        OR pg_has_role('taxido_app','taxido_migration','MEMBER')
        OR pg_has_role('taxido_app','taxido_role_writer','MEMBER')
        OR pg_has_role('taxido_app','taxido_admin_provisioner','MEMBER')
        OR pg_has_role('taxido_admin_provisioner','taxido_role_writer','MEMBER') THEN
        RAISE EXCEPTION 'Unsafe provisioning attributes or memberships';
    END IF;
END $$;

REVOKE INSERT,UPDATE,DELETE ON taxido.application_metadata FROM taxido_app;
REVOKE INSERT ON taxido.identity_account_role,taxido.identity_role_grant_audit FROM taxido_app;
REVOKE INSERT,UPDATE ON taxido.identity_account,taxido.identity_session,taxido.identity_email_verification,
    taxido.identity_refresh_family,taxido.identity_refresh_credential,taxido.identity_password_reset,
    taxido.identity_password_reset_notice FROM taxido_app;
REVOKE UPDATE ON taxido.identity_rate_limit FROM taxido_app;

GRANT INSERT(id,email_normalized,state,created_at),UPDATE(state,email_verified_at) ON taxido.identity_account TO taxido_app;
GRANT INSERT(id,account_id,token_hash,created_at,expires_at,family_id),UPDATE(revoked_at) ON taxido.identity_session TO taxido_app;
GRANT INSERT(id,account_id,transport,created_at,expires_at),UPDATE(revoked_at) ON taxido.identity_refresh_family TO taxido_app;
GRANT INSERT(id,family_id,token_hash,created_at,expires_at),UPDATE(consumed_at) ON taxido.identity_refresh_credential TO taxido_app;
GRANT INSERT(id,account_id,token_hash,created_at,expires_at,next_attempt_at),
    UPDATE(token_hash,created_at,expires_at,consumed_at,failed_attempts,send_attempts,next_attempt_at,last_sent_at)
    ON taxido.identity_email_verification TO taxido_app;
GRANT UPDATE(attempts,expires_at) ON taxido.identity_rate_limit TO taxido_app;
GRANT INSERT(id,account_id,token_hash,created_at,expires_at,next_attempt_at),
    UPDATE(token_hash,consumed_at,failed_attempts,send_attempts,next_attempt_at) ON taxido.identity_password_reset TO taxido_app;
GRANT INSERT(id,account_id,created_at,next_attempt_at),UPDATE(send_attempts,next_attempt_at,delivered_at)
    ON taxido.identity_password_reset_notice TO taxido_app;

-- An isolated NOLOGIN function owner, never inherited by runtime/provisioning logins.
GRANT USAGE,CREATE ON SCHEMA taxido TO taxido_role_writer;
GRANT USAGE ON SCHEMA taxido TO taxido_admin_provisioner;
GRANT SELECT(id,email_normalized,state,email_verified_at),UPDATE(state) ON taxido.identity_account TO taxido_role_writer;
GRANT SELECT,INSERT ON taxido.identity_account_role TO taxido_role_writer;
GRANT INSERT ON taxido.identity_role_grant_audit TO taxido_role_writer;

CREATE FUNCTION taxido.grant_customer_role(target_uuid uuid) RETURNS void
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, taxido, pg_temp AS $$
    INSERT INTO taxido.identity_account_role(account_id,role) VALUES (target_uuid,'CUSTOMER');
$$;

CREATE FUNCTION taxido.grant_driver_role(target_uuid uuid,actor_uuid uuid,grant_at timestamptz) RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, taxido, pg_temp AS $$
BEGIN
    -- Account first; revalidate the actor after any wait on the target account.
    PERFORM 1 FROM taxido.identity_account WHERE id=target_uuid AND state='ACTIVE' AND email_verified_at IS NOT NULL FOR NO KEY UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'An active verified target is required' USING ERRCODE='42501'; END IF;
    IF NOT EXISTS (SELECT 1 FROM taxido.identity_account a JOIN taxido.identity_account_role r ON r.account_id=a.id
        WHERE a.id=actor_uuid AND a.state='ACTIVE' AND a.email_verified_at IS NOT NULL AND r.role='ADMIN') THEN
        RAISE EXCEPTION 'An active administrator actor is required' USING ERRCODE='42501';
    END IF;
    IF grant_at IS NULL OR NOT isfinite(grant_at) THEN RAISE EXCEPTION 'A finite grant time is required' USING ERRCODE='23514'; END IF;
    INSERT INTO taxido.identity_account_role(account_id,role) VALUES (target_uuid,'DRIVER') ON CONFLICT DO NOTHING;
    IF FOUND THEN
        INSERT INTO taxido.identity_role_grant_audit(id,target_account_id,role,actor_account_id,source,occurred_at)
        VALUES (pg_catalog.gen_random_uuid(),target_uuid,'DRIVER',actor_uuid,'ADMIN_ONBOARDING',grant_at);
    END IF;
END $$;

CREATE FUNCTION taxido.bootstrap_initial_admin(normalized_email text) RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, taxido, pg_temp AS $$
DECLARE target_uuid uuid;
BEGIN
    IF NOT pg_has_role(session_user,'taxido_admin_provisioner','MEMBER')
        OR pg_has_role(session_user,'taxido_migration','MEMBER') OR pg_has_role(session_user,'taxido_role_writer','MEMBER')
        OR NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname=session_user AND rolcanlogin
            AND NOT rolsuper AND NOT rolcreatedb AND NOT rolcreaterole AND NOT rolreplication AND NOT rolbypassrls) THEN
        RAISE EXCEPTION 'A dedicated provisioning principal is required' USING ERRCODE='42501';
    END IF;
    IF current_database() !~ '^[a-z][a-z0-9_]{0,56}_local$' THEN
        RAISE EXCEPTION 'Initial ADMIN bootstrap is restricted to explicit local databases' USING ERRCODE='55000';
    END IF;
    -- Preserve the existing local first-admin serialization policy, outside public runtime startup.
    PERFORM pg_advisory_xact_lock(728104891214::bigint);
    IF EXISTS (SELECT 1 FROM taxido.identity_account_role WHERE role='ADMIN') THEN
        RAISE EXCEPTION 'An administrator already exists' USING ERRCODE='55000';
    END IF;
    SELECT id INTO target_uuid FROM taxido.identity_account WHERE email_normalized=normalized_email
        AND state='ACTIVE' AND email_verified_at IS NOT NULL FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'A verified active account is required' USING ERRCODE='55000'; END IF;
    INSERT INTO taxido.identity_account_role(account_id,role) VALUES (target_uuid,'ADMIN');
    INSERT INTO taxido.identity_role_grant_audit(id,target_account_id,role,actor_account_id,source,occurred_at)
    VALUES (pg_catalog.gen_random_uuid(),target_uuid,'ADMIN',NULL,'LOCAL_BOOTSTRAP',clock_timestamp());
    RETURN target_uuid;
END $$;

REVOKE ALL ON FUNCTION taxido.grant_customer_role(uuid),taxido.grant_driver_role(uuid,uuid,timestamptz),
    taxido.bootstrap_initial_admin(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION taxido.grant_customer_role(uuid),taxido.grant_driver_role(uuid,uuid,timestamptz) TO taxido_app;
GRANT EXECUTE ON FUNCTION taxido.bootstrap_initial_admin(text) TO taxido_admin_provisioner;
ALTER FUNCTION taxido.grant_customer_role(uuid) OWNER TO taxido_role_writer;
ALTER FUNCTION taxido.grant_driver_role(uuid,uuid,timestamptz) OWNER TO taxido_role_writer;
ALTER FUNCTION taxido.bootstrap_initial_admin(text) OWNER TO taxido_role_writer;
REVOKE CREATE ON SCHEMA taxido FROM taxido_role_writer;
