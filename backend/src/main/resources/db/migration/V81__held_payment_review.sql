-- A customer who asked to end early and did not reach the destination is not charged automatically.
ALTER TABLE taxido.payment_hold DROP CONSTRAINT payment_hold_reason_check;
ALTER TABLE taxido.payment_hold ADD CONSTRAINT payment_hold_reason_check
    CHECK (reason IN ('PICKUP_NOT_CONFIRMED','NO_MOVEMENT','EARLY_END_REQUESTED'));
