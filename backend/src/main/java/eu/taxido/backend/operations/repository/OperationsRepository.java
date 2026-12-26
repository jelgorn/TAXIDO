package eu.taxido.backend.operations.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Reads the operations views and owns incidents and the operator audit. It never changes a ride. */
@Repository
public class OperationsRepository {
    private final JdbcTemplate jdbc;
    public OperationsRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}

    public record Ride(UUID bookingId,String status,int attempt,boolean replacementPending,Instant assignedAt,Instant startedAt,
            Instant completedAt,Instant endedAt,UUID driverId,String driverApproval,Instant driverSeenAt,Instant authorizedAt,Instant capturedAt,
            Instant voidedAt,String providerState,String paymentDisposition,String openPaymentOperation,boolean paymentHeld) { }

    private static final String FINANCIAL = "(payment_disposition='REVIEW' OR coalesce(open_payment_operation,'') ~ ' (UNKNOWN|REVIEW|FAILED)$'"
            +" OR (captured_at IS NOT NULL AND status<>'COMPLETED')"
            +" OR (NOT payment_held AND authorized_at IS NOT NULL AND captured_at IS NULL AND voided_at IS NULL AND status IN ('COMPLETED','CANCELLED','EXPIRED','ABORTED') AND ended_at<now()-interval '15 minutes')"
            +" OR (status IN ('SEARCHING','ASSIGNED','ARRIVED','IN_PROGRESS') AND provider_state IN ('CANCELED','TIMEOUTED')))";

    /** Rides recovery has to look at: active ones, ones with an open incident and ones whose money disagrees. */
    public List<Ride> watched(int limit) {
        return jdbc.query("SELECT * FROM taxido.operations_ride WHERE status IN ('ASSIGNED','ARRIVED','IN_PROGRESS') OR open_incidents>0 OR "
                +FINANCIAL+" ORDER BY created_at LIMIT ?",this::mapRide,limit);
    }
    public Optional<Ride> ride(UUID booking) {
        return jdbc.query("SELECT * FROM taxido.operations_ride WHERE booking_id=?",this::mapRide,booking).stream().findFirst();
    }
    private Ride mapRide(ResultSet r,int row) throws SQLException {
        return new Ride(r.getObject("booking_id",UUID.class),r.getString("status"),r.getInt("assignment_attempt"),r.getBoolean("replacement_pending"),
                time(r,"assigned_at"),time(r,"started_at"),time(r,"completed_at"),time(r,"ended_at"),r.getObject("driver_id",UUID.class),
                r.getString("driver_approval"),time(r,"driver_seen_at"),time(r,"authorized_at"),time(r,"captured_at"),time(r,"voided_at"),
                r.getString("provider_state"),r.getString("payment_disposition"),r.getString("open_payment_operation"),r.getBoolean("payment_held"));
    }
    private static Instant time(ResultSet r,String column) throws SQLException {var t=r.getTimestamp(column);return t==null?null:t.toInstant();}

    /** A hold nobody released in time: the payment worker is not running, or the release did not go through. */
    private static final String STUCK_HOLD = "(h.decision IS NULL AND h.review_deadline<now()-interval '5 minutes')"
            +" OR (h.decision='RELEASE' AND r.authorized_at IS NOT NULL AND r.captured_at IS NULL AND r.voided_at IS NULL"
            +" AND (h.decided_at<now()-interval '15 minutes' OR coalesce(r.open_payment_operation,'') ~ ' (UNKNOWN|REVIEW|FAILED)$'))";
    private static final String HOLDS = " FROM taxido.payment_hold h JOIN taxido.operations_ride r ON r.booking_id=h.booking_id ";

    public int stuckHolds() {return jdbc.queryForObject("SELECT count(*)"+HOLDS+"WHERE "+STUCK_HOLD,Integer.class);}

    private static final String HOLD_SELECT = "SELECT h.booking_id,h.reason,h.held_at,h.review_deadline,h.decision,h.decided_at,h.note,"
            +"(SELECT a.email_normalized FROM taxido.identity_account a WHERE a.id=h.decided_by) AS decided_by,"
            +"r.status,r.gross_total,r.currency,r.provider_state,r.authorized_at,r.captured_at,r.voided_at,r.open_payment_operation,"
            +"r.payment_environment,r.started_at,r.completed_at,"
            +"EXISTS (SELECT 1 FROM taxido.booking_transition_audit a WHERE a.booking_id=h.booking_id AND a.operation='ARRIVE'"
            +" AND a.arrival_mode='STANDARD' AND a.attempt=r.assignment_attempt) AS standard_arrival,"
            +"EXISTS (SELECT 1 FROM taxido.ride_incident i WHERE i.booking_id=h.booking_id AND i.kind='CUSTOMER_END_REQUESTED') AS end_requested,"
            +"e.pickup_proximity_meters,e.destination_proximity_meters,e.moved_meters,e.observed_after_start_at,"
            +"("+STUCK_HOLD+") AS stuck"+HOLDS+"LEFT JOIN taxido.ride_evidence e ON e.booking_id=h.booking_id ";

    /** Open holds come by the nearest automatic release, decided ones by the newest decision. */
    public List<Map<String,Object>> holds(String state,int offset,int limit) {
        String where=switch(state) {
            case "OPEN"->"WHERE h.decision IS NULL ORDER BY h.review_deadline";
            case "DECIDED"->"WHERE h.decision IS NOT NULL ORDER BY h.decided_at DESC";
            default->"ORDER BY h.held_at DESC";
        };
        return rows(HOLD_SELECT+where+",h.booking_id OFFSET ? LIMIT ?",offset,limit);
    }
    public List<Map<String,Object>> hold(UUID booking) {return rows(HOLD_SELECT+"WHERE h.booking_id=?",booking);}

    public Map<String,Object> overview() {
        return jdbc.queryForMap("SELECT count(*) FILTER (WHERE status IN ('ASSIGNED','ARRIVED','IN_PROGRESS')) AS \"activeRides\","
                +"count(*) FILTER (WHERE status='SEARCHING') AS \"searching\","
                +"(SELECT count(*) FROM taxido.ride_incident WHERE status<>'RESOLVED') AS \"openIncidents\","
                +"(SELECT count(DISTINCT booking_id) FROM taxido.ride_incident WHERE status='REVIEW' OR (status='OPEN' AND kind='MANUAL_REVIEW')) AS \"ridesForReview\","
                +"count(*) FILTER (WHERE "+FINANCIAL+") AS \"unresolvedPayments\","
                +"(SELECT count(*) FROM taxido.payment_hold WHERE decision IS NULL) AS \"heldPayments\","
                +"(SELECT count(*)"+HOLDS+"WHERE "+STUCK_HOLD+") AS \"stuckHolds\" FROM taxido.operations_ride");
    }

    private static final String RIDE_COLUMNS = "booking_id,status,vehicle_category,gross_total,currency,created_at,assigned_at,arrived_at,started_at,"
            +"completed_at,aborted_at,search_deadline,assignment_attempt,replacement_pending,customer_id,customer_account_id,customer_name,customer_account_state,"
            +"'***'||right(customer_phone,3) AS customer_phone,driver_id,driver_account_id,driver_name,driver_approval,driver_online,"
            +"registration_number,driver_seen_at,provider_state,payment_disposition,payment_environment,authorized_at,captured_at,voided_at,"
            +"refunded_cents,open_payment_operation,open_incidents";

    public List<Map<String,Object>> rides(String status,String search,UUID searchId,int offset,int limit) {
        var sql=new StringBuilder("SELECT "+RIDE_COLUMNS+" FROM taxido.operations_ride WHERE true");
        var args=new ArrayList<Object>();
        if(status!=null) {
            if(status.equals("ACTIVE")) sql.append(" AND status IN ('SEARCHING','ASSIGNED','ARRIVED','IN_PROGRESS')");
            else {sql.append(" AND status=?");args.add(status);}
        }
        if(searchId!=null) {
            sql.append(" AND ? IN (booking_id,customer_id,customer_account_id,driver_id,driver_account_id)");args.add(searchId);
        } else if(search!=null) {
            // Exact phone or plate, or a name fragment; never a free scan of personal data.
            sql.append(" AND (customer_phone=? OR registration_number=upper(?) OR position(lower(?) in lower(coalesce(driver_name,'')))>0 OR position(lower(?) in lower(customer_name))>0)");
            args.add(search);args.add(search.replace(" ",""));args.add(search);args.add(search);
        }
        sql.append(" ORDER BY created_at DESC,booking_id OFFSET ? LIMIT ?");args.add(offset);args.add(limit);
        return rows(sql.toString(),args.toArray());
    }
    public Optional<Map<String,Object>> rideDetail(UUID booking) {
        return rows("SELECT "+RIDE_COLUMNS+" FROM taxido.operations_ride WHERE booking_id=?",booking).stream().findFirst();
    }
    public List<Map<String,Object>> timeline(UUID booking) {
        return rows("SELECT occurred_at,event,previous_state,new_state,actor_type,reason_code,detail,attempt FROM taxido.operations_timeline "
                +"WHERE booking_id=? ORDER BY occurred_at,event LIMIT 500",booking);
    }
    public List<Map<String,Object>> payments(String filter,int offset,int limit) {
        String where=switch(filter) {
            case "AUTHORIZED"->"authorized_at IS NOT NULL AND captured_at IS NULL AND voided_at IS NULL";
            case "CAPTURED"->"captured_at IS NOT NULL AND refunded_cents=0";
            case "VOIDED"->"voided_at IS NOT NULL";
            case "REFUNDED"->"refunded_cents>0";
            case "REVIEW"->"payment_disposition='REVIEW'";
            case "UNKNOWN"->"open_payment_operation LIKE '% UNKNOWN'";
            case "UNRESOLVED"->FINANCIAL;
            default->"provider_state IS NOT NULL";
        };
        return rows("SELECT booking_id,status,gross_total,currency,created_at,provider_state,payment_disposition,payment_environment,authorized_at,"
                +"captured_at,voided_at,refunded_cents,open_payment_operation FROM taxido.operations_ride WHERE "+where
                +" ORDER BY created_at DESC,booking_id OFFSET ? LIMIT ?",offset,limit);
    }

    private static final String INCIDENT_COLUMNS = "i.id,i.booking_id,i.attempt,i.kind,i.status,i.source,i.detail,i.detected_at,i.updated_at,i.resolved_at,i.resolved_by";
    public List<Map<String,Object>> incidents(boolean resolved,int offset,int limit) {
        return rows("SELECT "+INCIDENT_COLUMNS+",r.status AS booking_status FROM taxido.ride_incident i JOIN taxido.operations_ride r ON r.booking_id=i.booking_id "
                +"WHERE (i.status='RESOLVED')=? ORDER BY i.detected_at DESC,i.id OFFSET ? LIMIT ?",resolved,offset,limit);
    }
    public List<Map<String,Object>> rideIncidents(UUID booking) {
        return rows("SELECT "+INCIDENT_COLUMNS+" FROM taxido.ride_incident i WHERE i.booking_id=? ORDER BY i.detected_at DESC,i.id",booking);
    }
    public record Incident(UUID id,UUID bookingId,int attempt,String kind,String status,String source) { }
    public List<Incident> openIncidents(UUID booking) {
        return jdbc.query("SELECT id,booking_id,attempt,kind,status,source FROM taxido.ride_incident WHERE booking_id=? AND status<>'RESOLVED'",this::incident,booking);
    }
    public Optional<Incident> lockIncident(UUID id) {
        return jdbc.query("SELECT id,booking_id,attempt,kind,status,source FROM taxido.ride_incident WHERE id=? FOR UPDATE",this::incident,id).stream().findFirst();
    }
    private Incident incident(ResultSet r,int row) throws SQLException {
        return new Incident(r.getObject("id",UUID.class),r.getObject("booking_id",UUID.class),r.getInt("attempt"),r.getString("kind"),r.getString("status"),r.getString("source"));
    }
    /** At most one open incident of a kind per booking; a kind an operator closed is not reopened for the same attempt. */
    public boolean open(UUID booking,int attempt,String kind,String source,String detail,Instant now) {
        return jdbc.update("INSERT INTO taxido.ride_incident(id,booking_id,attempt,kind,source,detail,detected_at,updated_at) "
                +"SELECT ?,?,?,?,?,?,?,? WHERE ?<>'SYSTEM' OR NOT EXISTS (SELECT 1 FROM taxido.ride_incident WHERE booking_id=? AND kind=? AND attempt=? AND resolved_by='ADMIN') "
                +"ON CONFLICT(booking_id,kind) WHERE status<>'RESOLVED' DO NOTHING",
                UUID.randomUUID(),booking,attempt,kind,source,detail,Timestamp.from(now),Timestamp.from(now),source,booking,kind,attempt)==1;
    }
    public boolean status(UUID id,String status,String resolvedBy,Instant now) {
        return jdbc.update("UPDATE taxido.ride_incident SET status=?,updated_at=?,resolved_at=?,resolved_by=? WHERE id=? AND status<>'RESOLVED' AND status<>?",
                status,Timestamp.from(now),resolvedBy==null?null:Timestamp.from(now),resolvedBy,id,status)==1;
    }
    /** Recent driver safety releases that nobody has been told about yet. */
    public List<Object[]> unreportedSafetyReleases(Instant since) {
        return jdbc.query("SELECT t.booking_id,t.attempt FROM taxido.operations_timeline t WHERE t.event='RELEASE' AND t.reason_code='SAFETY_INCIDENT' AND t.occurred_at>? "
                +"AND NOT EXISTS (SELECT 1 FROM taxido.ride_incident i WHERE i.booking_id=t.booking_id AND i.attempt=t.attempt AND i.kind='DRIVER_SAFETY')",
                (r,n)->new Object[]{r.getObject(1,UUID.class),r.getInt(2)},Timestamp.from(since));
    }

    public record Audit(UUID actor,Instant at,UUID booking,UUID incident,String action,String previous,String result,String reason,
            String outcome,String errorCode,UUID correlation,byte[] keyHash,byte[] requestHash) { }
    public void audit(Audit a) {
        jdbc.update("INSERT INTO taxido.operations_audit(id,actor_account_id,occurred_at,booking_id,incident_id,action,previous_state,result_state,reason,outcome,error_code,correlation_id,key_hash,request_hash) "
                +"VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",UUID.randomUUID(),a.actor(),Timestamp.from(a.at()),a.booking(),a.incident(),a.action(),a.previous(),a.result(),
                a.reason(),a.outcome(),a.errorCode(),a.correlation(),a.keyHash(),a.requestHash());
    }
    public record Performed(String result,UUID correlation,byte[] requestHash) { }
    public Optional<Performed> performed(UUID actor,byte[] keyHash) {
        return jdbc.query("SELECT result_state,correlation_id,request_hash FROM taxido.operations_audit WHERE actor_account_id=? AND key_hash=? AND outcome='SUCCESS'",
                (r,n)->new Performed(r.getString(1),r.getObject(2,UUID.class),r.getBytes(3)),actor,keyHash).stream().findFirst();
    }
    public List<Map<String,Object>> auditLog(UUID booking,int offset,int limit) {
        return rows("SELECT a.id,a.occurred_at,a.actor_account_id,c.email_normalized AS actor_email,a.booking_id,a.incident_id,a.action,a.previous_state,a.result_state,"
                +"a.reason,a.outcome,a.error_code,a.correlation_id FROM taxido.operations_audit a JOIN taxido.identity_account c ON c.id=a.actor_account_id "
                +"WHERE (?::uuid IS NULL OR a.booking_id=?) ORDER BY a.occurred_at DESC,a.id OFFSET ? LIMIT ?",booking,booking,offset,limit);
    }

    private List<Map<String,Object>> rows(String sql,Object... args) {
        return jdbc.query(sql,(r,n)->{
            var meta=r.getMetaData();var row=new LinkedHashMap<String,Object>();
            for(int i=1;i<=meta.getColumnCount();i++) {
                Object value=r.getObject(i);
                if(value instanceof Timestamp t) value=t.toInstant();
                var parts=meta.getColumnLabel(i).split("_");var name=new StringBuilder(parts[0]);
                for(int p=1;p<parts.length;p++) name.append(Character.toUpperCase(parts[p].charAt(0))).append(parts[p].substring(1));
                row.put(name.toString(),value);
            }
            return row;
        },args);
    }
}
