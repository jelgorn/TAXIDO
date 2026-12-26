package eu.taxido.backend.dispatch.application;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.dispatch.repository.DispatchRepository;
import eu.taxido.backend.dispatch.repository.RideLocationRepository;
import eu.taxido.backend.dispatch.repository.TrackingAuthorityRepository;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RideLocationService {
    private final BookingService bookings;
    private final DriverService drivers;
    private final IdentityAccountAccess accounts;
    private final DispatchRepository dispatch;
    private final RideLocationRepository locations;
    private final RideLocationPolicy policy;
    private final TrackingAuthorityRepository authority;
    private final TrackingGrantPolicy grants;
    private final RideIntegrity integrity;

    public RideLocationService(BookingService bookings,DriverService drivers,IdentityAccountAccess accounts,DispatchRepository dispatch,
                               RideLocationRepository locations,RideLocationPolicy policy,TrackingAuthorityRepository authority,
                               TrackingGrantPolicy grants,RideIntegrity integrity) {
        this.integrity=integrity;
        this.bookings=bookings;this.drivers=drivers;this.accounts=accounts;this.dispatch=dispatch;this.locations=locations;
        this.policy=policy;this.authority=authority;this.grants=grants;
    }

    private record Source(UUID account,UUID session,DispatchRepository.Reservation reservation,Instant sessionExpiry) { }

    private Source lockSource(UUID booking) {
        UUID actor=accounts.requireAuthenticatedAccount();
        UUID driver=drivers.currentApprovedDriver().orElseThrow(this::missing);
        dispatch.ownReservation(booking,driver).orElseThrow(this::missing);
        dispatch.commandLockTimeout();
        accounts.lockExistingAccountForDispatch(actor);
        String status=bookings.lockRideTrackingStatus(booking).orElseThrow(this::missing);
        boolean online=drivers.lockForBookingAction(driver);
        UUID session=accounts.currentSessionId();
        Instant sessionExpiry=null;
        if (grants.enabled()) {
            sessionExpiry=accounts.lockDriverSessionExpiry(actor,session);
            if (!online) throw inactive();
        }
        else accounts.requireActiveDriver(actor);
        if (!active(status)) throw inactive();
        var reservation=dispatch.activeReservation(booking,driver).orElseThrow(this::inactive);
        verify(reservation);
        return new Source(actor,session,reservation,sessionExpiry);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Ticket prepareGrant(UUID booking,UUID attempt) {
        requireGate();
        accounts.requireMobileFamily();
        Source source=lockSource(booking);
        var previous=authority.find(booking,true).orElse(null);
        Instant now=locations.now();
        if (previous!=null && previous.live(now)) {
            if (sourceOwns(source,previous) && attempt.equals(previous.attempt())) return new Ticket(previous.ticket());
            throw inactive();
        }
        Instant expires=earliest(now.plus(grants.renewal()),source.sessionExpiry());
        if (!expires.isAfter(now)) throw inactive();
        UUID ticket=UUID.randomUUID();
        authority.prepare(booking,ticket,attempt,source.reservation().id(),source.reservation().driverId(),
                source.account(),source.session(),expires);
        return new Ticket(ticket);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Lease confirmGrant(UUID booking,UUID ticket) {
        requireGate();
        accounts.requireMobileFamily();
        Source source=lockSource(booking);
        var grant=authority.find(booking,true).filter(g->ticket.equals(g.ticket()) && sourceOwns(source,g)).orElseThrow(this::inactive);
        Instant now=locations.now();
        requireUnexpired(source,grant,now);
        if (grant.startedAt()!=null) return lease(now,grant.expiresAt());
        // Ticket issuance precedes the confirm request. Delay never buys more lease time.
        Instant expires=earliest(grant.expiresAt().minus(grants.renewal()).plus(grants.lease()),source.sessionExpiry());
        if (!expires.isAfter(now) || !authority.confirm(booking,now,expires)) {
            requireUnexpired(source,grant,locations.now());
            throw inactive();
        }
        return lease(now,expires);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Lease renewGrant(UUID booking,UUID ticket,Instant expectedExpiry) {
        requireGate();
        accounts.requireMobileFamily();
        Source source=lockSource(booking);
        var grant=authority.find(booking,true).filter(g->ticket.equals(g.ticket()) && sourceOwns(source,g)).orElseThrow(this::inactive);
        Instant now=locations.now();
        if (grant.startedAt()==null || expectedExpiry.isAfter(grant.expiresAt())
                || expectedExpiry.isBefore(grant.expiresAt().minus(grants.renewal()))) throw inactive();
        requireUnexpired(source,grant,now);
        Instant next=earliest(expectedExpiry.plus(grants.renewal()),source.sessionExpiry());
        if (!grant.expiresAt().equals(expectedExpiry)) {
            if (next.equals(grant.expiresAt()) && expectedExpiry.isBefore(next)) return lease(now,grant.expiresAt());
            throw inactive();
        }
        if (now.isBefore(renewAfter(expectedExpiry)) || !next.isAfter(expectedExpiry)) throw inactive();
        if (!authority.renew(booking,expectedExpiry,next)) {
            requireUnexpired(source,grant,locations.now());
            throw inactive();
        }
        return lease(now,next);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void revokeGrant(UUID booking,UUID ticket) {
        // Revocation remains available during rollback, including for a pending confirmation.
        UUID actor=accounts.requireAuthenticatedAccount();
        dispatch.commandLockTimeout();
        accounts.lockExistingAccountForDispatch(actor);
        authority.revoke(booking,ticket,actor,accounts.currentSessionId());
    }

    private Lease lease(Instant now,Instant expiry) {return new Lease(now,expiry,renewAfter(expiry));}
    private Instant renewAfter(Instant expiry) {return expiry.minus(grants.lease()).plus(grants.renewal());}
    private void requireGate() {if (!grants.enabled()) throw inactive();}
    private boolean sourceOwns(Source source,TrackingAuthorityRepository.Authority grant) {
        return source.session().equals(grant.session()) && source.account().equals(grant.account())
                && source.reservation().id().equals(grant.reservation()) && source.reservation().driverId().equals(grant.driver());
    }

    // Call only with a ticket bound to the currently authorized and locked source.
    private void requireUnexpired(Source source,TrackingAuthorityRepository.Authority grant,Instant now) {
        if (!source.sessionExpiry().isAfter(now)) throw inactive();
        if (!grant.live(now)) throw new DispatchException(HttpStatus.CONFLICT,"RIDE_TRACKING_GRANT_EXPIRED",
                "The ride tracking grant has expired.");
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Receipt update(UUID booking,double latitude,double longitude,double accuracy,Instant observedAt,UUID ticket) {
        Source source=lockSource(booking);
        var reservation=source.reservation();
        var grant=authority.find(booking,true).orElse(null);
        Instant now=locations.now(),observed=observedAt==null?null:observedAt.truncatedTo(ChronoUnit.MICROS);
        long generation=0;
        if (grants.enabled()) {
            accounts.requireMobileFamily();
            if (grant==null || ticket==null || !ticket.equals(grant.ticket()) || !sourceOwns(source,grant)
                    || grant.startedAt()==null || observed==null || observed.isBefore(grant.startedAt())) throw inactive();
            requireUnexpired(source,grant,now);
            generation=grant.generation();
        } else if (ticket!=null || grant!=null && grant.generation()>0) throw inactive();
        var rules=policy.values();rules.validate(latitude,longitude,accuracy,observed,now);
        var previous=generation==0?locations.current(booking):locations.current(booking,generation);
        if (previous.isPresent()) {
            var old=previous.get();
            if (!old.reservationId().equals(reservation.id()) || !old.driverId().equals(reservation.driverId())) throw inactive();
            if (observed.equals(old.observedAt()) && latitude==old.latitude() && longitude==old.longitude() && accuracy==old.accuracyMeters()) {
                if (generation!=0) requireUnexpired(source,grant,locations.now());
                return receipt(old);
            }
            if (!observed.isAfter(old.observedAt())) throw new DispatchException(HttpStatus.CONFLICT,"LOCATION_OUT_OF_ORDER","A newer location has already been received.");
            if (now.isBefore(old.receivedAt().plus(rules.minInterval()))) throw new DispatchException(HttpStatus.TOO_MANY_REQUESTS,"LOCATION_RATE_LIMITED","Location updates are too frequent.");
        }
        var sample=new RideLocationRepository.Sample(booking,reservation.id(),reservation.driverId(),source.session(),latitude,longitude,accuracy,observed,now);
        boolean written=locations.upsert(sample,rules.minInterval(),generation);
        // Check the database clock after the statement's locks and writes, while rollback can still discard the point.
        if (generation!=0) requireUnexpired(source,grant,locations.now());
        if (!written) throw new DispatchException(HttpStatus.CONFLICT,"LOCATION_OUT_OF_ORDER","Location ordering conflict.");
        integrity.observeUpload(booking,previous.map(RideLocationService::fix),fix(sample));
        return receipt(sample);
    }
    private static RideIntegrityPolicy.Fix fix(RideLocationRepository.Sample s) {
        return new RideIntegrityPolicy.Fix(s.latitude(),s.longitude(),s.accuracyMeters(),s.observedAt(),s.receivedAt());
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Admission admit(UUID booking,boolean includePoint) {
        String status=bookings.ownRideTrackingStatus(booking).orElseThrow(this::missing);
        if (!active(status)) throw inactive();
        var reservation=dispatch.activeBookingReservation(booking).orElseThrow(this::inactive);
        verify(reservation);
        var grant=grants.enabled() || !includePoint?authority.find(booking,false).orElse(null):null;
        Instant now=locations.now();
        if (grants.enabled()) {
            if (grant==null || !grant.active(now) || !reservation.id().equals(grant.reservation())
                    || !reservation.driverId().equals(grant.driver())
                    || !drivers.authorizedRideLocationSource(grant.driver(),grant.session())) return Admission.DENIED;
            return new Admission(grant.generation(),grant.expiresAt(),
                    includePoint?point(reservation,grant,now):Optional.empty());
        }
        if (grant!=null && grant.generation()>0) return Admission.DENIED;
        return new Admission(0,null,includePoint?point(reservation,null,now):Optional.empty());
    }

    private Optional<Snapshot> point(DispatchRepository.Reservation reservation,TrackingAuthorityRepository.Authority grant,Instant now) {
        var found=authorizedPoint(reservation,grant);
        if (found.isEmpty()) return Optional.empty();
        var sample=found.get();
        Instant expires=policy.values().expiresAt(sample.observedAt(),sample.receivedAt());
        if (grant!=null) expires=earliest(expires,grant.expiresAt());
        if (!expires.isAfter(now) || sample.receivedAt().isAfter(now) || sample.observedAt().isAfter(now.plus(policy.values().futureSkew()))
                || sample.accuracyMeters()>policy.values().maxAccuracyMeters()) return Optional.empty();
        return Optional.of(new Snapshot(sample.latitude(),sample.longitude(),sample.accuracyMeters(),sample.observedAt(),expires));
    }

    /** The caller already verified the accepted booking and reservation. ARRIVE applies its own GPS limits. */
    Optional<RideLocationRepository.Sample> arrivalSample(DispatchRepository.Reservation reservation) {
        var grant=authority.find(reservation.bookingId(),false).orElse(null);
        if (!grants.enabled()) {
            return grant!=null && grant.generation()>0?Optional.empty():authorizedPoint(reservation,null);
        }
        if (grant==null || !grant.active(locations.now()) || !reservation.id().equals(grant.reservation())
                || !reservation.driverId().equals(grant.driver())
                || !drivers.authorizedRideLocationSource(grant.driver(),grant.session())) return Optional.empty();
        return authorizedPoint(reservation,grant);
    }

    private Optional<RideLocationRepository.Sample> authorizedPoint(DispatchRepository.Reservation reservation,
            TrackingAuthorityRepository.Authority grant) {
        var found=grant==null?locations.current(reservation.bookingId()):locations.current(reservation.bookingId(),grant.generation());
        if (found.isEmpty()) return Optional.empty();
        var sample=found.get();
        if (!sample.reservationId().equals(reservation.id()) || !sample.driverId().equals(reservation.driverId())
                || (grant==null?!drivers.authorizedRideLocationSource(sample.driverId(),sample.sourceSessionId())
                               :!grant.session().equals(sample.sourceSessionId()))) return Optional.empty();
        return found;
    }

    @Transactional(readOnly=true,timeout=3)
    public Map<UUID,TrackingAuthorityRepository.Observation> observe(List<UUID> bookings) {
        return grants.enabled()?authority.observe(bookings,policy.values().freshness()):Map.of();
    }

    private Instant earliest(Instant first,Instant second) {return first.isBefore(second)?first:second;}
    private void verify(DispatchRepository.Reservation r) {
        if (!dispatch.acceptedReceipt(r) || !bookings.confirmedAssignment(r.bookingId(),r.driverId(),r.id(),r.createdAt())) throw inactive();
    }
    private boolean active(String status) {return List.of("ASSIGNED","ARRIVED","IN_PROGRESS").contains(status);}
    private DispatchException missing() {return new DispatchException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking was not found.");}
    private DispatchException inactive() {return new DispatchException(HttpStatus.CONFLICT,"RIDE_TRACKING_INACTIVE","Ride tracking is unavailable for this booking.");}
    private Receipt receipt(RideLocationRepository.Sample s) {return new Receipt(s.observedAt(),s.receivedAt(),policy.values().expiresAt(s.observedAt(),s.receivedAt()));}

    @Transactional
    public int removeExpiredBatch() {return authority.removeExpired()+locations.removeBefore(locations.now().minus(policy.values().retention()));}

    public record Ticket(UUID ticket) {
        @Override public String toString() {return "TrackingTicket[redacted]";}
    }
    public record Lease(Instant serverNow,Instant expiresAt,Instant renewAfter) { }
    public record Admission(long generation,Instant expiresAt,Optional<Snapshot> sample) {
        public static final Admission DENIED=new Admission(-1,null,Optional.empty());
        public boolean allowed() {return generation>=0;}
    }
    public record Receipt(Instant observedAt,Instant receivedAt,Instant expiresAt) { }
    public record Snapshot(double latitude,double longitude,double accuracyMeters,Instant observedAt,Instant expiresAt) {
        @Override public String toString() {return "RideLocationSnapshot[redacted]";}
    }
}
