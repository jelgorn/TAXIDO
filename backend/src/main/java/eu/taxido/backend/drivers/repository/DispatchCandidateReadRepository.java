package eu.taxido.backend.drivers.repository;

/** SELECT-only operational relation corresponding to DriverService.dispatchCandidate.
 * No ordering, capacity ownership, parameters other than category, or command authority. */
public final class DispatchCandidateReadRepository {
    private DispatchCandidateReadRepository() { }
    public static String eligibleRelationSql() {
        return """
                SELECT d.id AS driver_id,v.id AS vehicle_id,x.id AS assignment_id,v.category
                FROM taxido.driver_profile d
                JOIN taxido.identity_account a ON a.id=d.account_id AND a.state='ACTIVE' AND a.email_verified_at IS NOT NULL
                JOIN taxido.driver_vehicle_assignment x ON x.driver_id=d.id AND x.ended_at IS NULL
                JOIN taxido.vehicle v ON v.id=x.vehicle_id AND v.approval_status='APPROVED' AND v.active AND v.category=?
                WHERE d.approval_status='APPROVED' AND d.online
                  AND EXISTS (SELECT 1 FROM taxido.identity_account_role r WHERE r.account_id=a.id AND r.role='DRIVER')
                """;
    }
}
