CREATE TABLE taxido.fleet (
    id uuid PRIMARY KEY,
    name varchar(160) NOT NULL CHECK (name=btrim(name) AND name<>'' AND name !~ '[[:cntrl:]]'),
    active boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL CHECK (updated_at>=created_at)
);
CREATE TABLE taxido.fleet_membership (
    id uuid PRIMARY KEY,
    fleet_id uuid NOT NULL REFERENCES taxido.fleet(id) ON DELETE RESTRICT,
    account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    role varchar(16) NOT NULL CHECK (role IN ('MEMBER','MANAGER')),
    started_by uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    started_at timestamptz NOT NULL,
    ended_by uuid REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    ended_at timestamptz,
    CHECK ((ended_by IS NULL)=(ended_at IS NULL)),
    CHECK (ended_at IS NULL OR ended_at>=started_at)
);
CREATE UNIQUE INDEX fleet_membership_current_idx ON taxido.fleet_membership(fleet_id,account_id) WHERE ended_at IS NULL;
CREATE INDEX fleet_membership_actor_idx ON taxido.fleet_membership(account_id,fleet_id) WHERE ended_at IS NULL;
CREATE INDEX fleet_membership_history_idx ON taxido.fleet_membership(fleet_id,started_at,id);
CREATE TABLE taxido.fleet_driver_affiliation (
    id uuid PRIMARY KEY,
    fleet_id uuid NOT NULL REFERENCES taxido.fleet(id) ON DELETE RESTRICT,
    driver_id uuid NOT NULL REFERENCES taxido.driver_profile(id) ON DELETE RESTRICT,
    started_by uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    started_at timestamptz NOT NULL,
    ended_by uuid REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    ended_at timestamptz,
    CHECK ((ended_by IS NULL)=(ended_at IS NULL)),
    CHECK (ended_at IS NULL OR ended_at>=started_at)
);
CREATE UNIQUE INDEX fleet_driver_current_idx ON taxido.fleet_driver_affiliation(driver_id) WHERE ended_at IS NULL;
CREATE INDEX fleet_driver_history_idx ON taxido.fleet_driver_affiliation(fleet_id,started_at,id);
CREATE TABLE taxido.fleet_vehicle_affiliation (
    id uuid PRIMARY KEY,
    fleet_id uuid NOT NULL REFERENCES taxido.fleet(id) ON DELETE RESTRICT,
    vehicle_id uuid NOT NULL REFERENCES taxido.vehicle(id) ON DELETE RESTRICT,
    started_by uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    started_at timestamptz NOT NULL,
    ended_by uuid REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    ended_at timestamptz,
    CHECK ((ended_by IS NULL)=(ended_at IS NULL)),
    CHECK (ended_at IS NULL OR ended_at>=started_at)
);
CREATE UNIQUE INDEX fleet_vehicle_current_idx ON taxido.fleet_vehicle_affiliation(vehicle_id) WHERE ended_at IS NULL;
CREATE INDEX fleet_vehicle_history_idx ON taxido.fleet_vehicle_affiliation(fleet_id,started_at,id);
CREATE TABLE taxido.fleet_audit (
    id uuid PRIMARY KEY,
    fleet_id uuid NOT NULL REFERENCES taxido.fleet(id) ON DELETE RESTRICT,
    operation varchar(24) NOT NULL CHECK (operation IN ('CREATE','ACTIVATE','DEACTIVATE','MEMBER_ADDED','MEMBERSHIP_ENDED',
        'MANAGER_GRANTED','MANAGER_REVOKED','DRIVER_ADDED','DRIVER_ENDED','VEHICLE_ADDED','VEHICLE_ENDED')),
    target_id uuid NOT NULL,
    previous_state varchar(16) CHECK (previous_state IN ('ACTIVE','INACTIVE','MEMBER','MANAGER','AFFILIATED','UNAFFILIATED')),
    new_state varchar(16) NOT NULL CHECK (new_state IN ('ACTIVE','INACTIVE','MEMBER','MANAGER','AFFILIATED','UNAFFILIATED','ENDED')),
    actor_account_id uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    occurred_at timestamptz NOT NULL,
    reason varchar(500) CHECK (reason IS NULL OR (reason=btrim(reason) AND reason<>'' AND reason !~ '[[:cntrl:]]')),
    CHECK (operation NOT IN ('DEACTIVATE','MEMBERSHIP_ENDED','MANAGER_REVOKED','DRIVER_ENDED','VEHICLE_ENDED') OR reason IS NOT NULL)
);
CREATE INDEX fleet_audit_history_idx ON taxido.fleet_audit(fleet_id,occurred_at,id);
GRANT SELECT,INSERT ON taxido.fleet,taxido.fleet_membership,taxido.fleet_driver_affiliation,
    taxido.fleet_vehicle_affiliation,taxido.fleet_audit TO taxido_app;
GRANT UPDATE(active,updated_at) ON taxido.fleet TO taxido_app;
GRANT UPDATE(ended_by,ended_at) ON taxido.fleet_membership,taxido.fleet_driver_affiliation,taxido.fleet_vehicle_affiliation TO taxido_app;
