package eu.taxido.backend.vehicles.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.vehicles.application.VehicleAuditView;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class VehicleAuditRepository {
    private final JdbcTemplate jdbc;
    public VehicleAuditRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    public void append(UUID vehicle,String operation,String before,String after,Boolean oldActive,boolean active,
                       UUID actor,Instant now,String reason) {
        jdbc.update("""
                INSERT INTO taxido.vehicle_administration_audit(id,vehicle_id,operation,previous_state,new_state,
                    previous_active,new_active,actor_account_id,occurred_at,reason) VALUES (?,?,?,?,?,?,?,?,?,?)
                """,UUID.randomUUID(),vehicle,operation,before,after,oldActive,active,actor,Timestamp.from(now),reason);
    }
    public List<VehicleAuditView> history(UUID vehicle) {
        return jdbc.query("SELECT * FROM taxido.vehicle_administration_audit WHERE vehicle_id=? ORDER BY occurred_at,id",
                (rs,row) -> new VehicleAuditView(rs.getObject("id",UUID.class),vehicle,rs.getString("operation"),
                        rs.getString("previous_state"),rs.getString("new_state"),(Boolean)rs.getObject("previous_active"),
                        rs.getBoolean("new_active"),rs.getObject("actor_account_id",UUID.class),rs.getTimestamp("occurred_at").toInstant(),
                        rs.getString("reason")),vehicle);
    }
}
