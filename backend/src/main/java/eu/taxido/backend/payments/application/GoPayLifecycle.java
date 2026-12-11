package eu.taxido.backend.payments.application;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.payments.infrastructure.GoPayConfiguration;
import eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway;
import eu.taxido.backend.payments.repository.GoPayOperationRepository;
import eu.taxido.backend.payments.repository.GoPayOperationRepository.Operation;
import eu.taxido.backend.payments.repository.GoPayOperationRepository.Provider;
import eu.taxido.backend.payments.repository.PaymentIntentRepository;
import eu.taxido.backend.payments.repository.PaymentIntentRepository.Intent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import eu.taxido.backend.notifications.application.PushEvents;
import eu.taxido.backend.notifications.application.PushEventType;

/** Durable consent and provider evidence, without impersonating a customer's live browser session. */
@Service
public class GoPayLifecycle {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(GoPayLifecycle.class);
    private final PaymentIntentRepository intents;private final GoPayOperationRepository operations;
    private final IdentityAccountAccess accounts;private final GoPayPaymentGateway gateway;private final GoPayConfiguration config;
    private final BookingService bookings;private final eu.taxido.backend.bookings.application.BookingPaymentAccess bookingReads;private final eu.taxido.backend.payments.repository.PaymentRepository records;private final TransactionTemplate transactions;private final Clock clock;
    private final PushEvents push;
    private volatile boolean stopping;
    public GoPayLifecycle(PaymentIntentRepository intents,GoPayOperationRepository operations,IdentityAccountAccess accounts,
            GoPayPaymentGateway gateway,GoPayConfiguration config,BookingService bookings,eu.taxido.backend.bookings.application.BookingPaymentAccess bookingReads,eu.taxido.backend.payments.repository.PaymentRepository records,TransactionTemplate transactions,Clock clock,PushEvents push) {
        this.intents=intents;this.operations=operations;this.accounts=accounts;this.gateway=gateway;this.config=config;this.bookings=bookings;this.bookingReads=bookingReads;this.records=records;this.transactions=transactions;this.clock=clock;
        this.push=push;
    }
    private record Work(Intent intent,Provider provider,Operation operation,String email) {
        @Override public String toString() {return "GoPayWork[redacted]";}
    }
    @EventListener(ContextClosedEvent.class)
    void stopPolling() {stopping=true;}

    private boolean pollingStopped() {return stopping || Thread.currentThread().isInterrupted();}

