package eu.taxido.backend.bookings.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingView;
import eu.taxido.backend.bookings.application.BookingListItem;
import eu.taxido.backend.bookings.application.BookingListQuery;
import eu.taxido.backend.bookings.domain.Booking;
import eu.taxido.backend.bookings.domain.BookingPriceSnapshot;
import eu.taxido.backend.bookings.domain.BookingStatus;
import eu.taxido.backend.bookings.domain.BookingStop;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

@Repository
public class BookingRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public BookingRepository(JdbcTemplate jdbc,ObjectMapper mapper) {this.jdbc=jdbc;this.mapper=mapper;}
    public Optional<Completed> completed(UUID owner,byte[] keyHash) {
        return jdbc.query("SELECT request_hash,response_snapshot::text FROM taxido.booking_creation_idempotency "
                +"WHERE owner_account_id=? AND operation='CREATE_BOOKING_V1' AND key_hash=?",
                (rs,row)->new Completed(rs.getBytes(1),mapper.readValue(rs.getString(2),BookingView.class)),owner,keyHash).stream().findFirst();
    }
    public boolean quoteUsed(UUID quote) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM taxido.booking WHERE quote_id=?)",Boolean.class,quote));
    }
    public Optional<eu.taxido.backend.bookings.application.BookingPaymentAccess.Snapshot> paymentSnapshot(UUID id,UUID owner,boolean lock) {
        return jdbc.query("SELECT id,owner_account_id,payment_method,status,quote_id,tariff_version_id,gross_total,currency,created_at,completed_at FROM taxido.booking WHERE id=?"+(owner==null?"":" AND owner_account_id=?")+(lock?" FOR UPDATE":""),
                (rs,row)->new eu.taxido.backend.bookings.application.BookingPaymentAccess.Snapshot(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getString(3),rs.getString(4),rs.getObject(5,UUID.class),rs.getObject(6,UUID.class),rs.getBigDecimal(7),rs.getString(8),rs.getTimestamp(9).toInstant(),rs.getTimestamp(10)==null?null:rs.getTimestamp(10).toInstant()),owner==null?new Object[]{id}:new Object[]{id,owner}).stream().findFirst();
    }
    public List<eu.taxido.backend.bookings.application.DispatchBookingSnapshot> dispatchQueue(Instant afterAt,UUID after,int limit) {
        String sql=dispatchReadSql()+" WHERE b.status='SEARCHING'";
        var args=new java.util.ArrayList<Object>();
        if(after!=null) {sql+=" AND (b.created_at,b.id)>(?,?)";args.add(Timestamp.from(afterAt));args.add(after);}
        args.add(limit+1);
        return jdbc.query(sql+" ORDER BY b.created_at ASC,b.id ASC LIMIT ?",this::mapDispatchRead,args.toArray());
    }
    public Optional<eu.taxido.backend.bookings.application.DispatchBookingSnapshot> dispatchRead(UUID id) {
        return jdbc.query(dispatchReadSql()+" WHERE b.id=?",this::mapDispatchRead,id).stream().findFirst();
    }
    public static String dispatchReadSql() {
        return """
                SELECT b.id,b.status,b.created_at,b.search_deadline,b.vehicle_category,b.payment_method,
                  EXISTS (SELECT 1 FROM taxido.identity_account a JOIN taxido.identity_account_role r ON r.account_id=a.id
                    WHERE a.id=b.owner_account_id AND a.state='ACTIVE' AND a.email_verified_at IS NOT NULL AND r.role='CUSTOMER'
                    AND EXISTS (SELECT 1 FROM taxido.customer_profile c WHERE c.account_id=a.id)) AS active_customer
                FROM taxido.booking b
                """;
    }
    private eu.taxido.backend.bookings.application.DispatchBookingSnapshot mapDispatchRead(ResultSet rs,int row) throws SQLException {
        return new eu.taxido.backend.bookings.application.DispatchBookingSnapshot(rs.getObject("id",UUID.class),rs.getString("status"),
                rs.getTimestamp("created_at").toInstant(),rs.getTimestamp("search_deadline")==null?null:rs.getTimestamp("search_deadline").toInstant(),
                rs.getString("vehicle_category"),rs.getString("payment_method"),rs.getBoolean("active_customer"));
    }
    public List<BookingListItem> listOwn(UUID owner,BookingListQuery query) {
        String states=switch(query.scope()) {
            case ACTIVE->"'SEARCHING','ASSIGNED','ARRIVED','IN_PROGRESS'";
            case HISTORY->"'COMPLETED','CANCELLED','EXPIRED','ABORTED'";
        };
        String sql="SELECT id,quote_id,status,created_at,payment_method,vehicle_category,currency,gross_total FROM taxido.booking "
                +"WHERE owner_account_id=? AND status IN ("+states+")";
        var args=new java.util.ArrayList<Object>();args.add(owner);
        if(query.cursor()!=null) {
            sql+=" AND (created_at,id)<(?,?)";args.add(Timestamp.from(query.cursor().createdAt()));args.add(query.cursor().bookingId());
        }
        sql+=" ORDER BY created_at DESC,id DESC LIMIT ?";args.add(query.limit()+1);
        return jdbc.query(sql,(rs,row)->new BookingListItem(rs.getObject("id",UUID.class),rs.getObject("quote_id",UUID.class),rs.getString("status"),
                rs.getTimestamp("created_at").toInstant(),rs.getString("payment_method"),rs.getString("vehicle_category"),rs.getString("currency"),rs.getBigDecimal("gross_total")),args.toArray());
    }
    public void insert(Booking b) {insert(b,null);}
    public void insert(Booking b,UUID intentId) {
        var price=b.price();
        jdbc.update("""
                INSERT INTO taxido.booking(id,customer_id,owner_account_id,quote_id,status,payment_method,created_at,contact_name,
                    contact_phone,tariff_version_id,vehicle_category,currency,net_total,vat_total,gross_total,quote_snapshot,search_deadline,payment_intent_id)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,CAST(? AS jsonb),?,?)
                """,b.id(),b.customerId(),b.ownerAccountId(),b.quoteId(),b.status().name(),b.paymentMethod(),Timestamp.from(b.createdAt()),
                b.contactName(),b.contactPhone(),price.tariffVersionId(),price.vehicleCategory(),price.currency(),price.netTotal(),price.vatTotal(),price.grossTotal(),price.quoteJson(),
                b.searchDeadline()==null?null:Timestamp.from(b.searchDeadline()),intentId);
    }
    public void insertStop(UUID booking,BookingStop stop) {
        jdbc.update("INSERT INTO taxido.booking_stop(id,booking_id,position,kind,latitude,longitude) VALUES (?,?,?,?,?,?)",
                stop.id(),booking,stop.position(),stop.kind(),stop.latitude(),stop.longitude());
    }
    public void audit(UUID booking,UUID actor,Instant now) {
        jdbc.update("INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,occurred_at) "
                +"VALUES (?,?,'CREATE',NULL,'SEARCHING',?,?)",UUID.randomUUID(),booking,actor,Timestamp.from(now));
    }
    public void complete(UUID owner,byte[] keyHash,byte[] requestHash,BookingView response) {
        jdbc.update("""
                INSERT INTO taxido.booking_creation_idempotency(owner_account_id,operation,key_hash,request_hash,booking_id,created_at,response_snapshot)
                VALUES (?,'CREATE_BOOKING_V1',?,?,?,?,CAST(? AS jsonb))
                """,owner,keyHash,requestHash,response.bookingId(),Timestamp.from(response.createdAt()),mapper.writeValueAsString(response));
    }
    public Optional<Booking> own(UUID id,UUID owner) {
        return jdbc.query("SELECT * FROM taxido.booking WHERE id=? AND owner_account_id=?",this::map,id,owner).stream().findFirst().map(this::withStops);
    }
    public Optional<String> ownRideTrackingStatus(UUID id,UUID owner) {
        return jdbc.query("SELECT status FROM taxido.booking WHERE id=? AND owner_account_id=?",(rs,row)->rs.getString(1),id,owner).stream().findFirst();
    }
    public Optional<String> lockRideTrackingStatus(UUID id) {
        return jdbc.query("SELECT status FROM taxido.booking WHERE id=? FOR UPDATE",(rs,row)->rs.getString(1),id).stream().findFirst();
    }
    public Optional<String> ownActiveStatus(UUID id,UUID owner) {
        return jdbc.query("SELECT status FROM taxido.booking WHERE id=? AND owner_account_id=? AND status IN ('ASSIGNED','ARRIVED','IN_PROGRESS')",
                (rs,row)->rs.getString(1),id,owner).stream().findFirst();
    }
    public Optional<BookingView.Contact> activeContact(UUID id) {
        return jdbc.query("SELECT contact_name,contact_phone FROM taxido.booking WHERE id=? AND status IN ('ASSIGNED','ARRIVED','IN_PROGRESS')",
                (rs,row)->new BookingView.Contact(rs.getString("contact_name"),rs.getString("contact_phone")),id).stream().findFirst();
    }
    public Optional<Booking> forDispatch(UUID id) {
        return jdbc.query("SELECT * FROM taxido.booking WHERE id=?",this::map,id).stream().findFirst().map(this::withStops);
    }
    public Optional<Booking> lockForDispatch(UUID id) {
        return jdbc.query("SELECT * FROM taxido.booking WHERE id=? FOR UPDATE",this::map,id).stream().findFirst().map(this::withStops);
    }
    public Optional<Booking> tryLockForDispatch(UUID id) {
        return jdbc.query("SELECT * FROM taxido.booking WHERE id=? FOR UPDATE SKIP LOCKED",this::map,id).stream().findFirst().map(this::withStops);
    }
    public static String automaticDispatchRelationSql() {return "SELECT b.id,b.status,b.payment_method,b.created_at,b.search_deadline,(b.payment_method='CASH' OR EXISTS(SELECT 1 FROM ("+eu.taxido.backend.payments.application.PaymentDispatchEligibility.relationSql()+") p WHERE p.booking_id=b.id)) AS payment_authorized FROM taxido.booking b";}
    public Optional<Booking> lockOwn(UUID id,UUID owner) {
        return jdbc.query("SELECT * FROM taxido.booking WHERE id=? AND owner_account_id=? FOR UPDATE",this::map,id,owner).stream().findFirst().map(this::withStops);
    }
    public List<Booking> lockDue(Instant now,int limit) {
        return jdbc.query("SELECT * FROM taxido.booking WHERE status='SEARCHING' AND search_deadline<=? "
                +"ORDER BY search_deadline,id LIMIT ? FOR UPDATE SKIP LOCKED",this::map,Timestamp.from(now),limit);
    }
    public boolean transition(UUID id,BookingStatus target) {
        return jdbc.update("UPDATE taxido.booking SET status=? WHERE id=? AND status='SEARCHING'",target.name(),id)==1;
    }
    public void transitionAudit(UUID id,BookingStatus target,UUID actor,Instant now) {
        boolean cancel=target==BookingStatus.CANCELLED;
        jdbc.update("INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,occurred_at,actor_type,reason_code) "
                +"VALUES (?,?,?,'SEARCHING',?,?,?,?,?)",UUID.randomUUID(),id,cancel?"CANCEL":"EXPIRE",target.name(),actor,Timestamp.from(now),
                cancel?"CUSTOMER":"SYSTEM",cancel?"CUSTOMER_CANCELLED":"SEARCH_DEADLINE_ELAPSED");
    }
    public void assignmentAudit(UUID id,UUID actor,UUID driver,UUID reservation,Instant now) {
        jdbc.update("INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,actor_driver_id,reservation_id,occurred_at,actor_type,reason_code) "
                +"VALUES (?,?,'ASSIGN','SEARCHING','ASSIGNED',?,?,?,?,'DRIVER','DRIVER_ACCEPTED')",UUID.randomUUID(),id,actor,driver,reservation,Timestamp.from(now));
    }
    public Optional<Instant> assignmentTime(UUID id,UUID driver,UUID reservation) {
        return jdbc.query("SELECT occurred_at FROM taxido.booking_transition_audit WHERE booking_id=? AND operation='ASSIGN' AND actor_driver_id=? AND reservation_id=?",
                (rs,row)->rs.getTimestamp(1).toInstant(),id,driver,reservation).stream().findFirst();
    }
    public Instant arrivedAt(UUID id) {
        return jdbc.queryForObject("SELECT arrived_at FROM taxido.booking WHERE id=?",(rs,row)->rs.getTimestamp(1)==null?null:rs.getTimestamp(1).toInstant(),id);
    }
    public boolean arrive(UUID id,Instant now) {
        return jdbc.update("UPDATE taxido.booking SET status='ARRIVED',arrived_at=? WHERE id=? AND status='ASSIGNED' AND arrived_at IS NULL",Timestamp.from(now),id)==1;
    }
    public void arrivalAudit(UUID id,UUID actor,UUID driver,UUID reservation,Instant now) {
        jdbc.update("INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,actor_driver_id,reservation_id,occurred_at,actor_type,reason_code) "
                +"VALUES (?,?,'ARRIVE','ASSIGNED','ARRIVED',?,?,?,?,'DRIVER','DRIVER_ARRIVED')",UUID.randomUUID(),id,actor,driver,reservation,Timestamp.from(now));
    }
    public Optional<Instant> arrivalConfirmation(UUID id,UUID driver,UUID reservation) {
        return jdbc.query("SELECT occurred_at FROM taxido.booking_transition_audit WHERE booking_id=? AND operation='ARRIVE' AND actor_driver_id=? AND reservation_id=?",
                (rs,row)->rs.getTimestamp(1).toInstant(),id,driver,reservation).stream().findFirst();
    }
    public Instant startedAt(UUID id) {
        return jdbc.queryForObject("SELECT started_at FROM taxido.booking WHERE id=?",(rs,row)->rs.getTimestamp(1)==null?null:rs.getTimestamp(1).toInstant(),id);
    }
    public boolean startRide(UUID id,Instant now) {
        return jdbc.update("UPDATE taxido.booking SET status='IN_PROGRESS',started_at=? WHERE id=? AND status='ARRIVED' AND started_at IS NULL AND arrived_at<=?",
                Timestamp.from(now),id,Timestamp.from(now))==1;
    }
    public void startAudit(UUID id,UUID actor,UUID driver,UUID reservation,Instant now) {
        jdbc.update("INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,actor_driver_id,reservation_id,occurred_at,actor_type,reason_code) "
                +"VALUES (?,?,'START','ARRIVED','IN_PROGRESS',?,?,?,?,'DRIVER','DRIVER_STARTED_RIDE')",UUID.randomUUID(),id,actor,driver,reservation,Timestamp.from(now));
    }
    public Optional<Instant> startConfirmation(UUID id,UUID driver,UUID reservation) {
        return jdbc.query("SELECT occurred_at FROM taxido.booking_transition_audit WHERE booking_id=? AND operation='START' AND actor_driver_id=? AND reservation_id=?",
                (rs,row)->rs.getTimestamp(1).toInstant(),id,driver,reservation).stream().findFirst();
    }
    public Instant completedAt(UUID id) {
        return jdbc.queryForObject("SELECT completed_at FROM taxido.booking WHERE id=?",(rs,row)->rs.getTimestamp(1)==null?null:rs.getTimestamp(1).toInstant(),id);
    }
    public boolean completeRide(UUID id,Instant now) {
        return jdbc.update("UPDATE taxido.booking SET status='COMPLETED',completed_at=? WHERE id=? AND status='IN_PROGRESS' AND completed_at IS NULL AND started_at<=?",
                Timestamp.from(now),id,Timestamp.from(now))==1;
    }
    public void completionAudit(UUID id,UUID actor,UUID driver,UUID reservation,Instant now) {
        jdbc.update("INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,actor_driver_id,reservation_id,occurred_at,actor_type,reason_code) "
                +"VALUES (?,?,'COMPLETE','IN_PROGRESS','COMPLETED',?,?,?,?,'DRIVER','DRIVER_COMPLETED_RIDE')",UUID.randomUUID(),id,actor,driver,reservation,Timestamp.from(now));
    }
    public Optional<Instant> completionConfirmation(UUID id,UUID driver,UUID reservation) {
        return jdbc.query("SELECT occurred_at FROM taxido.booking_transition_audit WHERE booking_id=? AND operation='COMPLETE' AND actor_driver_id=? AND reservation_id=?",
                (rs,row)->rs.getTimestamp(1).toInstant(),id,driver,reservation).stream().findFirst();
    }
    public Instant abortedAt(UUID id) {
        return jdbc.queryForObject("SELECT aborted_at FROM taxido.booking WHERE id=?",(rs,row)->rs.getTimestamp(1)==null?null:rs.getTimestamp(1).toInstant(),id);
    }
    public Optional<eu.taxido.backend.bookings.application.AbortDecision> abortDecision(UUID actor,byte[] keyHash) {
        return jdbc.query("SELECT * FROM taxido.booking_transition_audit WHERE actor_account_id=? AND operation='ABORT' AND idempotency_key_hash=?",
                (rs,row)->new eu.taxido.backend.bookings.application.AbortDecision(rs.getObject("id",UUID.class),rs.getObject("booking_id",UUID.class),rs.getObject("actor_account_id",UUID.class),rs.getObject("actor_driver_id",UUID.class),rs.getObject("reservation_id",UUID.class),rs.getString("previous_state"),rs.getString("reason_code"),rs.getTimestamp("occurred_at").toInstant(),rs.getBytes("request_hash")),actor,keyHash).stream().findFirst();
    }
    public boolean abortRide(UUID id,String previous,Instant now) {
        return jdbc.update("UPDATE taxido.booking SET status='ABORTED',aborted_at=? WHERE id=? AND status=? AND aborted_at IS NULL AND completed_at IS NULL AND COALESCE(started_at,arrived_at,created_at)<=?",
                Timestamp.from(now),id,previous,Timestamp.from(now))==1;
    }
    public void abortAudit(eu.taxido.backend.bookings.application.AbortDecision decision,String note,byte[] keyHash) {
        jdbc.update("INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,actor_driver_id,reservation_id,occurred_at,actor_type,reason_code,note,idempotency_key_hash,request_hash) VALUES (?,?,'ABORT',?,'ABORTED',?,?,?,?,'ADMIN',?,?,?,?)",
                decision.decisionId(),decision.bookingId(),decision.previousStatus(),decision.actorAccountId(),decision.driverId(),decision.reservationId(),Timestamp.from(decision.abortedAt()),decision.reasonCode(),note,keyHash,decision.requestHash());
    }
    private Booking withStops(Booking b) {
        List<BookingStop> stops=jdbc.query("SELECT * FROM taxido.booking_stop WHERE booking_id=? ORDER BY position",
                (rs,row)->new BookingStop(rs.getObject("id",UUID.class),rs.getInt("position"),rs.getString("kind"),rs.getBigDecimal("latitude"),rs.getBigDecimal("longitude")),b.id());
        return new Booking(b.id(),b.customerId(),b.ownerAccountId(),b.quoteId(),b.status(),b.paymentMethod(),b.createdAt(),b.contactName(),b.contactPhone(),b.price(),stops,b.searchDeadline());
    }
    private Booking map(ResultSet rs,int row) throws SQLException {
        return new Booking(rs.getObject("id",UUID.class),rs.getObject("customer_id",UUID.class),rs.getObject("owner_account_id",UUID.class),
                rs.getObject("quote_id",UUID.class),BookingStatus.valueOf(rs.getString("status")),rs.getString("payment_method"),rs.getTimestamp("created_at").toInstant(),
                rs.getString("contact_name"),rs.getString("contact_phone"),new BookingPriceSnapshot(rs.getObject("tariff_version_id",UUID.class),
                rs.getString("vehicle_category"),rs.getString("currency"),rs.getBigDecimal("net_total"),rs.getBigDecimal("vat_total"),rs.getBigDecimal("gross_total"),rs.getString("quote_snapshot")),List.of(),
                rs.getTimestamp("search_deadline")==null?null:rs.getTimestamp("search_deadline").toInstant());
    }
    public record Completed(byte[] requestHash,BookingView response) { }
}
