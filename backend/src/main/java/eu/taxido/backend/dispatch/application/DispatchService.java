package eu.taxido.backend.dispatch.application;

import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.bookings.application.AbortReason;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.vehicles.application.VehicleService;
import eu.taxido.backend.fleet.application.FleetPolicy;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.dispatch.domain.DispatchOffer;
import eu.taxido.backend.dispatch.repository.DispatchRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true)
public class DispatchService {
    private final DispatchRepository repository;
    private final BookingService bookings;
    private final DriverService drivers;
    private final VehicleService vehicles;
    private final FleetPolicy fleets;
    private final IdentityAccountAccess accounts;
    private final DispatchPolicy policy;
    private final Clock clock;
    private final eu.taxido.backend.drivers.application.DriverLocationService locations;
    private final eu.taxido.backend.drivers.application.DriverLocationPolicy locationPolicy;
    private final AutomaticDispatchSettings automatic;
    private final io.micrometer.core.instrument.MeterRegistry metrics;
    public DispatchService(DispatchRepository repository,BookingService bookings,DriverService drivers,VehicleService vehicles,FleetPolicy fleets,
            IdentityAccountAccess accounts,DispatchPolicy policy,Clock clock,eu.taxido.backend.drivers.application.DriverLocationService locations,
            eu.taxido.backend.drivers.application.DriverLocationPolicy locationPolicy,AutomaticDispatchSettings automatic,io.micrometer.core.instrument.MeterRegistry metrics) {
        this.repository=repository;this.bookings=bookings;this.drivers=drivers;this.vehicles=vehicles;this.fleets=fleets;this.accounts=accounts;this.policy=policy;this.clock=clock;
        this.locations=locations;this.locationPolicy=locationPolicy;this.automatic=automatic;this.metrics=metrics;
    }
    /** Trusted backend candidate input; SYSTEM audit semantics and eligibility-first retries are retained. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public OfferView offer(UUID bookingId,UUID driverId) {
        if(bookingId==null || driverId==null) throw invalid();
        if(!policy.enabled()) throw conflict("DISPATCH_DISABLED","Dispatch offers are not enabled.");
        return view(createOffer(bookingId,driverId,null).offer());
    }
    /** Privileged HTTP use case. The permanent pair is also the response-loss recovery key. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public AdminOfferReceipt createAdminOffer(UUID bookingId,UUID driverId) {
        UUID actor=accounts.requireAdministrator();
        if(bookingId==null || driverId==null) throw invalid();
        repository.commandLockTimeout();
        var result=createOffer(bookingId,driverId,actor);var offer=result.offer();var current=view(offer);
        return new AdminOfferReceipt(offer.id(),bookingId,driverId,offer.vehicleId(),offer.status(),current.effectiveStatus(),
                current.actionable(),offer.createdAt(),offer.expiresAt(),current.unavailabilityReason(),result.created());
    }
    private OfferCreation createOffer(UUID bookingId,UUID driverId,UUID administrator) {
        return createOffer(bookingId,driverId,administrator,null);
    }
    /** AD02 trusted application capability, deliberately without an HTTP entry point. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public AutomaticOfferReceipt createAutomaticOffer(AutomaticOfferDecision decision) {
        if(decision==null || !automatic.enabled()) throw conflict("DISPATCH_DISABLED","Automatic evaluation is disabled.");
        var eta=decision.eta();repository.commandLockTimeout();
        try {
            var result=createOffer(eta.pickup().bookingId(),eta.origin().driverId(),null,decision);var offer=result.offer();
            metrics.counter("taxido.dispatch.system.offers","outcome",result.created()?"CREATED":"REPLAY").increment();
            return new AutomaticOfferReceipt(offer.id(),offer.bookingId(),offer.driverId(),offer.vehicleId(),offer.createdAt(),offer.expiresAt(),result.created());
        } catch(DispatchException failure) {metrics.counter("taxido.dispatch.system.offers","outcome",failure.code().equals("STALE_SNAPSHOT")?"STALE":"CONFLICT").increment();throw failure;}
    }
    public record AutomaticOfferReceipt(UUID offerId,UUID bookingId,UUID driverId,UUID vehicleId,Instant createdAt,Instant expiresAt,boolean created) { }
    private OfferCreation createOffer(UUID bookingId,UUID driverId,UUID administrator,AutomaticOfferDecision decision) {
        var context=lockContext(bookingId,driverId,administrator);
        if(decision!=null) {
            var eta=decision.eta();
            if(!bookings.pickupSnapshot(bookingId).filter(eta.pickup()::equals).isPresent()) throw stale();
            var prior=repository.pair(bookingId,driverId);
            if(prior.isPresent()) {
                var offer=prior.get();
                if(!offer.vehicleId().equals(eta.origin().vehicleId()) || !offer.assignmentId().equals(eta.origin().assignmentId())) throw stale();
                return new OfferCreation(offer,false);
            }
        }
        if(administrator!=null) {
            accounts.requireAdministrator();
            var existing=repository.pair(bookingId,driverId);
            if(existing.isPresent()) {
                // Refresh any JPA state read before Account/Booking waits, without demanding today's eligibility.
                drivers.lockForRecovery(driverId);
                var current=drivers.dispatchCandidate(driverId);
                if(current.vehicleId()!=null) vehicles.lockForDispatch(current.vehicleId());
                accounts.requireAdministrator();
                return new OfferCreation(repository.pair(bookingId,driverId).orElseThrow(this::missing),false);
            }
        }
        if(!policy.enabled()) throw conflict("DISPATCH_DISABLED","Dispatch offers are not enabled.");
        if(!context.ready()) throw conflict("BOOKING_NOT_READY","Booking is not ready for Dispatch.");
        var candidate=drivers.lockForDispatch(driverId,context.vehicleCategory());
        if(decision!=null) validateAutomatic(decision,candidate);
        if(administrator!=null) accounts.requireAdministrator();
        // Waiting on Driver/Vehicle locks must not allow the Booking deadline to be bypassed.
        if(!bookings.dispatchContext(bookingId).orElseThrow().ready()) throw conflict("BOOKING_NOT_READY","Booking is not ready for Dispatch.");
        var existing=repository.pair(bookingId,driverId);
        if(existing.isPresent()) return new OfferCreation(existing.get(),false);
        // Trusted internal callers retain their existing non-actionable-offer behavior; HTTP never creates for busy capacity.
        if((administrator!=null || decision!=null) && repository.occupied(driverId,candidate.vehicleId())) throw conflict("CAPACITY_UNAVAILABLE","Driver or vehicle is already reserved.");
        Instant now=now();
        if(context.searchDeadline()!=null && !now.isBefore(context.searchDeadline())) throw conflict("BOOKING_NOT_READY","Booking search deadline elapsed.");
        var preview=context.stops().stream().map(s->new DispatchOffer.AreaPoint(s.position(),s.kind(),s.latitude().setScale(2,RoundingMode.HALF_UP),s.longitude().setScale(2,RoundingMode.HALF_UP))).toList();
        var offer=new DispatchOffer(UUID.randomUUID(),bookingId,driverId,candidate.vehicleId(),candidate.assignmentId(),"OFFERED",now,now.plus(policy.ttl()),null,null,null,context.vehicleCategory(),preview);
        if(administrator!=null) accounts.requireAdministrator();
        repository.insert(offer);
        if(administrator==null) repository.audit(offer,"OFFERED","OFFER_CREATED",now);
        else repository.adminCreationAudit(offer,administrator,now);
        if(decision!=null && (!decision.eta().current(now()) || !bookings.dispatchContext(bookingId).orElseThrow().ready())) throw stale();
        return new OfferCreation(offer,true);
    }
    private void validateAutomatic(AutomaticOfferDecision decision,DriverService.DispatchCandidate candidate) {
        var eta=decision.eta();var origin=eta.origin();
        if(!candidate.vehicleId().equals(origin.vehicleId()) || !candidate.assignmentId().equals(origin.assignmentId())) throw stale();
        var sample=locations.lockForDispatch(origin.driverId()).orElseThrow(this::stale);
        Instant now=now();
        if(!eta.current(now) || !sample.observedAt().equals(origin.observedAt()) || !sample.receivedAt().equals(origin.receivedAt())
                || Double.compare(sample.latitude(),origin.latitude())!=0 || Double.compare(sample.longitude(),origin.longitude())!=0
                || Double.compare(sample.accuracyMeters(),origin.accuracyMeters())!=0 || sample.accuracyMeters()>locationPolicy.maxAccuracyMeters()
                || !locationPolicy.expiresAt(sample.observedAt(),sample.receivedAt()).equals(origin.expiresAt())
                || !now.isBefore(origin.expiresAt()) || sample.receivedAt().isAfter(now) || sample.observedAt().isAfter(now.plus(locationPolicy.futureSkew()))) throw stale();
    }
    private DispatchException stale() {return conflict("STALE_SNAPSHOT","Automatic dispatch snapshot is no longer current.");}
    private BookingService.DispatchContext lockContext(UUID bookingId,UUID driverId) {
        return lockContext(bookingId,driverId,null);
    }
    private BookingService.DispatchContext lockContext(UUID bookingId,UUID driverId,UUID administrator) {
        fleets.lockDispatchContext();
        var context=bookings.dispatchContext(bookingId).orElseThrow(this::missingBooking);
        var candidate=drivers.dispatchCandidate(driverId);
        if(candidate.accountId()==null) throw conflict("CANDIDATE_NOT_ELIGIBLE","Candidate is not eligible.");
        Stream.of(context.ownerAccountId(),candidate.accountId(),administrator).filter(java.util.Objects::nonNull).distinct().sorted().forEach(accounts::lockExistingAccountForDispatch);
        return bookings.lockForDispatch(bookingId).orElseThrow(this::missingBooking);
    }
    private record OfferCreation(DispatchOffer offer,boolean created) { }
    public OfferPage ownPage(int page,int size) {
        if(page<0 || page>10000 || size<1 || size>100) throw invalid();
        UUID driver=currentDriver();var rows=repository.ownPage(driver,page*size,size+1);
        return new OfferPage(rows.stream().limit(size).map(this::view).toList(),page,size,rows.size()>size);
    }
    public OfferView own(UUID id) {return view(repository.own(id,currentDriver()).orElseThrow(this::missing));}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public DriverBookingView activeBooking() {
        UUID driver=currentDriver();
        var reservation=repository.activeReservation(null,driver).orElseThrow(()->new DispatchException(HttpStatus.NOT_FOUND,"ACTIVE_BOOKING_NOT_FOUND","Active booking was not found."));
        return driverBookingView(reservation,bookings.driverBooking(reservation.bookingId(),driver,reservation.id()));
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public DriverBookingView arrive(UUID id) {
        var reservation=lockAssignedBooking(id);
        return driverBookingView(reservation,bookings.arrive(id,accounts.requireAuthenticatedAccount(),reservation.driverId(),reservation.id()));
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public DriverBookingView startRide(UUID id) {
        var reservation=lockAssignedBooking(id);
        return driverBookingView(reservation,bookings.startRide(id,accounts.requireAuthenticatedAccount(),reservation.driverId(),reservation.id()));
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public CompletionView completeRide(UUID id) {
        UUID actor=accounts.requireAuthenticatedAccount(),driver=currentDriver();
        var preliminary=repository.ownReservation(id,driver).orElseThrow(this::missingAssignedBooking);
        accounts.lockExistingAccountForDispatch(actor);
        var booking=bookings.lockForDispatch(id).orElseThrow(this::missingAssignedBooking);
        accounts.requireAuthenticatedAccount();currentDriver();drivers.lockForBookingAction(driver);
        vehicles.lockForDispatch(preliminary.vehicleId());
        var reservation=repository.lockOwnReservation(id,driver).orElseThrow(this::missingAssignedBooking);
        if(!repository.acceptedReceipt(reservation)) throw conflict("BOOKING_STATE_CONFLICT","Reservation has no accepted offer receipt.");
        boolean retry=booking.status().equals("COMPLETED");
        if(!(retry && reservation.status().equals("RELEASED")) && !(booking.status().equals("IN_PROGRESS") && reservation.status().equals("ACTIVE"))) throw conflict("BOOKING_STATE_CONFLICT","Booking and reservation do not allow completion.");
        var result=bookings.completeRide(id,actor,driver,reservation.id(),reservation.createdAt());
        if(!retry) {
            if(!repository.release(reservation,result.completedAt())) throw conflict("CAPACITY_STATE_CONFLICT","Reservation could not be released.");
            repository.releaseAudit(reservation,actor,result.completedAt());
            reservation=repository.ownReservation(id,driver).orElseThrow(this::missingAssignedBooking);
        }
        if(!reservation.status().equals("RELEASED") || !"RIDE_COMPLETED".equals(reservation.releaseReason())
                || !result.completedAt().equals(reservation.releasedAt()) || !repository.releaseConfirmed(reservation,actor,result.completedAt())) throw conflict("BOOKING_STATE_CONFLICT","Completion has no consistent release receipt.");
        return new CompletionView(id,"COMPLETED",result.arrivedAt(),result.startedAt(),result.completedAt(),driver,reservation.vehicleId(),true);
    }
    /** Minimal global ADMIN read of an active reserved ride; no customer contact or internal note. */
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public RecoveryBookingView recoveryBooking(UUID id) {
        accounts.requireAdministrator();var context=bookings.dispatchContext(id).orElseThrow(this::missingBooking);
        if(!List.of("ASSIGNED","ARRIVED","IN_PROGRESS").contains(context.status())) throw missingAssignedBooking();
        var reservation=repository.bookingReservation(id).orElseThrow(this::inconsistentRecovery);
        if(!reservation.status().equals("ACTIVE") || !repository.acceptedReceipt(reservation)) throw inconsistentRecovery();
        var booking=bookings.recoveryBooking(id,reservation.driverId(),reservation.id(),reservation.createdAt());
        return new RecoveryBookingView(id,booking.status(),booking.createdAt(),booking.arrivedAt(),booking.startedAt(),reservation.driverId(),reservation.vehicleId(),true);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public AbortView abortRide(UUID id,AbortReason reason,String note,String key) {
        UUID actor=accounts.requireAdministrator();BookingService.validateAbort(reason,note);
        if(key==null || !key.matches("[A-Za-z0-9_-]{16,128}")) throw new DispatchException(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY","One valid Idempotency-Key is required.");
        byte[] keyHash=hash(key),requestHash=hash("ABORT_BOOKING_V1\n"+id+"\n"+reason.name()+"\n"+(note==null?"":note));
        var prior=bookings.abortDecision(keyHash);
        if(prior.isPresent() && !java.security.MessageDigest.isEqual(requestHash,prior.get().requestHash())) throw idempotencyConflict();
        var preliminaryBooking=bookings.dispatchContext(id).orElseThrow(this::missingBooking);
        if(!List.of("ASSIGNED","ARRIVED","IN_PROGRESS","ABORTED").contains(preliminaryBooking.status())) throw conflict("BOOKING_STATE_CONFLICT","Booking cannot be administratively aborted in its current state.");
        var preliminary=repository.bookingReservation(id).orElseThrow(this::inconsistentRecovery);
        UUID driverAccount=drivers.recoveryAccountId(preliminary.driverId());
        Stream.of(actor,driverAccount).distinct().sorted().forEach(accounts::lockExistingAccountForDispatch);
        accounts.requireAdministrator();
        prior=bookings.abortDecision(keyHash);
        if(prior.isPresent() && !java.security.MessageDigest.isEqual(requestHash,prior.get().requestHash())) throw idempotencyConflict();
        var context=bookings.lockForDispatch(id).orElseThrow(this::missingBooking);
        if(!driverAccount.equals(drivers.lockForRecovery(preliminary.driverId()))) throw inconsistentRecovery();
        vehicles.lockForDispatch(preliminary.vehicleId());
        var reservation=repository.lockBookingReservation(id).orElseThrow(this::inconsistentRecovery);
        if(!reservation.id().equals(preliminary.id()) || !reservation.driverId().equals(preliminary.driverId())
                || !reservation.vehicleId().equals(preliminary.vehicleId()) || !repository.acceptedReceipt(reservation)) throw inconsistentRecovery();
        boolean retry=context.status().equals("ABORTED");
        if(!(retry && reservation.status().equals("RELEASED") && "RIDE_ABORTED".equals(reservation.releaseReason()))
                && !(List.of("ASSIGNED","ARRIVED","IN_PROGRESS").contains(context.status()) && reservation.status().equals("ACTIVE"))) throw inconsistentRecovery();
        var decision=bookings.abortRide(id,actor,reservation.driverId(),reservation.id(),reservation.createdAt(),reason,note,keyHash,requestHash);
        if(!retry) {
            if(!repository.releaseAborted(reservation,decision.abortedAt())) throw conflict("CAPACITY_STATE_CONFLICT","Reservation could not be released.");
            repository.abortReleaseAudit(reservation,actor,decision.decisionId(),decision.abortedAt());
            reservation=repository.bookingReservation(id).orElseThrow(this::inconsistentRecovery);
        }
        if(!reservation.status().equals("RELEASED") || !"RIDE_ABORTED".equals(reservation.releaseReason())
                || !decision.abortedAt().equals(reservation.releasedAt())
                || !repository.abortReleaseConfirmed(reservation,actor,decision.decisionId(),decision.abortedAt())) throw inconsistentRecovery();
        return new AbortView(id,decision.previousStatus(),"ABORTED",decision.abortedAt(),true,decision.decisionId());
    }
    private byte[] hash(String value) {
        try{return java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    private DispatchException idempotencyConflict() {return conflict("IDEMPOTENCY_CONFLICT","Idempotency-Key was already used for a different request.");}
    private DispatchException inconsistentRecovery() {return conflict("RECOVERY_STATE_INCONSISTENT","Recovery history is inconsistent and requires investigation.");}
    private DispatchRepository.Reservation lockAssignedBooking(UUID id) {
        UUID actor=accounts.requireAuthenticatedAccount(),driver=currentDriver();
        repository.activeReservation(id,driver).orElseThrow(this::missingAssignedBooking);
        // No Fleet/Vehicle/Offer locks: these actions use immutable accepted context and retain capacity.
        accounts.lockExistingAccountForDispatch(actor);
        bookings.lockForDispatch(id).orElseThrow(this::missingAssignedBooking);
        accounts.requireAuthenticatedAccount();currentDriver();drivers.lockForBookingAction(driver);
        return repository.activeReservation(id,driver).orElseThrow(this::missingAssignedBooking);
    }
    private DriverBookingView driverBookingView(DispatchRepository.Reservation reservation,BookingService.DriverBookingContext booking) {
        return new DriverBookingView(booking.bookingId(),booking.status(),booking.arrivedAt(),booking.startedAt(),reservation.driverId(),reservation.vehicleId(),booking.stops());
    }
    private DispatchException missingAssignedBooking() {return new DispatchException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Assigned booking was not found.");}
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public AcceptanceView accept(UUID id) {
        UUID driver=currentDriver();var preliminary=repository.own(id,driver).orElseThrow(this::missing);
        var context=lockContext(preliminary.bookingId(),driver);
        UUID actor=accounts.requireAuthenticatedAccount();currentDriver();
        // Replays require live ownership, but must survive TTL/eligibility changes after the original commit.
        var current=repository.own(id,driver).orElseThrow(this::missing);
        if(current.status().equals("ACCEPTED")) return repository.accepted(id,driver).orElseThrow(()->new IllegalStateException("Accepted offer has no reservation"));
        if(!current.status().equals("OFFERED") || !context.ready() || !now().isBefore(current.expiresAt())) throw conflict("OFFER_NOT_ACTIONABLE","Offer can no longer be accepted.");
        var candidate=drivers.lockForDispatch(driver,context.vehicleCategory());
        if(!current.vehicleId().equals(candidate.vehicleId()) || !current.assignmentId().equals(candidate.assignmentId())) throw conflict("CANDIDATE_NOT_ELIGIBLE","Offer assignment is no longer current.");
        var all=repository.lockBookingOffers(current.bookingId());
        var offer=all.stream().filter(o->o.id().equals(id)).findFirst().orElseThrow(this::missing);
        Instant confirmed=now();
        if(!offer.status().equals("OFFERED") || !confirmed.isBefore(offer.expiresAt()) || !bookings.dispatchContext(offer.bookingId()).orElseThrow().ready()) throw conflict("OFFER_NOT_ACTIONABLE","Offer can no longer be accepted.");
        accounts.requireAuthenticatedAccount();currentDriver();
        if(repository.occupied(driver,offer.vehicleId())) throw conflict("CAPACITY_UNAVAILABLE","Driver or vehicle is already reserved.");
        UUID reservation=UUID.randomUUID();repository.reserve(reservation,offer,confirmed);
        close(offer,"ACCEPTED","DRIVER_ACCEPTED",confirmed);
        bookings.assignDriver(offer.bookingId(),actor,driver,reservation,confirmed);
        for(var competing:all) if(!competing.id().equals(id) && competing.status().equals("OFFERED")) close(competing,"REVOKED","BOOKING_ASSIGNED",confirmed);
        return new AcceptanceView(offer.bookingId(),id,"ASSIGNED",driver,offer.vehicleId(),confirmed);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public OfferView decline(UUID id) {
        UUID driver=currentDriver();var preliminary=repository.own(id,driver).orElseThrow(this::missing);
        var context=lockContext(preliminary.bookingId(),driver);
        accounts.requireAuthenticatedAccount();currentDriver();
        // Eligibility locks precede Offer. Replays need only live ownership, not today's operational eligibility.
        if(preliminary.status().equals("OFFERED") && context.ready() && now().isBefore(preliminary.expiresAt())) {
            drivers.lockForDispatch(driver,context.vehicleCategory());
        }
        var offer=repository.lockOwn(id,driver).orElseThrow(this::missing);
        if(offer.status().equals("DECLINED")) return view(offer);
        var validity=validity(offer);
        if(!offer.status().equals("OFFERED") || validity!=null) throw conflict("OFFER_NOT_ACTIONABLE","Offer can no longer be declined as active.");
        Instant now=now();close(offer,"DECLINED","DRIVER_DECLINED",now);return view(repository.own(id,driver).orElseThrow());
    }
    /** Bounded expiry + reconciliation; only Offer locks, with non-locking cross-module reads. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public int reconcileBatch() {
        int changed=0;
        for(var offer:repository.lockBatch(now(),policy.batchSize())) {
            String reason=validity(offer);Instant now=now();
            if(reason!=null) {close(offer,reason.equals("OFFER_TTL_ELAPSED")?"EXPIRED":"REVOKED",reason,now);changed++;}
            else repository.checked(offer.id(),now);
        }
        return changed;
    }
    private void close(DispatchOffer offer,String target,String reason,Instant now) {
        if(!offer.status().equals("OFFERED") || !repository.close(offer.id(),target,reason,now)) throw conflict("OFFER_STATE_CONFLICT","Offer state changed.");
        repository.audit(offer,target,reason,now);
    }
    private UUID currentDriver() {return drivers.me(accounts.requireAuthenticatedAccount()).driverId();}
    private String validity(DispatchOffer offer) {
        if(!now().isBefore(offer.expiresAt())) return "OFFER_TTL_ELAPSED";
        var booking=bookings.dispatchContext(offer.bookingId());
        if(booking.isEmpty() || !booking.get().ready()) return "BOOKING_NOT_READY";
        var candidate=drivers.dispatchCandidate(offer.driverId());
        if(!candidate.eligible() || !offer.vehicleId().equals(candidate.vehicleId()) || !offer.assignmentId().equals(candidate.assignmentId())
                || !offer.vehicleCategory().equals(candidate.category())) return "CANDIDATE_NOT_ELIGIBLE";
        if(repository.occupied(offer.driverId(),offer.vehicleId())) return "CAPACITY_UNAVAILABLE";
        return null;
    }
    private OfferView view(DispatchOffer o) {
        String reason=o.status().equals("OFFERED")?validity(o):null;
        String effective=reason==null?o.status():reason.equals("OFFER_TTL_ELAPSED")?"EXPIRED":"REVOKED";
        return new OfferView(o.id(),o.bookingId(),o.vehicleId(),o.status(),effective,effective.equals("OFFERED"),o.createdAt(),o.expiresAt(),o.respondedAt(),o.reasonCode(),reason,o.vehicleCategory(),"APPROXIMATE_0_01_DEGREE",o.routePreview());
    }
    private Instant now() {return clock.instant().truncatedTo(ChronoUnit.MICROS);}
    private DispatchException invalid() {return new DispatchException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Dispatch request is invalid.");}
    private DispatchException missing() {return new DispatchException(HttpStatus.NOT_FOUND,"OFFER_NOT_FOUND","Offer was not found.");}
    private DispatchException missingBooking() {return new DispatchException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking was not found.");}
    private DispatchException conflict(String code,String message) {return new DispatchException(HttpStatus.CONFLICT,code,message);}
    public record OfferPage(List<OfferView> items,int page,int size,boolean hasNext) {public OfferPage {items=List.copyOf(items);}}
}
