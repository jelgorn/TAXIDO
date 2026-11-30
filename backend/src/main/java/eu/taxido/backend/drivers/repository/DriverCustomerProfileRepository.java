package eu.taxido.backend.drivers.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DriverCustomerProfileRepository {
    private final JdbcTemplate jdbc;
    public DriverCustomerProfileRepository(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public eu.taxido.backend.drivers.application.DriverCustomerProfile.Profile profile(UUID driver){return jdbc.queryForObject("SELECT display_name,image_id FROM taxido.driver_profile WHERE id=?",(rs,row)->new eu.taxido.backend.drivers.application.DriverCustomerProfile.Profile(rs.getString(1),rs.getObject(2,UUID.class)),driver);}
    public Instant name(UUID driver,String name,Instant now){
        return jdbc.queryForObject("""
                UPDATE taxido.driver_profile SET display_name=?,updated_at=greatest(updated_at,?)
                WHERE id=? RETURNING updated_at
                """,(row,index)->row.getTimestamp(1).toInstant(),name,stamp(now),driver);
    }
    public void image(UUID driver,UUID id,byte[] png,UUID actor,Instant now){
        jdbc.update("INSERT INTO taxido.driver_profile_image(id,driver_id,png,actor_account_id) VALUES (?,?,?,?)",id,driver,png,actor);
        jdbc.update("UPDATE taxido.driver_profile SET image_id=?,updated_at=greatest(updated_at,?) WHERE id=?",id,stamp(now),driver);
    }
    private static Timestamp stamp(Instant now){return Timestamp.from(now.truncatedTo(ChronoUnit.MICROS));}
    public Optional<byte[]> image(UUID id){return jdbc.query("SELECT png FROM taxido.driver_profile_image WHERE id=?",(rs,row)->rs.getBytes(1),id).stream().findFirst();}
}
