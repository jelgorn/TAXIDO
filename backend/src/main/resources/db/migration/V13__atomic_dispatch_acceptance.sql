-- Extend only the implemented Offer edges; preserve V1-V12 and historical records.
ALTER TABLE taxido.dispatch_offer DROP CONSTRAINT dispatch_offer_status_check,
    DROP CONSTRAINT dispatch_offer_check2;
ALTER TABLE taxido.dispatch_offer ADD CONSTRAINT dispatch_offer_status_check
    CHECK (status IN ('OFFERED','DECLINED','EXPIRED','REVOKED','ACCEPTED'));
ALTER TABLE taxido.dispatch_offer ADD CONSTRAINT dispatch_offer_lifecycle_check CHECK (
    (status='OFFERED' AND responded_at IS NULL AND closed_at IS NULL AND reason_code IS NULL)
    OR (status IN ('DECLINED','ACCEPTED') AND responded_at IS NOT NULL AND closed_at IS NOT NULL
        AND responded_at=closed_at AND responded_at>=created_at AND responded_at<expires_at
        AND reason_code IS NOT DISTINCT FROM CASE status WHEN 'DECLINED' THEN 'DRIVER_DECLINED' ELSE 'DRIVER_ACCEPTED' END)
    OR (status='EXPIRED' AND responded_at IS NULL AND closed_at IS NOT NULL AND closed_at>=expires_at AND reason_code IS NOT DISTINCT FROM 'OFFER_TTL_ELAPSED')
    OR (status='REVOKED' AND responded_at IS NULL AND closed_at IS NOT NULL AND closed_at>=created_at
        AND reason_code IS NOT NULL AND reason_code IN ('BOOKING_NOT_READY','CANDIDATE_NOT_ELIGIBLE','BOOKING_ASSIGNED','CAPACITY_UNAVAILABLE'))
);
ALTER TABLE taxido.dispatch_offer ADD CONSTRAINT dispatch_offer_acceptance_context_key UNIQUE(id,booking_id,driver_id,vehicle_id,status);
CREATE UNIQUE INDEX dispatch_offer_one_accepted_booking_idx ON taxido.dispatch_offer(booking_id) WHERE status='ACCEPTED';
ALTER TABLE taxido.dispatch_offer_audit DROP CONSTRAINT dispatch_offer_audit_check;
ALTER TABLE taxido.dispatch_offer_audit ADD CONSTRAINT dispatch_offer_audit_lifecycle_check CHECK (
    (previous_state IS NULL AND new_state='OFFERED' AND actor_type='SYSTEM' AND actor_driver_id IS NULL AND reason_code='OFFER_CREATED')
    OR (previous_state IS NOT DISTINCT FROM 'OFFERED' AND new_state='DECLINED' AND actor_type='DRIVER' AND actor_driver_id IS NOT DISTINCT FROM driver_id AND reason_code='DRIVER_DECLINED')
    OR (previous_state IS NOT DISTINCT FROM 'OFFERED' AND new_state='ACCEPTED' AND actor_type='DRIVER' AND actor_driver_id IS NOT DISTINCT FROM driver_id AND reason_code='DRIVER_ACCEPTED')
    OR (previous_state IS NOT DISTINCT FROM 'OFFERED' AND new_state='EXPIRED' AND actor_type='SYSTEM' AND actor_driver_id IS NULL AND reason_code='OFFER_TTL_ELAPSED')
    OR (previous_state IS NOT DISTINCT FROM 'OFFERED' AND new_state='REVOKED' AND actor_type='SYSTEM' AND actor_driver_id IS NULL
        AND reason_code IN ('BOOKING_NOT_READY','CANDIDATE_NOT_ELIGIBLE','BOOKING_ASSIGNED','CAPACITY_UNAVAILABLE'))
);

