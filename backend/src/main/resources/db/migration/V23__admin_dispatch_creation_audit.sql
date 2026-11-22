-- Preserve SYSTEM creation and DRIVER/SYSTEM exit receipts; add the real operator only for new ADMIN creation.
ALTER TABLE taxido.dispatch_offer_audit ADD COLUMN actor_account_id uuid
    REFERENCES taxido.identity_account(id) ON DELETE RESTRICT;
ALTER TABLE taxido.dispatch_offer_audit DROP CONSTRAINT dispatch_offer_audit_lifecycle_check;
ALTER TABLE taxido.dispatch_offer_audit ADD CONSTRAINT dispatch_offer_audit_lifecycle_check CHECK (
    (previous_state IS NULL AND new_state='OFFERED' AND actor_driver_id IS NULL AND reason_code='OFFER_CREATED'
        AND ((actor_type='SYSTEM' AND actor_account_id IS NULL) OR (actor_type='ADMIN' AND actor_account_id IS NOT NULL)))
    OR (previous_state IS NOT DISTINCT FROM 'OFFERED' AND new_state='DECLINED' AND actor_type='DRIVER'
        AND actor_driver_id IS NOT DISTINCT FROM driver_id AND actor_account_id IS NULL AND reason_code='DRIVER_DECLINED')
    OR (previous_state IS NOT DISTINCT FROM 'OFFERED' AND new_state='ACCEPTED' AND actor_type='DRIVER'
        AND actor_driver_id IS NOT DISTINCT FROM driver_id AND actor_account_id IS NULL AND reason_code='DRIVER_ACCEPTED')
    OR (previous_state IS NOT DISTINCT FROM 'OFFERED' AND new_state='EXPIRED' AND actor_type='SYSTEM'
        AND actor_driver_id IS NULL AND actor_account_id IS NULL AND reason_code='OFFER_TTL_ELAPSED')
    OR (previous_state IS NOT DISTINCT FROM 'OFFERED' AND new_state='REVOKED' AND actor_type='SYSTEM'
        AND actor_driver_id IS NULL AND actor_account_id IS NULL
        AND reason_code IN ('BOOKING_NOT_READY','CANDIDATE_NOT_ELIGIBLE','BOOKING_ASSIGNED','CAPACITY_UNAVAILABLE'))
);
-- Existing SELECT/INSERT table grants cover the additive column. No UPDATE/DELETE/DDL grants or backfill.
