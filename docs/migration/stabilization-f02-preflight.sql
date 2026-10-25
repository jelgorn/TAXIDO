-- READ ONLY. Run on a non-production V17 copy before scheduling V18.
-- Legacy rows are warnings, never instructions to invent missing history.
WITH facts AS (
    SELECT b.*,r.id AS reservation_id,r.driver_id,r.vehicle_id,r.status AS capacity_status,
        r.created_at AS accepted_at,r.released_at,r.release_reason,
        c.id AS create_receipt,c.occurred_at AS create_time,c.actor_account_id AS create_actor,
        s.id AS assign_receipt,s.reservation_id AS assigned_reservation,s.actor_driver_id AS assigned_driver,s.occurred_at AS assign_time,
        a.id AS arrive_receipt,a.reservation_id AS arrival_reservation,a.actor_driver_id AS arrival_driver,a.occurred_at AS arrival_time,
        t.id AS start_receipt,t.reservation_id AS start_reservation,t.actor_driver_id AS start_driver,t.occurred_at AS start_time,
        x.id AS exit_receipt,x.occurred_at AS exit_time,
        z.id AS terminal_receipt,z.reservation_id AS terminal_reservation,z.actor_driver_id AS terminal_driver,
        z.occurred_at AS terminal_time,z.previous_state AS terminal_previous,
        EXISTS (SELECT 1 FROM taxido.dispatch_offer o JOIN taxido.dispatch_offer_audit oa ON oa.offer_id=o.id
            WHERE o.id=r.accepted_offer_id AND o.booking_id=b.id AND o.driver_id=r.driver_id AND o.vehicle_id=r.vehicle_id
                AND o.status='ACCEPTED' AND o.responded_at=r.created_at AND oa.new_state='ACCEPTED'
                AND oa.actor_driver_id=r.driver_id AND oa.occurred_at=r.created_at) AS accepted_offer_receipt
    FROM taxido.booking b
    LEFT JOIN taxido.dispatch_capacity_reservation r ON r.booking_id=b.id
    LEFT JOIN taxido.booking_transition_audit c ON c.booking_id=b.id AND c.operation='CREATE'
    LEFT JOIN taxido.booking_transition_audit s ON s.booking_id=b.id AND s.operation='ASSIGN'
    LEFT JOIN taxido.booking_transition_audit a ON a.booking_id=b.id AND a.operation='ARRIVE'
    LEFT JOIN taxido.booking_transition_audit t ON t.booking_id=b.id AND t.operation='START'
    LEFT JOIN taxido.booking_transition_audit x ON x.booking_id=b.id AND x.operation=CASE b.status WHEN 'CANCELLED' THEN 'CANCEL' WHEN 'EXPIRED' THEN 'EXPIRE' END
    LEFT JOIN taxido.booking_transition_audit z ON z.booking_id=b.id AND z.operation=CASE b.status WHEN 'COMPLETED' THEN 'COMPLETE' WHEN 'ABORTED' THEN 'ABORT' END
), diagnosed AS (
    SELECT f.id,f.status,
        CASE WHEN (f.status='COMPLETED' AND f.completed_at IS NULL) OR (f.status='ABORTED' AND f.aborted_at IS NULL)
                THEN 'LEGACY_NULL_TERMINAL'
            WHEN f.status='WAITING_PAYMENT' THEN 'LEGACY_UNIMPLEMENTED_PAYMENT'
            WHEN f.create_receipt IS NULL OR f.create_time IS DISTINCT FROM f.created_at OR f.create_actor IS DISTINCT FROM f.owner_account_id THEN 'INVALID_CREATE_RECEIPT'
            WHEN f.status IN ('SEARCHING','CANCELLED','EXPIRED') AND f.reservation_id IS NOT NULL THEN 'INVALID_UNASSIGNED_CAPACITY'
            WHEN f.status IN ('SEARCHING','CANCELLED','EXPIRED') AND (f.arrived_at IS NOT NULL OR f.started_at IS NOT NULL) THEN 'INVALID_UNASSIGNED_EXECUTION_FACTS'
            WHEN f.status IN ('CANCELLED','EXPIRED') AND (f.exit_receipt IS NULL OR f.exit_time<f.created_at) THEN 'INVALID_SEARCH_EXIT'
            WHEN f.status IN ('ASSIGNED','ARRIVED','IN_PROGRESS','COMPLETED','ABORTED') AND
                (f.reservation_id IS NULL OR f.assign_receipt IS NULL OR f.assigned_reservation IS DISTINCT FROM f.reservation_id
                    OR f.assigned_driver IS DISTINCT FROM f.driver_id OR f.assign_time IS DISTINCT FROM f.accepted_at
                    OR f.accepted_at<f.created_at OR NOT f.accepted_offer_receipt) THEN 'INVALID_ACCEPTANCE'
            WHEN f.status IN ('ASSIGNED','ARRIVED','IN_PROGRESS') AND f.capacity_status<>'ACTIVE' THEN 'INVALID_ACTIVE_CAPACITY'
            WHEN f.arrived_at IS NOT NULL AND (f.arrive_receipt IS NULL OR f.arrival_reservation IS DISTINCT FROM f.reservation_id
                OR f.arrival_driver IS DISTINCT FROM f.driver_id OR f.arrival_time IS DISTINCT FROM f.arrived_at OR f.arrived_at<f.accepted_at) THEN 'INVALID_ARRIVAL'
            WHEN f.started_at IS NOT NULL AND (f.start_receipt IS NULL OR f.start_reservation IS DISTINCT FROM f.reservation_id
                OR f.start_driver IS DISTINCT FROM f.driver_id OR f.start_time IS DISTINCT FROM f.started_at
                OR f.arrived_at IS NULL OR f.started_at<f.arrived_at) THEN 'INVALID_START'
            WHEN (f.status='ASSIGNED' AND (f.arrived_at IS NOT NULL OR f.started_at IS NOT NULL))
                OR (f.status='ARRIVED' AND (f.arrived_at IS NULL OR f.started_at IS NOT NULL))
                OR (f.status IN ('IN_PROGRESS','COMPLETED') AND (f.arrived_at IS NULL OR f.started_at IS NULL)) THEN 'INVALID_PHASE_TIMESTAMPS'
            WHEN f.status IN ('COMPLETED','ABORTED') AND (f.terminal_receipt IS NULL
                OR f.terminal_reservation IS DISTINCT FROM f.reservation_id OR f.terminal_driver IS DISTINCT FROM f.driver_id
                OR f.terminal_time IS DISTINCT FROM coalesce(f.completed_at,f.aborted_at)
                OR f.capacity_status<>'RELEASED' OR f.released_at IS DISTINCT FROM f.terminal_time
                OR f.release_reason IS DISTINCT FROM (CASE f.status WHEN 'COMPLETED' THEN 'RIDE_COMPLETED' ELSE 'RIDE_ABORTED' END)
                OR f.terminal_previous IS DISTINCT FROM (CASE WHEN f.started_at IS NOT NULL THEN 'IN_PROGRESS' WHEN f.arrived_at IS NOT NULL THEN 'ARRIVED' ELSE 'ASSIGNED' END)
                OR f.terminal_time<coalesce(f.started_at,f.arrived_at,f.accepted_at)) THEN 'INVALID_TERMINAL_RECEIPT'
            WHEN EXISTS (SELECT 1 FROM taxido.booking_transition_audit e WHERE e.booking_id=f.id AND NOT (
                e.operation='CREATE'
                OR (e.operation='CANCEL' AND f.status='CANCELLED') OR (e.operation='EXPIRE' AND f.status='EXPIRED')
                OR (e.operation='ASSIGN' AND f.status IN ('ASSIGNED','ARRIVED','IN_PROGRESS','COMPLETED','ABORTED'))
                OR (e.operation='ARRIVE' AND f.arrived_at IS NOT NULL) OR (e.operation='START' AND f.started_at IS NOT NULL)
                OR (e.operation='COMPLETE' AND f.status='COMPLETED') OR (e.operation='ABORT' AND f.status='ABORTED')))
                THEN 'INVALID_UNEXPECTED_RECEIPT'
        END AS finding
    FROM facts f
)
SELECT id,status,finding,CASE WHEN finding LIKE 'LEGACY_%' THEN 'REVIEW_LEGACY_NO_BACKFILL' ELSE 'STOP_MIGRATION' END AS action
FROM diagnosed WHERE finding IS NOT NULL ORDER BY id;
