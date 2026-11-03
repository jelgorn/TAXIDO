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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true)
public class BookingService {
    private final BookingRepository repository;
    private final CustomerService customers;
    private final QuoteService quotes;
    private final Clock clock;
    private final BookingSearchPolicy search;
    private final IdentityAccountAccess accounts;
    private final eu.taxido.backend.payments.application.PaymentService payments;
    private final eu.taxido.backend.payments.application.AuthorizedIntentAccess intents;
    public BookingService(BookingRepository repository,CustomerService customers,QuoteService quotes,Clock clock,BookingSearchPolicy search,IdentityAccountAccess accounts,eu.taxido.backend.payments.application.PaymentService payments,eu.taxido.backend.payments.application.AuthorizedIntentAccess intents) {
        this.repository=repository;this.customers=customers;this.quotes=quotes;this.clock=clock;this.search=search;this.accounts=accounts;this.payments=payments;this.intents=intents;
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public BookingView create(UUID quoteId,String paymentMethod,String key) {return create(quoteId,paymentMethod,key,null);}
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public BookingView createAuthorizedCard(UUID quoteId,UUID intentId) {return create(quoteId,"CARD",intentId.toString(),intentId);}
    private BookingView create(UUID quoteId,String paymentMethod,String key,UUID intentId) {
        if(quoteId==null || !("CASH".equals(paymentMethod) || "CARD".equals(paymentMethod) && payments.demoEnabled())) throw invalid();
        if(key==null || !key.matches("[A-Za-z0-9_-]{16,128}")) throw new BookingException(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY","One valid Idempotency-Key is required.");
        UUID owner=customers.lockCurrentAccountForBooking();
        byte[] keyHash=hash(key),requestHash=hash("CREATE_BOOKING_V1\n"+quoteId+"\n"+paymentMethod);
        var completed=repository.completed(owner,keyHash);
        if(completed.isPresent()) {
            if(!MessageDigest.isEqual(completed.get().requestHash(),requestHash)) throw conflict("IDEMPOTENCY_CONFLICT","Idempotency-Key was already used for a different request.");
            return completed.get().response();
        }
        eu.taxido.backend.payments.application.AuthorizedIntentAccess.Authorization authorization=null;
        if("CARD".equals(paymentMethod)) {
            if(intentId==null)throw new BookingException(HttpStatus.CONFLICT,"CARD_INTENT_REQUIRED","Create a payment intent before a CARD Booking.");
            authorization=intents.require(intentId,owner,quoteId);
        } else intents.requireCashQuoteAvailable(quoteId);
        var contact=customers.requireActiveCustomer(owner);validateContact(contact,owner);
        var quote=quotes.lockForBookingCreation(quoteId);
        if(!owner.equals(quote.ownerAccountId()) || !"TAXI".equals(quote.serviceType())) throw invalid();
        if(repository.quoteUsed(quoteId)) throw conflict("QUOTE_ALREADY_USED","Price quote was already used by a booking.");
        var now=clock.instant().truncatedTo(ChronoUnit.MICROS);var stops=new ArrayList<BookingStop>();
        for(int i=0;i<quote.points().size();i++) {
            var point=quote.points().get(i);String kind=i==0?"PICKUP":i==quote.points().size()-1?"DROPOFF":"VIA";
            stops.add(new BookingStop(UUID.randomUUID(),i,kind,point.latitude(),point.longitude()));
        }
        var price=new BookingPriceSnapshot(quote.tariffVersionId(),quote.vehicleCategory(),quote.currency(),quote.netTotal(),quote.vatTotal(),quote.grossTotal(),quote.quoteJson());
        var booking=new Booking(UUID.randomUUID(),contact.customerId(),owner,quoteId,BookingStatus.SEARCHING,paymentMethod,now,
                contact.firstName()+" "+contact.lastName(),contact.phoneNumber(),price,stops,search.deadline(now));
        repository.insert(booking,intentId);
        for(var stop:stops) repository.insertStop(booking.id(),stop);
        repository.audit(booking.id(),owner,now);
        if(authorization==null)payments.created(booking.id(),key);
        else payments.bindAuthorized(booking.id(),key,authorization);
        var result=view(booking);repository.complete(owner,keyHash,requestHash,result);return result;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public BookingView get(UUID id) {
        UUID owner=customers.currentAccountId();
        return repository.own(id,owner).map(this::view).orElseThrow(()->new BookingException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking was not found."));
    }
    public BookingListPage list(BookingListQuery query) {
        UUID owner=customers.currentAccountId();
        var rows=repository.listOwn(owner,query);
        boolean more=rows.size()>query.limit();
        var items=rows.subList(0,Math.min(rows.size(),query.limit()));
        var last=items.isEmpty()?null:items.getLast();
        return new BookingListPage(items,more?new BookingListQuery.Cursor(last.createdAt(),last.bookingId()).encode():null);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public BookingView cancel(UUID id) {
        UUID owner=customers.lockCurrentAccountForBooking();
        var booking=repository.lockOwn(id,owner).orElseThrow(()->new BookingException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking was not found."));
        customers.currentAccountId();
        if(booking.status()!=BookingStatus.CANCELLED) transition(booking,BookingStatus.CANCELLED,owner);
        return repository.own(id,owner).map(this::view).orElseThrow();
    }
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
    private void transition(Booking booking,BookingStatus target,UUID actor) {
        if(!BookingStateMachine.permits(booking.status(),target) || !repository.transition(booking.id(),target)) {
            throw conflict("BOOKING_STATE_CONFLICT","Booking does not allow this operation in its current state.");
        }
        repository.transitionAudit(booking.id(),target,actor,clock.instant().truncatedTo(ChronoUnit.MICROS));
    }
    /** Trusted internal read for future Dispatch, with no customer contact data or state mutation. */
    public Optional<DispatchContext> dispatchContext(UUID id) {
        return repository.forDispatch(id).map(this::dispatchContext);
    }
    /** Trusted minimal matching read. Pickup comes exclusively from the persisted booking stops. */
    public Optional<DispatchPickup> pickupForDispatch(UUID id) {
        return dispatchContext(id).filter(DispatchContext::ready).flatMap(c->pickupSnapshot(id));
    }
    /** Historical immutable identity, also usable for permanent-pair receipts after terminal states. */
    public Optional<DispatchPickup> pickupSnapshot(UUID id) {
        return dispatchContext(id).flatMap(c->c.stops().stream()
                .filter(s->s.kind().equals("PICKUP")).min(java.util.Comparator.comparingInt(BookingView.Stop::position))
                .map(s->new DispatchPickup(id,c.vehicleCategory(),s.position(),s.latitude(),s.longitude(),c.searchDeadline())));
    }
    /** Caller holds all earlier context/Account locks required by its use case before this Booking lock. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Optional<DispatchContext> lockForDispatch(UUID id) {
        return repository.lockForDispatch(id).map(this::dispatchContext);
    }
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Optional<DispatchContext> tryLockForDispatch(UUID id) {return repository.tryLockForDispatch(id).map(this::dispatchContext);}
    /** Dispatch holds context/Accounts/Booking/Driver/Vehicle/Offers and has inserted the reservation.
     * The audit FK proves reservation/Booking/driver identity; the deferred reservation FK requires an ACCEPTED offer at commit. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void assignDriver(UUID id,UUID actor,UUID driver,UUID reservation,java.time.Instant confirmedAt) {
        if(!accounts.requireAuthenticatedAccount().equals(actor)) throw conflict("BOOKING_STATE_CONFLICT","Acceptance actor changed.");
        accounts.requireActiveDriver(actor);
        var booking=repository.lockForDispatch(id).orElseThrow(()->new BookingException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking was not found."));
        if(!dispatchContext(booking).ready() || confirmedAt==null || confirmedAt.isAfter(clock.instant())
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
    public DriverBookingContext arrive(UUID id,UUID actor,UUID driver,UUID reservation) {
        if(!accounts.requireAuthenticatedAccount().equals(actor)) throw conflict("BOOKING_STATE_CONFLICT","Arrival actor changed.");
        accounts.requireActiveDriver(actor);
        var booking=repository.lockForDispatch(id).orElseThrow(this::missingDriverBooking);
        var acceptedAt=repository.assignmentTime(id,driver,reservation).orElseThrow(this::missingDriverBooking);
        if(booking.status()==BookingStatus.ARRIVED) return driverContext(booking);
        var now=clock.instant().truncatedTo(ChronoUnit.MICROS);
        if(!BookingStateMachine.permits(booking.status(),BookingStatus.ARRIVED) || now.isBefore(acceptedAt)
                || !repository.arrive(id,now)) throw conflict("BOOKING_STATE_CONFLICT","Booking does not allow arrival in its current state.");
        repository.arrivalAudit(id,actor,driver,reservation,now);
        return new DriverBookingContext(id,"ARRIVED",now,null,stopViews(booking));
    }
    /** Same Account -> Booking -> Driver boundary as arrival; accepted capacity remains ACTIVE. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public DriverBookingContext startRide(UUID id,UUID actor,UUID driver,UUID reservation) {
        if(!accounts.requireAuthenticatedAccount().equals(actor)) throw conflict("BOOKING_STATE_CONFLICT","Start actor changed.");
        accounts.requireActiveDriver(actor);
        var booking=repository.lockForDispatch(id).orElseThrow(this::missingDriverBooking);
        repository.assignmentTime(id,driver,reservation).orElseThrow(this::missingDriverBooking);
        if(booking.status()==BookingStatus.IN_PROGRESS) return driverContext(booking);
        var arrived=repository.arrivedAt(id);
        var confirmed=repository.arrivalConfirmation(id,driver,reservation);
        var now=clock.instant().truncatedTo(ChronoUnit.MICROS);
        if(!BookingStateMachine.permits(booking.status(),BookingStatus.IN_PROGRESS) || arrived==null
                || confirmed.isEmpty() || !arrived.equals(confirmed.get()) || now.isBefore(arrived)
                || !repository.startRide(id,now)) throw conflict("BOOKING_STATE_CONFLICT","Booking does not allow starting in its current state.");
        repository.startAudit(id,actor,driver,reservation,now);
        return new DriverBookingContext(id,"IN_PROGRESS",arrived,now,stopViews(booking));
    }
    private DriverBookingContext driverContext(Booking booking) {
        var arrived=repository.arrivedAt(booking.id());
        var started=repository.startedAt(booking.id());
        if((booking.status()==BookingStatus.ARRIVED || booking.status()==BookingStatus.IN_PROGRESS) && arrived==null
                || booking.status()==BookingStatus.IN_PROGRESS && started==null) throw conflict("BOOKING_STATE_CONFLICT","Booking lifecycle has no confirmation time.");
        return new DriverBookingContext(booking.id(),booking.status().name(),arrived,started,stopViews(booking));
    }
    /** Dispatch holds Account -> Booking -> Driver -> accepted Vehicle -> Reservation, in one transaction.
     * Deferred audit FKs require the matching release and release audit at commit. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public CompletionContext completeRide(UUID id,UUID actor,UUID driver,UUID reservation,java.time.Instant acceptedAt) {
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
            return new CompletionContext(id,"COMPLETED",arrived,started,completed);
        }
        var now=clock.instant().truncatedTo(ChronoUnit.MICROS);
        if(!BookingStateMachine.permits(booking.status(),BookingStatus.COMPLETED) || completed!=null || now.isBefore(started)
                || !repository.completeRide(id,now)) throw conflict("BOOKING_STATE_CONFLICT","Booking does not allow completion in its current state.");
        repository.completionAudit(id,actor,driver,reservation,now);
        return new CompletionContext(id,"COMPLETED",arrived,started,now);
    }
    public record CompletionContext(UUID bookingId,String status,java.time.Instant arrivedAt,java.time.Instant startedAt,java.time.Instant completedAt) { }
    public Optional<AbortDecision> abortDecision(byte[] keyHash) {
        return repository.abortDecision(accounts.requireAdministrator(),keyHash);
    }
    public static void validateAbort(AbortReason reason,String note) {
        if(reason==null || note!=null && (note.isBlank() || !note.equals(note.strip()) || note.length()>500 || !note.matches("[^\\p{Cc}]+")))
            throw new BookingException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","A valid recovery reason and optional short note are required.");
    }
    /** Trusted ADMIN read in the caller's snapshot; no Driver eligibility or customer data. */
    public RecoveryContext recoveryBooking(UUID id,UUID driver,UUID reservation,java.time.Instant acceptedAt) {
        accounts.requireAdministrator();var booking=repository.forDispatch(id).orElseThrow(this::missingDriverBooking);
        requireRecoveryHistory(booking,booking.status().name(),driver,reservation,acceptedAt);
        return new RecoveryContext(id,booking.status().name(),booking.createdAt(),repository.arrivedAt(id),repository.startedAt(id));
    }
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public AbortDecision abortRide(UUID id,UUID actor,UUID driver,UUID reservation,java.time.Instant acceptedAt,
            AbortReason reason,String note,byte[] keyHash,byte[] requestHash) {
        validateAbort(reason,note);
        if(!accounts.requireAdministrator().equals(actor)) throw conflict("BOOKING_STATE_CONFLICT","Recovery actor changed.");
        var booking=repository.lockForDispatch(id).orElseThrow(this::missingDriverBooking);
        var previous=repository.abortDecision(actor,keyHash);
        if(previous.isPresent()) {
            var decision=previous.get();
            if(!MessageDigest.isEqual(requestHash,decision.requestHash())) throw conflict("IDEMPOTENCY_CONFLICT","Idempotency-Key was already used for a different request.");
            if(!id.equals(decision.bookingId()) || !driver.equals(decision.driverId()) || !reservation.equals(decision.reservationId())
                    || booking.status()!=BookingStatus.ABORTED || !decision.abortedAt().equals(repository.abortedAt(id))) throw recoveryConflict();
            requireRecoveryHistory(booking,decision.previousStatus(),driver,reservation,acceptedAt);return decision;
        }
        if(!BookingStateMachine.permits(booking.status(),BookingStatus.ABORTED) || repository.abortedAt(id)!=null) throw conflict("BOOKING_STATE_CONFLICT","Booking cannot be administratively aborted in its current state.");
        requireRecoveryHistory(booking,booking.status().name(),driver,reservation,acceptedAt);
        var now=clock.instant().truncatedTo(ChronoUnit.MICROS);var arrived=repository.arrivedAt(id);var started=repository.startedAt(id);
        var latest=started!=null?started:arrived!=null?arrived:acceptedAt;
        if(now.isBefore(latest) || !repository.abortRide(id,booking.status().name(),now)) throw conflict("BOOKING_STATE_CONFLICT","Booking cannot be aborted at this time.");
        var decision=new AbortDecision(UUID.randomUUID(),id,actor,driver,reservation,booking.status().name(),reason.name(),now,requestHash);
        repository.abortAudit(decision,note,keyHash);return decision;
    }
    private void requireRecoveryHistory(Booking booking,String phase,UUID driver,UUID reservation,java.time.Instant acceptedAt) {
        if(!List.of("ASSIGNED","ARRIVED","IN_PROGRESS").contains(phase)) throw recoveryConflict();
        var accepted=repository.assignmentTime(booking.id(),driver,reservation);var arrived=repository.arrivedAt(booking.id());var started=repository.startedAt(booking.id());
        var arrival=repository.arrivalConfirmation(booking.id(),driver,reservation);var start=repository.startConfirmation(booking.id(),driver,reservation);
        if(accepted.isEmpty() || !accepted.get().equals(acceptedAt) || acceptedAt.isBefore(booking.createdAt()) || repository.completedAt(booking.id())!=null) throw recoveryConflict();
        if(phase.equals("ASSIGNED")) {if(arrived!=null || started!=null || arrival.isPresent() || start.isPresent()) throw recoveryConflict();}
        else {
            if(arrived==null || arrived.isBefore(acceptedAt) || arrival.isEmpty() || !arrived.equals(arrival.get())) throw recoveryConflict();
            if(phase.equals("ARRIVED")) {if(started!=null || start.isPresent()) throw recoveryConflict();}
            else if(started==null || started.isBefore(arrived) || start.isEmpty() || !started.equals(start.get())) throw recoveryConflict();
        }
    }
    private BookingException recoveryConflict() {return new BookingException(HttpStatus.CONFLICT,"RECOVERY_STATE_INCONSISTENT","Recovery history is inconsistent and requires investigation.");}
    public record RecoveryContext(UUID bookingId,String status,java.time.Instant createdAt,java.time.Instant arrivedAt,java.time.Instant startedAt) { }
    private BookingException missingDriverBooking() {return new BookingException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Assigned booking was not found.");}
    public record DriverBookingContext(UUID bookingId,String status,java.time.Instant arrivedAt,java.time.Instant startedAt,List<BookingView.Stop> stops) {
        public DriverBookingContext {stops=List.copyOf(stops);}
    }
    public List<DispatchBookingSnapshot> dispatchQueue(java.time.Instant afterAt,UUID after,int limit) {return repository.dispatchQueue(afterAt,after,limit).stream().map(this::paymentRead).toList();}
    public Optional<DispatchBookingSnapshot> dispatchRead(UUID id) {return repository.dispatchRead(id).map(this::paymentRead);}
    /** Narrow tracking reads never hydrate historical contact, price or stops. */
    public Optional<String> ownRideTrackingStatus(UUID id) {return repository.ownRideTrackingStatus(id,customers.currentAccountId());}
    /** Caller holds the driver Account; Booking remains the sole lifecycle owner. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Optional<String> lockRideTrackingStatus(UUID id) {return repository.lockRideTrackingStatus(id);}
    /** Live CUSTOMER ownership and active-state boundary; never loads the contact for a customer assignment read. */
    public Optional<String> ownFulfillmentStatus(UUID id) {return repository.ownActiveStatus(id,customers.currentAccountId());}
    /** Existing immutable ASSIGN receipt; caller must separately prove the ACTIVE accepted reservation in Dispatch. */
    public boolean confirmedAssignment(UUID id,UUID driver,UUID reservation,java.time.Instant acceptedAt) {
        return repository.assignmentTime(id,driver,reservation).filter(acceptedAt::equals).isPresent();
    }
    /** Trusted Dispatch boundary, after live DRIVER ownership and ACTIVE accepted-capacity verification. */
    public Optional<BookingView.Contact> fulfillmentContact(UUID id,UUID driver,UUID reservation,java.time.Instant acceptedAt) {
        if(!confirmedAssignment(id,driver,reservation,acceptedAt)) return Optional.empty();
        return repository.activeContact(id);
    }
    private DispatchBookingSnapshot paymentRead(DispatchBookingSnapshot b) {return new DispatchBookingSnapshot(b.bookingId(),b.status(),b.createdAt(),b.searchDeadline(),b.vehicleCategory(),b.paymentMethod(),b.activeCustomer(),payments.dispatchAuthorized(b.bookingId(),b.paymentMethod()));}
    private DispatchContext dispatchContext(Booking b) {
        return new DispatchContext(b.id(),b.ownerAccountId(),b.status().name(),b.price().vehicleCategory(),stopViews(b),b.searchDeadline(),
                DispatchBookingSnapshot.unavailableReason(b.status().name(),b.paymentMethod(),b.searchDeadline(),customers.isActive(b.ownerAccountId()),clock.instant(),payments.dispatchAuthorized(b.id(),b.paymentMethod()))==null);
    }
    public static void validateContact(BookingCustomerDetails c,UUID owner) {
        if(c==null || c.customerId()==null || !owner.equals(c.accountId()) || !name(c.firstName()) || !name(c.lastName()) || c.phoneNumber()==null || !c.phoneNumber().matches("\\+[1-9][0-9]{6,14}")) {
            throw new BookingException(HttpStatus.BAD_REQUEST,"INVALID_CUSTOMER_PROFILE","A valid customer contact profile is required.");
        }
    }
    private static boolean name(String name) {return name!=null && !name.isBlank() && name.equals(name.strip()) && name.length()<=100 && name.matches("[^\\p{Cc}]+");}
    private BookingView view(Booking b) {
        var p=b.price();return new BookingView(b.id(),b.customerId(),b.quoteId(),b.status().name(),b.paymentMethod(),b.createdAt(),repository.arrivedAt(b.id()),repository.startedAt(b.id()),repository.completedAt(b.id()),repository.abortedAt(b.id()),
                new BookingView.Contact(b.contactName(),b.contactPhone()),new BookingView.Price(p.tariffVersionId(),p.vehicleCategory(),p.currency(),p.netTotal(),p.vatTotal(),p.grossTotal()),stopViews(b));
    }
    private List<BookingView.Stop> stopViews(Booking b) {return b.stops().stream().map(s->new BookingView.Stop(s.position(),s.kind(),s.latitude(),s.longitude())).toList();}
    private byte[] hash(String value) {
        try {return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));}
        catch(NoSuchAlgorithmException unavailable) {throw new IllegalStateException("SHA-256 unavailable");}
    }
    private BookingException invalid() {return new BookingException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","A valid quote reference and supported payment method are required.");}
    private BookingException conflict(String code,String message) {return new BookingException(HttpStatus.CONFLICT,code,message);}
    public record DispatchContext(UUID bookingId,UUID ownerAccountId,String status,String vehicleCategory,List<BookingView.Stop> stops,java.time.Instant searchDeadline,boolean ready) {
        public DispatchContext {stops=List.copyOf(stops);}
    }
}
