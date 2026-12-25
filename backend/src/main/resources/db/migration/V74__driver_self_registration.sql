-- Self-service driver profile. Completing it grants the DRIVER role with a PENDING driver profile only;
-- approval, ONLINE and dispatch conditions are unchanged.
CREATE TABLE taxido.driver_registration (
    account_id uuid PRIMARY KEY REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    first_name varchar(50) CHECK (first_name IS NULL OR (first_name=btrim(first_name) AND first_name<>'' AND first_name !~ '[[:cntrl:]]')),
    last_name varchar(49) CHECK (last_name IS NULL OR (last_name=btrim(last_name) AND last_name<>'' AND last_name !~ '[[:cntrl:]]')),
    phone varchar(16) CHECK (phone ~ '^\+[1-9][0-9]{7,14}$'),
    terms_accepted_at timestamptz,
    vehicle_brand varchar(100) CHECK (vehicle_brand IS NULL OR (vehicle_brand=btrim(vehicle_brand) AND vehicle_brand<>'' AND vehicle_brand !~ '[[:cntrl:]]')),
    vehicle_model varchar(100) CHECK (vehicle_model IS NULL OR (vehicle_model=btrim(vehicle_model) AND vehicle_model<>'' AND vehicle_model !~ '[[:cntrl:]]')),
    vehicle_year integer CHECK (vehicle_year BETWEEN 1950 AND 2100),
    vehicle_color varchar(80) CHECK (vehicle_color IS NULL OR (vehicle_color=btrim(vehicle_color) AND vehicle_color<>'' AND vehicle_color !~ '[[:cntrl:]]')),
    vehicle_plate varchar(10) CHECK (vehicle_plate ~ '^[A-Z0-9]{5,10}$'),
    vehicle_seats integer CHECK (vehicle_seats BETWEEN 1 AND 8),
    upload_window_started_at timestamptz,
    upload_count integer NOT NULL DEFAULT 0 CHECK (upload_count >= 0),
    completed_at timestamptz,
    updated_at timestamptz NOT NULL,
    CHECK (completed_at IS NULL OR num_nulls(first_name,last_name,phone,terms_accepted_at,
        vehicle_brand,vehicle_model,vehicle_year,vehicle_color,vehicle_plate,vehicle_seats)=0)
);
-- Only the server-generated name of a re-encoded image; the bytes live in private storage outside the database.
CREATE TABLE taxido.driver_registration_file (
    account_id uuid NOT NULL REFERENCES taxido.driver_registration(account_id) ON DELETE RESTRICT,
    kind varchar(16) NOT NULL CHECK (kind IN ('PROFILE','LICENCE_FRONT','LICENCE_BACK','VEHICLE')),
    file_id uuid NOT NULL UNIQUE,
    uploaded_at timestamptz NOT NULL,
    PRIMARY KEY (account_id,kind)
);
GRANT SELECT,INSERT ON taxido.driver_registration,taxido.driver_registration_file TO taxido_app;
GRANT UPDATE(first_name,last_name,phone,terms_accepted_at,vehicle_brand,vehicle_model,vehicle_year,vehicle_color,
    vehicle_plate,vehicle_seats,upload_window_started_at,upload_count,completed_at,updated_at)
    ON taxido.driver_registration TO taxido_app;
GRANT UPDATE(file_id,uploaded_at) ON taxido.driver_registration_file TO taxido_app;
GRANT SELECT(account_id,completed_at) ON taxido.driver_registration TO taxido_role_writer;

ALTER TABLE taxido.identity_role_grant_audit DROP CONSTRAINT identity_role_grant_audit_check;
ALTER TABLE taxido.identity_role_grant_audit ADD CONSTRAINT identity_role_grant_audit_check
    CHECK ((source='ADMIN_ONBOARDING' AND role='DRIVER' AND actor_account_id IS NOT NULL)
        OR (source='LOCAL_BOOTSTRAP' AND role='ADMIN' AND actor_account_id IS NULL)
        OR (source='SELF_REGISTRATION' AND role='DRIVER' AND actor_account_id=target_account_id));

GRANT CREATE ON SCHEMA taxido TO taxido_role_writer;
CREATE FUNCTION taxido.grant_registered_driver_role(target_uuid uuid,grant_at timestamptz) RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, taxido, pg_temp AS $$
BEGIN
    PERFORM 1 FROM taxido.identity_account WHERE id=target_uuid AND state='ACTIVE' AND email_verified_at IS NOT NULL FOR NO KEY UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'An active verified target is required' USING ERRCODE='42501'; END IF;
    IF NOT EXISTS (SELECT 1 FROM taxido.driver_registration WHERE account_id=target_uuid AND completed_at IS NOT NULL) THEN
        RAISE EXCEPTION 'A completed driver registration is required' USING ERRCODE='42501';
    END IF;
    IF grant_at IS NULL OR NOT isfinite(grant_at) THEN RAISE EXCEPTION 'A finite grant time is required' USING ERRCODE='23514'; END IF;
    INSERT INTO taxido.identity_account_role(account_id,role) VALUES (target_uuid,'DRIVER') ON CONFLICT DO NOTHING;
    IF FOUND THEN
        INSERT INTO taxido.identity_role_grant_audit(id,target_account_id,role,actor_account_id,source,occurred_at)
        VALUES (pg_catalog.gen_random_uuid(),target_uuid,'DRIVER',target_uuid,'SELF_REGISTRATION',grant_at);
    END IF;
END $$;
REVOKE ALL ON FUNCTION taxido.grant_registered_driver_role(uuid,timestamptz) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION taxido.grant_registered_driver_role(uuid,timestamptz) TO taxido_app;
ALTER FUNCTION taxido.grant_registered_driver_role(uuid,timestamptz) OWNER TO taxido_role_writer;
REVOKE CREATE ON SCHEMA taxido FROM taxido_role_writer;
