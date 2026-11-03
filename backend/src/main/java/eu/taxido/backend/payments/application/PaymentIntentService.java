package eu.taxido.backend.payments.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.customers.application.CustomerService;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.payments.repository.PaymentIntentRepository;
import eu.taxido.backend.payments.repository.PaymentIntentRepository.Intent;
import eu.taxido.backend.pricing.application.QuoteService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PaymentIntentService {
    private final PaymentIntentRepository repository;private final CustomerService customers;private final IdentityAccountAccess accounts;
    private final eu.taxido.backend.bookings.application.BookingPaymentAccess bookingAccess;private final QuoteService quotes;private final BookingService bookings;private final DemoPaymentPolicy policy;
    private final DemoPaymentAdapter adapter;private final TransactionTemplate transactions;private final Clock clock;
    public PaymentIntentService(PaymentIntentRepository repository,CustomerService customers,IdentityAccountAccess accounts,QuoteService quotes,
            BookingService bookings,DemoPaymentPolicy policy,DemoPaymentAdapter adapter,TransactionTemplate transactions,Clock clock,eu.taxido.backend.bookings.application.BookingPaymentAccess bookingAccess) {
        this.bookingAccess=bookingAccess;this.repository=repository;this.customers=customers;this.accounts=accounts;this.quotes=quotes;this.bookings=bookings;
        this.policy=policy;this.adapter=adapter;this.transactions=transactions;this.clock=clock;
    }
    public record Backlog(String status,long count,Instant oldestCreatedAt) { }
    public record Cleanup(UUID batchId,int removed) { }
    @Transactional(readOnly=true)
    public java.util.List<Backlog> backlog() {
        policy.requireEnabled();accounts.requireAdministrator();
        return repository.backlog().stream().map(b->new Backlog(b.status(),b.count(),b.oldestCreatedAt())).toList();
    }
    @Transactional
    public Cleanup cleanup(String key) {
        policy.requireEnabled();UUID actor=accounts.requireAdministrator();accounts.lockExistingAccount(actor);accounts.requireAdministrator();
        if(!repository.retentionEnabled())throw failure(HttpStatus.CONFLICT,"RETENTION_NOT_APPROVED");
        var result=repository.cleanup(actor,accounts.currentSessionId(),key(key));return new Cleanup(result.batchId(),result.removed());
    }
    @Transactional(readOnly=true)
    public PaymentIntentView own(UUID id) {return find(id,customers.currentAccountId(),false).view();}
    @Transactional(propagation=Propagation.NEVER)
    public PaymentIntentView create(UUID id,UUID quote,String key) {
        policy.requireEnabled();if(id==null || quote==null)throw failure(HttpStatus.BAD_REQUEST,"INVALID_REQUEST");byte[] hash=key(key);
        transactions.execute(s->{
            UUID owner=customers.lockCurrentAccountForBooking();var previous=repository.byKey(owner,hash);
            if(previous.isPresent()) {
                if(!previous.get().id().equals(id) || !previous.get().quote().equals(quote))throw failure(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT");
                return previous.get().view();
            }
            BookingService.validateContact(customers.requireActiveCustomer(owner),owner);
            var q=quotes.lockForBookingCreation(quote);bookingAccess.requireUnusedQuote(quote);
            if(repository.recent(owner,now().minusSeconds(60))>=30)throw failure(HttpStatus.TOO_MANY_REQUESTS,"PAYMENT_RATE_LIMITED");
            repository.insert(id,owner,quote,q.tariffVersionId(),q.grossTotal(),q.currency(),now(),q.expiresAt(),hash);
            var i=find(id,owner,true);repository.event(i,"CREATE",null,hash,now());return i.view();
        });
        var work=claim(id,hash,false);if(work!=null)execute(work,false);
        return bind(id);
    }
    @Transactional(propagation=Propagation.NEVER)
    public PaymentIntentView reconcile(UUID id,String key) {
        policy.requireEnabled();var work=claim(id,key(key),true);if(work!=null)execute(work,true);return bind(id);
    }
    private record Work(Intent intent,UUID claim,byte[] key) { }
    private Work claim(UUID id,byte[] key,boolean reconcile) {
        return transactions.execute(s->{
            policy.requireEnabled();UUID owner=customers.lockCurrentAccountForBooking();var i=find(id,owner,true);var time=now();
            if(reconcile) {
                if(repository.requested(id,"RECONCILE_STARTED",key))return null;
                if(!i.status().equals("UNKNOWN"))return null;
                if(i.claimUntil()!=null && time.isBefore(i.claimUntil()))return null;
                if(repository.recentReconciliations(owner,time.minusSeconds(60))>=30)throw failure(HttpStatus.TOO_MANY_REQUESTS,"PAYMENT_RATE_LIMITED");
            } else {
                if(!MessageDigest.isEqual(i.key(),key))throw failure(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT");
                if(!i.status().equals("PENDING_AUTHORIZATION"))return null;
                if(!time.isBefore(i.expires())) {expire(i,key,time);return null;}
                BookingService.validateContact(customers.requireActiveCustomer(owner),owner);quotes.lockForBookingCreation(i.quote());
            }
            UUID claim=UUID.randomUUID();repository.change(i,"UNKNOWN",i.authorized(),null,claim,time.plusSeconds(30));
            repository.event(i,reconcile?"RECONCILE_STARTED":"AUTHORIZE_STARTED",null,key,time);
            return new Work(find(id,owner,true),claim,key);
        });
    }
    private void execute(Work work,boolean reconcile) {
        if(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Authorization must not hold a database transaction");
        DemoPaymentAdapter.Outcome outcome;
        try {outcome=reconcile?adapter.reconcile(work.intent().reference()):adapter.execute(work.intent().reference(),"AUTHORIZE");}
        catch(RuntimeException unavailable) {outcome=DemoPaymentAdapter.Outcome.UNKNOWN;}
        if(outcome==null)outcome=DemoPaymentAdapter.Outcome.UNKNOWN;
        final var result=outcome;
        transactions.execute(s->{
            policy.requireEnabled();UUID owner=customers.lockCurrentAccountForBooking();var i=find(work.intent().id(),owner,true);
            if(!work.claim().equals(i.claim()) || !i.status().equals("UNKNOWN"))return i.view();
            Instant time=now();String status=switch(result){case SUCCESS->time.isBefore(i.expires())?"AUTHORIZED":"EXPIRED";case REJECTED->"REJECTED";case UNKNOWN->"UNKNOWN";};
            repository.change(i,status,result==DemoPaymentAdapter.Outcome.SUCCESS?time:null,null,null,null);
            repository.event(i,reconcile?"RECONCILE_RESULT":"AUTHORIZE_RESULT",result.name(),work.key(),time);
            return find(i.id(),owner,false).view();
        });
    }
    private PaymentIntentView bind(UUID id) {
        try {
            return transactions.execute(s->{
                UUID owner=customers.lockCurrentAccountForBooking();var i=find(id,owner,true);
                if(!i.status().equals("AUTHORIZED"))return i.view();
                if(!now().isBefore(i.expires())) {expire(i,i.key(),now());return find(id,owner,false).view();}
                policy.requireEnabled();var booking=bookings.createAuthorizedCard(i.quote(),i.id());
                repository.change(i,"BOOKING_CREATED",i.authorized(),booking.bookingId(),null,null);
                repository.event(i,"BOOKING_CREATED",null,i.key(),now());return find(id,owner,false).view();
            });
        } catch(eu.taxido.backend.pricing.application.PricingException expired) {
            if(!expired.code().equals("QUOTE_EXPIRED"))throw expired;
            return transactions.execute(s->{UUID owner=customers.lockCurrentAccountForBooking();var i=find(id,owner,true);if(i.status().equals("AUTHORIZED") && !now().isBefore(i.expires()))expire(i,i.key(),now());return find(id,owner,false).view();});
        } catch(org.springframework.dao.DataAccessException unavailable) {
            // Authorization is already durable; an explicit POST may retry only Booking binding.
            return own(id);
        }
    }
    private void expire(Intent i,byte[] key,Instant time) {repository.change(i,"EXPIRED",i.authorized(),null,null,null);repository.event(i,"EXPIRE",null,key,time);}
    private Intent find(UUID id,UUID owner,boolean lock) {return repository.own(id,owner,lock).orElseThrow(()->failure(HttpStatus.NOT_FOUND,"INTENT_NOT_FOUND"));}
    private Instant now() {return clock.instant().truncatedTo(ChronoUnit.MICROS);}
    private static byte[] key(String key) {
        if(key==null || !key.matches("[A-Za-z0-9_-]{16,128}"))throw failure(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY");
        try {return MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException("SHA-256 unavailable");}
    }
    private static PaymentException failure(HttpStatus status,String code) {return new PaymentException(status,code,"Payment intent operation is unavailable in its current context.");}
}
