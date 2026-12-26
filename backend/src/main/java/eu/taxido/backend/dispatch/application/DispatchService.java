package eu.taxido.backend.dispatch.application;

import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.bookings.application.ArrivalCheck;
import eu.taxido.backend.drivers.application.DriverException;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.drivers.application.DriverView;
import eu.taxido.backend.vehicles.application.VehicleView;
import eu.taxido.backend.vehicles.application.VehicleService;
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
    private final IdentityAccountAccess accounts;
    private final DispatchPolicy policy;
    private final Clock clock;
    private final eu.taxido.backend.drivers.application.DriverLocationService locations;
    private final eu.taxido.backend.drivers.application.DriverLocationPolicy locationPolicy;
    private final AutomaticDispatchSettings automatic;
    private final io.micrometer.core.instrument.MeterRegistry metrics;
    private final eu.taxido.backend.dispatch.repository.AutomaticDispatchRepository coordination;
    private final AutomaticDispatchCoordination claims;
    private final AutomaticOrchestrationSettings orchestration;
    private final eu.taxido.backend.earnings.application.EarningsService earnings;
    private final GeographicDriverDiscovery geography;
    private final RideIntegrity integrity;
    public DispatchService(DispatchRepository repository,BookingService bookings,DriverService drivers,VehicleService vehicles,
            IdentityAccountAccess accounts,DispatchPolicy policy,Clock clock,eu.taxido.backend.drivers.application.DriverLocationService locations,
            eu.taxido.backend.drivers.application.DriverLocationPolicy locationPolicy,AutomaticDispatchSettings automatic,io.micrometer.core.instrument.MeterRegistry metrics,
            eu.taxido.backend.dispatch.repository.AutomaticDispatchRepository coordination,AutomaticDispatchCoordination claims,AutomaticOrchestrationSettings orchestration,
            eu.taxido.backend.earnings.application.EarningsService earnings,GeographicDriverDiscovery geography,
            RideIntegrity integrity) {
        this.integrity=integrity;
        this.repository=repository;this.bookings=bookings;this.drivers=drivers;this.vehicles=vehicles;this.accounts=accounts;this.policy=policy;this.clock=clock;
        this.locations=locations;this.locationPolicy=locationPolicy;this.automatic=automatic;this.metrics=metrics;
        this.coordination=coordination;this.claims=claims;this.orchestration=orchestration;
        this.earnings=earnings;
        this.geography=geography;
    }
    /** AD02 trusted application capability, deliberately without an HTTP entry point. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public AutomaticOfferReceipt createAutomaticOffer(AutomaticOfferDecision decision) {
        if(decision==null || !automatic.enabled()) throw conflict("DISPATCH_DISABLED","Automatic evaluation is disabled.");
        var eta=decision.eta();repository.commandLockTimeout();
        try {
            var result=createOffer(eta.pickup().bookingId(),eta.origin().driverId(),decision);var offer=result.offer();
            metrics.counter("taxido.dispatch.system.offers","outcome",result.created()?"CREATED":"REPLAY").increment();
            return new AutomaticOfferReceipt(offer.id(),offer.bookingId(),offer.driverId(),offer.vehicleId(),offer.createdAt(),offer.expiresAt(),result.created());
        } catch(DispatchException failure) {metrics.counter("taxido.dispatch.system.offers","outcome",failure.code().equals("STALE_SNAPSHOT")?"STALE":"CONFLICT").increment();throw failure;}
    }
    public record AutomaticOfferReceipt(UUID offerId,UUID bookingId,UUID driverId,UUID vehicleId,Instant createdAt,Instant expiresAt,boolean created) { }
    private OfferCreation createOffer(UUID bookingId,UUID driverId,AutomaticOfferDecision decision) {
        var context=lockContext(bookingId,driverId);
        if(repository.hasManualHistory(bookingId)) throw conflict("BOOKING_NOT_READY","Historical manual dispatch cannot be automatically reassigned.");
        AutomaticDispatchClaim claim=decision.claim();
        if(claim!=null) {
            if(!bookingId.equals(claim.bookingId())) throw stale();
            claims.requireClaim(claim);
        }
        var eta=decision.eta();
        if(bookings.pickupSnapshot(bookingId).filter(eta.pickup()::equals).isEmpty()) throw stale();
        var prior=repository.pair(bookingId,driverId);
        if(prior.isPresent()) {
            var offer=prior.get();
            if(!offer.vehicleId().equals(eta.origin().vehicleId()) || !offer.assignmentId().equals(eta.origin().assignmentId())) throw stale();
            if(claim!=null) coordination.committed(bookingId,offer.id(),offer.expiresAt(),orchestration.pollDelay(),false);
            return new OfferCreation(offer,false);
        }
        if(!policy.enabled()) throw conflict("DISPATCH_DISABLED","Dispatch offers are not enabled.");
        if(!context.ready()) throw conflict("BOOKING_NOT_READY","Booking is not ready for Dispatch.");
        var workflow=coordination.state(bookingId,true,false);
        if(claim==null && workflow.isPresent()) throw conflict("CLAIM_REQUIRED","Coordinated dispatch requires a valid claim.");
        if(workflow.isPresent() && !workflow.get().mode().equals("AUTO")) throw conflict("BOOKING_NOT_READY","Automatic dispatch is paused for this booking.");
        if(repository.pendingBookingOffers(bookingId)>0) throw conflict("AUTOMATIC_OFFER_PENDING","A previous offer must be reconciled first.");
        var candidate=drivers.lockForDispatch(driverId,context.vehicleCategory());
        validateAutomatic(decision,candidate);
        // Waiting on Driver/Vehicle locks must not allow the Booking deadline to be bypassed.
        if(!bookings.dispatchContext(bookingId).orElseThrow().ready()) throw conflict("BOOKING_NOT_READY","Booking is not ready for Dispatch.");
        var existing=repository.pair(bookingId,driverId);
        if(existing.isPresent()) return new OfferCreation(existing.get(),false);
        if(repository.occupied(driverId,candidate.vehicleId())) throw conflict("CAPACITY_UNAVAILABLE","Driver or vehicle is already reserved.");
        if(repository.pendingAutomaticCapacity(driverId,candidate.vehicleId())) throw conflict("CAPACITY_UNAVAILABLE","Driver or vehicle already has a pending automatic offer.");
        Instant now=coordination.now();
        Instant expiresAt=now.plus(DispatchPolicy.AUTOMATIC_RESPONSE_WINDOW);
        if(!automatic.gpsCoversOffer(eta.origin().expiresAt(),expiresAt)) {
            metrics.counter("taxido.dispatch.gps.reserve.rejected","stage","issue").increment();
            throw stale();
        }
        if(context.searchDeadline()==null || expiresAt.isAfter(context.searchDeadline())) throw conflict("BOOKING_NOT_READY","Insufficient response window.");
        var offer=new DispatchOffer(UUID.randomUUID(),bookingId,driverId,candidate.vehicleId(),candidate.assignmentId(),"OFFERED",now,expiresAt,null,null,null,context.vehicleCategory(),true);
        repository.insert(offer);
        repository.audit(offer,"OFFERED","OFFER_CREATED",now);
        if(!eta.current(now()) || !bookings.dispatchContext(bookingId).orElseThrow().ready()) throw stale();
        if(claim!=null) {
            claims.requireClaim(claim);coordination.committed(bookingId,offer.id(),offer.expiresAt(),orchestration.pollDelay(),true);
            if(workflow.orElseThrow().offeredCount()==0) bookings.dispatchRead(bookingId).ifPresent(b->metrics.timer("taxido.dispatch.orchestration.first_offer_wait")
                    .record(java.time.Duration.ofMillis(Math.max(0,java.time.Duration.between(b.createdAt(),now).toMillis()))));
        }
        return new OfferCreation(offer,true);
    }
    /** Short business transaction; no provider I/O. Physical reconciliation precedes another evaluation. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public boolean prepareAutomatic(AutomaticDispatchClaim claim) {
        repository.commandLockTimeout();drivers.lockDispatchContext();
        var initial=bookings.dispatchContext(claim.bookingId()).orElseThrow(this::missingBooking);
        accounts.lockExistingAccountForDispatch(initial.ownerAccountId());
        var booking=bookings.lockForDispatch(claim.bookingId()).orElseThrow(this::missingBooking);
        var state=claims.requireClaim(claim);var all=repository.lockBookingOffers(claim.bookingId());
        for(var offer:all) if(offer.status().equals("OFFERED")) {
            Instant time=offerNow(offer);
            String reason=validity(offer,time,false);
            if(reason!=null) close(offer,reason.equals("OFFER_TTL_ELAPSED")?"EXPIRED":"REVOKED",reason,time);
        }
        if(!booking.ready() || booking.searchDeadline()==null || !coordination.now().isBefore(booking.searchDeadline())) {
            if(List.of("ASSIGNED","ARRIVED","IN_PROGRESS","COMPLETED").contains(booking.status())) {
                claims.count("ACCEPTED",1);var reservation=repository.bookingReservation(claim.bookingId());
                bookings.dispatchRead(claim.bookingId()).ifPresent(b->reservation.ifPresent(r->metrics.timer("taxido.dispatch.orchestration.accepted_wait")
                        .record(java.time.Duration.ofMillis(Math.max(0,java.time.Duration.between(b.createdAt(),r.createdAt()).toMillis())))));
            } else if(booking.status().equals("EXPIRED") || booking.searchDeadline()!=null && !coordination.now().isBefore(booking.searchDeadline())) claims.count("SEARCH_TIMEOUT",1);
            coordination.terminal(claim.bookingId(),"BOOKING_TERMINAL");claims.count("BOOKING_TERMINAL",1);return false;
        }
        var reconciled=repository.lockBookingOffers(claim.bookingId());
        var pending=reconciled.stream().filter(o->o.status().equals("OFFERED")).findFirst();
        if(pending.isPresent()) {var offer=pending.get();coordination.waiting(claim.bookingId(),offer.id(),offer.expiresAt(),orchestration.pollDelay());return false;}
        if(state.activeOfferId()!=null) reconciled.stream().filter(o->o.id().equals(state.activeOfferId()) && !o.status().equals("OFFERED"))
                .findFirst().ifPresent(o->claims.count(o.status().equals("DECLINED")?"DRIVER_DECLINED":o.status().equals("EXPIRED")?"OFFER_EXPIRED":"OFFER_REVOKED",1));
        // No further offer fits: the search deadline alone ends the Booking, never this workflow before it.
        Instant time=coordination.now();
        if(time.plus(orchestration.responseWindow()).isAfter(booking.searchDeadline())) {
            coordination.finish(claim,"AWAITING_DEADLINE",java.time.Duration.between(time,booking.searchDeadline()));return false;
        }
        // Only offers and Matrix rounds spend the budget, not searches without a candidate. A spent budget ends the
        // Booking itself, so it never stays SEARCHING with nobody left to offer it to.
        if(state.offeredCount()>=orchestration.maxBookingAttempts() || state.etaRounds()>=orchestration.maxBookingAttempts()
                || !time.isBefore(state.createdAt().plus(orchestration.maxSearchAge()))) {
            bookings.expireSearch(claim.bookingId());
            coordination.terminal(claim.bookingId(),"ATTEMPTS_EXHAUSTED");claims.count("ATTEMPTS_EXHAUSTED",1);return false;
        }
        coordination.started(claim.bookingId());claims.count("EVALUATION_STARTED",1);return true;
    }
    private void validateAutomatic(AutomaticOfferDecision decision,DriverService.DispatchCandidate candidate) {
        var eta=decision.eta();var origin=eta.origin();
        if(!geography.zonesAllow(origin.driverId(),eta.pickup().latitude().doubleValue(),eta.pickup().longitude().doubleValue(),eta.pickup().placesPoint())) throw stale();
        if(!candidate.vehicleId().equals(origin.vehicleId()) || !candidate.assignmentId().equals(origin.assignmentId())) throw stale();
        var sample=locations.lockForDispatch(origin.driverId()).orElseThrow(this::stale);
        Instant now=now();
        // A newer sample keeps the paid ETA while the driver is still close to the origin it was computed from;
        // demanding the very same sample would buy a second Matrix call whenever GPS arrives during the first one.
        if(!eta.current(now) || sample.observedAt().isBefore(origin.observedAt()) || sample.receivedAt().isBefore(origin.receivedAt())
                || meters(origin.latitude(),origin.longitude(),sample.latitude(),sample.longitude())>DispatchPolicy.AUTOMATIC_ORIGIN_DRIFT_METERS
                || sample.accuracyMeters()>locationPolicy.maxAccuracyMeters()
                || !locationPolicy.expiresAt(origin.observedAt(),origin.receivedAt()).equals(origin.expiresAt())
                || !now.isBefore(origin.expiresAt()) || !now.isBefore(locationPolicy.expiresAt(sample.observedAt(),sample.receivedAt()))
                || sample.receivedAt().isAfter(now) || sample.observedAt().isAfter(now.plus(locationPolicy.futureSkew()))) throw stale();
    }
    /** Equirectangular distance; exact enough for a drift of about a hundred metres. */
    private static double meters(double latitude,double longitude,double otherLatitude,double otherLongitude) {
        double north=Math.toRadians(otherLatitude-latitude);
        double east=Math.toRadians(otherLongitude-longitude)*Math.cos(Math.toRadians((latitude+otherLatitude)/2));
        return Math.hypot(north,east)*6_371_000;
    }
    private DispatchException stale() {return conflict("STALE_SNAPSHOT","Automatic dispatch snapshot is no longer current.");}
    private BookingService.DispatchContext lockContext(UUID bookingId,UUID driverId) {
        drivers.lockDispatchContext();
        var context=bookings.dispatchContext(bookingId).orElseThrow(this::missingBooking);
        var candidate=drivers.dispatchCandidate(driverId);
        if(candidate.accountId()==null) throw conflict("CANDIDATE_NOT_ELIGIBLE","Candidate is not eligible.");
        Stream.of(context.ownerAccountId(),candidate.accountId()).distinct().sorted().forEach(accounts::lockExistingAccountForDispatch);
        return bookings.lockForDispatch(bookingId).orElseThrow(this::missingBooking);
    }
    private record OfferCreation(DispatchOffer offer,boolean created) { }
    public OfferPage ownPage(int page,int size) {
        if(page<0 || page>10000 || size<1 || size>100) throw invalid();
        UUID driver=currentDriver();var rows=repository.ownPage(driver,page*size,size+1);
        var items=rows.stream().limit(size).toList();
        Instant automaticNow=items.stream().anyMatch(DispatchOffer::automatic)?coordination.now():null;
        Instant manualNow=now();
        return new OfferPage(items.stream().map(o->view(o,o.automatic()?automaticNow:manualNow)).toList(),page,size,rows.size()>size);
    }
    List<OfferView> activeOffers(DriverReadiness readiness,int limit) {
        Instant manualNow=now();
        Instant automaticNow=coordination.now();
        var active=readiness.activeBooking();
        return repository.activeOffers(readiness.profile().driverId(),active==null?null:active.bookingId(),
                automaticNow,manualNow,limit).stream().map(o->view(o,o.automatic()?automaticNow:manualNow)).toList();
    }
    public OfferView own(UUID id) {return view(repository.own(id,currentDriver()).orElseThrow(this::missing));}
    Optional<Instant> ownedOfferExpiry(UUID id) {
        return repository.own(id,currentDriver()).map(DispatchOffer::expiresAt);
    }
    public boolean ownsOffer(UUID id) {return repository.own(id,currentDriver()).isPresent();}
    public boolean ownsReadiness(UUID id) {return currentDriver().equals(id);}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public DriverBookingView activeBooking() {
        return activeBookingFor(currentDriver()).orElseThrow(() ->
                new DispatchException(HttpStatus.NOT_FOUND,"ACTIVE_BOOKING_NOT_FOUND","Active booking was not found."));
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public DriverReadiness readiness() {
        // PostgreSQL uses one MVCC snapshot for the live session, profile, assignment and booking reads.
        UUID account=accounts.requireAuthenticatedAccount();
        DriverView profile;
        try {
            profile=drivers.me(account);
        } catch(DriverException error) {
            if(error.status()!=HttpStatus.NOT_FOUND) throw error;
            throw new DispatchException(error.status(),error.code(),error.getMessage());
        }
        return new DriverReadiness(profile,drivers.ownActiveVehicleIfAssigned(account).orElse(null),
                activeBookingFor(profile.driverId()).orElse(null));
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
    public record DriverReadiness(DriverView profile, VehicleView activeVehicle, DriverBookingView activeBooking) { }

    private Optional<DriverBookingView> activeBookingFor(UUID driver) {
        return repository.activeReservation(null,driver).map(reservation ->
                driverBookingView(reservation,bookings.driverBooking(reservation.bookingId(),driver,reservation.id())));
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public DriverBookingView arrive(UUID id,ArrivalCheck.Mode mode) {
        var reservation=lockAssignedBooking(id);
        var context=bookings.arrive(id,accounts.requireAuthenticatedAccount(),reservation.driverId(),reservation.id(),mode,stops->{
            if(mode==ArrivalCheck.Mode.MANUAL) integrity.requireNearEnough(id,geography.latestFix(reservation));
            return geography.arrival(reservation,stops);
        });
        integrity.observe(id,geography.latestFix(reservation));
        return driverBookingView(reservation,context);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public DriverBookingView startRide(UUID id) {
        var reservation=lockAssignedBooking(id);
        integrity.observe(id,geography.latestFix(reservation));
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
        var active=reservation;
        var result=bookings.completeRide(id,actor,driver,reservation.id(),reservation.createdAt(),
                ()->integrity.holdReason(id,geography.latestFix(active)));
        if(!retry) {
            if(!repository.release(reservation,result.completedAt())) throw conflict("CAPACITY_STATE_CONFLICT","Reservation could not be released.");
            repository.releaseAudit(reservation,actor,result.completedAt());
            reservation=repository.ownReservation(id,driver).orElseThrow(this::missingAssignedBooking);
        }
        if(!reservation.status().equals("RELEASED") || !"RIDE_COMPLETED".equals(reservation.releaseReason())
                || !result.completedAt().equals(reservation.releasedAt()) || !repository.releaseConfirmed(reservation,actor,result.completedAt())) throw conflict("BOOKING_STATE_CONFLICT","Completion has no consistent release receipt.");
        if(!retry && !result.paymentHeld()) {
            earnings.completed(id,driver,actor,reservation.vehicleId(),reservation.id(),reservation.acceptedOfferId());
        }
        return new CompletionView(id,"COMPLETED",result.arrivedAt(),result.startedAt(),result.completedAt(),driver,reservation.vehicleId(),true);
    }
    /** Resolves a held capture: CAPTURE charges the customer and records the Driver's earning, RELEASE frees the hold. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public PaymentDecision decideHeldRide(UUID id,boolean capture,String note) {
        UUID operator=accounts.requireAdministrator();
        var preliminary=repository.bookingReservation(id).orElseThrow(this::missingAssignedBooking);
        UUID driver=preliminary.driverId(),driverAccount=drivers.accountOf(driver);
        accounts.lockExistingAccountForDispatch(driverAccount);
        boolean changed=bookings.decideHeldPayment(id,capture,operator,note.strip());
        accounts.requireAdministrator();
        if(changed && capture) earnings.completed(id,driver,driverAccount,preliminary.vehicleId(),preliminary.id(),preliminary.acceptedOfferId());
        return new PaymentDecision(id,capture?"CAPTURE":"RELEASE");
    }
    public record PaymentDecision(UUID bookingId,String decision) { }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public AbortView abortAssignedRide(UUID id,UUID expectedDriver,UUID expectedVehicle,BookingService.AbortReason reason,boolean confirmIncident) {
        UUID actor=accounts.requireAuthenticatedAccount(),driver=currentDriver();
        if(!driver.equals(expectedDriver)) throw missingAssignedBooking();
        var preliminary=repository.ownReservation(id,driver).orElseThrow(this::missingAssignedBooking);
        accounts.lockExistingAccountForDispatch(actor);
        var booking=bookings.lockForDispatch(id).orElseThrow(this::missingAssignedBooking);
        accounts.requireActiveDriver(actor);
        if(!currentDriver().equals(driver)) throw missingAssignedBooking();
        drivers.lockForBookingAction(driver);
        vehicles.lockForDispatch(preliminary.vehicleId());
        var reservation=repository.lockOwnReservation(id,driver).orElseThrow(this::missingAssignedBooking);
        if(!reservation.vehicleId().equals(expectedVehicle) || !repository.acceptedReceipt(reservation))
            throw conflict("BOOKING_STATE_CONFLICT","Abort requires the original accepted reservation.");
        if("ASSIGNMENT_RELEASED".equals(reservation.releaseReason())) {
            var view=releasedByDriver(reservation,actor);
            if(view.reason()!=reason) throw conflict("BOOKING_STATE_CONFLICT","Abort reason differs from the original command.");
            return view;
        }
        if(booking.status().equals("ABORTED")) {
            // Ended by an operator: this command did not commit and never will.
            if(bookings.operatorAbortReceipt(id).isPresent()) throw conflict("BOOKING_STATE_CONFLICT","The ride was already ended by support.");
            var view=verifiedAbort(reservation,actor);
            if(view.reason()!=reason) throw conflict("BOOKING_STATE_CONFLICT","Abort reason differs from the original command.");
            return view;
        }
        if(!reservation.status().equals("ACTIVE")) throw conflict("BOOKING_STATE_CONFLICT","Abort requires an active reservation.");
        boolean started=booking.status().equals("IN_PROGRESS");
        if(!started) {
            if(reason==BookingService.AbortReason.OPERATIONAL_FAILURE) throw conflict("BOOKING_STATE_CONFLICT","This reason is reserved for operators.");
            var at=now().truncatedTo(ChronoUnit.MICROS);
            releaseAssignment(reservation,actor,BookingService.ReleaseActor.DRIVER,BookingService.ReleaseReason.valueOf(reason.name()),at);
            if(reason==BookingService.AbortReason.VEHICLE_BREAKDOWN || reason==BookingService.AbortReason.SAFETY_INCIDENT
                    || reason==BookingService.AbortReason.DRIVER_UNAVAILABLE) drivers.takeOfflineAfterIncident(driver,actor);
            return releasedByDriver(repository.ownReservation(id,driver).orElseThrow(this::missingAssignedBooking),actor);
        }
        if(reason!=BookingService.AbortReason.DRIVER_UNAVAILABLE && reason!=BookingService.AbortReason.VEHICLE_BREAKDOWN
                && reason!=BookingService.AbortReason.SAFETY_INCIDENT) throw conflict("BOOKING_STATE_CONFLICT","This reason applies only before the ride starts.");
        var receipt=bookings.abortAssigned(id,actor,driver,reservation.id(),reservation.createdAt(),reason,confirmIncident);
        release(reservation,actor,receipt,true);
        if(started) drivers.takeOfflineAfterIncident(driver,actor);
        return verifiedAbort(repository.ownReservation(id,driver).orElseThrow(this::missingAssignedBooking),actor);
    }
    /** ADR-003 incident exception: an authenticated ADMIN ends a ride whose Driver cannot. Never assigns or takes over. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public AbortView abortByOperator(UUID id,String expectedStatus,BookingService.AbortReason reason,String note,String key) {
        UUID operator=accounts.requireAdministrator();
        if(key==null || !key.matches("[A-Za-z0-9_-]{16,128}"))
            throw new DispatchException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","A valid Idempotency-Key is required.");
        String text=note.strip();
        byte[] keyHash=sha256(key),requestHash=sha256("ADMIN_ABORT_V1\n"+id+"\n"+expectedStatus+"\n"+reason+"\n"+text);
        var preliminary=repository.bookingReservation(id).orElseThrow(this::missingAssignedBooking);
        UUID driver=preliminary.driverId(),driverAccount=drivers.accountOf(driver);
        accounts.lockExistingAccountForDispatch(driverAccount);
        var booking=bookings.lockForDispatch(id).orElseThrow(this::missingAssignedBooking);
        accounts.requireAdministrator();
        drivers.lockForIncident(driver);
        vehicles.lockForDispatch(preliminary.vehicleId());
        var reservation=repository.lockOwnReservation(id,driver).orElseThrow(this::missingAssignedBooking);
        if(!repository.acceptedReceipt(reservation)) throw conflict("BOOKING_STATE_CONFLICT","Abort requires the original accepted reservation.");
        if(booking.status().equals("ABORTED")) {
            var original=bookings.operatorAbortReceipt(id)
                    .orElseThrow(()->conflict("BOOKING_STATE_CONFLICT","The Driver already ended this ride."));
            if(!original.operator().equals(operator) || !java.security.MessageDigest.isEqual(original.keyHash(),keyHash)
                    || !java.security.MessageDigest.isEqual(original.requestHash(),requestHash))
                throw conflict("IDEMPOTENCY_CONFLICT","The ride was ended by a different request.");
            return new AbortView(id,"ABORTED",driver,reservation.vehicleId(),original.reason(),original.at());
        }
        if(bookings.abortKeyUsed(operator,keyHash)) throw conflict("IDEMPOTENCY_CONFLICT","Idempotency-Key was already used.");
        if(!reservation.status().equals("ACTIVE")) throw conflict("BOOKING_STATE_CONFLICT","Abort requires an active reservation.");
        var receipt=bookings.abortByOperator(id,driver,reservation.id(),reservation.createdAt(),expectedStatus,reason,text,keyHash,requestHash);
        release(reservation,operator,receipt,false);
        drivers.takeOfflineAfterIncident(driver,operator);
        return new AbortView(id,"ABORTED",driver,reservation.vehicleId(),receipt.reason(),receipt.at());
    }
    /** Shared by every pre-start release. The caller holds Account(s) -> Booking -> Driver -> Vehicle -> Reservation. */
    void releaseAssignment(DispatchRepository.Reservation reservation,UUID actor,BookingService.ReleaseActor actorType,
            BookingService.ReleaseReason reason,Instant at) {
        if(!reservation.status().equals("ACTIVE") || !repository.releaseAssignment(reservation,at))
            throw conflict("BOOKING_STATE_CONFLICT","The ride can no longer be released.");
        bookings.releaseAssignment(reservation.bookingId(),reservation.driverId(),reservation.id(),reservation.createdAt(),actor,actorType,reason,at);
    }
    private AbortView releasedByDriver(DispatchRepository.Reservation reservation,UUID actor) {
        var receipt=bookings.releaseReceipt(reservation.bookingId(),reservation.driverId(),reservation.id())
                .filter(r->r.actorType()==BookingService.ReleaseActor.DRIVER && actor.equals(r.actor()))
                .orElseThrow(()->conflict("BOOKING_STATE_CONFLICT","This assignment has already ended."));
        return new AbortView(reservation.bookingId(),"ABORTED",reservation.driverId(),reservation.vehicleId(),
                BookingService.AbortReason.valueOf(receipt.reason().name()),receipt.at());
    }
    private void release(DispatchRepository.Reservation reservation,UUID actor,BookingService.AbortReceipt receipt,boolean byDriver) {
        if(!repository.releaseAborted(reservation,receipt.at())) throw conflict("CAPACITY_STATE_CONFLICT","Reservation could not be released.");
        repository.abortReleaseAudit(reservation,actor,receipt.at(),receipt.decision(),byDriver);
        coordination.terminal(reservation.bookingId(),"BOOKING_TERMINAL");
    }
    private static byte[] sha256(String value) {
        try {return java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
        catch(java.security.NoSuchAlgorithmException impossible) {throw new IllegalStateException(impossible);}
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public AbortView abortReceipt(UUID id) {
        UUID actor=accounts.requireAuthenticatedAccount(),driver=currentDriver();
        accounts.requireActiveDriver(actor);
        var reservation=repository.ownReservation(id,driver).filter(repository::acceptedReceipt).orElseThrow(this::missingAssignedBooking);
        return "ASSIGNMENT_RELEASED".equals(reservation.releaseReason())?releasedByDriver(reservation,actor):verifiedAbort(reservation,actor);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public TerminalArrivalStartStatus terminalArrivalStartStatus(UUID id) {
        UUID actor=accounts.requireAuthenticatedAccount(),driver=drivers.me(actor).driverId();
        var released=repository.ownReservation(id,driver).filter(r->"ASSIGNMENT_RELEASED".equals(r.releaseReason()) && repository.acceptedReceipt(r));
        if(released.isPresent()) {
            var receipt=bookings.releaseReceipt(id,driver,released.get().id()).orElseThrow(this::missingAssignedBooking);
            return new TerminalArrivalStartStatus(id,driver,released.get().vehicleId(),"ABORTED",receipt.arrivalConfirmed(),false,receipt.actorType().name());
        }
        var reservation=repository.history(driver,id).filter(repository::acceptedReceipt).orElseThrow(this::missingAssignedBooking);
        String status=reservation.releaseReason().equals("RIDE_COMPLETED")?"COMPLETED":"ABORTED";
        var evidence=bookings.terminalArrivalStart(id,actor,driver,reservation.id(),reservation.createdAt(),status,
                reservation.releasedAt()).orElseThrow(this::missingAssignedBooking);
        return new TerminalArrivalStartStatus(id,driver,reservation.vehicleId(),status,
                evidence.arrivalConfirmed(),evidence.startConfirmed(),null);
    }
    public record TerminalArrivalStartStatus(UUID bookingId,UUID driverId,UUID vehicleId,String status,
            boolean arrivalConfirmed,boolean startConfirmed,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String releasedBy) { }
    private AbortView verifiedAbort(DispatchRepository.Reservation reservation,UUID actor) {
        var receipt=bookings.driverAbortReceipt(reservation.bookingId(),actor,reservation.driverId(),reservation.id(),reservation.createdAt())
                .orElseThrow(this::missingAssignedBooking);
        if(!reservation.status().equals("RELEASED") || !"RIDE_ABORTED".equals(reservation.releaseReason())
                || !receipt.at().equals(reservation.releasedAt())
                || !repository.abortReleaseConfirmed(reservation,actor,receipt.at(),receipt.decision()))
            throw conflict("BOOKING_STATE_CONFLICT","Abort has no consistent release receipt.");
        return new AbortView(reservation.bookingId(),"ABORTED",reservation.driverId(),reservation.vehicleId(),receipt.reason(),receipt.at());
    }
    private DispatchRepository.Reservation lockAssignedBooking(UUID id) {
        UUID actor=accounts.requireAuthenticatedAccount(),driver=currentDriver();
        repository.activeReservation(id,driver).orElseThrow(this::missingAssignedBooking);
        // No context/Vehicle/Offer locks: these actions use immutable accepted context and retain capacity.
        accounts.lockExistingAccountForDispatch(actor);
        bookings.lockForDispatch(id).orElseThrow(this::missingAssignedBooking);
        accounts.requireAuthenticatedAccount();currentDriver();drivers.lockForBookingAction(driver);
        return repository.activeReservation(id,driver).orElseThrow(this::missingAssignedBooking);
    }
    private DriverBookingView driverBookingView(DispatchRepository.Reservation reservation,BookingService.DriverBookingContext booking) {
        return new DriverBookingView(booking.bookingId(),booking.status(),booking.arrivedAt(),booking.startedAt(),reservation.driverId(),reservation.vehicleId(),
                booking.stops(),booking.trip(),"ASSIGNED".equals(booking.status())?geography.arrival(reservation,booking.stops()):null,
                bookings.openIncidentKinds(booking.bookingId()).contains("CUSTOMER_END_REQUESTED")?Boolean.TRUE:null);
    }
    private DispatchException missingAssignedBooking() {return new DispatchException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Assigned booking was not found.");}
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public AcceptanceView accept(UUID id) {
        repository.commandLockTimeout();
        UUID driver=currentDriver();var preliminary=repository.own(id,driver).orElseThrow(this::missing);
        var context=lockContext(preliminary.bookingId(),driver);
        UUID actor=accounts.requireAuthenticatedAccount();currentDriver();
        // Replays require live ownership, but must survive TTL/eligibility changes after the original commit.
        var current=repository.own(id,driver).orElseThrow(this::missing);
        if(current.status().equals("ACCEPTED")) {
            if(context.status().equals("ABORTED")) throw conflict("OFFER_NOT_ACTIONABLE","The accepted booking was aborted.");
            if(repository.ownReservation(current.bookingId(),driver).filter(r->"ASSIGNMENT_RELEASED".equals(r.releaseReason())).isPresent())
                throw conflict("OFFER_NOT_ACTIONABLE","This assignment has already ended.");
            return repository.accepted(id,driver).orElseThrow(()->new IllegalStateException("Accepted offer has no reservation"));
        }
        if(!current.automatic() || !current.status().equals("OFFERED") || !context.ready() || !offerNow(current).isBefore(current.expiresAt())) throw conflict("OFFER_NOT_ACTIONABLE","Offer can no longer be accepted.");
        var candidate=drivers.lockForDispatch(driver,context.vehicleCategory());
        if(!current.vehicleId().equals(candidate.vehicleId()) || !current.assignmentId().equals(candidate.assignmentId())) throw conflict("CANDIDATE_NOT_ELIGIBLE","Offer assignment is no longer current.");
        if(current.automatic() && !locations.hasMatchableLocation(driver,true)) throw conflict("CANDIDATE_NOT_ELIGIBLE","Driver location is no longer eligible.");
        if(current.automatic()) {
            var pickup=context.stops().getFirst();
            if(!geography.zonesAllow(driver,pickup.latitude().doubleValue(),pickup.longitude().doubleValue(),"PLACES".equals(pickup.source())))
                throw conflict("CANDIDATE_NOT_ELIGIBLE","Operating zone eligibility changed.");
        }
        var all=repository.lockBookingOffers(current.bookingId());
        var offer=all.stream().filter(o->o.id().equals(id)).findFirst().orElseThrow(this::missing);
        Instant confirmed=offerNow(offer);
        if(!offer.status().equals("OFFERED") || !confirmed.isBefore(offer.expiresAt()) || !bookings.dispatchContext(offer.bookingId()).orElseThrow().ready()) throw conflict("OFFER_NOT_ACTIONABLE","Offer can no longer be accepted.");
        accounts.requireAuthenticatedAccount();currentDriver();
        if(repository.occupied(driver,offer.vehicleId())) throw conflict("CAPACITY_UNAVAILABLE","Driver or vehicle is already reserved.");
        // Location remains locked, but waiting for Offers may outlive its GPS freshness.
        if(offer.automatic() && !locations.hasMatchableLocation(driver,false)) throw conflict("CANDIDATE_NOT_ELIGIBLE","Driver location is no longer eligible.");
        UUID reservation=UUID.randomUUID();repository.reserve(reservation,offer,confirmed);
        close(offer,"ACCEPTED","DRIVER_ACCEPTED",confirmed);
        bookings.assignDriver(offer.bookingId(),actor,driver,reservation,confirmed);
        for(var competing:all) if(!competing.id().equals(id) && competing.status().equals("OFFERED")) close(competing,"REVOKED","BOOKING_ASSIGNED",confirmed);
        Instant checkedAt=requireResponseBeforeDeadline(offer);
        if(!locations.isLocationFreshAt(driver,checkedAt)) throw conflict("CANDIDATE_NOT_ELIGIBLE","Driver location is no longer eligible.");
        return new AcceptanceView(offer.bookingId(),id,"ASSIGNED",driver,offer.vehicleId(),confirmed);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public OfferView decline(UUID id) {
        repository.commandLockTimeout();
        UUID driver=currentDriver();var preliminary=repository.own(id,driver).orElseThrow(this::missing);
        var context=lockContext(preliminary.bookingId(),driver);
        accounts.requireAuthenticatedAccount();currentDriver();
        // Eligibility locks precede Offer. Replays need only live ownership, not today's operational eligibility.
        if(preliminary.status().equals("OFFERED") && context.ready() && offerNow(preliminary).isBefore(preliminary.expiresAt())) {
            drivers.lockForDispatch(driver,context.vehicleCategory());
        }
        var offer=repository.lockOwn(id,driver).orElseThrow(this::missing);
        if(offer.status().equals("DECLINED")) return view(offer);
        Instant time=offerNow(offer);
        // A driver can release an open offer even after dispatch GPS becomes stale.
        var validity=validity(offer,time,false);
        if(!offer.status().equals("OFFERED") || validity!=null) throw conflict("OFFER_NOT_ACTIONABLE","Offer can no longer be declined as active.");
        close(offer,"DECLINED","DRIVER_DECLINED",time);
        var result=view(repository.own(id,driver).orElseThrow());
        requireResponseBeforeDeadline(offer);
        return result;
    }
    private Instant requireResponseBeforeDeadline(DispatchOffer offer) {
        Instant checkedAt=repository.finishResponseWrites();
        if(!checkedAt.isBefore(offer.expiresAt())) throw conflict("OFFER_NOT_ACTIONABLE","Offer has expired.");
        return checkedAt;
    }
    /** Bounded expiry + reconciliation; only Offer locks, with non-locking cross-module reads. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public int reconcileBatch() {
        int changed=0;
        for(var offer:repository.lockBatch(now(),policy.batchSize())) {
            Instant now=offerNow(offer);String reason=validity(offer,now,false);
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
    private String validity(DispatchOffer offer,Instant time,boolean requireFreshGps) {
        if(!offer.automatic()) return "BOOKING_NOT_READY";
        if(!time.isBefore(offer.expiresAt())) return "OFFER_TTL_ELAPSED";
        var booking=bookings.dispatchContext(offer.bookingId());
        if(booking.isEmpty() || !booking.get().ready()) return "BOOKING_NOT_READY";
        var candidate=drivers.dispatchCandidate(offer.driverId());
        if(!candidate.eligible() || !offer.vehicleId().equals(candidate.vehicleId()) || !offer.assignmentId().equals(candidate.assignmentId())
                || !offer.vehicleCategory().equals(candidate.category())) return "CANDIDATE_NOT_ELIGIBLE";
        if(requireFreshGps && !locations.hasMatchableLocation(offer.driverId(),false)) return "CANDIDATE_NOT_ELIGIBLE";
        if(offer.automatic()) {
            var pickup=booking.get().stops().getFirst();
            if(!geography.zonesAllow(offer.driverId(),pickup.latitude().doubleValue(),pickup.longitude().doubleValue(),"PLACES".equals(pickup.source()))) return "CANDIDATE_NOT_ELIGIBLE";
        }
        if(repository.occupied(offer.driverId(),offer.vehicleId())) return "CAPACITY_UNAVAILABLE";
        return null;
    }
    private OfferView view(DispatchOffer o) {return view(o,offerNow(o));}
    private OfferView view(DispatchOffer o,Instant serverNow) {
        String reason=o.status().equals("OFFERED")?validity(o,serverNow,false):null;
        String effective=reason==null?o.status():reason.equals("OFFER_TTL_ELAPSED")?"EXPIRED":"REVOKED";
        // GPS loss can clear while the offer is open. Keep DECLINE available and require live GPS on ACCEPT.
        if(effective.equals("OFFERED") && !locations.hasMatchableLocation(o.driverId(),false)) reason="GPS_UNAVAILABLE";
        boolean actionable=effective.equals("OFFERED") && reason==null;
        var preview=actionable
                ? bookings.dispatchContext(o.bookingId()).filter(BookingService.DispatchContext::ready)
                    .map(context->approximate(context.stops())).orElse(List.of())
                : List.<DispatchOffer.AreaPoint>of();
        var tripEstimate=preview.isEmpty()?null:bookings.offerTripEstimate(o.bookingId()).orElse(null);
        var payment=preview.isEmpty()?null:bookings.offerPayment(o.bookingId()).orElse(null);
        return new OfferView(o.id(),o.bookingId(),o.vehicleId(),o.status(),effective,actionable,o.createdAt(),o.expiresAt(),o.respondedAt(),o.reasonCode(),reason,o.vehicleCategory(),"APPROXIMATE_0_01_DEGREE",preview,serverNow,tripEstimate,payment);
    }
    private List<DispatchOffer.AreaPoint> approximate(List<eu.taxido.backend.bookings.application.BookingView.Stop> stops) {
        return stops.stream().map(s->new DispatchOffer.AreaPoint(s.position(),s.kind(),
                s.latitude().setScale(2,RoundingMode.HALF_UP),s.longitude().setScale(2,RoundingMode.HALF_UP))).toList();
    }
    private Instant offerNow(DispatchOffer offer) {return offer.automatic()?coordination.now():now();}
    private Instant now() {return clock.instant().truncatedTo(ChronoUnit.MICROS);}
    private DispatchException invalid() {return new DispatchException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Dispatch request is invalid.");}
    private DispatchException missing() {return new DispatchException(HttpStatus.NOT_FOUND,"OFFER_NOT_FOUND","Offer was not found.");}
    private DispatchException missingBooking() {return new DispatchException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking was not found.");}
    private DispatchException conflict(String code,String message) {return new DispatchException(HttpStatus.CONFLICT,code,message);}
    public record OfferPage(List<OfferView> items,int page,int size,boolean hasNext) {public OfferPage {items=List.copyOf(items);}}
}
