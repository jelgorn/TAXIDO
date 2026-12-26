package eu.taxido.backend.bookings.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.bookings.domain.Booking;
import eu.taxido.backend.bookings.domain.BookingPriceSnapshot;
import eu.taxido.backend.bookings.domain.BookingStatus;
import eu.taxido.backend.bookings.domain.BookingStateMachine;
import eu.taxido.backend.bookings.domain.BookingStop;
import eu.taxido.backend.bookings.repository.BookingRepository;
import eu.taxido.backend.customers.application.BookingCustomerDetails;
import eu.taxido.backend.customers.application.CustomerService;
import eu.taxido.backend.pricing.application.QuoteService;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true)
public class BookingService {
    private final BookingRepository repository;
    private final BookingRideData rideData;
    private final CustomerService customers;
    private final QuoteService quotes;
    private final Clock clock;
    private final BookingSearchPolicy search;
    private final IdentityAccountAccess accounts;
    private final eu.taxido.backend.payments.application.PaymentService payments;
    private final eu.taxido.backend.payments.application.AuthorizedIntentAccess intents;
    private final eu.taxido.backend.earnings.application.EarningsService earnings;
    private final RecoverySettings recovery;
    private final eu.taxido.backend.payments.application.PaymentHolds holds;
    public BookingService(BookingRideData rideData,BookingRepository repository,CustomerService customers,QuoteService quotes,Clock clock,BookingSearchPolicy search,IdentityAccountAccess accounts,eu.taxido.backend.payments.application.PaymentService payments,eu.taxido.backend.payments.application.AuthorizedIntentAccess intents,eu.taxido.backend.earnings.application.EarningsService earnings,eu.taxido.backend.payments.application.PaymentHolds holds,RecoverySettings recovery) {
        this.holds=holds;this.recovery=recovery;
        this.rideData=rideData;this.repository=repository;this.customers=customers;this.quotes=quotes;this.clock=clock;this.search=search;this.accounts=accounts;this.payments=payments;this.intents=intents;this.earnings=earnings;
    }
    /** The only way a booking is created: the payment lifecycle binds one authorized intent, whose ID is the idempotency key. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public BookingView createAuthorizedCard(UUID quoteId,UUID intentId) {
        String key=intentId.toString();
        UUID owner=intents.lockOwnerForBooking(intentId);
        byte[] keyHash=hash(key),requestHash=hash("CREATE_BOOKING_V1\n"+quoteId+"\nCARD");
        var completed=repository.completed(owner,keyHash);
        if(completed.isPresent()) {
            if(!MessageDigest.isEqual(completed.get().requestHash(),requestHash)) throw conflict("IDEMPOTENCY_CONFLICT","Idempotency-Key was already used for a different request.");
            return completed.get().response();
        }
        if(!payments.cardEnabled() && !payments.stagingSandboxEnabled())
            throw new BookingException(HttpStatus.SERVICE_UNAVAILABLE,"GOPAY_CHECKOUT_DISABLED","Card checkout is not activated.");
        var authorization=intents.require(intentId,owner,quoteId);
        var contact=customers.requireActiveCustomer(owner);validateContact(contact,owner);
        var quote=quotes.lockForBookingCreation(quoteId,owner);
        if(!owner.equals(quote.ownerAccountId()) || !"TAXI".equals(quote.serviceType())) throw invalid();
        if(repository.quoteUsed(quoteId)) throw conflict("QUOTE_ALREADY_USED","Price quote was already used by a booking.");
        var now=clock.instant().truncatedTo(ChronoUnit.MICROS);var stops=new ArrayList<BookingStop>();
        for(int i=0;i<quote.stops().size();i++) {
            String kind=i==0?"PICKUP":"DROPOFF";
            var point=quote.stops().get(i);
            stops.add(new BookingStop(UUID.randomUUID(),i,kind,point.latitude(),point.longitude(),
                    point.label().name(),point.label().formattedAddress(),point.label().source()));
        }
        var price=new BookingPriceSnapshot(quote.tariffVersionId(),quote.vehicleCategory(),quote.currency(),quote.netTotal(),quote.vatTotal(),quote.grossTotal(),quote.quoteJson());
        var booking=new Booking(UUID.randomUUID(),contact.customerId(),owner,quoteId,BookingStatus.SEARCHING,now,
                contact.firstName()+" "+contact.lastName(),contact.phoneNumber(),price,stops,search.deadline(now));
        repository.insert(booking,intentId);
        for(var stop:stops) repository.insertStop(booking.id(),stop);
        repository.audit(booking.id(),owner,now);
        payments.bindAuthorized(booking.id(),authorization);
        earnings.bookingCreated(booking.id(),now);
        var result=view(booking);repository.complete(owner,keyHash,requestHash,result);return result;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public BookingView get(UUID id) {
        UUID owner=customers.currentAccountId();
        return repository.own(id,owner).map(this::detail).orElseThrow(()->new BookingException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking was not found."));
    }
    /** Realtime operational fields. The authorized REST detail supplies presentation and ratings on demand. */
    public java.util.List<BookingView> realtimeBookings(java.util.List<UUID> ids) {
        return repository.realtimeBookings(customers.currentAccountId(),ids).stream().map(this::withRecovery).toList();
    }
    public java.util.List<UUID> realtimeActiveIds(int limit) {
        return repository.realtimeActiveIds(customers.currentAccountId(),limit);
    }
    public BookingListPage list(BookingListQuery query) {
        UUID owner=customers.currentAccountId();
        var rows=repository.listOwn(owner,query);
        boolean more=rows.size()>query.limit();
        var items=rows.subList(0,Math.min(rows.size(),query.limit()));
        var last=items.isEmpty()?null:items.getLast();
        return new BookingListPage(items,more?new BookingListQuery.Cursor(last.createdAt(),last.bookingId()).encode():null);
    }
    /** A booking nobody is assigned to. Assigned rides are released first by Dispatch. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public BookingView cancel(UUID id) {
        UUID owner=customers.lockCurrentAccountForBooking();
        var booking=repository.lockOwn(id,owner).orElseThrow(()->new BookingException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking was not found."));
        customers.currentAccountId();
        if(booking.status()!=BookingStatus.CANCELLED) transition(booking,BookingStatus.CANCELLED,owner);
        return repository.own(id,owner).map(this::detail).orElseThrow();
    }
    public enum ReleaseReason { CUSTOMER_CANCELLED, CUSTOMER_REPLACEMENT, CUSTOMER_NO_SHOW, VEHICLE_BREAKDOWN, PICKUP_UNREACHABLE,
        SAFETY_INCIDENT, DRIVER_UNAVAILABLE, OTHER, OPERATOR_CANCELLED, OPERATOR_RELEASED, DRIVER_CONNECTION_LOST, DRIVER_SUSPENDED, PAYMENT_RESERVATION_LOST }
    public enum ReleaseActor { CUSTOMER, DRIVER, ADMIN, SYSTEM }
    /** Ends one assignment before the ride starts. Dispatch holds Account(s) -> Booking -> Driver -> Vehicle -> Reservation
     * and has already released that reservation in this transaction. The card hold is untouched. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void releaseAssignment(UUID id,UUID driver,UUID reservation,java.time.Instant acceptedAt,UUID actor,
            ReleaseActor actorType,ReleaseReason reason,java.time.Instant at) {
        var booking=repository.lockForDispatch(id).orElseThrow(this::missingDriverBooking);
        if(!confirmedAssignment(id,driver,reservation,acceptedAt)
                || booking.status()!=BookingStatus.ASSIGNED && booking.status()!=BookingStatus.ARRIVED)
            throw conflict("BOOKING_STATE_CONFLICT","The ride can no longer be released.");
        repository.releaseAudit(id,booking.status().name(),actor,actorType.name(),driver,reservation,at,reason.name());
        if(!repository.releaseAssignment(id,reservation,at.plus(recovery.replacementDecisionTimeout())))
            throw conflict("BOOKING_STATE_CONFLICT","The ride can no longer be released.");
    }
    /** A replacement search the customer (or an operator for them) asked for. Same booking, same card hold. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void resumeSearch(UUID id,UUID actor,ReleaseActor actorType) {
        var booking=repository.lockForDispatch(id).orElseThrow(this::missingDriverBooking);
        var replacement=repository.replacement(id);
        var now=clock.instant().truncatedTo(ChronoUnit.MICROS);
        if(booking.status()==BookingStatus.SEARCHING && !replacement.pending() && replacement.attempt()>1) return;
        if(booking.status()!=BookingStatus.SEARCHING || !replacement.pending()
                || booking.searchDeadline()!=null && !now.isBefore(booking.searchDeadline()))
            throw conflict("BOOKING_STATE_CONFLICT","A replacement search is not available for this booking.");
        if(!payments.dispatchAuthorized(id))
            throw conflict("PAYMENT_NOT_AUTHORIZED","The card authorization is no longer valid.");
        var deadline=search.enabled()?search.deadline(now):now.plus(recovery.replacementDecisionTimeout());
        if(!repository.resumeSearch(id,deadline)) throw conflict("BOOKING_STATE_CONFLICT","A replacement search is not available for this booking.");
        repository.resumeAudit(id,actor,actorType.name(),now);
    }
    /** Operator cancellation of a booking nobody is assigned to. The caller holds the owner's Account. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void cancelByOperator(UUID id,UUID operator) {
        var booking=repository.lockForDispatch(id).orElseThrow(this::missingDriverBooking);
        if(booking.status()!=BookingStatus.SEARCHING || !repository.transition(id,BookingStatus.CANCELLED))
            throw conflict("BOOKING_STATE_CONFLICT","Booking does not allow this operation in its current state.");
        repository.operatorCancelAudit(id,operator,clock.instant().truncatedTo(ChronoUnit.MICROS));
        payments.lifecycle(id,"CANCELLED");
    }
    /** The card reservation is gone: an unassigned booking cannot be paid for, so the server ends it. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void cancelUnfunded(UUID id) {
        var booking=repository.lockForDispatch(id).orElseThrow(this::missingDriverBooking);
        if(booking.status()!=BookingStatus.SEARCHING || !repository.transition(id,BookingStatus.CANCELLED))
            throw conflict("BOOKING_STATE_CONFLICT","Booking does not allow this operation in its current state.");
        repository.unfundedCancelAudit(id,clock.instant().truncatedTo(ChronoUnit.MICROS));
        payments.lifecycle(id,"CANCELLED");
    }
    /** Lock-free facts used to decide which locks a recovery operation needs. */
    public Optional<RecoveryFacts> recoveryFacts(UUID id) {
        return repository.forDispatch(id).map(b->{var r=repository.replacement(id);
            return new RecoveryFacts(id,b.ownerAccountId(),b.status().name(),r.pending(),r.attempt(),repository.openIncidentKinds(id));});
    }
    public record RecoveryFacts(UUID bookingId,UUID ownerAccountId,String status,boolean replacementPending,int attempt,List<String> incidents) { }
    public record ReleaseReceipt(java.time.Instant at,ReleaseReason reason,ReleaseActor actorType,boolean arrivalConfirmed,UUID actor) { }
    public Optional<ReleaseReceipt> releaseReceipt(UUID id,UUID driver,UUID reservation) {
        return repository.release(id,driver,reservation).map(r->new ReleaseReceipt(r.at(),ReleaseReason.valueOf(r.reason()),
                ReleaseActor.valueOf(r.actorType()),r.arrived(),r.actor()));
    }
    public List<String> openIncidentKinds(UUID id) {return repository.openIncidentKinds(id);}
    /** Trusted internal bounded operation, not an HTTP expiration endpoint. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public int expireDueBatch() {
        if(!search.enabled()) return 0;
        var now=clock.instant().truncatedTo(ChronoUnit.MICROS);
        var due=repository.lockDue(now,search.batchSize());
        for(var booking:due) {
            if(booking.searchDeadline()==null || now.isBefore(booking.searchDeadline())) throw new IllegalStateException("Booking is not due");
            transition(booking,BookingStatus.EXPIRED,null);
        }
        return due.size();
    }
    /** Trusted Dispatch command: ends a search that spent its offer or provider budget. Releases the hold like a timeout. */
    @Transactional(propagation=Propagation.MANDATORY)
    public void expireSearch(UUID id) {
        transition(repository.lockForDispatch(id).orElseThrow(),BookingStatus.EXPIRED,null);
    }
    @Scheduled(fixedDelay=60_000,initialDelay=60_000,scheduler="taskScheduler")
    @Transactional
    public void expireTemporaryPlaces() {repository.expireTemporaryPlaces();}

