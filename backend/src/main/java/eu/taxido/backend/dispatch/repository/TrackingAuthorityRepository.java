package eu.taxido.backend.dispatch.repository;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class TrackingAuthorityRepository {
    private final JdbcTemplate jdbc;

    public TrackingAuthorityRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}

    public record Authority(long generation,UUID ticket,UUID attempt,UUID reservation,UUID driver,UUID account,UUID session,
                            Instant expiresAt,Instant startedAt) {
        public boolean live(Instant now) {return ticket!=null && expiresAt.isAfter(now);}
        public boolean active(Instant now) {return live(now) && startedAt!=null;}
    }

    public Optional<Authority> find(UUID booking,boolean lock) {
        return jdbc.query("""
                SELECT generation,ticket,attempt_id,reservation_id,driver_id,account_id,session_id,expires_at,started_at
                FROM taxido.tracking_authority WHERE booking_id=?
                """+(lock?" FOR UPDATE":""),(rs,row)->{
            var expires=rs.getTimestamp("expires_at");
            var started=rs.getTimestamp("started_at");
            return new Authority(rs.getLong("generation"),rs.getObject("ticket",UUID.class),
                    rs.getObject("attempt_id",UUID.class),rs.getObject("reservation_id",UUID.class),rs.getObject("driver_id",UUID.class),
                    rs.getObject("account_id",UUID.class),rs.getObject("session_id",UUID.class),
                    expires==null?null:expires.toInstant(),started==null?null:started.toInstant());
        },booking).stream().findFirst();
    }

    public void prepare(UUID booking,UUID ticket,UUID attempt,UUID reservation,UUID driver,UUID account,UUID session,Instant expires) {
        jdbc.update("""
                INSERT INTO taxido.tracking_authority(booking_id,ticket,attempt_id,reservation_id,driver_id,account_id,session_id,expires_at)
                VALUES (?,?,?,?,?,?,?,?)
                ON CONFLICT (booking_id) DO UPDATE SET ticket=excluded.ticket,attempt_id=excluded.attempt_id,
                    reservation_id=excluded.reservation_id,driver_id=excluded.driver_id,account_id=excluded.account_id,
                    session_id=excluded.session_id,expires_at=excluded.expires_at,started_at=NULL,
                    generation=tracking_authority.generation+(tracking_authority.started_at IS NOT NULL)::int
                """,booking,ticket,attempt,reservation,driver,account,session,Timestamp.from(expires));
    }

    public boolean confirm(UUID booking,Instant started,Instant expires) {
        return jdbc.update("""
                UPDATE taxido.tracking_authority SET generation=generation+1,started_at=?,expires_at=?
                WHERE booking_id=? AND started_at IS NULL AND expires_at>clock_timestamp() AND ?>clock_timestamp()
                """,Timestamp.from(started),Timestamp.from(expires),booking,Timestamp.from(expires))==1;
    }

    public boolean renew(UUID booking,Instant expected,Instant expires) {
        return jdbc.update("""
                UPDATE taxido.tracking_authority SET expires_at=?
                WHERE booking_id=? AND started_at IS NOT NULL AND expires_at=? AND expires_at>clock_timestamp()
                """,Timestamp.from(expires),booking,Timestamp.from(expected))==1;
    }

    public void revoke(UUID booking,UUID ticket,UUID account,UUID session) {
        jdbc.update("""
                UPDATE taxido.tracking_authority SET generation=generation+(started_at IS NOT NULL)::int,
                    ticket=NULL,attempt_id=NULL,reservation_id=NULL,driver_id=NULL,account_id=NULL,session_id=NULL,expires_at=NULL,started_at=NULL
                WHERE booking_id=? AND ticket=? AND account_id=? AND session_id=?
                """,booking,ticket,account,session);
    }

    public record Observation(long generation,Instant sampleAt,Instant expiresAt) { }

    public Map<UUID,Observation> observe(List<UUID> bookings,Duration freshness) {
        return jdbc.query(connection->{
            var statement=connection.prepareStatement("""
                    SELECT g.booking_id,g.generation,g.expires_at,
                        CASE WHEN LEAST(p.observed_at,p.received_at)+(? * interval '1 microsecond')>statement_timestamp()
                            THEN p.observed_at END AS sample_at
                    FROM unnest(?::uuid[]) AS due(booking_id)
                    JOIN taxido.tracking_authority g USING (booking_id)
                    LEFT JOIN taxido.tracking_current_location p ON p.booking_id=g.booking_id AND p.generation=g.generation
                    WHERE g.started_at IS NOT NULL AND g.expires_at>statement_timestamp()
                    """);
            statement.setLong(1,freshness.toNanos()/1000);
            statement.setArray(2,connection.createArrayOf("uuid",bookings.toArray()));
            return statement;
        },(rs,row)->{
            var point=rs.getTimestamp("sample_at");
            return Map.entry(rs.getObject("booking_id",UUID.class),new Observation(rs.getLong("generation"),
                    point==null?null:point.toInstant(),rs.getTimestamp("expires_at").toInstant()));
        }).stream().collect(Collectors.toMap(Map.Entry::getKey,Map.Entry::getValue));
    }

    public int removeExpired() {
        return jdbc.update("""
                WITH expired AS (
                    SELECT booking_id FROM taxido.tracking_authority WHERE ticket IS NOT NULL
                        AND expires_at<=statement_timestamp() ORDER BY expires_at,booking_id LIMIT 500 FOR UPDATE SKIP LOCKED
                )
                UPDATE taxido.tracking_authority g SET generation=g.generation+(started_at IS NOT NULL)::int,
                    ticket=NULL,attempt_id=NULL,reservation_id=NULL,driver_id=NULL,account_id=NULL,session_id=NULL,expires_at=NULL,started_at=NULL
                FROM expired WHERE g.booking_id=expired.booking_id
                """);
    }
}
