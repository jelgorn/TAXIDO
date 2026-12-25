package eu.taxido.backend.payments.application;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.UUID;
import eu.taxido.backend.customers.application.CustomerService;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.payments.repository.PaymentIntentRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class PaymentIntentService {
    private final PaymentIntentRepository repository;private final CustomerService customers;private final IdentityAccountAccess accounts;
    private final eu.taxido.backend.pricing.application.QuoteService quotes;private final eu.taxido.backend.bookings.application.BookingPaymentAccess bookings;
    private final PaymentService payments;private final eu.taxido.backend.payments.infrastructure.GoPayConfiguration config;
    private final eu.taxido.backend.payments.repository.GoPayOperationRepository operations;private final org.springframework.transaction.support.TransactionTemplate transactions;private final java.time.Clock clock;
    private final ObjectMapper json;
    private final NativeCheckoutAdmission admission;
    public PaymentIntentService(PaymentIntentRepository repository,CustomerService customers,IdentityAccountAccess accounts,eu.taxido.backend.pricing.application.QuoteService quotes,eu.taxido.backend.bookings.application.BookingPaymentAccess bookings,PaymentService payments,eu.taxido.backend.payments.infrastructure.GoPayConfiguration config,eu.taxido.backend.payments.repository.GoPayOperationRepository operations,org.springframework.transaction.support.TransactionTemplate transactions,java.time.Clock clock,ObjectMapper json,NativeCheckoutAdmission admission) {
        this.repository=repository;this.customers=customers;this.accounts=accounts;this.quotes=quotes;this.bookings=bookings;this.payments=payments;this.config=config;this.operations=operations;this.transactions=transactions;this.clock=clock;
        this.json=json;
        this.admission=admission;
    }
    public record Backlog(String status,long count,Instant oldestCreatedAt) { }
    public record Cleanup(UUID batchId,int removed) { }
    @Transactional(readOnly=true)
    public java.util.List<Backlog> backlog() {
        accounts.requireAdministrator();
        return repository.backlog().stream().map(b->new Backlog(b.status(),b.count(),b.oldestCreatedAt())).toList();
    }
    @Transactional
    public Cleanup cleanup(String key) {
        UUID actor=accounts.requireAdministrator();accounts.lockExistingAccount(actor);accounts.requireAdministrator();
        if(!repository.retentionEnabled())throw new PaymentException(HttpStatus.CONFLICT,"RETENTION_NOT_APPROVED","Historical retention has not been approved.");
        if(key==null || !key.matches("[A-Za-z0-9_-]{16,128}"))throw new PaymentException(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY","One valid Idempotency-Key is required.");
        try {
            var result=repository.cleanup(actor,accounts.currentSessionId(),MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));
            return new Cleanup(result.batchId(),result.removed());
        } catch(java.security.NoSuchAlgorithmException impossible) {throw new IllegalStateException("SHA-256 unavailable");}
    }
    @Transactional(readOnly=true)
    public PaymentIntentView own(UUID id) {
        return repository.own(id,customers.currentAccountId(),false).orElseThrow(()->new PaymentException(HttpStatus.NOT_FOUND,"INTENT_NOT_FOUND","Payment intent was not found.")).view();
    }
    @Transactional(readOnly=true)
    public boolean ownsIntent(UUID id) {return repository.own(id,customers.currentAccountId(),false).isPresent();}
    @Transactional(readOnly=true)
    public java.util.List<PaymentIntentView> activeIntents(java.util.List<UUID> activeBookings,int limit) {
        return repository.activeIntents(customers.currentAccountId(),activeBookings,limit);
    }
    @Transactional(readOnly=true)
    public java.util.List<PaymentIntentView> realtimeIntents(int limit) {
        return repository.realtimeIntents(customers.currentAccountId(),limit);
    }
    @Transactional(propagation=Propagation.NEVER)
    public PaymentIntentView create(UUID id,UUID quote,String key) {
        customers.currentAccountId();if(!payments.cardEnabled() && !payments.stagingSandboxEnabled())throw PaymentService.cardUnavailable();
        if(id==null || quote==null)throw new PaymentException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Payment intent identity is required.");
        UUID approvedQuote=config.approvedQuoteId();
        if(approvedQuote!=null && !approvedQuote.equals(quote))throw PaymentService.cardUnavailable();
        byte[] hash=requestKey(key);
        requireJournalIdentity(id,quote,key);
        return transactions.execute(tx->{
            UUID owner=customers.lockCurrentAccountForBooking();var existing=repository.byKey(owner,hash);
            if(existing.isPresent()) {
                if(!existing.get().id().equals(id) || !existing.get().quote().equals(quote))throw new PaymentException(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT","Request key is already used.");
                return existing.get().view();
            }
            if(!payments.cardEnabled())throw PaymentService.cardUnavailable();
            eu.taxido.backend.bookings.application.BookingService.validateContact(customers.requireActiveCustomer(owner),owner);
            var q=quotes.lockForBookingCreation(quote);bookings.requireUnusedQuote(quote);
            Instant at=clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
            NativeCheckoutAdmission.Approval approval=null;
            if(config.scenarioAJournal()==null && approvedQuote==null) {
                approval=admission.require(owner);
            }
            if(repository.recent(owner,at.minusSeconds(60))>=30)throw new PaymentException(HttpStatus.TOO_MANY_REQUESTS,"PAYMENT_RATE_LIMITED","Too many payment requests.");
            repository.insert(id,owner,quote,q.tariffVersionId(),q.grossTotal(),q.currency(),at,q.expiresAt(),hash);
            var i=repository.own(id,owner,false).orElseThrow();repository.event(i,"CREATE",null,hash,at);
            operations.insert(i,config.environment(),config.merchantGoId());
            operations.enqueue(id,"CREATE",q.grossTotal().movePointRight(2).longValueExact(),owner,hash,approval==null?null:approval.reference());
            if(approval!=null)admission.reserve(approval,id);
            // Read again: the provider environment is stored only by the operation inserted above.
            return repository.own(id,owner,false).orElseThrow().view();
        });
    }
    private void requireJournalIdentity(UUID id,UUID quote,String key) {
        var journal=config.scenarioAJournal();
        if(journal==null)return;
        try(var input=Files.newInputStream(journal,LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes=input.readNBytes(4097);
            if(bytes.length<=4096) {
                var entry=json.readTree(bytes);
                if(id.toString().equals(entry.path("intentId").asString("")) && quote.toString().equals(entry.path("quoteId").asString(""))
                        && key.equals(entry.path("idempotencyKey").asString("")))return;
            }
        } catch(IOException | tools.jackson.core.JacksonException unavailable) {
            throw PaymentService.cardUnavailable();
        }
        throw PaymentService.cardUnavailable();
    }
    @Transactional(propagation=Propagation.NEVER)
    public PaymentIntentView reconcile(UUID id,String key) {
        customers.currentAccountId();byte[] hash=requestKey(key);
        return transactions.execute(tx->{
            UUID owner=customers.lockCurrentAccountForBooking();var i=repository.own(id,owner,true).orElseThrow(()->new PaymentException(HttpStatus.NOT_FOUND,"INTENT_NOT_FOUND","Payment intent was not found."));
            if(!i.mode().equals("GOPAY"))throw PaymentService.cardUnavailable();
            var replay=repository.reconciliationRequest(owner,hash);
            if(replay.isPresent()) {
                if(!replay.get().equals(id))throw new PaymentException(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT","Reconciliation key is already used.");
                return i.view();
            }
            if(repository.recentRequests(owner)>=30)throw new PaymentException(HttpStatus.TOO_MANY_REQUESTS,"PAYMENT_RATE_LIMITED","Too many reconciliation requests.");
            repository.reconciliationRequest(owner,id,hash);

            if(operations.provider(id,true).paymentId()!=null)operations.lateStatus(id);
            return i.view();
        });
    }
    private static byte[] requestKey(String key) {
        if(key==null || !key.matches("[A-Za-z0-9_-]{16,128}"))throw new PaymentException(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY","One valid Idempotency-Key is required.");
        return GoPayLifecycle.hash(key);
    }
}