    @Transactional(propagation=Propagation.NEVER)
    public int runBatch() {
        if(!config.enabled() || pollingStopped())return 0;
        for(var candidate:operations.expiredLeases(16)) {
            if(pollingStopped())return 0;
            transactions.executeWithoutResult(tx->{
                accounts.lockExistingAccount(candidate.owner());lockBooking(candidate.intent());
                var i=intents.own(candidate.intent(),candidate.owner(),true).orElseThrow();
                operations.provider(i.id(),true);
                if(operations.expireLease(candidate.operation())) {
                    var p=operations.provider(i.id(),false);
                    if(p.paymentId()!=null)operations.status(i.id(),now());
                    else operations.disposition(i.id(),"REVIEW");
                }
            });
        }
        if(pollingStopped())return 0;
        for(UUID id:intents.bindingCandidates()) {
            if(pollingStopped())return 0;
            transactions.executeWithoutResult(tx->{var i=intents.byId(id).orElseThrow();accounts.lockExistingAccount(i.owner());lockBooking(id);intents.own(id,i.owner(),true);operations.provider(id,true);operations.status(id,now());});
        }
        if(pollingStopped())return 0;
        int count=0;
        for(var candidate:operations.candidates(16)) {
            if(pollingStopped())break;
            Work work=transactions.execute(tx->{
                accounts.lockExistingAccount(candidate.owner());lockBooking(candidate.intent());
                var i=intents.own(candidate.intent(),candidate.owner(),true).orElseThrow();
                var p=operations.provider(i.id(),true);
                var selected=operations.operation(candidate.operation(),true);
                if(selected.isEmpty() || !selected.get().state().equals("READY"))return null;
                if(!p.environment().equals(config.environment()) || p.merchant()!=config.merchantGoId())return null;
                if(pollingStopped())return null;
                var op=operations.claim(selected.get());
                if(config.strictStagingSandbox() && !op.kind().equals("STATUS")
                        && !operations.stagingOperationApproved(i.id(),op.kind(),op.cents())) {
                    operations.finish(op,"REVIEW");operations.disposition(i.id(),"REVIEW");return null;
                }
                if(!java.util.Set.of("CREATE","STATUS").contains(op.kind()) && !eligible(i,p,op)) {operations.finish(op,"REVIEW");return null;}

                if(op.kind().equals("CREATE")) {
                    if(!i.status().equals("PENDING_AUTHORIZATION") || !now().isBefore(i.expires()) || !accounts.isActiveCustomer(i.owner())) {
                        operations.finish(op,"FAILED");expire(i);return null;
                    }
                    intents.change(i,"UNKNOWN",null,null,null,null);
                    intents.event(i,"AUTHORIZE_STARTED",null,i.key(),now());
                }
                return new Work(i,p,op,op.kind().equals("CREATE")?accounts.paymentEmail(i.owner()):null);
            });
            if(work==null)continue;
            count++;
            execute(work);
        }
        return count;
    }
    private void execute(Work work) {
        GoPayPaymentGateway.Payment result;
        try {
            if(work.operation().kind().equals("CREATE"))result=gateway.create(work.provider().order(),work.provider().cents(),work.email());
            else {
                result=gateway.status(work.provider().paymentId(),work.provider().order(),work.provider().cents());
                String kind=work.operation().kind();
                if(kind.equals("CAPTURE") && result.state()==GoPayPaymentGateway.State.AUTHORIZED)gateway.capture(result.id());
                else if(kind.equals("VOID") && result.state()==GoPayPaymentGateway.State.AUTHORIZED)gateway.voidAuthorization(result.id());
                else if(kind.equals("REFUND") && result.state()==GoPayPaymentGateway.State.PAID)gateway.refund(result.id(),work.operation().cents());
                if(!kind.equals("STATUS"))result=gateway.status(work.provider().paymentId(),work.provider().order(),work.provider().cents());
            }
        } catch(RuntimeException unavailable) {
            // An interrupted exchange leaves the durable lease for the existing restart recovery.
            if(Thread.currentThread().isInterrupted())return;
            if(unavailable instanceof GoPayPaymentGateway.BoundaryFailure failure)
                logBoundary(work,failure.boundary().name(),failure.providerHttpStatus(),failure.code());
            transactions.executeWithoutResult(tx->{
                accounts.lockExistingAccount(work.intent().owner());lockBooking(work.intent().id());
                var i=intents.own(work.intent().id(),work.intent().owner(),true).orElseThrow();
                operations.provider(i.id(),true);
                if(!operations.ownsLease(work.operation()))return;
                operations.finish(work.operation(),"UNKNOWN");
                if(work.operation().kind().equals("CREATE"))operations.disposition(i.id(),"REVIEW");
                else {
                    if(i.booking()!=null && !work.operation().kind().equals("STATUS"))records.financial(i.booking(),"RECONCILIATION_REQUIRED",i.owner(),work.operation().id(),now());
                    operations.status(i.id(),now().plusSeconds(10));
                }
            });
            return;
        }
        final var response=result;
        transactions.executeWithoutResult(tx->{
            accounts.lockExistingAccount(work.intent().owner());lockBooking(work.intent().id());
            var i=intents.own(work.intent().id(),work.intent().owner(),true).orElseThrow();
            var p=operations.provider(i.id(),true);
            if(!operations.ownsLease(work.operation()))return;
            Instant at=now();UUID observation=operations.observe(work.operation(),p,response,at);
            if(work.operation().kind().equals("CREATE")) {
                operations.verified(p,response,observation,at,null,null,null,0,
                        response.state()==GoPayPaymentGateway.State.PAID?"REVIEW":"OPEN");
                operations.finish(work.operation(),"FINISHED");
                operations.status(i.id(),at);
                return;
            }
            if((p.captured()!=null && !java.util.Set.of(GoPayPaymentGateway.State.PAID,GoPayPaymentGateway.State.REFUNDED,GoPayPaymentGateway.State.PARTIALLY_REFUNDED).contains(response.state())) || (p.refunded()>0 && response.state()!=GoPayPaymentGateway.State.REFUNDED) || (p.voided()!=null && response.state()==GoPayPaymentGateway.State.AUTHORIZED)) {
                operations.finish(work.operation(),"FINISHED");return;
            }
            if(!work.operation().kind().equals("STATUS") || i.booking()!=null || p.authorized()!=null && i.status().equals("EXPIRED")) {
                financialResult(work.operation(),i,p,response,observation,at);return;
            }
            if(i.status().equals("AUTHORIZED") && response.state()!=GoPayPaymentGateway.State.AUTHORIZED) {
                if(response.state()==GoPayPaymentGateway.State.CREATED || response.state()==GoPayPaymentGateway.State.PAYMENT_METHOD_CHOSEN) {
                    operations.verified(p,response,observation,at,p.authorized(),p.captured(),p.voided(),p.refunded(),p.disposition());
                    operations.finish(work.operation(),"FINISHED");operations.status(i.id(),at.plusSeconds(3));return;
                }
                operations.verified(p,response,observation,at,p.authorized(),p.captured(),p.voided(),p.refunded(),response.state()==GoPayPaymentGateway.State.PAID?"REVIEW":"VOID_REQUIRED");
                expire(i);if(response.state()!=GoPayPaymentGateway.State.PAID)voidRequired(i,p.cents());operations.finish(work.operation(),"FINISHED");return;
            }
            Instant authorized=p.authorized();String disposition=p.disposition();
            if(response.state()==GoPayPaymentGateway.State.AUTHORIZED && authorized==null)authorized=at;
            if(response.state()==GoPayPaymentGateway.State.PAID)disposition="REVIEW";
            operations.verified(p,response,observation,at,authorized,null,null,0,disposition);
            if(i.status().equals("UNKNOWN")) {
                String status=response.state()==GoPayPaymentGateway.State.AUTHORIZED?(at.isBefore(i.expires()) && accounts.isActiveCustomer(i.owner())?"AUTHORIZED":"EXPIRED"):
                        response.state()==GoPayPaymentGateway.State.CANCELED || response.state()==GoPayPaymentGateway.State.TIMEOUTED?"REJECTED":"UNKNOWN";
                intents.change(i,status,authorized,null,null,null);
                intents.event(i,"RECONCILE_RESULT",authorized!=null?"SUCCESS":status.equals("REJECTED")?"REJECTED":"UNKNOWN",hash(work.operation().lease().toString()),at);
                if(status.equals("EXPIRED") && authorized!=null)voidRequired(i,p.cents());
            }
            operations.finish(work.operation(),"FINISHED");
            var current=intents.own(i.id(),i.owner(),false).orElseThrow();
            if(current.status().equals("UNKNOWN"))operations.status(i.id(),at.plusSeconds(3));
        });
        if(response.state()==GoPayPaymentGateway.State.AUTHORIZED)bind(work);
    }
    private void logBoundary(Work work,String boundary,Integer httpStatus,String code) {
        LOG.warn(
                "A1_PAYMENT_BOUNDARY phase={} operation={} operationId={} intentId={} http={} code={}",
                boundary,work.operation().kind(),java.util.HexFormat.of().formatHex(hash(work.operation().id().toString())),
                java.util.HexFormat.of().formatHex(hash(work.intent().id().toString())),httpStatus,code);
    }
    private void lockBooking(UUID intent) {var i=intents.byId(intent).orElseThrow();if(i.booking()!=null)bookingReads.read(i.booking(),null,true);}
    private boolean eligible(Intent i,Provider p,Operation op) {
        if(p.paymentId()==null || p.authorized()==null)return false;
        if(op.kind().equals("VOID"))return p.captured()==null && p.voided()==null && !"PAID".equals(p.state())
                && !operations.capturePending(i.id())
                && (i.booking()==null && i.status().equals("EXPIRED") || i.booking()!=null && java.util.Set.of("CANCELLED","EXPIRED","ABORTED").contains(bookingReads.read(i.booking(),null,false).status()));
        if(i.booking()==null || !bookingReads.read(i.booking(),null,false).status().equals("COMPLETED"))return false;
        if(op.kind().equals("CAPTURE"))return p.captured()==null && p.voided()==null && now().isBefore(i.created().plusSeconds(4*86400));
        return op.kind().equals("REFUND") && p.captured()!=null && p.refunded()==0 && op.actor()!=null && op.approval()!=null;
    }
    private void financialResult(Operation op,Intent i,Provider p,GoPayPaymentGateway.Payment result,UUID observation,Instant at) {
        Instant captured=p.captured(),voided=p.voided();long refunded=p.refunded();String disposition=p.disposition();String record=null;
        boolean capture=op.kind().equals("CAPTURE") || operations.unresolved(i.id(),"CAPTURE");
        boolean cancel=op.kind().equals("VOID") || operations.unresolved(i.id(),"VOID");
        boolean refund=op.kind().equals("REFUND") || operations.unresolved(i.id(),"REFUND");
        if(result.state()==GoPayPaymentGateway.State.PAID && capture && i.booking()!=null && bookingReads.read(i.booking(),null,false).status().equals("COMPLETED")) {captured=captured==null?at:captured;record="CAPTURED";disposition="OPEN";}
        else if(result.state()==GoPayPaymentGateway.State.CANCELED && cancel && captured==null) {voided=voided==null?at:voided;record="VOIDED";disposition="OPEN";}
        else if(result.state()==GoPayPaymentGateway.State.REFUNDED && refund && captured!=null) {refunded=p.cents();record="REFUNDED";disposition="OPEN";}
        else if(result.state()==GoPayPaymentGateway.State.PARTIALLY_REFUNDED || result.state()==GoPayPaymentGateway.State.PAID && captured==null)disposition="REVIEW";
        operations.verified(p,result,observation,at,p.authorized(),captured,voided,refunded,disposition);
        if(record!=null && i.booking()!=null && records.financial(i.booking(),record,i.owner(),op.id(),at)
                && (record.equals("CAPTURED") || record.equals("VOIDED")))
            push.customerRide(PushEventType.valueOf(record),i.booking(),i.owner(),at);
        boolean finished=op.kind().equals("STATUS") || record!=null;
        operations.finish(op,finished?"FINISHED":"UNKNOWN");
        if(record!=null)operations.resolved(i.id(),record.equals("CAPTURED")?"CAPTURE":record.equals("VOIDED")?"VOID":"REFUND","FINISHED");
        if(!finished || operations.unresolved(i.id(),"CAPTURE") || operations.unresolved(i.id(),"VOID") || operations.unresolved(i.id(),"REFUND"))operations.status(i.id(),at.plusSeconds(10));
    }
    private void bind(Work work) {
        UUID id=work.intent().id(),owner=work.intent().owner();
        try {
            transactions.executeWithoutResult(tx->{
                accounts.lockExistingAccount(owner);var i=intents.own(id,owner,true).orElseThrow();
                if(!i.status().equals("AUTHORIZED"))return;
                var p=operations.provider(id,true);
                if(!now().isBefore(i.expires()) || !accounts.isActiveCustomer(owner)) {expire(i);voidRequired(i,p.cents());return;}
                if(config.strictStagingSandbox() && !operations.stagingOperationApproved(id,"CAPTURE",p.cents())) {
                    expire(i);voidRequired(i,p.cents());return;
                }
                var booking=bookings.createAuthorizedCard(i.quote(),i.id());
                intents.change(i,"BOOKING_CREATED",i.authorized(),booking.bookingId(),null,null);
                intents.event(i,"BOOKING_CREATED",null,i.key(),now());
            });
        } catch(eu.taxido.backend.pricing.application.PricingException | eu.taxido.backend.customers.application.CustomerException invalidated) {
            logBoundary(work,"BOOKING_BIND",null,"BOOKING_BIND_REJECTED");
            transactions.executeWithoutResult(tx->{
                accounts.lockExistingAccount(owner);var i=intents.own(id,owner,true).orElseThrow();
                var p=operations.provider(id,true);if(i.status().equals("AUTHORIZED")) {expire(i);voidRequired(i,p.cents());}
            });
        } catch(RuntimeException failure) {
            logBoundary(work,"BOOKING_BIND",null,"BOOKING_BIND_ERROR");
            throw failure;
        }
    }
    private void expire(Intent i) {
        if(i.status().equals("PENDING_AUTHORIZATION") || i.status().equals("AUTHORIZED")) {
            intents.change(i,"EXPIRED",i.authorized(),null,null,null);intents.event(i,"EXPIRE",null,i.key(),now());
        }
    }
    private void voidRequired(Intent i,long cents) {
        operations.disposition(i.id(),"VOID_REQUIRED");operations.enqueue(i.id(),"VOID",cents,null,hash("VOID:"+i.id()),null);
    }
    private Instant now() {return clock.instant().truncatedTo(ChronoUnit.MICROS);}
    static byte[] hash(String value) {
        try {return java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
        catch(java.security.NoSuchAlgorithmException impossible) {throw new IllegalStateException(impossible);}
    }
}
