-- Bind immutable offer context to a real historical administrative assignment.
ALTER TABLE taxido.driver_vehicle_assignment ADD CONSTRAINT assignment_dispatch_context_key UNIQUE(id,driver_id,vehicle_id);
CREATE TABLE taxido.dispatch_offer (
    id uuid PRIMARY KEY,
    booking_id uuid NOT NULL REFERENCES taxido.booking(id) ON DELETE RESTRICT,
    driver_id uuid NOT NULL REFERENCES taxido.driver_profile(id) ON DELETE RESTRICT,
    vehicle_id uuid NOT NULL REFERENCES taxido.vehicle(id) ON DELETE RESTRICT,
    assignment_id uuid NOT NULL,
    status varchar(16) NOT NULL CHECK (status IN ('OFFERED','DECLINED','EXPIRED','REVOKED')),
    created_at timestamptz NOT NULL CHECK (isfinite(created_at)),
    expires_at timestamptz NOT NULL CHECK (expires_at>created_at AND isfinite(expires_at)),
    responded_at timestamptz,
    closed_at timestamptz CHECK (closed_at IS NULL OR isfinite(closed_at)),
    reason_code varchar(48),
    route_preview jsonb NOT NULL CHECK (jsonb_typeof(route_preview)='array' AND jsonb_array_length(route_preview) BETWEEN 2 AND 10),
    vehicle_category varchar(16) NOT NULL CHECK (vehicle_category IN ('ECONOMY','BUSINESS','FIRST_CLASS','XX7')),
    last_checked_at timestamptz CHECK (last_checked_at IS NULL OR (last_checked_at>=created_at AND isfinite(last_checked_at))),
    UNIQUE(booking_id,driver_id),
    UNIQUE(id,driver_id),
    FOREIGN KEY(assignment_id,driver_id,vehicle_id) REFERENCES taxido.driver_vehicle_assignment(id,driver_id,vehicle_id) ON DELETE RESTRICT,
    CHECK ((status='OFFERED' AND responded_at IS NULL AND closed_at IS NULL AND reason_code IS NULL)
        OR (status='DECLINED' AND responded_at IS NOT NULL AND closed_at IS NOT NULL AND responded_at=closed_at AND responded_at>=created_at AND responded_at<expires_at AND reason_code IS NOT DISTINCT FROM 'DRIVER_DECLINED')
        OR (status='EXPIRED' AND responded_at IS NULL AND closed_at IS NOT NULL AND closed_at>=expires_at AND reason_code IS NOT DISTINCT FROM 'OFFER_TTL_ELAPSED')
        OR (status='REVOKED' AND responded_at IS NULL AND closed_at IS NOT NULL AND closed_at>=created_at AND reason_code IN ('BOOKING_NOT_READY','CANDIDATE_NOT_ELIGIBLE') AND reason_code IS NOT NULL))
);
CREATE INDEX dispatch_offer_driver_history_idx ON taxido.dispatch_offer(driver_id,created_at DESC,id DESC);
CREATE INDEX dispatch_offer_driver_pending_idx ON taxido.dispatch_offer(driver_id,expires_at,id) WHERE status='OFFERED';
CREATE INDEX dispatch_offer_booking_idx ON taxido.dispatch_offer(booking_id,created_at,id);
CREATE INDEX dispatch_offer_expiry_idx ON taxido.dispatch_offer(expires_at,id) WHERE status='OFFERED';
CREATE INDEX dispatch_offer_reconcile_idx ON taxido.dispatch_offer(last_checked_at NULLS FIRST,id) WHERE status='OFFERED';
CREATE TABLE taxido.dispatch_offer_audit (
    id uuid PRIMARY KEY,
    offer_id uuid NOT NULL REFERENCES taxido.dispatch_offer(id) ON DELETE RESTRICT,
    driver_id uuid NOT NULL,
    previous_state varchar(16),
    new_state varchar(16) NOT NULL,
    actor_type varchar(16) NOT NULL,
    actor_driver_id uuid REFERENCES taxido.driver_profile(id) ON DELETE RESTRICT,
    occurred_at timestamptz NOT NULL CHECK (isfinite(occurred_at)),
    reason_code varchar(48) NOT NULL,
    FOREIGN KEY(offer_id,driver_id) REFERENCES taxido.dispatch_offer(id,driver_id) ON DELETE RESTRICT,
    CHECK ((previous_state IS NULL AND new_state='OFFERED' AND actor_type='SYSTEM' AND actor_driver_id IS NULL AND reason_code='OFFER_CREATED')
        OR (previous_state IS NOT DISTINCT FROM 'OFFERED' AND new_state='DECLINED' AND actor_type='DRIVER' AND actor_driver_id IS NOT DISTINCT FROM driver_id AND reason_code='DRIVER_DECLINED')
        OR (previous_state IS NOT DISTINCT FROM 'OFFERED' AND new_state='EXPIRED' AND actor_type='SYSTEM' AND actor_driver_id IS NULL AND reason_code='OFFER_TTL_ELAPSED')
        OR (previous_state IS NOT DISTINCT FROM 'OFFERED' AND new_state='REVOKED' AND actor_type='SYSTEM' AND actor_driver_id IS NULL AND reason_code IN ('BOOKING_NOT_READY','CANDIDATE_NOT_ELIGIBLE')))
);
CREATE UNIQUE INDEX dispatch_offer_one_creation_idx ON taxido.dispatch_offer_audit(offer_id) WHERE previous_state IS NULL;
CREATE UNIQUE INDEX dispatch_offer_one_exit_idx ON taxido.dispatch_offer_audit(offer_id) WHERE previous_state='OFFERED';
GRANT SELECT,INSERT ON taxido.dispatch_offer,taxido.dispatch_offer_audit TO taxido_app;
GRANT UPDATE(status,responded_at,closed_at,reason_code,last_checked_at) ON taxido.dispatch_offer TO taxido_app;
