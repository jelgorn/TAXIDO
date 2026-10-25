CREATE TABLE taxido.driver_profile (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL UNIQUE REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    approval_status varchar(16) NOT NULL CHECK (approval_status IN ('PENDING', 'APPROVED', 'SUSPENDED')),
    online boolean NOT NULL DEFAULT false,
    approved_by uuid REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    approved_at timestamptz,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL CHECK (updated_at >= created_at),
    CHECK (NOT online OR approval_status = 'APPROVED'),
    CHECK ((approved_by IS NULL) = (approved_at IS NULL)),
    CHECK (approval_status <> 'APPROVED' OR approved_by IS NOT NULL),
    CHECK (approved_at IS NULL OR approved_at >= created_at),
    CHECK (approved_by IS NULL OR approved_by <> account_id)
);

CREATE TABLE taxido.vehicle (
    id uuid PRIMARY KEY,
    registration_number varchar(10) NOT NULL UNIQUE CHECK (registration_number ~ '^[A-Z0-9]{5,10}$'),
    brand varchar(100) NOT NULL CHECK (brand=btrim(brand) AND brand<>'' AND brand !~ '[[:cntrl:]]'),
    model varchar(100) NOT NULL CHECK (model=btrim(model) AND model<>'' AND model !~ '[[:cntrl:]]'),
    passenger_capacity integer NOT NULL CHECK (passenger_capacity BETWEEN 1 AND 8),
    category varchar(16) NOT NULL CHECK (category IN ('ECONOMY', 'BUSINESS', 'FIRST_CLASS', 'XX7')),
    approval_status varchar(16) NOT NULL CHECK (approval_status IN ('PENDING', 'APPROVED', 'SUSPENDED')),
    active boolean NOT NULL DEFAULT false,
    approved_by uuid REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    approved_at timestamptz,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL CHECK (updated_at >= created_at),
    CHECK ((approved_by IS NULL) = (approved_at IS NULL)),
    CHECK (approval_status <> 'APPROVED' OR approved_by IS NOT NULL),
    CHECK (approved_at IS NULL OR approved_at >= created_at)
);

CREATE TABLE taxido.driver_vehicle_assignment (
    id uuid PRIMARY KEY,
    driver_id uuid NOT NULL REFERENCES taxido.driver_profile(id) ON DELETE RESTRICT,
    vehicle_id uuid NOT NULL REFERENCES taxido.vehicle(id) ON DELETE RESTRICT,
    assigned_by uuid NOT NULL REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    assigned_at timestamptz NOT NULL,
    ended_by uuid REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    ended_at timestamptz,
    CHECK ((ended_by IS NULL) = (ended_at IS NULL)),
    CHECK (ended_at IS NULL OR ended_at >= assigned_at)
);
CREATE UNIQUE INDEX driver_vehicle_one_active_driver_idx ON taxido.driver_vehicle_assignment(driver_id) WHERE ended_at IS NULL;
CREATE UNIQUE INDEX driver_vehicle_one_active_vehicle_idx ON taxido.driver_vehicle_assignment(vehicle_id) WHERE ended_at IS NULL;
CREATE INDEX driver_vehicle_history_idx ON taxido.driver_vehicle_assignment(driver_id, assigned_at, id);
CREATE INDEX driver_vehicle_vehicle_history_idx ON taxido.driver_vehicle_assignment(vehicle_id);

GRANT SELECT, INSERT ON taxido.driver_profile, taxido.vehicle, taxido.driver_vehicle_assignment TO taxido_app;
GRANT UPDATE (approval_status, online, approved_by, approved_at, updated_at) ON taxido.driver_profile TO taxido_app;
GRANT UPDATE (approval_status, active, approved_by, approved_at, updated_at) ON taxido.vehicle TO taxido_app;
GRANT UPDATE (ended_by, ended_at) ON taxido.driver_vehicle_assignment TO taxido_app;
