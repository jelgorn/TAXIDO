-- READ ONLY on V18. STOP rows require investigation; REVIEW rows never authorize backfill.
WITH interval_history AS (
    SELECT 'driver_vehicle_assignment'::text AS source,id,ended_at,ended_by,to_jsonb(d) AS facts FROM taxido.driver_vehicle_assignment d
    UNION ALL SELECT 'fleet_membership',id,ended_at,ended_by,to_jsonb(m) FROM taxido.fleet_membership m
    UNION ALL SELECT 'fleet_driver_affiliation',id,ended_at,ended_by,to_jsonb(d) FROM taxido.fleet_driver_affiliation d
    UNION ALL SELECT 'fleet_vehicle_affiliation',id,ended_at,ended_by,to_jsonb(v) FROM taxido.fleet_vehicle_affiliation v
), findings AS (
    SELECT 'dispatch_offer'::text AS source,o.id,'ACCEPTANCE_RECEIPT_MISMATCH'::text AS finding,'STOP_MIGRATION'::text AS action
    FROM taxido.dispatch_offer o WHERE o.status='ACCEPTED' AND (
        (SELECT count(*) FROM taxido.dispatch_capacity_reservation r WHERE r.accepted_offer_id=o.id)<>1
        OR NOT EXISTS (SELECT 1 FROM taxido.dispatch_capacity_reservation r
            JOIN taxido.dispatch_offer_audit a ON a.offer_id=o.id AND a.new_state='ACCEPTED'
            WHERE r.accepted_offer_id=o.id AND r.booking_id=o.booking_id AND r.driver_id=o.driver_id
                AND r.vehicle_id=o.vehicle_id AND r.created_at=o.responded_at
                AND a.actor_driver_id=o.driver_id AND a.occurred_at=o.responded_at))
    UNION ALL
    SELECT 'dispatch_offer',o.id,'OFFER_EXIT_RECEIPT_MISMATCH','STOP_MIGRATION'
    FROM taxido.dispatch_offer o JOIN taxido.dispatch_offer_audit a ON a.offer_id=o.id AND a.previous_state='OFFERED'
    WHERE o.status IS DISTINCT FROM a.new_state OR o.closed_at IS DISTINCT FROM a.occurred_at OR o.reason_code IS DISTINCT FROM a.reason_code
    UNION ALL
    SELECT 'driver_vehicle_assignment',d.id,'ASSIGNMENT_END_RECEIPT_MISMATCH','STOP_MIGRATION'
    FROM taxido.driver_vehicle_assignment d JOIN taxido.driver_administration_audit a ON a.assignment_id=d.id AND a.operation='END_ASSIGNMENT'
    WHERE d.ended_at IS DISTINCT FROM a.occurred_at OR d.ended_by IS DISTINCT FROM a.actor_account_id
        OR d.driver_id IS DISTINCT FROM a.driver_id OR d.vehicle_id IS DISTINCT FROM a.vehicle_id
    UNION ALL
    SELECT 'dispatch_offer',o.id,'MISSING_TERMINAL_AUDIT','REVIEW_LEGACY_NO_BACKFILL'
    FROM taxido.dispatch_offer o WHERE o.status<>'OFFERED'
        AND NOT EXISTS (SELECT 1 FROM taxido.dispatch_offer_audit a WHERE a.offer_id=o.id AND a.previous_state='OFFERED')
    UNION ALL
    -- A missing/unattributable audit is not proof of a rewrite (including pre-V7 assignments).
    SELECT source,id,'CLOSED_INTERVAL_WITHOUT_MATCHING_AUDIT','REVIEW_HISTORY_NO_BACKFILL' FROM interval_history h
    WHERE ended_at IS NOT NULL AND NOT (
        (source='driver_vehicle_assignment' AND EXISTS (SELECT 1 FROM taxido.driver_administration_audit a
            WHERE a.assignment_id=h.id AND a.operation='END_ASSIGNMENT' AND a.occurred_at=h.ended_at AND a.actor_account_id=h.ended_by))
        OR (source<>'driver_vehicle_assignment' AND EXISTS (SELECT 1 FROM taxido.fleet_audit a
            WHERE a.fleet_id=(h.facts->>'fleet_id')::uuid AND a.occurred_at=h.ended_at AND a.actor_account_id=h.ended_by
                AND a.target_id=coalesce(h.facts->>'account_id',h.facts->>'driver_id',h.facts->>'vehicle_id')::uuid
                AND ((source='fleet_membership' AND a.previous_state=h.facts->>'role'
                    AND a.operation IN ('MEMBERSHIP_ENDED','MANAGER_REVOKED','MANAGER_GRANTED'))
                    OR (source='fleet_driver_affiliation' AND a.operation='DRIVER_ENDED')
                    OR (source='fleet_vehicle_affiliation' AND a.operation='VEHICLE_ENDED')))))
    UNION ALL
    -- Fleet audits do not contain the interval UUID; these are review candidates, not proof.
    SELECT source,id,'POSSIBLY_REOPENED_FLEET_INTERVAL','REVIEW_HISTORY_NO_BACKFILL' FROM interval_history h
    WHERE source<>'driver_vehicle_assignment' AND ended_at IS NULL AND EXISTS (
        SELECT 1 FROM taxido.fleet_audit a WHERE a.fleet_id=(h.facts->>'fleet_id')::uuid
            AND a.target_id=coalesce(h.facts->>'account_id',h.facts->>'driver_id',h.facts->>'vehicle_id')::uuid
            AND a.occurred_at>(h.facts->>'started_at')::timestamptz
            AND ((source='fleet_membership' AND a.previous_state=h.facts->>'role' AND a.operation IN ('MEMBERSHIP_ENDED','MANAGER_REVOKED'))
                OR (source='fleet_driver_affiliation' AND a.operation='DRIVER_ENDED')
                OR (source='fleet_vehicle_affiliation' AND a.operation='VEHICLE_ENDED')))
    UNION ALL
    SELECT 'booking',id,'LEGACY_NULL_TERMINAL','REVIEW_LEGACY_NO_BACKFILL' FROM taxido.booking
    WHERE (status='COMPLETED' AND completed_at IS NULL) OR (status='ABORTED' AND aborted_at IS NULL)
)
SELECT DISTINCT source,id,finding,action FROM findings ORDER BY source,id,finding;
