-- Arrival is a server-confirmed Booking fact, independent of capacity release or Ride start.
ALTER TABLE taxido.booking ADD COLUMN arrived_at timestamptz;
ALTER TABLE taxido.booking ADD CONSTRAINT booking_arrival_time_check CHECK (
    arrived_at IS NULL OR (isfinite(arrived_at) AND arrived_at>=created_at
        AND status IN ('ARRIVED','IN_PROGRESS','COMPLETED','CANCELLED','ABORTED'))
);
ALTER TABLE taxido.booking ADD CONSTRAINT booking_arrived_requires_time_check
    CHECK (status<>'ARRIVED' OR arrived_at IS NOT NULL);
GRANT UPDATE(arrived_at) ON taxido.booking TO taxido_app;

ALTER TABLE taxido.booking_transition_audit DROP CONSTRAINT booking_transition_audit_transition_check;
ALTER TABLE taxido.booking_transition_audit ADD CONSTRAINT booking_transition_audit_transition_check CHECK (
    (operation='CREATE' AND previous_state IS NULL AND new_state='SEARCHING' AND actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code='BOOKING_CREATED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
    OR (operation='CANCEL' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='CANCELLED' AND actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code='CUSTOMER_CANCELLED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
    OR (operation='EXPIRE' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='EXPIRED' AND actor_type='SYSTEM' AND actor_account_id IS NULL AND reason_code='SEARCH_DEADLINE_ELAPSED' AND actor_driver_id IS NULL AND reservation_id IS NULL)
    OR (operation='ASSIGN' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='ASSIGNED' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_ACCEPTED' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
    OR (operation='ARRIVE' AND previous_state IS NOT DISTINCT FROM 'ASSIGNED' AND new_state='ARRIVED' AND actor_type='DRIVER' AND actor_account_id IS NOT NULL AND reason_code='DRIVER_ARRIVED' AND actor_driver_id IS NOT NULL AND reservation_id IS NOT NULL)
);
-- Existing UNIQUE(booking_id,operation) also ensures one ARRIVE audit per Booking.
-- No capacity/assignment/Offer writes, new indexes, broad UPDATE, DELETE or DDL runtime grants.
