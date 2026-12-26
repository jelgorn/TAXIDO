package eu.taxido.backend.dispatch.repository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.dispatch.domain.DispatchOffer;
import eu.taxido.backend.dispatch.application.AcceptanceView;
import eu.taxido.backend.drivers.application.DriverRideCapacity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DispatchRepository implements DriverRideCapacity {
    private final JdbcTemplate jdbc;
    public DispatchRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}
    /** Transaction-local bound on all dispatch command lock waits; expiry never becomes an automatic retry. */
    public void commandLockTimeout() {jdbc.query("SELECT set_config('lock_timeout','5s',true)",(rs,row)->rs.getString(1));}
    public Instant finishResponseWrites() {
        // These are the producers queued by ACCEPT/DECLINE. Keep the V32 deadline guard deferred.
        jdbc.execute("""
                SET CONSTRAINTS taxido.realtime_offer_change, taxido.realtime_booking_change,
                                taxido.realtime_offer_capacity_eligibility IMMEDIATE
                """);
        return jdbc.queryForObject("SELECT clock_timestamp()",(rs,row)->rs.getTimestamp(1).toInstant());
    }
    public Optional<DispatchOffer> pair(UUID booking,UUID driver) {return jdbc.query("SELECT * FROM taxido.dispatch_offer WHERE booking_id=? AND driver_id=?",this::map,booking,driver).stream().findFirst();}
    public int countBookingOffers(UUID booking) {return jdbc.queryForObject("SELECT count(*) FROM taxido.dispatch_offer WHERE booking_id=?",Integer.class,booking);}
    public boolean hasManualHistory(UUID booking) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM taxido.dispatch_offer WHERE booking_id=? AND NOT automatic) OR EXISTS (SELECT 1 FROM taxido.automatic_dispatch_state WHERE booking_id=? AND mode='MANUAL_TAKEOVER')",Boolean.class,booking,booking));
    }
    public int pendingBookingOffers(UUID booking) {return jdbc.queryForObject("SELECT count(*) FROM taxido.dispatch_offer WHERE booking_id=? AND status='OFFERED'",Integer.class,booking);}
    public Optional<DispatchOffer> own(UUID id,UUID driver) {return jdbc.query("SELECT * FROM taxido.dispatch_offer WHERE id=? AND driver_id=?",this::map,id,driver).stream().findFirst();}
    public Optional<DispatchOffer> lockOwn(UUID id,UUID driver) {return jdbc.query("SELECT * FROM taxido.dispatch_offer WHERE id=? AND driver_id=? FOR UPDATE",this::map,id,driver).stream().findFirst();}
    public List<DispatchOffer> ownPage(UUID driver,int offset,int limit) {return jdbc.query("SELECT * FROM taxido.dispatch_offer WHERE driver_id=? ORDER BY created_at DESC,id DESC OFFSET ? LIMIT ?",this::map,driver,offset,limit);}
    public List<DispatchOffer> activeOffers(UUID driver,UUID activeBooking,Instant automaticNow,Instant manualNow,int limit) {
        return jdbc.query("""
                SELECT * FROM taxido.dispatch_offer WHERE driver_id=? AND
                  ((status='OFFERED' AND expires_at>CASE WHEN automatic THEN ?::timestamptz ELSE ?::timestamptz END)
                   OR (status='ACCEPTED' AND booking_id=?))
                ORDER BY created_at DESC,id DESC LIMIT ?
                """,this::map,driver,Timestamp.from(automaticNow),Timestamp.from(manualNow),activeBooking,limit);
    }
    public List<UUID> recoveryRides(UUID driver,int limit) {
        String pending=eu.taxido.backend.payments.application.PaymentService.recoveryBookingRelation();
        return jdbc.query("SELECT booking_id FROM ("+DRIVER_HISTORY+") history WHERE booking_id IN ("+pending
                +") ORDER BY released_at DESC,booking_id DESC LIMIT ?",(r,n)->r.getObject(1,UUID.class),driver,limit);
    }
    public void insert(DispatchOffer o) {
        jdbc.update("INSERT INTO taxido.dispatch_offer(id,booking_id,driver_id,vehicle_id,assignment_id,status,created_at,expires_at,vehicle_category,automatic) VALUES (?,?,?,?,?,'OFFERED',?,?,?,?)",
                o.id(),o.bookingId(),o.driverId(),o.vehicleId(),o.assignmentId(),Timestamp.from(o.createdAt()),Timestamp.from(o.expiresAt()),o.vehicleCategory(),o.automatic());
    }
    public List<DispatchOffer> lockBatch(Instant now,int limit) {
        return jdbc.query("SELECT * FROM taxido.dispatch_offer WHERE status='OFFERED' AND id IN "
                +"(SELECT id FROM taxido.dispatch_offer WHERE status='OFFERED' ORDER BY (expires_at<=?) DESC,last_checked_at NULLS FIRST,id LIMIT ?) "
                +"ORDER BY id FOR UPDATE SKIP LOCKED",this::map,Timestamp.from(now),limit);
    }
    public List<DispatchOffer> lockBookingOffers(UUID booking) {
        return jdbc.query("SELECT * FROM taxido.dispatch_offer WHERE booking_id=? ORDER BY id FOR UPDATE",this::map,booking);
    }
    @Override
    public boolean hasActiveReservation(UUID driverId) {
        return occupied(driverId,null);
    }

    public boolean occupied(UUID driver,UUID vehicle) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM taxido.dispatch_capacity_reservation WHERE status='ACTIVE' AND (driver_id=? OR vehicle_id=?))",Boolean.class,driver,vehicle));
    }
    public boolean pendingAutomaticCapacity(UUID driver,UUID vehicle) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM taxido.dispatch_offer WHERE automatic AND status='OFFERED' AND (driver_id=? OR vehicle_id=?))",Boolean.class,driver,vehicle));
    }
    public Optional<eu.taxido.backend.bookings.application.BookingRideData.Snapshot> customerSnapshot(UUID booking,
            eu.taxido.backend.bookings.application.BookingRideData.Phase phase) {
        var reservation=phase==eu.taxido.backend.bookings.application.BookingRideData.Phase.ACTIVE
                ?activeBookingReservation(booking):bookingReservation(booking);
        if(reservation.isEmpty() || !acceptedReceipt(reservation.get()))return Optional.empty();
        var r=reservation.get();
        if(phase!=eu.taxido.backend.bookings.application.BookingRideData.Phase.ACTIVE
                && !(r.status().equals("RELEASED") && ("RIDE_"+phase.name()).equals(r.releaseReason())))return Optional.empty();
        return rideSnapshot(r);
    }
    public Optional<eu.taxido.backend.bookings.application.BookingRideData.Snapshot> rideSnapshot(Reservation r) {
        return jdbc.query("SELECT * FROM taxido.dispatch_ride_snapshot WHERE reservation_id=? AND booking_id=? AND driver_id=? AND vehicle_id=?",(rs,row)->
                new eu.taxido.backend.bookings.application.BookingRideData.Snapshot(r.id(),r.driverId(),rs.getString("display_name"),rs.getObject("image_id",UUID.class),
                new eu.taxido.backend.bookings.application.BookingRideData.Vehicle(r.vehicleId(),rs.getString("brand"),rs.getString("model"),rs.getString("color"),rs.getString("registration_number"),rs.getString("category"))),r.id(),r.bookingId(),r.driverId(),r.vehicleId()).stream().findFirst();
    }
    private static final String DRIVER_HISTORY = """
            SELECT * FROM taxido.dispatch_capacity_reservation
            WHERE driver_id=? AND status='RELEASED' AND release_reason IN ('RIDE_COMPLETED','RIDE_ABORTED')
            """;
    public List<Reservation> history(UUID driver,int offset,int limit) {
        return jdbc.query(DRIVER_HISTORY+" ORDER BY released_at DESC,booking_id DESC OFFSET ? LIMIT ?",
                this::reservation,driver,offset,limit);
    }
    public Optional<Reservation> history(UUID driver,UUID booking) {
        return jdbc.query(DRIVER_HISTORY+" AND booking_id=?",this::reservation,driver,booking).stream().findFirst();
    }
    public Optional<Reservation> activeReservation(UUID booking,UUID driver) {
        return jdbc.query("SELECT * FROM taxido.dispatch_capacity_reservation WHERE driver_id=? AND status='ACTIVE' AND (?::uuid IS NULL OR booking_id=?)",this::reservation,driver,booking,booking).stream().findFirst();
    }
    public Optional<Reservation> ownReservation(UUID booking,UUID driver) {
        return jdbc.query("SELECT * FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND driver_id=?",this::reservation,booking,driver).stream().findFirst();
    }
    public Optional<Reservation> lockOwnReservation(UUID booking,UUID driver) {
        return jdbc.query("SELECT * FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND driver_id=? FOR UPDATE",this::reservation,booking,driver).stream().findFirst();
    }
    /** The assignment the booking currently has or finished with; released earlier attempts are history only. */
    public Optional<Reservation> bookingReservation(UUID booking) {
        return jdbc.query("SELECT * FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND release_reason IS DISTINCT FROM 'ASSIGNMENT_RELEASED'",this::reservation,booking).stream().findFirst();
    }
    public Optional<Reservation> activeBookingReservation(UUID booking) {
        return jdbc.query("SELECT * FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND status='ACTIVE'",this::reservation,booking).stream().findFirst();
    }
    public boolean acceptedReceipt(Reservation r) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM taxido.dispatch_offer o JOIN taxido.dispatch_offer_audit a ON a.offer_id=o.id WHERE o.id=? AND o.booking_id=? AND o.driver_id=? AND o.vehicle_id=? AND o.status='ACCEPTED' AND o.responded_at=? AND a.new_state='ACCEPTED' AND a.actor_driver_id=o.driver_id AND a.occurred_at=o.responded_at)",
                Boolean.class,r.acceptedOfferId(),r.bookingId(),r.driverId(),r.vehicleId(),Timestamp.from(r.createdAt())));
    }
    public boolean release(Reservation r,Instant now) {
        return release(r,now,"RIDE_COMPLETED");
    }
    public void releaseAudit(Reservation r,UUID actor,Instant now) {
        jdbc.update("INSERT INTO taxido.dispatch_capacity_release_audit(id,reservation_id,booking_id,driver_id,actor_account_id,occurred_at,reason_code) VALUES (?,?,?,?,?,?,'RIDE_COMPLETED')",
                UUID.randomUUID(),r.id(),r.bookingId(),r.driverId(),actor,Timestamp.from(now));
    }
    public boolean releaseConfirmed(Reservation r,UUID actor,Instant now) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM taxido.dispatch_capacity_release_audit WHERE reservation_id=? AND booking_id=? AND driver_id=? AND actor_account_id=? AND occurred_at=? AND reason_code='RIDE_COMPLETED')",
                Boolean.class,r.id(),r.bookingId(),r.driverId(),actor,Timestamp.from(now)));
    }
    public boolean releaseAborted(Reservation r,Instant now) {
        return release(r,now,"RIDE_ABORTED");
    }
    public boolean releaseAssignment(Reservation r,Instant now) {
        return release(r,now,"ASSIGNMENT_RELEASED");
    }
    private boolean release(Reservation r,Instant now,String reason) {
        return jdbc.update("""
                UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=?,release_reason=?
                WHERE id=? AND booking_id=? AND driver_id=? AND vehicle_id=? AND accepted_offer_id=?
                  AND status='ACTIVE' AND released_at IS NULL AND release_reason IS NULL
                """,Timestamp.from(now),reason,r.id(),r.bookingId(),r.driverId(),r.vehicleId(),r.acceptedOfferId())==1;
    }
    public void abortReleaseAudit(Reservation r,UUID actor,Instant now,UUID decision,boolean byDriver) {
        jdbc.update("""
                INSERT INTO taxido.dispatch_capacity_release_audit
                (id,reservation_id,booking_id,driver_id,actor_account_id,occurred_at,reason_code,decision_id,driver_abort)
                VALUES (?,?,?,?,?,?,'RIDE_ABORTED',?,?)
                """,UUID.randomUUID(),r.id(),r.bookingId(),r.driverId(),actor,Timestamp.from(now),decision,byDriver);
    }
    public boolean abortReleaseConfirmed(Reservation r,UUID actor,Instant now,UUID decision) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM taxido.dispatch_capacity_release_audit
                WHERE reservation_id=? AND booking_id=? AND driver_id=? AND actor_account_id=? AND occurred_at=?
                  AND decision_id=? AND reason_code='RIDE_ABORTED' AND driver_abort)
                """,Boolean.class,r.id(),r.bookingId(),r.driverId(),actor,Timestamp.from(now),decision));
    }
    private Reservation reservation(ResultSet rs,int row) throws SQLException {
        return new Reservation(rs.getObject("id",UUID.class),rs.getObject("booking_id",UUID.class),rs.getObject("driver_id",UUID.class),rs.getObject("vehicle_id",UUID.class),rs.getObject("accepted_offer_id",UUID.class),rs.getString("status"),rs.getTimestamp("created_at").toInstant(),instant(rs,"released_at"),rs.getString("release_reason"));
    }
    public record Reservation(UUID id,UUID bookingId,UUID driverId,UUID vehicleId,UUID acceptedOfferId,String status,Instant createdAt,Instant releasedAt,String releaseReason) { }
    public void reserve(UUID id,DispatchOffer offer,Instant now) {
        jdbc.update("INSERT INTO taxido.dispatch_capacity_reservation(id,booking_id,driver_id,vehicle_id,accepted_offer_id,status,created_at) VALUES (?,?,?,?,?,'ACTIVE',?)",
                id,offer.bookingId(),offer.driverId(),offer.vehicleId(),offer.id(),Timestamp.from(now));
    }
    public Optional<AcceptanceView> accepted(UUID offer,UUID driver) {
        return jdbc.query("SELECT booking_id,accepted_offer_id,driver_id,vehicle_id,created_at FROM taxido.dispatch_capacity_reservation WHERE accepted_offer_id=? AND driver_id=?",
                (rs,row)->new AcceptanceView(rs.getObject("booking_id",UUID.class),rs.getObject("accepted_offer_id",UUID.class),"ASSIGNED",rs.getObject("driver_id",UUID.class),rs.getObject("vehicle_id",UUID.class),rs.getTimestamp("created_at").toInstant()),offer,driver).stream().findFirst();
    }
    public void checked(UUID id,Instant now) {jdbc.update("UPDATE taxido.dispatch_offer SET last_checked_at=? WHERE id=? AND status='OFFERED'",Timestamp.from(now),id);}
    public boolean close(UUID id,String target,String reason,Instant now) {
        return jdbc.update("UPDATE taxido.dispatch_offer SET status=?,reason_code=?,closed_at=?,responded_at=? WHERE id=? AND status='OFFERED'",
                target,reason,Timestamp.from(now),driverResponse(target)?Timestamp.from(now):null,id)==1;
    }
    public void audit(DispatchOffer offer,String target,String reason,Instant now) {
        jdbc.update("INSERT INTO taxido.dispatch_offer_audit(id,offer_id,driver_id,previous_state,new_state,actor_type,actor_driver_id,occurred_at,reason_code) VALUES (?,?,?,?,?,?,?,?,?)",
                UUID.randomUUID(),offer.id(),offer.driverId(),target.equals("OFFERED")?null:"OFFERED",target,driverResponse(target)?"DRIVER":"SYSTEM",
                driverResponse(target)?offer.driverId():null,Timestamp.from(now),reason);
    }
    private boolean driverResponse(String target) {return target.equals("DECLINED") || target.equals("ACCEPTED");}
    private DispatchOffer map(ResultSet rs,int row) throws SQLException {
        return new DispatchOffer(rs.getObject("id",UUID.class),rs.getObject("booking_id",UUID.class),rs.getObject("driver_id",UUID.class),rs.getObject("vehicle_id",UUID.class),rs.getObject("assignment_id",UUID.class),
                rs.getString("status"),rs.getTimestamp("created_at").toInstant(),rs.getTimestamp("expires_at").toInstant(),instant(rs,"responded_at"),instant(rs,"closed_at"),rs.getString("reason_code"),rs.getString("vehicle_category"),rs.getBoolean("automatic"));
    }
    private Instant instant(ResultSet rs,String column) throws SQLException {var value=rs.getTimestamp(column);return value==null?null:value.toInstant();}
}
