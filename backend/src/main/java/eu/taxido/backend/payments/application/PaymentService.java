package eu.taxido.backend.payments.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingPaymentAccess;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.payments.repository.PaymentRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true)
public class PaymentService {
    private final PaymentRepository repository;private final BookingPaymentAccess bookings;private final IdentityAccountAccess accounts;
    private final DemoPaymentPolicy policy;private final DemoPaymentAdapter adapter;private final Clock clock;
    private final eu.taxido.backend.earnings.application.EarningsService earnings;
    public PaymentService(PaymentRepository repository,BookingPaymentAccess bookings,IdentityAccountAccess accounts,DemoPaymentPolicy policy,DemoPaymentAdapter adapter,Clock clock,eu.taxido.backend.earnings.application.EarningsService earnings) {
        this.repository=repository;this.bookings=bookings;this.accounts=accounts;this.policy=policy;this.adapter=adapter;this.clock=clock;
        this.earnings=earnings;
    }
    public boolean demoEnabled() {return policy.enabled();}
    public boolean dispatchAuthorized(UUID booking,String method) {return "CASH".equals(method) || "CARD".equals(method) && policy.enabled() && repository.authorized(booking);}
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void created(UUID booking,String key) {
        if(!policy.enabled())return;
        UUID actor=accounts.requireAuthenticatedAccount();var b=bookings.read(booking,actor,false);var now=clock.instant().truncatedTo(ChronoUnit.MICROS);
        var p=new PaymentView(UUID.randomUUID(),booking,b.method(),"DEMO","UNSETTLED",b.amount(),b.currency(),now,null,null);
        if(repository.recent(actor,clock.instant().minusSeconds(60))>=30)throw failure(HttpStatus.TOO_MANY_REQUESTS,"PAYMENT_RATE_LIMITED");
        repository.insert(p,b.quoteId(),b.tariffVersionId());repository.event(p.paymentId(),"CREATE","UNSETTLED",actor,hash("CREATE:"+key),now,UUID.randomUUID());
        if(b.method().equals("CARD"))throw failure(HttpStatus.CONFLICT,"CARD_INTENT_REQUIRED");
    }
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void bindAuthorized(UUID booking,String key,AuthorizedIntentAccess.Authorization authorization) {
        policy.requireEnabled();UUID actor=accounts.requireAuthenticatedAccount();var b=bookings.read(booking,actor,false);
        var now=clock.instant().truncatedTo(ChronoUnit.MICROS);
        var p=new PaymentView(UUID.randomUUID(),booking,"CARD","DEMO","UNSETTLED",b.amount(),b.currency(),now,null,null);
        repository.insert(p,b.quoteId(),b.tariffVersionId(),authorization.intentId());
        repository.event(p.paymentId(),"CREATE","UNSETTLED",actor,hash("CREATE:"+key),now,authorization.reference(),"INTENT_BINDING");
        repository.update(p,"DEMO_AUTHORIZED",now);
        repository.event(p.paymentId(),"AUTHORIZE","DEMO_AUTHORIZED",actor,hash("AUTHORIZE:"+key),now,authorization.reference(),"INTENT_BINDING");
    }
    public PaymentView own(UUID booking) {
        UUID owner=accounts.requireAuthenticatedAccount();accounts.requireActiveCustomer(owner);var b=bookings.read(booking,owner,false);
        return repository.find(booking,false).orElseGet(()->new PaymentView(null,booking,b.method(),"NONE","UNRECORDED",b.amount(),b.currency(),b.createdAt(),null,null));
    }
    @Transactional
    public PaymentView process(UUID booking,String operation,String key) {
        policy.requireEnabled();UUID actor=accounts.requireAdministrator();accounts.lockExistingAccount(actor);accounts.requireAdministrator();
        var b=bookings.read(booking,null,true);
        if(!java.util.List.of("AUTHORIZE","SETTLE","RECONCILE").contains(operation))throw failure(HttpStatus.BAD_REQUEST,"INVALID_REQUEST");
        if(key==null || !key.matches("[A-Za-z0-9_-]{16,128}"))throw failure(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY");
        var p=repository.find(booking,true).orElseGet(()->{
            if(!b.method().equals("CASH") || !b.status().equals("COMPLETED") || b.completedAt()==null || !operation.equals("SETTLE"))throw failure(HttpStatus.NOT_FOUND,"PAYMENT_NOT_FOUND");
            var now=clock.instant().truncatedTo(ChronoUnit.MICROS);
            var record=new PaymentView(UUID.randomUUID(),booking,"CASH","DEMO","UNSETTLED",b.amount(),b.currency(),now,null,null);
            repository.insert(record,b.quoteId(),b.tariffVersionId());repository.event(record.paymentId(),"CREATE","UNSETTLED",actor,hash("CREATE:"+key),now,UUID.randomUUID());return record;
        });
        byte[] hash=hash(key);var replay=repository.replay(actor,hash);
        if(replay.isPresent()) {
            if(!replay.get().payment().equals(p.paymentId()) || !replay.get().operation().equals(operation))throw failure(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT");
            if(p.status().equals("DEMO_SUCCEEDED")) {
                var settlement=repository.settlement(p.paymentId());
                earnings.confirmed(booking,p.paymentId(),settlement.eventId(),settlement.occurredAt());
            }
            return p;
        }
        if(p.status().equals("UNKNOWN") && !operation.equals("RECONCILE"))throw failure(HttpStatus.CONFLICT,"PAYMENT_RECONCILIATION_REQUIRED");
        if(p.settledAt()!=null)throw failure(HttpStatus.CONFLICT,"PAYMENT_FINAL");
        if(repository.recent(actor,clock.instant().minusSeconds(60))>=30)throw failure(HttpStatus.TOO_MANY_REQUESTS,"PAYMENT_RATE_LIMITED");
        boolean reconcile=operation.equals("RECONCILE");String effective=operation;
        if(reconcile) {
            if(!p.status().equals("UNKNOWN"))throw failure(HttpStatus.CONFLICT,"PAYMENT_NOT_UNCERTAIN");
            effective=p.authorizedAt()==null && p.method().equals("CARD")?"AUTHORIZE":"SETTLE";
        }
        // shortcut: terminal UNKNOWN authorization stays unresolved; implement void reconciliation before a real PSP.
        if(effective.equals("AUTHORIZE") && (!p.method().equals("CARD") || p.authorizedAt()!=null || !b.status().equals("SEARCHING")))throw failure(HttpStatus.CONFLICT,"AUTHORIZATION_NOT_ALLOWED");
        if(effective.equals("SETTLE") && (!b.status().equals("COMPLETED") || b.completedAt()==null || p.method().equals("CARD") && p.authorizedAt()==null))throw failure(HttpStatus.CONFLICT,"SETTLEMENT_NOT_ALLOWED");
        apply(p,effective,actor,hash,reconcile);return repository.find(booking,false).orElseThrow();
    }
    private void apply(PaymentView p,String operation,UUID actor,byte[] key,boolean reconcile) {
        policy.requireEnabled();UUID reference=reconcile?repository.latest(p.paymentId()).reference():UUID.randomUUID();
        DemoPaymentAdapter.Outcome result;
        try {result=reconcile?adapter.reconcile(reference):adapter.execute(reference,operation);}catch(RuntimeException unavailable){result=DemoPaymentAdapter.Outcome.UNKNOWN;}
        if(result==null)result=DemoPaymentAdapter.Outcome.UNKNOWN;
        String status=switch(result){case SUCCESS->operation.equals("AUTHORIZE")?"DEMO_AUTHORIZED":"DEMO_SUCCEEDED";case REJECTED->"DEMO_REJECTED";case UNKNOWN->"UNKNOWN";};
        if(!eu.taxido.backend.payments.domain.PaymentStatus.valueOf(p.status()).permits(eu.taxido.backend.payments.domain.PaymentStatus.valueOf(status),p.method(),p.authorizedAt()!=null))throw failure(HttpStatus.CONFLICT,"PAYMENT_STATE_CONFLICT");
        var now=clock.instant().truncatedTo(ChronoUnit.MICROS);repository.update(p,status,now);
        UUID event=repository.event(p.paymentId(),reconcile?"RECONCILE":operation,status,actor,key,now,reference);
        if(status.equals("DEMO_SUCCEEDED")) earnings.confirmed(p.bookingId(),p.paymentId(),event,now);
    }
    private static byte[] hash(String key) {try{return MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException("SHA-256 unavailable");}}
    private PaymentException failure(HttpStatus status,String code) {return new PaymentException(status,code,"Payment operation is not available in its current context.");}
}
