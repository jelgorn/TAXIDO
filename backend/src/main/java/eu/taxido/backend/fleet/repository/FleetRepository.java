package eu.taxido.backend.fleet.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.fleet.application.FleetAuditView;
import eu.taxido.backend.fleet.domain.Fleet;
import eu.taxido.backend.fleet.domain.FleetAffiliation;
import eu.taxido.backend.fleet.domain.FleetAffiliation.Resource;
import eu.taxido.backend.fleet.domain.FleetMembership;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class FleetRepository {
    private final JdbcTemplate jdbc;
    public FleetRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    /** Shared short transaction lock: affiliation, permissions and DriverVehicleAssignment mutations. */
    public void lockContext() { jdbc.query("SELECT pg_advisory_xact_lock(?)",(rs,row)->0,812442901376L); }
    public void lockDispatchContext() { jdbc.query("SELECT pg_advisory_xact_lock_shared(?)",(rs,row)->0,812442901376L); }
    public Optional<Fleet> fleet(UUID id) { return jdbc.query("SELECT * FROM taxido.fleet WHERE id=?",this::mapFleet,id).stream().findFirst(); }
    public void create(UUID id,String name,Instant now) {
        jdbc.update("INSERT INTO taxido.fleet(id,name,active,created_at,updated_at) VALUES (?,?,false,?,?)",id,name,ts(now),ts(now));
    }
    public void activity(UUID id,boolean active,Instant now) { jdbc.update("UPDATE taxido.fleet SET active=?,updated_at=? WHERE id=?",active,ts(now),id); }
    public List<Fleet> fleets(UUID actor,boolean admin,int offset,int limit) {
        if(admin) return jdbc.query("SELECT * FROM taxido.fleet ORDER BY created_at,id LIMIT ? OFFSET ?",this::mapFleet,limit,offset);
        return jdbc.query("""
                SELECT f.* FROM taxido.fleet f WHERE f.active AND EXISTS (
                    SELECT 1 FROM taxido.fleet_membership m WHERE m.fleet_id=f.id AND m.account_id=?
                    AND m.role='MANAGER' AND m.ended_at IS NULL)
                ORDER BY f.created_at,f.id LIMIT ? OFFSET ?
                """,this::mapFleet,actor,limit,offset);
    }
    public boolean manager(UUID fleet,UUID actor) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM taxido.fleet_membership "
                + "WHERE fleet_id=? AND account_id=? AND role='MANAGER' AND ended_at IS NULL)",Boolean.class,fleet,actor));
    }
    public Optional<FleetMembership> membership(UUID fleet,UUID id) {
        return jdbc.query("SELECT * FROM taxido.fleet_membership WHERE fleet_id=? AND id=?",this::membership,fleet,id).stream().findFirst();
    }
    public Optional<FleetMembership> currentMember(UUID fleet,UUID account) {
        return jdbc.query("SELECT * FROM taxido.fleet_membership WHERE fleet_id=? AND account_id=? AND ended_at IS NULL",
                this::membership,fleet,account).stream().findFirst();
    }
    public FleetMembership addMember(UUID fleet,UUID account,FleetMembership.Role role,UUID actor,Instant now) {
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO taxido.fleet_membership(id,fleet_id,account_id,role,started_by,started_at) VALUES (?,?,?,?,?,?)",
                id,fleet,account,role.name(),actor,ts(now));
        return new FleetMembership(id,fleet,account,role,now,null);
    }
    public void endMember(UUID id,UUID actor,Instant now) {
        jdbc.update("UPDATE taxido.fleet_membership SET ended_by=?,ended_at=? WHERE id=? AND ended_at IS NULL",actor,ts(now),id);
    }
    public List<FleetMembership> members(UUID fleet,boolean history,int offset,int limit) {
        return jdbc.query("SELECT * FROM taxido.fleet_membership WHERE fleet_id=?"+(history?"":" AND ended_at IS NULL")
                +" ORDER BY started_at,id LIMIT ? OFFSET ?",this::membership,fleet,limit,offset);
    }
    public Optional<UUID> currentFleet(Resource type,UUID resource) {
        return jdbc.query("SELECT fleet_id FROM taxido."+table(type)+" WHERE "+column(type)+"=? AND ended_at IS NULL",
                (rs,row)->rs.getObject(1,UUID.class),resource).stream().findFirst();
    }
    public Optional<FleetAffiliation> affiliation(Resource type,UUID fleet,UUID id) {
        return jdbc.query("SELECT * FROM taxido."+table(type)+" WHERE fleet_id=? AND id=?",(rs,row)->affiliation(rs,type),fleet,id).stream().findFirst();
    }
    public FleetAffiliation affiliate(Resource type,UUID fleet,UUID resource,UUID actor,Instant now) {
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO taxido."+table(type)+"(id,fleet_id,"+column(type)+",started_by,started_at) VALUES (?,?,?,?,?)",
                id,fleet,resource,actor,ts(now));
        return new FleetAffiliation(id,fleet,resource,now,null);
    }
    public void endAffiliation(Resource type,UUID id,UUID actor,Instant now) {
        jdbc.update("UPDATE taxido."+table(type)+" SET ended_by=?,ended_at=? WHERE id=? AND ended_at IS NULL",actor,ts(now),id);
    }
    public List<FleetAffiliation> affiliations(Resource type,UUID fleet,boolean history,int offset,int limit) {
        return jdbc.query("SELECT * FROM taxido."+table(type)+" WHERE fleet_id=?"+(history?"":" AND ended_at IS NULL")
                +" ORDER BY started_at,id LIMIT ? OFFSET ?",(rs,row)->affiliation(rs,type),fleet,limit,offset);
    }
    public void audit(UUID fleet,String operation,UUID target,String before,String after,UUID actor,Instant now,String reason) {
        jdbc.update("""
                INSERT INTO taxido.fleet_audit(id,fleet_id,operation,target_id,previous_state,new_state,actor_account_id,occurred_at,reason)
                VALUES (?,?,?,?,?,?,?,?,?)
                """,UUID.randomUUID(),fleet,operation,target,before,after,actor,ts(now),reason);
    }
    public List<FleetAuditView> audit(UUID fleet,int offset,int limit) {
        return jdbc.query("SELECT * FROM taxido.fleet_audit WHERE fleet_id=? ORDER BY occurred_at,id LIMIT ? OFFSET ?",
                (rs,row)->new FleetAuditView(rs.getObject("id",UUID.class),fleet,rs.getString("operation"),rs.getObject("target_id",UUID.class),
                        rs.getString("previous_state"),rs.getString("new_state"),rs.getObject("actor_account_id",UUID.class),
                        rs.getTimestamp("occurred_at").toInstant(),rs.getString("reason")),fleet,limit,offset);
    }
    private Fleet mapFleet(ResultSet rs,int row) throws SQLException {
        return new Fleet(rs.getObject("id",UUID.class),rs.getString("name"),rs.getBoolean("active"),
                rs.getTimestamp("created_at").toInstant(),rs.getTimestamp("updated_at").toInstant());
    }
    private FleetMembership membership(ResultSet rs,int row) throws SQLException {
        return new FleetMembership(rs.getObject("id",UUID.class),rs.getObject("fleet_id",UUID.class),rs.getObject("account_id",UUID.class),
                FleetMembership.Role.valueOf(rs.getString("role")),rs.getTimestamp("started_at").toInstant(),ended(rs));
    }
    private FleetAffiliation affiliation(ResultSet rs,Resource type) throws SQLException {
        return new FleetAffiliation(rs.getObject("id",UUID.class),rs.getObject("fleet_id",UUID.class),rs.getObject(column(type),UUID.class),
                rs.getTimestamp("started_at").toInstant(),ended(rs));
    }
    private Instant ended(ResultSet rs) throws SQLException { var end=rs.getTimestamp("ended_at");return end==null?null:end.toInstant(); }
    private String table(Resource type) { return type==Resource.DRIVER?"fleet_driver_affiliation":"fleet_vehicle_affiliation"; }
    private String column(Resource type) { return type==Resource.DRIVER?"driver_id":"vehicle_id"; }
    private Timestamp ts(Instant time) { return Timestamp.from(time); }
}
