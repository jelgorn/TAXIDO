package eu.taxido.backend.bookings.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingView;
import eu.taxido.backend.bookings.application.ArrivalCheck;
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
    public record RatingSummary(java.math.BigDecimal average,long count) { }
    public RatingSummary ratingSummary(UUID driver){return jdbc.queryForObject("SELECT round(avg(stars),2),count(*) FROM taxido.booking_driver_rating WHERE driver_id=?",(rs,row)->new RatingSummary(rs.getBigDecimal(1),rs.getLong(2)),driver);}
    public record QuoteMetrics(java.math.BigDecimal distanceMeters,java.math.BigDecimal durationSeconds) { }
    public QuoteMetrics quoteMetrics(UUID quoteId) {
        return jdbc.query("SELECT route::text FROM taxido.pricing_quote_route WHERE quote_id=?",
                (rs,row)->readQuoteMetrics(rs),quoteId).stream().findFirst().orElse(new QuoteMetrics(null,null));
    }
    public Optional<QuoteMetrics> offerQuoteMetrics(UUID bookingId) {
        return jdbc.query("""
                SELECT r.route::text FROM taxido.booking b
                JOIN taxido.pricing_quote_route r ON r.quote_id=b.quote_id
                WHERE b.id=? AND b.status='SEARCHING'
                """,(rs,row)->readQuoteMetrics(rs),bookingId).stream().findFirst();
    }
    /** The price the customer agreed to, read from the booking itself. */
    public Optional<eu.taxido.backend.bookings.application.BookingService.OfferPayment> offerPayment(UUID bookingId) {
        return jdbc.query("SELECT gross_total,currency FROM taxido.booking WHERE id=? AND status='SEARCHING'",
                (rs,row)->new eu.taxido.backend.bookings.application.BookingService.OfferPayment(
                        rs.getBigDecimal("gross_total"),rs.getString("currency")),
                bookingId).stream().findFirst();
    }
    private QuoteMetrics readQuoteMetrics(ResultSet rs) throws SQLException {
        var route=mapper.readTree(rs.getString(1));
        return new QuoteMetrics(positiveMetric(route.path("distanceMeters"),"10000000"),
                positiveMetric(route.path("durationSeconds"),"604800"));
    }
    private java.math.BigDecimal positiveMetric(tools.jackson.databind.JsonNode node,String maximum) {
        if(!node.isNumber())return null;
        var value=node.decimalValue();
        return value.signum()>0 && value.compareTo(new java.math.BigDecimal(maximum))<=0 && value.stripTrailingZeros().scale()<=3?value:null;
    }
    public BookingView.RouteGeometry routeGeometry(UUID quoteId) {
        return jdbc.query("""
                SELECT provider,route->>'encodedPolyline' AS polyline FROM taxido.pricing_quote_route
                WHERE quote_id=? AND jsonb_typeof(route->'encodedPolyline')='string'
                """,(rs,row)->new BookingView.RouteGeometry(rs.getString("provider"),rs.getString("polyline")),quoteId)
                .stream().findFirst().orElse(null);
    }
    public Integer rating(UUID booking){return jdbc.query("SELECT stars FROM taxido.booking_driver_rating WHERE booking_id=?",(rs,row)->rs.getInt(1),booking).stream().findFirst().orElse(null);}
    public boolean rate(UUID booking,UUID owner,UUID reservation,UUID driver,int stars,Instant now){return jdbc.update("INSERT INTO taxido.booking_driver_rating VALUES (?,?,?,?,?,?) ON CONFLICT(booking_id) DO NOTHING",booking,owner,reservation,driver,stars,Timestamp.from(now))==1;}
    public Optional<Completed> completed(UUID owner,byte[] keyHash) {
        return jdbc.query("SELECT request_hash,response_snapshot::text FROM taxido.booking_creation_idempotency "
                +"WHERE owner_account_id=? AND operation='CREATE_BOOKING_V1' AND key_hash=?",
                (rs,row)->{
                    var receipt=BookingCreationReceiptV2.read(rs.getString(2));
                    return new Completed(rs.getBytes(1),receipt.response(stopViews(receipt.bookingId())));
                },owner,keyHash).stream().findFirst();
    }
    public boolean quoteUsed(UUID quote) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM taxido.booking WHERE quote_id=?)",Boolean.class,quote));
    }
    public Optional<eu.taxido.backend.bookings.application.BookingPaymentAccess.Snapshot> paymentSnapshot(UUID id,UUID owner,boolean lock) {
        return jdbc.query("SELECT id,owner_account_id,status,quote_id,tariff_version_id,gross_total,currency,created_at,completed_at FROM taxido.booking WHERE id=?"+(owner==null?"":" AND owner_account_id=?")+(lock?" FOR UPDATE":""),
                (rs,row)->new eu.taxido.backend.bookings.application.BookingPaymentAccess.Snapshot(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getString(3),rs.getObject(4,UUID.class),rs.getObject(5,UUID.class),rs.getBigDecimal(6),rs.getString(7),rs.getTimestamp(8).toInstant(),rs.getTimestamp(9)==null?null:rs.getTimestamp(9).toInstant()),owner==null?new Object[]{id}:new Object[]{id,owner}).stream().findFirst();
    }
    public Optional<eu.taxido.backend.bookings.application.DispatchBookingSnapshot> dispatchRead(UUID id) {
        return jdbc.query(dispatchReadSql()+" WHERE b.id=?",this::mapDispatchRead,id).stream().findFirst();
    }
    public static String dispatchReadSql() {
        return """
                SELECT b.id,b.status,b.created_at,b.search_deadline,b.vehicle_category,
                  EXISTS (SELECT 1 FROM taxido.identity_account a JOIN taxido.identity_account_role r ON r.account_id=a.id
                    WHERE a.id=b.owner_account_id AND a.state='ACTIVE' AND a.email_verified_at IS NOT NULL AND r.role='CUSTOMER'
                    AND EXISTS (SELECT 1 FROM taxido.customer_profile c WHERE c.account_id=a.id)) AS active_customer
                FROM taxido.booking b
                """;
    }
    private eu.taxido.backend.bookings.application.DispatchBookingSnapshot mapDispatchRead(ResultSet rs,int row) throws SQLException {
        return new eu.taxido.backend.bookings.application.DispatchBookingSnapshot(rs.getObject("id",UUID.class),rs.getString("status"),
                rs.getTimestamp("created_at").toInstant(),rs.getTimestamp("search_deadline")==null?null:rs.getTimestamp("search_deadline").toInstant(),
                rs.getString("vehicle_category"),rs.getBoolean("active_customer"));
    }
    /** The caller passes only bounded active and payment-recovery IDs from the same MVCC snapshot. */
    public List<BookingView> realtimeBookings(UUID owner,List<UUID> ids) {
        if (ids.isEmpty()) return List.of();
        String marks=String.join(",",java.util.Collections.nCopies(ids.size(),"?"));
        var args=new java.util.ArrayList<Object>();
        args.add(owner);
        args.addAll(ids);
        return jdbc.query("""
                SELECT b.id,b.customer_id,b.quote_id,b.status,b.created_at,b.arrived_at,
                       b.started_at,b.completed_at,b.aborted_at,b.contact_name,b.contact_phone,b.tariff_version_id,
                       b.vehicle_category,b.currency,b.net_total,b.vat_total,b.gross_total,
                       (SELECT coalesce(jsonb_agg(jsonb_build_object('position',s.position,'kind',s.kind,
                           'latitude',s.latitude,'longitude',s.longitude,'name',s.name,'formattedAddress',s.formatted_address,
                           'placeId',s.place_id,'source',s.source,'verification',s.verification) ORDER BY s.position),'[]')
                        FROM taxido.booking_route_stop s WHERE s.booking_id=b.id) AS stops
                FROM taxido.booking b WHERE b.owner_account_id=? AND b.id IN (
                """+marks+") ORDER BY b.id",(rs,n)->new BookingView(rs.getObject("id",UUID.class),
                rs.getObject("customer_id",UUID.class),rs.getObject("quote_id",UUID.class),rs.getString("status"),
                rs.getTimestamp("created_at").toInstant(),optionalTime(rs,"arrived_at"),
                optionalTime(rs,"started_at"),optionalTime(rs,"completed_at"),optionalTime(rs,"aborted_at"),
                new BookingView.Contact(rs.getString("contact_name"),rs.getString("contact_phone")),
                new BookingView.Price(rs.getObject("tariff_version_id",UUID.class),rs.getString("vehicle_category"),
                        rs.getString("currency"),rs.getBigDecimal("net_total"),rs.getBigDecimal("vat_total"),rs.getBigDecimal("gross_total")),
                List.of(mapper.readValue(rs.getString("stops"),BookingView.Stop[].class))),args.toArray());
    }
    private static Instant optionalTime(ResultSet rs,String column) throws SQLException {
        var time=rs.getTimestamp(column);
        return time==null?null:time.toInstant();
    }
    public List<UUID> realtimeActiveIds(UUID owner,int limit) {
        return jdbc.query("""
                SELECT id FROM taxido.booking WHERE owner_account_id=?
                  AND status IN ('SEARCHING','ASSIGNED','ARRIVED','IN_PROGRESS')
                ORDER BY id LIMIT ?
                """,(rs,n)->rs.getObject(1,UUID.class),owner,limit);
    }
    public List<BookingListItem> listOwn(UUID owner,BookingListQuery query) {
        String states=switch(query.scope()) {
            case ACTIVE->"'SEARCHING','ASSIGNED','ARRIVED','IN_PROGRESS'";
            case HISTORY->"'COMPLETED','CANCELLED','EXPIRED','ABORTED'";
        };
        String sql="SELECT id,quote_id,status,created_at,vehicle_category,currency,gross_total,"
                +"(SELECT coalesce(jsonb_agg(jsonb_build_object('position',s.position,'kind',s.kind,'name',s.name,'formattedAddress',s.formatted_address) ORDER BY s.position),'[]'::jsonb)::text FROM taxido.booking_route_stop s WHERE s.booking_id=b.id) AS stops FROM taxido.booking b "
                +"WHERE owner_account_id=? AND status IN ("+states+")";
        var args=new java.util.ArrayList<Object>();args.add(owner);
        if(query.cursor()!=null) {
            sql+=" AND (created_at,id)<(?,?)";args.add(Timestamp.from(query.cursor().createdAt()));args.add(query.cursor().bookingId());
        }
        sql+=" ORDER BY created_at DESC,id DESC LIMIT ?";args.add(query.limit()+1);
        return jdbc.query(sql,(rs,row)->new BookingListItem(rs.getObject("id",UUID.class),rs.getObject("quote_id",UUID.class),rs.getString("status"),
                rs.getTimestamp("created_at").toInstant(),rs.getString("vehicle_category"),rs.getString("currency"),rs.getBigDecimal("gross_total"),List.of(mapper.readValue(rs.getString("stops"),BookingListItem.Stop[].class))),args.toArray());
    }
    public void insert(Booking b,UUID intentId) {
        var price=b.price();
        jdbc.update("""
                INSERT INTO taxido.booking(id,customer_id,owner_account_id,quote_id,status,created_at,contact_name,
                    contact_phone,tariff_version_id,vehicle_category,currency,net_total,vat_total,gross_total,quote_snapshot,search_deadline,payment_intent_id)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,CAST(? AS jsonb),?,?)
                """,b.id(),b.customerId(),b.ownerAccountId(),b.quoteId(),b.status().name(),Timestamp.from(b.createdAt()),
                b.contactName(),b.contactPhone(),price.tariffVersionId(),price.vehicleCategory(),price.currency(),price.netTotal(),price.vatTotal(),price.grossTotal(),price.quoteJson(),
                b.searchDeadline()==null?null:Timestamp.from(b.searchDeadline()),intentId);
    }
    public void expireTemporaryPlaces() {
        jdbc.queryForObject("SELECT taxido.expire_booking_places()",Integer.class);
    }
    /** Pickup and drop-off street in one read; either may be absent. */
    private String[] streets(UUID booking) {
        var streets=new String[2];
        jdbc.query("SELECT kind,approximate_place FROM taxido.booking_route_stop WHERE booking_id=?",
                rs->{streets["PICKUP".equals(rs.getString("kind"))?0:1]=rs.getString("approximate_place");},booking);
        return streets;
    }
    public record Times(Instant arrivedAt,Instant startedAt,Instant completedAt,Instant abortedAt) { }
    public Times times(UUID id) {
        return jdbc.queryForObject("SELECT arrived_at,started_at,completed_at,aborted_at FROM taxido.booking WHERE id=?",
                (rs,row)->new Times(optionalTime(rs,"arrived_at"),optionalTime(rs,"started_at"),
                        optionalTime(rs,"completed_at"),optionalTime(rs,"aborted_at")),id);
    }
    public List<BookingView.Stop> stopViews(UUID booking) {
        return jdbc.query("SELECT * FROM taxido.booking_route_stop WHERE booking_id=? ORDER BY position",(rs,row)->new BookingView.Stop(rs.getInt("position"),rs.getString("kind"),rs.getBigDecimal("latitude"),rs.getBigDecimal("longitude"),rs.getString("name"),rs.getString("formatted_address"),rs.getString("place_id"),rs.getString("source"),rs.getString("verification")),booking);
    }
    public void insertStop(UUID booking,BookingStop stop) {
        jdbc.update("""
                INSERT INTO taxido.booking_stop(id,booking_id,position,kind,latitude,longitude,name,formatted_address,source,approximate_place)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """,stop.id(),booking,stop.position(),stop.kind(),stop.latitude(),stop.longitude(),
                stop.name(),stop.formattedAddress(),stop.source(),
                eu.taxido.backend.bookings.application.BookingService.HistoricalRide.approximatePlace(stop.source(),
                        stop.formattedAddress()!=null?stop.formattedAddress():stop.name()));
    }
    public Optional<eu.taxido.backend.bookings.application.BookingService.HistoricalRide> historicalRide(
            UUID booking,String status,Instant endedAt) {
        return jdbc.query("""
                SELECT id,status,created_at,arrived_at,started_at,vehicle_category,gross_total,currency,quote_id
                FROM taxido.booking WHERE id=? AND status=? AND coalesce(completed_at,aborted_at)=?
                """,(rs,row)->{var streets=streets(booking);return new eu.taxido.backend.bookings.application.BookingService.HistoricalRide(
                rs.getObject("id",UUID.class),rs.getString("status"),rs.getTimestamp("created_at").toInstant(),
                Optional.ofNullable(rs.getTimestamp("arrived_at")).map(Timestamp::toInstant).orElse(null),
                Optional.ofNullable(rs.getTimestamp("started_at")).map(Timestamp::toInstant).orElse(null),
                endedAt,rs.getString("vehicle_category"),rs.getBigDecimal("gross_total"),rs.getString("currency"),
                quoteMetrics(rs.getObject("quote_id",UUID.class)),
                        streets[0],streets[1]);},
                booking,status,Timestamp.from(endedAt)).stream().findFirst();
    }
    public void audit(UUID booking,UUID actor,Instant now) {
        jdbc.update("INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,occurred_at) "
                +"VALUES (?,?,'CREATE',NULL,'SEARCHING',?,?)",UUID.randomUUID(),booking,actor,Timestamp.from(now));
    }
    public void complete(UUID owner,byte[] keyHash,byte[] requestHash,BookingView response) {
        jdbc.update("""
                INSERT INTO taxido.booking_creation_idempotency(owner_account_id,operation,key_hash,request_hash,booking_id,created_at,response_snapshot)
                VALUES (?,'CREATE_BOOKING_V1',?,?,?,?,CAST(? AS jsonb))
                """,owner,keyHash,requestHash,response.bookingId(),Timestamp.from(response.createdAt()),BookingCreationReceiptV2.write(response));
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
    public static String automaticDispatchRelationSql() {return "SELECT b.id,b.status,b.created_at,b.search_deadline,EXISTS(SELECT 1 FROM ("+eu.taxido.backend.payments.application.PaymentDispatchEligibility.relationSql()+") p WHERE p.booking_id=b.id) AS payment_authorized FROM taxido.booking b";}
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
    public void operatorCancelAudit(UUID id,UUID actor,Instant now) {
        jdbc.update("INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,occurred_at,actor_type,reason_code) "
                +"VALUES (?,?,'CANCEL','SEARCHING','CANCELLED',?,?,'ADMIN','OPERATOR_CANCELLED')",UUID.randomUUID(),id,actor,Timestamp.from(now));
    }
    public void unfundedCancelAudit(UUID id,Instant now) {
        jdbc.update("INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,occurred_at,actor_type,reason_code) "
                +"VALUES (?,?,'CANCEL','SEARCHING','CANCELLED',?,'SYSTEM','PAYMENT_RESERVATION_LOST')",UUID.randomUUID(),id,Timestamp.from(now));
    }
    /** Written before the booking leaves its phase, so the receipt carries the attempt being ended. */
    public void releaseAudit(UUID id,String previous,UUID actor,String actorType,UUID driver,UUID reservation,Instant now,String reason) {
        jdbc.update("INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,actor_driver_id,reservation_id,occurred_at,actor_type,reason_code) "
                +"VALUES (?,?,'RELEASE',?,'SEARCHING',?,?,?,?,?,?)",UUID.randomUUID(),id,previous,actor,driver,reservation,Timestamp.from(now),actorType,reason);
    }
    public boolean releaseAssignment(UUID id,UUID reservation,Instant decisionDeadline) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT taxido.release_assignment(?,?,?)",Boolean.class,id,reservation,Timestamp.from(decisionDeadline)));
    }
    public boolean resumeSearch(UUID id,Instant deadline) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT taxido.resume_replacement_search(?,?)",Boolean.class,id,Timestamp.from(deadline)));
    }
    public void resumeAudit(UUID id,UUID actor,String actorType,Instant now) {
        jdbc.update("INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,occurred_at,actor_type,reason_code) "
                +"VALUES (?,?,'RESUME',NULL,'SEARCHING',?,?,?,'REPLACEMENT_REQUESTED') ON CONFLICT(booking_id,operation,attempt) DO NOTHING",
                UUID.randomUUID(),id,actor,Timestamp.from(now),actorType);
    }
    public record Replacement(int attempt,boolean pending,String releaseReason,Instant searchDeadline) { }
    public Replacement replacement(UUID id) {
        return jdbc.queryForObject("""
                SELECT b.assignment_attempt,b.replacement_pending,b.search_deadline,
                  (SELECT a.reason_code FROM taxido.booking_transition_audit a WHERE a.booking_id=b.id AND a.operation='RELEASE'
                    AND a.attempt=b.assignment_attempt-1) AS release_reason
                FROM taxido.booking b WHERE b.id=?
                """,(rs,row)->new Replacement(rs.getInt(1),rs.getBoolean(2),rs.getString("release_reason"),optionalTime(rs,"search_deadline")),id);
    }
    /** Open problems a client shows beside the booking state. */
    public List<String> openIncidentKinds(UUID id) {
        return jdbc.queryForList("SELECT kind FROM taxido.ride_incident WHERE booking_id=? AND status<>'RESOLVED' "
                +"AND attempt=(SELECT assignment_attempt FROM taxido.booking WHERE id=?) ORDER BY kind",String.class,id,id);
    }
    public record Release(Instant at,String reason,String actorType,boolean arrived,UUID actor) { }
    /** The receipt of one released assignment. */
    public Optional<Release> release(UUID id,UUID driver,UUID reservation) {
        return jdbc.query("""
                SELECT r.occurred_at,r.reason_code,r.actor_type,r.actor_account_id,
                  EXISTS (SELECT 1 FROM taxido.booking_transition_audit a WHERE a.booking_id=r.booking_id AND a.operation='ARRIVE'
                    AND a.reservation_id=r.reservation_id) AS arrived
                FROM taxido.booking_transition_audit r
                WHERE r.booking_id=? AND r.operation='RELEASE' AND r.actor_driver_id=? AND r.reservation_id=?
                """,(rs,row)->new Release(rs.getTimestamp("occurred_at").toInstant(),rs.getString("reason_code"),rs.getString("actor_type"),
                        rs.getBoolean("arrived"),rs.getObject("actor_account_id",UUID.class)),id,driver,reservation).stream().findFirst();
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
    public void arrivalAudit(UUID id,UUID actor,UUID driver,UUID reservation,Instant now,ArrivalCheck.Mode mode,ArrivalCheck check) {
        jdbc.update("""
                INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,
                    actor_driver_id,reservation_id,occurred_at,actor_type,reason_code,arrival_mode,arrival_geography,arrival_radius_meters)
                VALUES (?,?,'ARRIVE','ASSIGNED','ARRIVED',?,?,?,?,'DRIVER','DRIVER_ARRIVED',?,?,?)
                """,UUID.randomUUID(),id,actor,driver,reservation,Timestamp.from(now),mode.name(),check.outcome().name(),check.radiusMeters());
    }
    /** One statement: it runs on every accepted ride location. */
    public eu.taxido.backend.bookings.application.BookingService.RideRoute rideRoute(UUID id) {
        return jdbc.queryForObject("""
                SELECT p.latitude,p.longitude,d.latitude,d.longitude,b.started_at,EXISTS(
                    SELECT 1 FROM taxido.booking_transition_audit a WHERE a.booking_id=b.id AND a.operation='ARRIVE' AND a.arrival_mode='STANDARD'
                        AND a.attempt=b.assignment_attempt)
                FROM taxido.booking b
                LEFT JOIN taxido.booking_stop p ON p.booking_id=b.id AND p.kind='PICKUP'
                LEFT JOIN taxido.booking_stop d ON d.booking_id=b.id AND d.kind='DROPOFF'
                WHERE b.id=?
                """,(r,n)->new eu.taxido.backend.bookings.application.BookingService.RideRoute(
                        coordinate(r.getBigDecimal(1)),coordinate(r.getBigDecimal(2)),coordinate(r.getBigDecimal(3)),coordinate(r.getBigDecimal(4)),
                        r.getBoolean(6),r.getTimestamp(5)==null?null:r.getTimestamp(5).toInstant()),id);
    }
    private static Double coordinate(java.math.BigDecimal value) {return value==null?null:value.doubleValue();}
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
    public Optional<eu.taxido.backend.bookings.application.BookingService.TerminalArrivalStart> terminalArrivalStart(
            UUID id,UUID actor,UUID driver,UUID reservation,Instant acceptedAt,String status,Instant endedAt) {
        return jdbc.query("""
                SELECT arrival.id IS NOT NULL, start.id IS NOT NULL
                FROM taxido.booking b
                JOIN taxido.booking_transition_audit assignment ON assignment.booking_id=b.id AND assignment.operation='ASSIGN'
                LEFT JOIN taxido.booking_transition_audit arrival ON arrival.booking_id=b.id AND arrival.operation='ARRIVE'
                    AND arrival.actor_account_id=assignment.actor_account_id AND arrival.actor_driver_id=assignment.actor_driver_id
                    AND arrival.reservation_id=assignment.reservation_id AND arrival.occurred_at=b.arrived_at
                LEFT JOIN taxido.booking_transition_audit start ON start.booking_id=b.id AND start.operation='START'
                    AND start.actor_account_id=assignment.actor_account_id AND start.actor_driver_id=assignment.actor_driver_id
                    AND start.reservation_id=assignment.reservation_id AND start.occurred_at=b.started_at
                WHERE b.id=? AND b.status=? AND b.capacity_released_at=?
                    AND assignment.actor_account_id=? AND assignment.actor_driver_id=?
                    AND assignment.reservation_id=? AND assignment.occurred_at=?
                """,(rs,row)->new eu.taxido.backend.bookings.application.BookingService.TerminalArrivalStart(
                        rs.getBoolean(1),rs.getBoolean(2)),id,status,Timestamp.from(endedAt),actor,driver,reservation,
                Timestamp.from(acceptedAt)).stream().findFirst();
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
    public boolean abortAssigned(UUID id,UUID driver,UUID reservation,Instant now) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT taxido.abort_assigned_booking(?,?,?,?)",
                Boolean.class,id,driver,reservation,Timestamp.from(now)));
    }
    public void driverAbortAudit(UUID decision,UUID id,String previous,UUID actor,UUID driver,UUID reservation,Instant now,
            String reason,byte[] keyHash,byte[] requestHash) {
        jdbc.update("""
                INSERT INTO taxido.booking_transition_audit
                (id,booking_id,operation,previous_state,new_state,actor_account_id,actor_driver_id,reservation_id,occurred_at,actor_type,reason_code,idempotency_key_hash,request_hash)
                VALUES (?,?,'ABORT',?,'ABORTED',?,?,?,?,'DRIVER',?,?,?)
                """,decision,id,previous,actor,driver,reservation,Timestamp.from(now),reason,keyHash,requestHash);
    }
    public record AbortAudit(UUID decision,Instant at,String reason) { }
    public Optional<AbortAudit> driverAbort(UUID id,UUID actor,UUID driver,UUID reservation) {
        return jdbc.query("""
                SELECT a.id,a.occurred_at,a.reason_code
                FROM taxido.booking_transition_audit a JOIN taxido.booking b
                    ON b.id=a.booking_id AND b.status='ABORTED' AND b.aborted_at=a.occurred_at
                WHERE a.booking_id=? AND a.operation='ABORT' AND a.actor_type='DRIVER'
                  AND a.actor_account_id=? AND a.actor_driver_id=? AND a.reservation_id=?
                """,(rs,row)->new AbortAudit(rs.getObject(1,UUID.class),rs.getTimestamp(2).toInstant(),rs.getString(3)),
                id,actor,driver,reservation).stream().findFirst();
    }
    public void operatorAbortAudit(UUID decision,UUID id,String previous,UUID operator,UUID driver,UUID reservation,Instant now,
            String reason,String note,byte[] keyHash,byte[] requestHash) {
        jdbc.update("""
                INSERT INTO taxido.booking_transition_audit
                (id,booking_id,operation,previous_state,new_state,actor_account_id,actor_driver_id,reservation_id,occurred_at,actor_type,reason_code,note,idempotency_key_hash,request_hash)
                VALUES (?,?,'ABORT',?,'ABORTED',?,?,?,?,'ADMIN',?,?,?,?)
                """,decision,id,previous,operator,driver,reservation,Timestamp.from(now),reason,note,keyHash,requestHash);
    }
    public record OperatorAudit(UUID decision,Instant at,String reason,UUID operator,byte[] keyHash,byte[] requestHash) { }
    public Optional<OperatorAudit> operatorAbort(UUID id) {
        return jdbc.query("""
                SELECT id,occurred_at,reason_code,actor_account_id,idempotency_key_hash,request_hash
                FROM taxido.booking_transition_audit WHERE booking_id=? AND operation='ABORT' AND actor_type='ADMIN'
                """,(rs,row)->new OperatorAudit(rs.getObject(1,UUID.class),rs.getTimestamp(2).toInstant(),rs.getString(3),
                rs.getObject(4,UUID.class),rs.getBytes(5),rs.getBytes(6)),id).stream().findFirst();
    }
    public boolean abortKeyUsed(UUID operator,byte[] keyHash) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM taxido.booking_transition_audit WHERE operation='ABORT' AND actor_account_id=? AND idempotency_key_hash=?)",
                Boolean.class,operator,keyHash));
    }
    public boolean abortedByDriver(UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM taxido.booking_transition_audit
                    WHERE booking_id=? AND operation='ABORT' AND actor_type='DRIVER')
                """,Boolean.class,id));
    }

    private Booking withStops(Booking b) {
        List<BookingStop> stops=jdbc.query("SELECT id,position,kind FROM taxido.booking_stop WHERE booking_id=? ORDER BY position",
                (rs,row)->new BookingStop(rs.getObject("id",UUID.class),rs.getInt("position"),rs.getString("kind")),b.id());
        return new Booking(b.id(),b.customerId(),b.ownerAccountId(),b.quoteId(),b.status(),b.createdAt(),b.contactName(),b.contactPhone(),b.price(),stops,b.searchDeadline());
    }
    private Booking map(ResultSet rs,int row) throws SQLException {
        return new Booking(rs.getObject("id",UUID.class),rs.getObject("customer_id",UUID.class),rs.getObject("owner_account_id",UUID.class),
                rs.getObject("quote_id",UUID.class),BookingStatus.valueOf(rs.getString("status")),rs.getTimestamp("created_at").toInstant(),
                rs.getString("contact_name"),rs.getString("contact_phone"),new BookingPriceSnapshot(rs.getObject("tariff_version_id",UUID.class),
                rs.getString("vehicle_category"),rs.getString("currency"),rs.getBigDecimal("net_total"),rs.getBigDecimal("vat_total"),rs.getBigDecimal("gross_total"),
                rs.getString("quote_snapshot")),List.of(),
                rs.getTimestamp("search_deadline")==null?null:rs.getTimestamp("search_deadline").toInstant());
    }
    public record Completed(byte[] requestHash,BookingView response) { }
}
