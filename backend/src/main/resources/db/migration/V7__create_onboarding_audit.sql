ALTER TABLE taxido.driver_profile DROP CONSTRAINT driver_profile_approval_status_check;
ALTER TABLE taxido.driver_profile ADD CONSTRAINT driver_profile_approval_status_check
    CHECK (approval_status IN ('PENDING', 'APPROVED', 'REJECTED', 'SUSPENDED'));
ALTER TABLE taxido.vehicle DROP CONSTRAINT vehicle_approval_status_check;
ALTER TABLE taxido.vehicle ADD CONSTRAINT vehicle_approval_status_check
    CHECK (approval_status IN ('PENDING', 'APPROVED', 'REJECTED', 'SUSPENDED'));

CREATE TABLE taxido.identity_role_grant_audit (
    id uuid PRIMARY KEY,
    target_account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    role varchar(16) NOT NULL CHECK (role IN ('DRIVER','ADMIN')),
    actor_account_id uuid REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    source varchar(24) NOT NULL,
    occurred_at timestamptz NOT NULL,
    CHECK ((source='ADMIN_ONBOARDING' AND role='DRIVER' AND actor_account_id IS NOT NULL)
        OR (source='LOCAL_BOOTSTRAP' AND role='ADMIN' AND actor_account_id IS NULL))
);
CREATE INDEX identity_role_grant_target_idx ON taxido.identity_role_grant_audit(target_account_id, occurred_at, id);

CREATE TABLE taxido.driver_administration_audit (
    id uuid PRIMARY KEY,
    driver_id uuid NOT NULL REFERENCES taxido.driver_profile(id) ON DELETE RESTRICT,
    operation varchar(24) NOT NULL CHECK (operation IN ('CREATE','APPROVE','REJECT','SUSPEND','ONLINE_CHANGED','ASSIGN_VEHICLE','END_ASSIGNMENT')),
    previous_state varchar(16) CHECK (previous_state IN ('PENDING','APPROVED','REJECTED','SUSPENDED')),
    new_state varchar(16) NOT NULL CHECK (new_state IN ('PENDING','APPROVED','REJECTED','SUSPENDED')),
    previous_online boolean,
    new_online boolean NOT NULL,
    actor_account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    occurred_at timestamptz NOT NULL,
    reason varchar(500),
    vehicle_id uuid REFERENCES taxido.vehicle(id) ON DELETE RESTRICT,
    assignment_id uuid REFERENCES taxido.driver_vehicle_assignment(id) ON DELETE RESTRICT,
    CHECK (reason IS NULL OR (reason=btrim(reason) AND reason<>'' AND reason !~ '[[:cntrl:]]')),
    CHECK (operation NOT IN ('REJECT','SUSPEND') OR reason IS NOT NULL)
);
CREATE INDEX driver_administration_history_idx ON taxido.driver_administration_audit(driver_id, occurred_at, id);

CREATE TABLE taxido.vehicle_administration_audit (
    id uuid PRIMARY KEY,
    vehicle_id uuid NOT NULL REFERENCES taxido.vehicle(id) ON DELETE RESTRICT,
    operation varchar(24) NOT NULL CHECK (operation IN ('CREATE','APPROVE','REJECT','SUSPEND','ACTIVITY_CHANGED')),
    previous_state varchar(16) CHECK (previous_state IN ('PENDING','APPROVED','REJECTED','SUSPENDED')),
    new_state varchar(16) NOT NULL CHECK (new_state IN ('PENDING','APPROVED','REJECTED','SUSPENDED')),
    previous_active boolean,
    new_active boolean NOT NULL,
    actor_account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    occurred_at timestamptz NOT NULL,
    reason varchar(500),
    CHECK (reason IS NULL OR (reason=btrim(reason) AND reason<>'' AND reason !~ '[[:cntrl:]]')),
    CHECK (operation NOT IN ('REJECT','SUSPEND') OR reason IS NOT NULL)
);
CREATE INDEX vehicle_administration_history_idx ON taxido.vehicle_administration_audit(vehicle_id, occurred_at, id);

GRANT SELECT, INSERT ON taxido.identity_role_grant_audit, taxido.driver_administration_audit,
    taxido.vehicle_administration_audit TO taxido_app;