    private void transition(Booking booking,BookingStatus target,UUID actor) {
        if(!BookingStateMachine.permits(booking.status(),target) || !repository.transition(booking.id(),target)) {
            throw conflict("BOOKING_STATE_CONFLICT","Booking does not allow this operation in its current state.");
        }
        var now=clock.instant().truncatedTo(ChronoUnit.MICROS);
        repository.transitionAudit(booking.id(),target,actor,now);
        payments.lifecycle(booking.id(),target.name());
    }
    /** Trusted internal read for future Dispatch, with no customer contact data or state mutation. */
    public Optional<DispatchContext> dispatchContext(UUID id) {
        return repository.forDispatch(id).map(this::dispatchContext);
    }

    /** Coarse trip totals for Dispatch after it has verified a live offer and its owner. */
    public Optional<OfferTripEstimate> offerTripEstimate(UUID bookingId) {
        return repository.offerQuoteMetrics(bookingId)
                .filter(metrics->metrics.distanceMeters()!=null && metrics.durationSeconds()!=null)
                .map(metrics->new OfferTripEstimate(
                        Math.max(1,metrics.durationSeconds().divide(java.math.BigDecimal.valueOf(60),0,java.math.RoundingMode.HALF_UP).intValueExact()),
                        Math.max(1,metrics.distanceMeters().movePointLeft(3).setScale(0,java.math.RoundingMode.HALF_UP).intValueExact())));
    }

