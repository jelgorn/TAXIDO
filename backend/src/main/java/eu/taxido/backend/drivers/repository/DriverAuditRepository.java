package eu.taxido.backend.drivers.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.drivers.application.DriverAuditView;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DriverAuditRepository {
    private final JdbcTemplate jdbc;
    public DriverAuditRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    public void append(UUID driver, String operation, String before, String after, Boolean oldOnline, boolean online,
                       UUID actor, Instant now, String reason, UUID vehicle, UUID assignment) {
        jdbc.update("""
                INSERT INTO taxido.driver_administration_audit(id,driver_id,operation,previous_state,new_state,
                    previous_online,new_online,actor_account_id,occurred_at,reason,vehicle_id,assignment_id)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                """, UUID.randomUUID(),driver,operation,before,after,oldOnline,online,actor,Timestamp.from(now),reason,vehicle,assignment);
    }
    public List<DriverAuditView> history(UUID driver) {
        return jdbc.query("SELECT * FROM taxido.driver_administration_audit WHERE driver_id=? ORDER BY occurred_at,id",
                (rs,row) -> new DriverAuditView(rs.getObject("id",UUID.class),driver,rs.getString("operation"),
                        rs.getString("previous_state"),rs.getString("new_state"),(Boolean)rs.getObject("previous_online"),
                        rs.getBoolean("new_online"),rs.getObject("actor_account_id",UUID.class),rs.getTimestamp("occurred_at").toInstant(),
                        rs.getString("reason"),rs.getObject("vehicle_id",UUID.class),rs.getObject("assignment_id",UUID.class)),driver);
    }
}
