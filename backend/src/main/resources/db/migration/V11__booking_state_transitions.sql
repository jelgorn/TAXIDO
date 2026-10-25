-- No invented deadline for historical V10 bookings. New deadlines are stamped by the server policy.
ALTER TABLE taxido.booking ADD COLUMN search_deadline timestamptz;
ALTER TABLE taxido.booking ADD CONSTRAINT booking_search_deadline_check
    CHECK (search_deadline IS NULL OR (search_deadline>created_at AND isfinite(search_deadline)));
CREATE INDEX booking_due_search_idx ON taxido.booking(search_deadline,id)
    WHERE status='SEARCHING' AND search_deadline IS NOT NULL;
GRANT UPDATE(status) ON taxido.booking TO taxido_app;

-- Existing CREATE records keep their IDs, actors, times and states; classify them explicitly.
ALTER TABLE taxido.booking_transition_audit
    ADD COLUMN actor_type varchar(16) NOT NULL DEFAULT 'CUSTOMER',
    ADD COLUMN reason_code varchar(48) NOT NULL DEFAULT 'BOOKING_CREATED',
    ALTER COLUMN actor_account_id DROP NOT NULL,
    DROP CONSTRAINT booking_transition_audit_operation_check,
    DROP CONSTRAINT booking_transition_audit_previous_state_check,
    DROP CONSTRAINT booking_transition_audit_new_state_check;
ALTER TABLE taxido.booking_transition_audit ADD CONSTRAINT booking_transition_audit_transition_check CHECK (
    (operation='CREATE' AND previous_state IS NULL AND new_state='SEARCHING'
        AND actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code='BOOKING_CREATED')
    OR (operation='CANCEL' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='CANCELLED'
        AND actor_type='CUSTOMER' AND actor_account_id IS NOT NULL AND reason_code='CUSTOMER_CANCELLED')
    OR (operation='EXPIRE' AND previous_state IS NOT DISTINCT FROM 'SEARCHING' AND new_state='EXPIRED'
        AND actor_type='SYSTEM' AND actor_account_id IS NULL AND reason_code='SEARCH_DEADLINE_ELAPSED')
);
-- Only one actual exit from SEARCHING, even if conflicting audit inserts are attempted.
CREATE UNIQUE INDEX booking_one_search_exit_idx ON taxido.booking_transition_audit(booking_id)
    WHERE previous_state='SEARCHING';