    public record OfferTripEstimate(int durationMinutes,int distanceKilometers) { }
    /** Shown to the Driver beside a live offer: the ride price, never earnings or a new calculation. */
    public Optional<OfferPayment> offerPayment(UUID bookingId) {return repository.offerPayment(bookingId);}
    public record OfferPayment(java.math.BigDecimal amount,String currency) { }
    /** Trusted minimal matching read. Pickup comes exclusively from the persisted booking stops. */
    public Optional<DispatchPickup> pickupForDispatch(UUID id) {
        return dispatchContext(id).filter(DispatchContext::ready).flatMap(c->pickupSnapshot(id));
    }
    /** Historical immutable identity, also usable for permanent-pair receipts after terminal states. */
    public Optional<DispatchPickup> pickupSnapshot(UUID id) {
        return dispatchContext(id).flatMap(c->c.stops().stream()
                .filter(s->s.kind().equals("PICKUP") && s.latitude()!=null).min(java.util.Comparator.comparingInt(BookingView.Stop::position))
                .map(s->new DispatchPickup(id,c.vehicleCategory(),s.position(),s.latitude(),s.longitude(),c.searchDeadline(),
                        "PLACES".equals(s.source()))));
    }
    /** Caller holds all earlier context/Account locks required by its use case before this Booking lock. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Optional<DispatchContext> lockForDispatch(UUID id) {
        return repository.lockForDispatch(id).map(this::dispatchContext);
    }
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Optional<DispatchContext> tryLockForDispatch(UUID id) {return repository.tryLockForDispatch(id).map(this::dispatchContext);}
    /** Dispatch holds context/Accounts/Booking/Driver/Vehicle/Offers and has inserted the reservation.
     * The audit and deferred reservation constraints bind confirmedAt to the accepted offer response. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void assignDriver(UUID id,UUID actor,UUID driver,UUID reservation,java.time.Instant confirmedAt) {
        if(!accounts.requireAuthenticatedAccount().equals(actor)) throw conflict("BOOKING_STATE_CONFLICT","Acceptance actor changed.");
        accounts.requireActiveDriver(actor);
        var booking=repository.lockForDispatch(id).orElseThrow(()->new BookingException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking was not found."));
        if(!dispatchContext(booking).ready() || confirmedAt==null
                || driver==null || reservation==null || !BookingStateMachine.permits(booking.status(),BookingStatus.ASSIGNED)
                || !repository.transition(id,BookingStatus.ASSIGNED)) throw conflict("BOOKING_STATE_CONFLICT","Booking is no longer assignable.");
        repository.assignmentAudit(id,actor,driver,reservation,confirmedAt);
    }
    /** Trusted Dispatch read: the reservation must match the immutable acceptance audit. */
    public DriverBookingContext driverBooking(UUID id,UUID driver,UUID reservation) {
        repository.assignmentTime(id,driver,reservation).orElseThrow(this::missingDriverBooking);
        var booking=repository.forDispatch(id).orElseThrow(this::missingDriverBooking);
        if(booking.status()!=BookingStatus.ASSIGNED && booking.status()!=BookingStatus.ARRIVED && booking.status()!=BookingStatus.IN_PROGRESS) throw conflict("BOOKING_STATE_CONFLICT","Booking is not in a supported active state.");
        return driverContext(booking);
    }
    /** Caller holds Account -> Booking -> Driver and has revalidated its ACTIVE accepted reservation. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public DriverBookingContext arrive(UUID id,UUID actor,UUID driver,UUID reservation,ArrivalCheck.Mode mode,
            java.util.function.Function<List<BookingView.Stop>,ArrivalCheck> checkArrival) {
        if(!accounts.requireAuthenticatedAccount().equals(actor)) throw conflict("BOOKING_STATE_CONFLICT","Arrival actor changed.");
        accounts.requireActiveDriver(actor);
        var booking=repository.lockForDispatch(id).orElseThrow(this::missingDriverBooking);
        var acceptedAt=repository.assignmentTime(id,driver,reservation).orElseThrow(this::missingDriverBooking);
        if(booking.status()==BookingStatus.ARRIVED) return driverContext(booking);
        var now=clock.instant().truncatedTo(ChronoUnit.MICROS);
        if(!BookingStateMachine.permits(booking.status(),BookingStatus.ARRIVED) || now.isBefore(acceptedAt))
            throw conflict("BOOKING_STATE_CONFLICT","Booking does not allow arrival in its current state.");
        var check=checkArrival.apply(stopViews(booking));
        if(mode==ArrivalCheck.Mode.STANDARD && check.outcome()!=ArrivalCheck.Outcome.INSIDE_ZONE) {
            throw conflict("ARRIVAL_"+check.outcome().name(),"The current pickup and location require explicit manual arrival confirmation.");
        }
        if(!repository.arrive(id,now)) throw conflict("BOOKING_STATE_CONFLICT","Booking does not allow arrival in its current state.");
        repository.arrivalAudit(id,actor,driver,reservation,now,mode,check);
        return driverContext(booking,"ARRIVED",now,null);
    }
    /** Same Account -> Booking -> Driver boundary as arrival; accepted capacity remains ACTIVE. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public DriverBookingContext startRide(UUID id,UUID actor,UUID driver,UUID reservation) {
        if(!accounts.requireAuthenticatedAccount().equals(actor)) throw conflict("BOOKING_STATE_CONFLICT","Start actor changed.");
        accounts.requireActiveDriver(actor);
        var booking=repository.lockForDispatch(id).orElseThrow(this::missingDriverBooking);
        repository.assignmentTime(id,driver,reservation).orElseThrow(this::missingDriverBooking);
        if(booking.status()==BookingStatus.IN_PROGRESS) return driverContext(booking);
        // Under the Booking lock: GoPay already ended the reservation, so this ride must not begin.
        if(payments.reservationLost(id)) throw conflict("PAYMENT_NOT_AUTHORIZED","The card authorization is no longer valid.");
        var arrived=repository.arrivedAt(id);
        var confirmed=repository.arrivalConfirmation(id,driver,reservation);
        var now=clock.instant().truncatedTo(ChronoUnit.MICROS);
        if(!BookingStateMachine.permits(booking.status(),BookingStatus.IN_PROGRESS) || arrived==null
                || confirmed.isEmpty() || !arrived.equals(confirmed.get()) || now.isBefore(arrived)
                || !repository.startRide(id,now)) throw conflict("BOOKING_STATE_CONFLICT","Booking does not allow starting in its current state.");
        repository.startAudit(id,actor,driver,reservation,now);
        return driverContext(booking,"IN_PROGRESS",arrived,now);
    }
    private DriverBookingContext driverContext(Booking booking) {
        var arrived=repository.arrivedAt(booking.id());
        var started=repository.startedAt(booking.id());
        if((booking.status()==BookingStatus.ARRIVED || booking.status()==BookingStatus.IN_PROGRESS) && arrived==null
                || booking.status()==BookingStatus.IN_PROGRESS && started==null) throw conflict("BOOKING_STATE_CONFLICT","Booking lifecycle has no confirmation time.");
        return driverContext(booking,booking.status().name(),arrived,started);
    }
    private DriverBookingContext driverContext(Booking booking,String status,java.time.Instant arrived,java.time.Instant started) {
        var stops=stopViews(booking);
        DriverTrip trip=null;
        if(stops.stream().allMatch(stop->stop.latitude()!=null)) {
            var metrics=repository.quoteMetrics(booking.quoteId());
            trip=new DriverTrip(metrics.distanceMeters(),metrics.durationSeconds());
        }
        return new DriverBookingContext(booking.id(),status,arrived,started,stops,trip);
    }
    /** Dispatch holds Account -> Booking -> Driver -> accepted Vehicle -> Reservation, in one transaction.
     * Deferred audit FKs require the matching release and release audit at commit. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public CompletionContext completeRide(UUID id,UUID actor,UUID driver,UUID reservation,java.time.Instant acceptedAt,
            java.util.function.Supplier<Optional<String>> holdReason) {
        if(!accounts.requireAuthenticatedAccount().equals(actor)) throw conflict("BOOKING_STATE_CONFLICT","Completion actor changed.");
        accounts.requireActiveDriver(actor);
        var booking=repository.lockForDispatch(id).orElseThrow(this::missingDriverBooking);
        var accepted=repository.assignmentTime(id,driver,reservation).orElseThrow(this::missingDriverBooking);
        var arrived=repository.arrivedAt(id);var started=repository.startedAt(id);var completed=repository.completedAt(id);
        var arrival=repository.arrivalConfirmation(id,driver,reservation);var start=repository.startConfirmation(id,driver,reservation);
        if(!accepted.equals(acceptedAt) || accepted.isBefore(booking.createdAt()) || arrived==null || started==null || arrived.isBefore(accepted) || started.isBefore(arrived)
                || arrival.isEmpty() || !arrived.equals(arrival.get()) || start.isEmpty() || !started.equals(start.get())) throw conflict("BOOKING_STATE_CONFLICT","Booking has no consistent accepted ride history.");
        if(booking.status()==BookingStatus.COMPLETED) {
            var confirmation=repository.completionConfirmation(id,driver,reservation);
            if(completed==null || completed.isBefore(started) || confirmation.isEmpty() || !completed.equals(confirmation.get())) throw conflict("BOOKING_STATE_CONFLICT","Booking has no consistent completion receipt.");
            return new CompletionContext(id,"COMPLETED",arrived,started,completed,holds.find(id).isPresent());
        }
        var now=clock.instant().truncatedTo(ChronoUnit.MICROS);
        // Read under the Booking lock, so no ride location can arrive between the verdict and the completion.
        var held=BookingStateMachine.permits(booking.status(),BookingStatus.COMPLETED)?holdReason.get():Optional.<String>empty();
        if(!BookingStateMachine.permits(booking.status(),BookingStatus.COMPLETED) || completed!=null || now.isBefore(started)
                || !repository.completeRide(id,now)) throw conflict("BOOKING_STATE_CONFLICT","Booking does not allow completion in its current state.");
        repository.completionAudit(id,actor,driver,reservation,now);
        if(held.isPresent()) holds.hold(id,held.get()); else payments.lifecycle(id,"COMPLETED");
        return new CompletionContext(id,"COMPLETED",arrived,started,now,held.isPresent());
    }
    public record RideRoute(Double pickupLatitude,Double pickupLongitude,Double destinationLatitude,Double destinationLongitude,
            boolean standardArrival,java.time.Instant startedAt) { }
    /** Trusted Dispatch read of the ordered endpoints and lifecycle times, for ride integrity only. */
    public RideRoute rideRoute(UUID id) {return repository.rideRoute(id);}
    /** Administrator decision or expiry of a held capture. Returns false for a repeated identical decision. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public boolean decideHeldPayment(UUID id,boolean capture,UUID actor,String note) {
        var booking=repository.lockForDispatch(id).orElseThrow(this::missingDriverBooking);
        if(booking.status()!=BookingStatus.COMPLETED) throw conflict("PAYMENT_NOT_HELD","This ride's payment is not held.");
        return holds.decide(id,capture,actor,note);
    }
    public record CompletionContext(UUID bookingId,String status,java.time.Instant arrivedAt,java.time.Instant startedAt,java.time.Instant completedAt,boolean paymentHeld) { }
    public enum AbortReason { DRIVER_UNAVAILABLE, VEHICLE_BREAKDOWN, SAFETY_INCIDENT, OPERATIONAL_FAILURE, OTHER, CUSTOMER_NO_SHOW, PICKUP_UNREACHABLE }
    public record AbortReceipt(UUID decision,java.time.Instant at,AbortReason reason) { }
    /** Same accepted-capacity lock boundary as completion. Dispatch writes the linked release.
     * A started ride ends only when the Driver explicitly confirmed an incident: a queued pre-start
     * cancellation that arrives after START must not end the running ride. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public AbortReceipt abortAssigned(UUID id,UUID actor,UUID driver,UUID reservation,java.time.Instant acceptedAt,AbortReason reason,boolean confirmIncident) {
        if(!accounts.requireAuthenticatedAccount().equals(actor)) throw conflict("BOOKING_STATE_CONFLICT","Abort actor changed.");
        accounts.requireActiveDriver(actor);
        var booking=abortable(id,driver,reservation,acceptedAt);
        if(booking.status()==BookingStatus.IN_PROGRESS && !confirmIncident)
            throw conflict("BOOKING_STATE_CONFLICT","Ending a started ride requires an incident confirmation.");
        var now=end(booking,driver,reservation);
        UUID decision=UUID.randomUUID();
        repository.driverAbortAudit(decision,id,booking.status().name(),actor,driver,reservation,now,reason.name(),
                hash("DRIVER_ABORT_V1\n"+id),hash("DRIVER_ABORT_V1\n"+id+"\n"+reservation+"\n"+reason));
        return new AbortReceipt(decision,now,reason);
    }
    /** Incident path for a ride its Driver cannot end. Dispatch holds the same locks as for a Driver abort. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public AbortReceipt abortByOperator(UUID id,UUID driver,UUID reservation,java.time.Instant acceptedAt,String expectedStatus,
            AbortReason reason,String note,byte[] keyHash,byte[] requestHash) {
        UUID operator=accounts.requireAdministrator();
        var booking=abortable(id,driver,reservation,acceptedAt);
        if(!booking.status().name().equals(expectedStatus))
            throw conflict("BOOKING_STATE_CONFLICT","Booking is no longer in the expected state.");
        var now=end(booking,driver,reservation);
        UUID decision=UUID.randomUUID();
        repository.operatorAbortAudit(decision,id,booking.status().name(),operator,driver,reservation,now,reason.name(),note,keyHash,requestHash);
        return new AbortReceipt(decision,now,reason);
    }
    private Booking abortable(UUID id,UUID driver,UUID reservation,java.time.Instant acceptedAt) {
        var booking=repository.lockForDispatch(id).orElseThrow(this::missingDriverBooking);
        if(!confirmedAssignment(id,driver,reservation,acceptedAt) || !BookingStateMachine.permits(booking.status(),BookingStatus.ABORTED))
            throw conflict("BOOKING_STATE_CONFLICT","Booking does not allow abort in its current state.");
        return booking;
    }
    private java.time.Instant end(Booking booking,UUID driver,UUID reservation) {
        var now=clock.instant().truncatedTo(ChronoUnit.MICROS);
        boolean started=booking.status()==BookingStatus.IN_PROGRESS;
        if(!repository.abortAssigned(booking.id(),driver,reservation,now)) {
            if(started) throw conflict("INCIDENT_SETTLEMENT_UNAVAILABLE","This ride's payment cannot be settled after an incident yet.");
            throw conflict("BOOKING_STATE_CONFLICT","Booking could not be aborted.");
        }
        // An unfinished ride is never captured: the hold is released. Charging incidents needs its own approved policy.
        payments.lifecycle(booking.id(),"ABORTED");
        return now;
    }
    public record OperatorAbort(UUID decision,java.time.Instant at,AbortReason reason,UUID operator,byte[] keyHash,byte[] requestHash) { }
    public Optional<OperatorAbort> operatorAbortReceipt(UUID id) {
        return repository.operatorAbort(id).map(a->new OperatorAbort(a.decision(),a.at(),AbortReason.valueOf(a.reason()),a.operator(),a.keyHash(),a.requestHash()));
    }
    public boolean abortKeyUsed(UUID operator,byte[] keyHash) {return repository.abortKeyUsed(operator,keyHash);}
    public Optional<AbortReceipt> driverAbortReceipt(UUID id,UUID actor,UUID driver,UUID reservation,java.time.Instant acceptedAt) {
        if(!confirmedAssignment(id,driver,reservation,acceptedAt)) return Optional.empty();
        return repository.driverAbort(id,actor,driver,reservation)
                .map(a->new AbortReceipt(a.decision(),a.at(),AbortReason.valueOf(a.reason())));
    }
    private BookingException missingDriverBooking() {return new BookingException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Assigned booking was not found.");}
    public record DriverTrip(java.math.BigDecimal distanceMeters,java.math.BigDecimal durationSeconds) { }
    public record DriverBookingContext(UUID bookingId,String status,java.time.Instant arrivedAt,java.time.Instant startedAt,List<BookingView.Stop> stops,DriverTrip trip) {
        public DriverBookingContext {stops=List.copyOf(stops);}
    }
    public Optional<DispatchBookingSnapshot> dispatchRead(UUID id) {return repository.dispatchRead(id).map(this::paymentRead);}
    /** Narrow tracking reads never hydrate historical contact, price or stops. */
    public Optional<String> ownRideTrackingStatus(UUID id) {return repository.ownRideTrackingStatus(id,customers.currentAccountId());}
    /** Caller holds the driver Account; Booking remains the sole lifecycle owner. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Optional<String> lockRideTrackingStatus(UUID id) {return repository.lockRideTrackingStatus(id);}
    /** Live CUSTOMER ownership and active-state boundary; never loads the contact for a customer assignment read. */
    public Optional<String> ownFulfillmentStatus(UUID id) {return repository.ownActiveStatus(id,customers.currentAccountId());}
    public boolean ownsBooking(UUID id) {return repository.ownRideTrackingStatus(id,customers.currentAccountId()).isPresent();}
    /** Existing immutable ASSIGN receipt; caller must separately prove the ACTIVE accepted reservation in Dispatch. */
    public boolean confirmedAssignment(UUID id,UUID driver,UUID reservation,java.time.Instant acceptedAt) {
        return repository.assignmentTime(id,driver,reservation).filter(acceptedAt::equals).isPresent();
    }
    /** Dispatch supplies the authenticated driver's released, accepted reservation. */
    public Optional<TerminalArrivalStart> terminalArrivalStart(UUID id,UUID actor,UUID driver,UUID reservation,
            java.time.Instant acceptedAt,String status,java.time.Instant endedAt) {
        if(!List.of("COMPLETED","ABORTED").contains(status)) return Optional.empty();
        return repository.terminalArrivalStart(id,actor,driver,reservation,acceptedAt,status,endedAt);
    }
    public record TerminalArrivalStart(boolean arrivalConfirmed,boolean startConfirmed) { }
    /** Dispatch supplies its authenticated, accepted terminal reservation. */
    public Optional<HistoricalRide> historicalRide(UUID id,UUID driver,UUID reservation,java.time.Instant acceptedAt,
            String status,java.time.Instant endedAt) {
        if(!List.of("COMPLETED","ABORTED").contains(status) || !confirmedAssignment(id,driver,reservation,acceptedAt))
            return Optional.empty();
        return repository.historicalRide(id,status,endedAt);
    }
    public record HistoricalRide(UUID bookingId,String status,java.time.Instant createdAt,java.time.Instant arrivedAt,
            java.time.Instant startedAt,java.time.Instant endedAt,String vehicleCategory,java.math.BigDecimal grossTotal,
            String currency,BookingRepository.QuoteMetrics trip,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String pickupStreet,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String destinationStreet) {
        private static final java.util.regex.Pattern HOUSE_NUMBER =
                java.util.regex.Pattern.compile("\\s+(?:č\\.\\s*)?\\d+\\s?\\p{L}?(?:\\s*[/-]\\s*(?:\\d+\\s?\\p{L}?|\\p{L}))*$");
        /** A postcode with its town, a town district or a part of a building is not a street. */
        private static final java.util.regex.Pattern NOT_A_STREET =
                java.util.regex.Pattern.compile("^(?:\\d{3}\\s?\\d{2}\\b.*|Bratislava|Košice|vchod|byt|blok)$",
                        java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE);
        /**
         * The street a finished ride may show the Driver. Only text a person typed may be kept: names that come from
         * Google (Places, map or GPS geocoding) have no confirmed permission to be stored. Only a part that carried a
         * house number is known to be a street, so anything else stays hidden.
         */
        public static String approximatePlace(String source,String address) {
            return "MANUAL".equals(source)?street(address):null;
        }
        private static String street(String address) {
            if(address==null) return null;
            String street=null;
            for(String part:java.util.Arrays.stream(address.split(",")).limit(2).map(String::strip).toList()) {
                var number=HOUSE_NUMBER.matcher(part);
                if(!number.find()) continue;
                String rest=part.substring(0,number.start()).strip();
                if(rest.codePoints().anyMatch(Character::isLetter) && !NOT_A_STREET.matcher(rest).matches()) street=rest;
            }
            return street;
        }
        @Override public String toString() {return "HistoricalRide[redacted]";}
    }
    /** Trusted Dispatch boundary, after live DRIVER ownership and ACTIVE accepted-capacity verification. */
    public Optional<BookingView.Contact> fulfillmentContact(UUID id,UUID driver,UUID reservation,java.time.Instant acceptedAt) {
        if(!confirmedAssignment(id,driver,reservation,acceptedAt)) return Optional.empty();
        return repository.activeContact(id);
    }
    private DispatchBookingSnapshot paymentRead(DispatchBookingSnapshot b) {return new DispatchBookingSnapshot(b.bookingId(),b.status(),b.createdAt(),b.searchDeadline(),b.vehicleCategory(),b.activeCustomer(),payments.dispatchAuthorized(b.bookingId()));}
    private DispatchContext dispatchContext(Booking b) {
        var stops=stopViews(b);
        // A released ride waits for the customer's decision; nothing may be offered or accepted until then.
        boolean waiting=b.status()==BookingStatus.SEARCHING && repository.replacement(b.id()).pending();
        return new DispatchContext(b.id(),b.ownerAccountId(),b.status().name(),b.price().vehicleCategory(),stops,b.searchDeadline(),
                !waiting && !stops.isEmpty() && stops.stream().allMatch(s->s.latitude()!=null) && DispatchBookingSnapshot.unavailableReason(b.status().name(),b.searchDeadline(),customers.isActive(b.ownerAccountId()),clock.instant(),payments.dispatchAuthorized(b.id()))==null);
    }
    public static void validateContact(BookingCustomerDetails c,UUID owner) {
        if(c==null || c.customerId()==null || !owner.equals(c.accountId()) || !name(c.firstName()) || !name(c.lastName()) || c.phoneNumber()==null || !c.phoneNumber().matches("\\+[1-9][0-9]{6,14}")) {
            throw new BookingException(HttpStatus.BAD_REQUEST,"INVALID_CUSTOMER_PROFILE","A valid customer contact profile is required.");
        }
    }
    private static boolean name(String name) {return name!=null && !name.isBlank() && name.equals(name.strip()) && name.length()<=100 && name.matches("[^\\p{Cc}]+");}
    private Optional<BookingRideData.Snapshot> ride(Booking b){
        return switch(b.status()) {
            case ASSIGNED,ARRIVED,IN_PROGRESS -> rideData.snapshot(b.id(),BookingRideData.Phase.ACTIVE);
            case COMPLETED -> rideData.snapshot(b.id(),BookingRideData.Phase.COMPLETED);
            case ABORTED -> rideData.snapshot(b.id(),BookingRideData.Phase.ABORTED);
            default -> Optional.empty();
        };
    }
    public record DriverRating(java.math.BigDecimal average,long count) { }
    public DriverRating driverRating(UUID driver) {
        var summary=repository.ratingSummary(driver);
        return new DriverRating(summary.average(),summary.count());
    }
    private BookingView detail(Booking b){
        var v=view(b);var snapshot=ride(b).orElse(null);
        var ratings=snapshot==null?null:repository.ratingSummary(snapshot.driverId());
        var driver=snapshot==null?null:new BookingView.Driver(snapshot.driverId(),snapshot.displayName(),snapshot.imageId()==null?null:"/api/v1/bookings/"+b.id()+"/driver-image",ratings.average(),ratings.count());
        return withRecovery(new BookingView(v.bookingId(),v.customerId(),v.quoteId(),v.status(),v.createdAt(),v.arrivedAt(),v.startedAt(),v.completedAt(),v.abortedAt(),v.contact(),v.price(),v.stops(),driver,snapshot==null?null:snapshot.vehicle(),payments.own(b.id()),repository.rating(b.id()),
                b.status()==BookingStatus.ABORTED && v.startedAt()==null && repository.abortedByDriver(b.id())?Boolean.TRUE:null,
                b.status()==BookingStatus.COMPLETED?repository.routeGeometry(b.quoteId()):null));
    }
    /** Why the customer is searching again, or what is currently wrong with an unfinished ride. */
    private BookingView withRecovery(BookingView v) {
        switch(v.status()) {
            case "SEARCHING","EXPIRED" -> {
                var r=repository.replacement(v.bookingId());
                return r.attempt()==1?v:v.recovery(new BookingView.Recovery("SEARCHING".equals(v.status()) && r.pending(),r.releaseReason(),
                        "SEARCHING".equals(v.status()) && r.pending()?r.searchDeadline():null,false,false,false));
            }
            case "ASSIGNED","ARRIVED","IN_PROGRESS" -> {
                var kinds=repository.openIncidentKinds(v.bookingId());
                boolean unreachable=kinds.contains("DRIVER_UNREACHABLE") || kinds.contains("DRIVER_SIGNAL_LOST") || kinds.contains("DRIVER_SUSPENDED");
                boolean ending=kinds.contains("CUSTOMER_END_REQUESTED"),review=kinds.contains("MANUAL_REVIEW") || kinds.contains("RIDE_OVERDUE");
                return !unreachable && !ending && !review?v:v.recovery(new BookingView.Recovery(false,null,null,unreachable,ending,review));
            }
            default -> {return v;}
        }
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public BookingView rate(UUID id,int stars){
        UUID owner=customers.currentAccountId();
        var b=repository.lockOwn(id,owner).orElseThrow(()->new BookingException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking was not found."));
        if(stars<1 || stars>5)throw new BookingException(HttpStatus.BAD_REQUEST,"INVALID_RATING","Rating must be between one and five.");
        if(b.status()!=BookingStatus.COMPLETED)throw conflict("RATING_NOT_ALLOWED","Only a completed ride can be rated.");
        var s=ride(b).orElseThrow(()->conflict("RATING_NOT_ALLOWED","The completed ride driver is unavailable."));
        if(!repository.rate(id,owner,s.reservationId(),s.driverId(),stars,clock.instant()))throw conflict("RATING_EXISTS","This ride already has a rating.");
        return detail(b);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public byte[] driverImage(UUID id){
        UUID owner=customers.currentAccountId();
        var b=repository.own(id,owner).orElseThrow(()->new BookingException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking was not found."));
        return ride(b).map(BookingRideData.Snapshot::imageId).flatMap(rideData::image).orElseThrow(()->new BookingException(HttpStatus.NOT_FOUND,"IMAGE_NOT_FOUND","Driver image was not found."));
    }
    private BookingView view(Booking b) {
        var p=b.price();var t=repository.times(b.id());
        return new BookingView(b.id(),b.customerId(),b.quoteId(),b.status().name(),b.createdAt(),t.arrivedAt(),t.startedAt(),t.completedAt(),t.abortedAt(),
                new BookingView.Contact(b.contactName(),b.contactPhone()),new BookingView.Price(p.tariffVersionId(),p.vehicleCategory(),p.currency(),p.netTotal(),p.vatTotal(),p.grossTotal()),stopViews(b));
    }
    private List<BookingView.Stop> stopViews(Booking b) {return repository.stopViews(b.id());}
    private byte[] hash(String value) {
        try {return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));}
        catch(NoSuchAlgorithmException unavailable) {throw new IllegalStateException("SHA-256 unavailable");}
    }
    private BookingException invalid() {return new BookingException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","A valid quote reference is required.");}
    private BookingException conflict(String code,String message) {return new BookingException(HttpStatus.CONFLICT,code,message);}
    public record DispatchContext(UUID bookingId,UUID ownerAccountId,String status,String vehicleCategory,List<BookingView.Stop> stops,java.time.Instant searchDeadline,boolean ready) {
        public DispatchContext {stops=List.copyOf(stops);}
    }
}