-- Administrative vehicle usage is distinct from capacity reserved for a particular Booking.
CREATE TABLE taxido.dispatch_capacity_reservation (
    id uuid PRIMARY KEY,
    booking_id uuid NOT NULL REFERENCES taxido.booking(id) ON DELETE RESTRICT,
    driver_id uuid NOT NULL REFERENCES taxido.driver_profile(id) ON DELETE RESTRICT,
    vehicle_id uuid NOT NULL REFERENCES taxido.vehicle(id) ON DELETE RESTRICT,
    accepted_offer_id uuid NOT NULL UNIQUE,
    accepted_offer_status varchar(16) GENERATED ALWAYS AS ('ACCEPTED'::varchar) STORED,
    status varchar(16) NOT NULL CHECK (status IN ('ACTIVE','RELEASED')),
    created_at timestamptz NOT NULL CHECK (isfinite(created_at)),
    released_at timestamptz,
    CHECK ((status='ACTIVE' AND released_at IS NULL)
        OR (status='RELEASED' AND released_at IS NOT NULL AND released_at>=created_at AND isfinite(released_at))),
    UNIQUE(id,booking_id,driver_id),
    -- Insert precedes the Offer transition in the same transaction, never in a separate commit.
    FOREIGN KEY(accepted_offer_id,booking_id,driver_id,vehicle_id,accepted_offer_status)
        REFERENCES taxido.dispatch_offer(id,booking_id,driver_id,vehicle_id,status)
        ON DELETE RESTRICT DEFERRABLE INITIALLY DEFERRED
);
CREATE UNIQUE INDEX dispatch_capacity_active_booking_idx ON taxido.dispatch_capacity_reservation(booking_id) WHERE status='ACTIVE';
CREATE UNIQUE INDEX dispatch_capacity_active_driver_idx ON taxido.dispatch_capacity_reservation(driver_id) WHERE status='ACTIVE';
CREATE UNIQUE INDEX dispatch_capacity_active_vehicle_idx ON taxido.dispatch_capacity_reservation(vehicle_id) WHERE status='ACTIVE';
CREATE INDEX dispatch_capacity_booking_history_idx ON taxido.dispatch_capacity_reservation(booking_id,created_at,id);
CREATE INDEX dispatch_capacity_driver_history_idx ON taxido.dispatch_capacity_reservation(driver_id,created_at,id);
CREATE INDEX dispatch_capacity_vehicle_history_idx ON taxido.dispatch_capacity_reservation(vehicle_id,created_at,id);
-- Release is a future authorized Booking lifecycle operation; no runtime UPDATE/DELETE grant yet.
GRANT SELECT,INSERT ON taxido.dispatch_capacity_reservation TO taxido_app;

ALTER TABLE taxido.driver_profile ADD CONSTRAINT driver_profile_actor_key UNIQUE(id,account_id);
ALTER TABLE taxido.booking_transition_audit
    DROP CONSTRAINT booking_transition_audit_booking_id_actor_account_id_fkey,
    DROP CONSTRAINT booking_transition_audit_transition_check,
    ADD COLUMN actor_driver_id uuid,
    ADD COLUMN reservation_id uuid,
    ADD COLUMN customer_actor_account_id uuid GENERATED ALWAYS AS (CASE WHEN actor_type='CUSTOMER' THEN actor_account_id END) STORED;
ALTER TABLE taxido.booking_transition_audit
    ADD FOREIGN KEY(booking_id,customer_actor_account_id) REFERENCES taxido.booking(id,owner_account_id) ON DELETE RESTRICT,
    ADD FOREIGN KEY(actor_account_id) REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    ADD FOREIGN KEY(actor_driver_id,actor_account_id) REFERENCES taxido.driver_profile(id,account_id) ON DELETE RESTRICT,
    ADD FOREIGN KEY(reservation_id,booking_id,actor_driver_id) REFERENCES taxido.dispatch_capacity_reservation(id,booking_id,driver_id) ON DELETE RESTRICT,
    ADD CONSTRAINT booking_transition_audit_transition_check CHECK (
        (operation='CREATE' AND previous_state IS NULL AND new_state='SEARCHING' AND actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code='BOOKING_CREATED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
        OR (operation='CANCEL' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='CANCELLED' AND actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code='CUSTOMER_CANCELLED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
        OR (operation='EXPIRE' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='EXPIRED' AND actor_type='SYSTEM' AND actor_account_id IS NULL AND reason_code='SEARCH_DEADLINE_ELAPSED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
        OR (operation='ASSIGN' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='ASSIGNED' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_ACCEPTED' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
    );
