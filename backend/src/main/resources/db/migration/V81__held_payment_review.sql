-- A customer who asked to end early and did not reach the destination is not charged automatically.
ALTER TABLE taxido.payment_hold DROP CONSTRAINT payment_hold_reason_check;
ALTER TABLE taxido.payment_hold ADD CONSTRAINT payment_hold_reason_check
    CHECK (reason IN ('PICKUP_NOT_CONFIRMED','NO_MOVEMENT','EARLY_END_REQUESTED'));

-- Read model for the operations panel: the hold beside the ride, its money and what the server saw of it.
CREATE VIEW taxido.operations_payment_hold AS
SELECT h.booking_id,h.reason,h.held_at,h.review_deadline,h.decision,h.decided_at,h.note,
    (SELECT a.email_normalized FROM taxido.identity_account a WHERE a.id=h.decided_by) AS decided_by,
    r.status,r.gross_total,r.currency,r.provider_state,r.authorized_at,r.captured_at,r.voided_at,r.open_payment_operation,
    r.payment_environment,r.started_at,r.completed_at,
    EXISTS (SELECT 1 FROM taxido.booking_transition_audit a WHERE a.booking_id=h.booking_id AND a.operation='ARRIVE'
        AND a.arrival_mode='STANDARD' AND a.attempt=r.assignment_attempt) AS standard_arrival,
    EXISTS (SELECT 1 FROM taxido.ride_incident i WHERE i.booking_id=h.booking_id AND i.kind='CUSTOMER_END_REQUESTED') AS end_requested,
    e.pickup_proximity_meters,e.destination_proximity_meters,e.moved_meters,e.observed_after_start_at
FROM taxido.payment_hold h
JOIN taxido.operations_ride r ON r.booking_id=h.booking_id
LEFT JOIN taxido.ride_evidence e ON e.booking_id=h.booking_id;
GRANT SELECT ON taxido.operations_payment_hold TO taxido_app;
