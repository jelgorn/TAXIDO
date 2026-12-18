package eu.taxido.backend.dispatch.repository;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingDispatchDiscovery;
import eu.taxido.backend.dispatch.application.AutomaticDispatchClaim;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AutomaticDispatchRepository {
    private static final String DUE = "(s.next_attempt_at<=statement_timestamp() OR EXISTS "
            +"(SELECT 1 FROM taxido.dispatch_offer o WHERE o.id=s.active_offer_id AND o.status<>'OFFERED'))";
    private final JdbcTemplate jdbc;
    public AutomaticDispatchRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}
    public Instant now() {return jdbc.queryForObject("SELECT clock_timestamp()",(rs,row)->rs.getTimestamp(1).toInstant());}
    public void requireStorage() {if(jdbc.queryForObject("SELECT count(*) FROM taxido.automatic_dispatch_quota WHERE id=1",Integer.class)!=1) throw new IllegalStateException("Automatic dispatch storage is not installed");}
    public List<UUID> due(int limit) {
        return jdbc.query("SELECT b.id FROM ("+BookingDispatchDiscovery.relationSql()+") b LEFT JOIN taxido.automatic_dispatch_state s ON s.booking_id=b.id "
                +"WHERE (s.booking_id IS NULL AND b.status='SEARCHING' AND b.payment_authorized AND b.search_deadline>clock_timestamp()) "
                +"OR (s.mode='AUTO' AND "+DUE+" AND (s.lease_until IS NULL OR s.lease_until<=statement_timestamp())) "
                +"ORDER BY coalesce(s.next_attempt_at,b.created_at),b.search_deadline NULLS LAST,b.created_at,b.id LIMIT ?",(rs,row)->rs.getObject(1,UUID.class),limit);
    }
    public record State(UUID bookingId,String mode,UUID activeOfferId,UUID owner,long generation,Instant leaseUntil,int evaluations,int offeredCount,
            int etaRounds,int etaRequests,int etaElements,String lastOutcome,Instant createdAt) { }
    public Optional<State> state(UUID id,boolean lock,boolean skip) {
        return jdbc.query("SELECT * FROM taxido.automatic_dispatch_state WHERE booking_id=?"+(lock?" FOR UPDATE"+(skip?" SKIP LOCKED":""):""),(rs,row)->new State(
                id,rs.getString("mode"),rs.getObject("active_offer_id",UUID.class),rs.getObject("claim_owner",UUID.class),rs.getLong("generation"),
                rs.getTimestamp("lease_until")==null?null:rs.getTimestamp("lease_until").toInstant(),rs.getInt("evaluations"),rs.getInt("offered_count"),
                rs.getInt("eta_rounds"),rs.getInt("eta_requests"),rs.getInt("eta_elements"),rs.getString("last_outcome"),rs.getTimestamp("created_at").toInstant()),id).stream().findFirst();
    }
    public boolean initialize(UUID id,boolean historicalOffers,int offers) {
        String mode=historicalOffers?"TERMINAL":"AUTO",reason=historicalOffers?"MANUAL_HISTORY":"ENQUEUED";
        boolean created=jdbc.update("INSERT INTO taxido.automatic_dispatch_state(booking_id,mode,offered_count,last_outcome) VALUES (?,?,?,?) ON CONFLICT DO NOTHING",id,mode,offers,reason)==1;
        if(created) audit(id,null,null,mode,reason);return created;
    }
    public Optional<AutomaticDispatchClaim> acquire(UUID id,Duration lease) {
        UUID token=UUID.randomUUID();
        return jdbc.query("UPDATE taxido.automatic_dispatch_state s SET claim_owner=?,generation=generation+1,lease_until=clock_timestamp()+(?*interval '1 millisecond'),updated_at=clock_timestamp() "
                +"WHERE booking_id=? AND mode='AUTO' AND "+DUE+" AND (lease_until IS NULL OR lease_until<=clock_timestamp()) RETURNING generation,lease_until",
                (rs,row)->new AutomaticDispatchClaim(id,token,rs.getLong(1),rs.getTimestamp(2).toInstant()),token,lease.toMillis(),id).stream().findFirst();
    }
    public boolean owns(State state,AutomaticDispatchClaim claim) {
        return state.mode().equals("AUTO") && claim.owner().equals(state.owner()) && claim.generation()==state.generation()
                && state.leaseUntil()!=null && now().isBefore(state.leaseUntil());
    }
    public Optional<Instant> dispatchLease(AutomaticDispatchClaim claim) {
        return jdbc.query("""
                SELECT lease_until FROM taxido.automatic_dispatch_state
                WHERE booking_id=? AND mode='AUTO' AND claim_owner=? AND generation=? AND lease_until>clock_timestamp()
                """,(rs,row)->rs.getTimestamp(1).toInstant(),claim.bookingId(),claim.owner(),claim.generation())
                .stream().findFirst();
    }
    public void started(UUID id) {jdbc.update("UPDATE taxido.automatic_dispatch_state SET evaluations=evaluations+1,active_offer_id=NULL,last_outcome='EVALUATING',updated_at=clock_timestamp() WHERE booking_id=?",id);}
    public void waiting(UUID id,UUID offer,Instant expiresAt,Duration delay) {
        jdbc.update("UPDATE taxido.automatic_dispatch_state SET active_offer_id=?,claim_owner=NULL,lease_until=NULL,next_attempt_at=least(?,clock_timestamp()+(?*interval '1 millisecond')),last_outcome='WAITING_OFFER',updated_at=clock_timestamp() WHERE booking_id=?",offer,Timestamp.from(expiresAt),delay.toMillis(),id);
    }
    public void committed(UUID id,UUID offer,Instant expiresAt,Duration delay,boolean created) {
        jdbc.update("UPDATE taxido.automatic_dispatch_state SET active_offer_id=?,offered_count=offered_count+?,claim_owner=NULL,lease_until=NULL,next_attempt_at=least(?,clock_timestamp()+(?*interval '1 millisecond')),last_outcome=?,updated_at=clock_timestamp() WHERE booking_id=?",
                offer,created?1:0,Timestamp.from(expiresAt),delay.toMillis(),created?"OFFER_CREATED":"OFFER_REPLAYED",id);
    }
    public void terminal(UUID id,String outcome) {
        if(jdbc.update("UPDATE taxido.automatic_dispatch_state SET mode='TERMINAL',claim_owner=NULL,lease_until=NULL,active_offer_id=NULL,last_outcome=?,updated_at=clock_timestamp() WHERE booking_id=? AND mode='AUTO'",outcome,id)==1)
            audit(id,null,"AUTO","TERMINAL",outcome);
    }

    public boolean finish(AutomaticDispatchClaim claim,String outcome,Duration delay) {
        return jdbc.update("UPDATE taxido.automatic_dispatch_state SET claim_owner=NULL,lease_until=NULL,last_outcome=?,next_attempt_at=clock_timestamp()+(?*interval '1 millisecond'),updated_at=clock_timestamp() "
                +"WHERE booking_id=? AND mode='AUTO' AND claim_owner=? AND generation=? AND lease_until>clock_timestamp()",outcome,delay.toMillis(),claim.bookingId(),claim.owner(),claim.generation())==1;
    }
    public boolean reserve(AutomaticDispatchClaim claim,int elements,boolean round,int roundsLimit,int elementsLimit,int callsLimit,int globalElements) {
        jdbc.queryForList("SELECT id FROM taxido.automatic_dispatch_quota WHERE id=1 FOR UPDATE");
        Instant time=now();
        var usage=jdbc.queryForMap("SELECT count(*) AS calls,coalesce(sum(elements),0) AS elements FROM taxido.automatic_dispatch_quota_slot WHERE used_at>?",Timestamp.from(time.minusSeconds(60)));
        if(((Number)usage.get("calls")).intValue()>=callsLimit || ((Number)usage.get("elements")).intValue()+elements>globalElements) return false;
        var slot=jdbc.queryForObject("SELECT id FROM taxido.automatic_dispatch_quota_slot WHERE used_at IS NULL OR used_at<=? ORDER BY used_at NULLS FIRST,id LIMIT 1 FOR UPDATE",Integer.class,Timestamp.from(time.minusSeconds(60)));
        if(jdbc.update("UPDATE taxido.automatic_dispatch_state SET eta_rounds=eta_rounds+?,eta_requests=eta_requests+1,eta_elements=eta_elements+?,updated_at=clock_timestamp() "
                +"WHERE booking_id=? AND mode='AUTO' AND claim_owner=? AND generation=? AND lease_until>clock_timestamp() AND eta_rounds+?<=? AND eta_elements+?<=?",
                round?1:0,elements,claim.bookingId(),claim.owner(),claim.generation(),round?1:0,roundsLimit,elements,elementsLimit)!=1) return false;
        jdbc.update("UPDATE taxido.automatic_dispatch_quota_slot SET used_at=?,elements=? WHERE id=?",Timestamp.from(time),elements,slot);return true;
    }
    public long backlog() {return jdbc.queryForObject("SELECT count(*) FROM taxido.automatic_dispatch_state WHERE mode='AUTO'",Long.class);}
    private void audit(UUID id,UUID actor,String previous,String target,String reason) {
        jdbc.update("INSERT INTO taxido.automatic_dispatch_audit(id,booking_id,actor_type,actor_account_id,previous_mode,new_mode,reason_code) VALUES (?,?,?,?,?,?,?)",
                UUID.randomUUID(),id,actor==null?"SYSTEM":"ADMIN",actor,previous,target,reason);
    }
}
