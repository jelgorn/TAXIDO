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
import eu.taxido.backend.payments.repository.GoPayOperationRepository.ReviewRequest;
import eu.taxido.backend.payments.repository.PaymentIntentRepository;
import eu.taxido.backend.payments.repository.PaymentIntentRepository.Intent;
import eu.taxido.backend.payments.repository.PaymentRepository;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Durable consent and provider evidence, without impersonating a customer's live browser session. */
@Service
public class GoPayLifecycle {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(GoPayLifecycle.class);
    private final PaymentIntentRepository intents;private final GoPayOperationRepository operations;
    private final IdentityAccountAccess accounts;private final GoPayPaymentGateway gateway;private final GoPayConfiguration config;
    private final PaymentHolds holds;private final BookingService bookings;private final eu.taxido.backend.bookings.application.BookingPaymentAccess bookingReads;private final PaymentRepository records;private final TransactionTemplate transactions;private final Clock clock;
    private volatile boolean stopping;
    private final org.springframework.beans.factory.ObjectProvider<UnfundedRides> unfundedRides;
    public GoPayLifecycle(PaymentIntentRepository intents,GoPayOperationRepository operations,IdentityAccountAccess accounts,
            GoPayPaymentGateway gateway,GoPayConfiguration config,BookingService bookings,eu.taxido.backend.bookings.application.BookingPaymentAccess bookingReads,PaymentRepository records,TransactionTemplate transactions,Clock clock,PaymentHolds holds,org.springframework.beans.factory.ObjectProvider<UnfundedRides> unfundedRides) {
        this.holds=holds;this.unfundedRides=unfundedRides;
        this.intents=intents;this.operations=operations;this.accounts=accounts;this.gateway=gateway;this.config=config;this.bookings=bookings;this.bookingReads=bookingReads;this.records=records;this.transactions=transactions;this.clock=clock;
    }
    private record Work(Intent intent,Provider provider,Operation operation,String email,ReviewRequest review) {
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
                var p=operations.provider(i.id(),true);
                var op=operations.operation(candidate.operation(),true).orElse(null);
                if(op==null)return;
                if(operations.expireLease(candidate.operation())) {
                    if(op.kind().equals("STATUS")) {
                        var review=operations.queuedReview(i.id()).orElse(null);
                        operations.finishReview(review,null);
                        String reason=reviewReason(op,review);
                        if(reason!=null)statusReview(op,i,reason);
                        else operations.status(i.id(),statusBackoff(op));
                    } else if(p.paymentId()!=null)operations.status(i.id(),0);
                    else {
                        operations.review(op,"MISSING_PROVIDER_ID",false);
                        operations.disposition(i.id(),"REVIEW");
                    }
                }
            });
        }
        if(pollingStopped())return 0;
        for(UUID id:intents.bindingCandidates()) {
            if(pollingStopped())return 0;
            transactions.executeWithoutResult(tx->{var i=intents.byId(id).orElseThrow();accounts.lockExistingAccount(i.owner());lockBooking(id);intents.own(id,i.owner(),true);operations.provider(id,true);operations.status(id,0);});
        }
        for(var candidate:operations.lateStatuses(config.environment(),config.merchantGoId(),16)) {
            if(pollingStopped())return 0;
            transactions.executeWithoutResult(tx->{lockIntent(candidate);operations.lateStatus(candidate.intent());});
        }
        for(var candidate:operations.undeliveredCheckouts(now(),16)) {
            if(pollingStopped())return 0;
            transactions.executeWithoutResult(tx->{
                var i=lockIntent(candidate);
                // The CREATE stays in REVIEW; only the customer stops waiting for a checkout that can no longer be opened.
                if(!i.status().equals("UNKNOWN") || operations.provider(i.id(),false).paymentId()!=null
                        || operations.queuedReview(i.id()).isPresent())return;
                intents.change(i,"EXPIRED",null,null,null,null);intents.event(i,"EXPIRE",null,i.key(),now());
            });
        }
        // A held ride never keeps the customer's reservation past its review window.
        for(UUID booking:holds.expired(16)) {
            if(pollingStopped())return 0;
            transactions.executeWithoutResult(tx->{
                var i=intents.byId(records.boundIntent(booking).orElseThrow()).orElseThrow();
                accounts.lockExistingAccount(i.owner());bookingReads.read(booking,null,true);
                if(holds.find(booking).orElseThrow().decision()==null)holds.decide(booking,false,null,null);
            });
        }
        if(pollingStopped())return 0;
        int count=0;RuntimeException failed=null;
        // Ending a ride takes Driver locks, so it runs in Dispatch's own transaction, never inside a payment one.
        for(UUID booking:operations.unfundedBookings(16)) {
            if(pollingStopped())return 0;
            try {unfundedRides.getObject().end(booking);}
            catch(RuntimeException failure) {failed=failure;}
        }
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
                var ready=selected.get();
                var review=ready.kind().equals("STATUS")?operations.queuedReview(i.id()).orElse(null):null;
                if(ready.kind().equals("STATUS") && ready.reviewReason()==null && review==null) {
                    String reason=budgetExhaustion(ready);
                    if(reason!=null) {statusReview(ready,i,reason);return null;}
                }
                var op=operations.claim(ready);
                if(config.strictStagingSandbox() && !op.kind().equals("STATUS")
                        && !operations.stagingOperationApproved(i.id(),op.kind(),op.cents())) {
                    operations.review(op,"STAGING_NOT_APPROVED",true);operations.disposition(i.id(),"REVIEW");return null;
                }
                // Verified evidence, such as a refund made in the GoPay portal, can overtake the queued mutation.
                if(confirmed(p,op.kind())) {operations.finish(op,"FINISHED");return null;}
                if(java.util.Set.of("CAPTURE","VOID").contains(op.kind()) && operations.lostObservation(i.id()).isPresent()) {
                    operations.failNotSent(op,null);return null;
                }
                if(!java.util.Set.of("CREATE","STATUS").contains(op.kind()) && !eligible(i,p,op)) {
                    operations.review(op,"INELIGIBLE",true);return null;
                }

                if(op.kind().equals("CREATE")) {
                    boolean first=i.status().equals("PENDING_AUTHORIZATION");
                    boolean retry=i.status().equals("UNKNOWN") && "NOT_SENT".equals(ready.sendCertainty());
                    if((!first && !retry) || !now().isBefore(i.expires()) || !accounts.isActiveCustomer(i.owner())) {
                        operations.failNotSent(op,null);
                        if(retry) {
                            intents.change(i,"EXPIRED",null,null,null,null);intents.event(i,"EXPIRE",null,i.key(),now());
                        } else expire(i);
                        return null;
                    }
                    if(first) {
                        intents.change(i,"UNKNOWN",null,null,null,null);
                        intents.event(i,"AUTHORIZE_STARTED",null,i.key(),now());
                    }
                }
                return new Work(i,p,op,op.kind().equals("CREATE")?accounts.paymentEmail(i.owner()):null,review);
            });
            if(work==null)continue;
            count++;
            // One payment that cannot be finished must not hold back the others.
            try {execute(work);}
            catch(RuntimeException failure) {if(failed==null)failed=failure;}
        }
        if(failed!=null)throw failed;
        return count;
    }
    private Intent lockIntent(GoPayOperationRepository.Candidate candidate) {
        accounts.lockExistingAccount(candidate.owner());lockBooking(candidate.intent());
        var i=intents.own(candidate.intent(),candidate.owner(),true).orElseThrow();
        operations.provider(i.id(),true);
        return i;
    }
    public record RecoveryReview(UUID requestId,UUID operationId,String outcome,UUID observationId) { }
    @Transactional
    public RecoveryReview review(UUID operation,String key,String reason,String evidence,Long paymentId) {
        UUID actor=accounts.requireAdministrator();
        if(key==null || !key.matches("[A-Za-z0-9_-]{16,128}") || reason==null
                || !java.util.Set.of("LOST_CREATE_RESPONSE","STATUS_RECOVERY_EXHAUSTED","PROVIDER_SUPPORT_UPDATE").contains(reason)
                || evidence==null || !evidence.matches("[A-Za-z0-9_./:-]{8,150}") || paymentId==null || paymentId<=0)
            throw new PaymentException(HttpStatus.BAD_REQUEST,"INVALID_RECOVERY_REVIEW","A reason, evidence reference and GoPay payment ID are required.");
        var target=operations.reviewTarget(operation).orElseThrow(()->new PaymentException(HttpStatus.NOT_FOUND,"OPERATION_NOT_FOUND","GoPay operation was not found."));
        java.util.stream.Stream.of(actor,target.owner()).distinct().sorted().forEach(accounts::lockExistingAccount);
        accounts.requireAdministrator();
        byte[] hash=hash(key);
        var replay=operations.reviewRequest(actor,hash);
        if(replay.isPresent()) {
            var previous=replay.get();
            if(!previous.operation().equals(operation) || !previous.reason().equals(reason)
                    || !previous.evidenceReference().equals(evidence) || previous.paymentId()!=paymentId)
                throw new PaymentException(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT","Recovery review key is already used.");
            return new RecoveryReview(previous.id(),previous.operation(),previous.outcome(),previous.observation());
        }
        if(!config.enabled())throw PaymentService.cardUnavailable();
        var current=intents.byId(target.intent()).orElseThrow();
        if(current.booking()!=null)bookingReads.read(current.booking(),null,true);
        intents.own(current.id(),current.owner(),true).orElseThrow();
        var p=operations.provider(current.id(),true);
        var op=operations.operation(operation,true).orElseThrow(GoPayLifecycle::reviewConflict);
        if(!op.state().equals("REVIEW") || !p.environment().equals(config.environment()) || p.merchant()!=config.merchantGoId()
                || (p.paymentId()==null
                    ? !op.kind().equals("CREATE") || !"MISSING_PROVIDER_ID".equals(op.reviewReason())
                    : !p.paymentId().equals(paymentId.toString()))
                || paymentIdBoundElsewhere(p,paymentId)
                || operations.activeStatus(current.id()) || operations.queuedReview(current.id()).isPresent())
            throw reviewConflict();
        if(operations.reviewRateLimited(current.id(),actor))
            throw new PaymentException(HttpStatus.TOO_MANY_REQUESTS,"RECOVERY_REVIEW_RATE_LIMITED","Too many GoPay recovery reviews.");
        operations.requestReview(op,actor,hash,reason,evidence,paymentId);
        operations.lateStatus(current.id());
        var queued=operations.reviewRequest(actor,hash).orElseThrow();
        return new RecoveryReview(queued.id(),operation,queued.outcome(),null);
    }
    private static PaymentException reviewConflict() {
        return new PaymentException(HttpStatus.CONFLICT,"RECOVERY_REVIEW_CONFLICT","Operation is not available for this GoPay recovery review.");
    }
    private boolean paymentIdBoundElsewhere(Provider provider,long paymentId) {
        return operations.notificationTarget(provider.environment(),provider.merchant(),paymentId)
                .filter(binding->!binding.intent().equals(provider.intent())).isPresent();
    }

    private void execute(Work work) {
        GoPayPaymentGateway.Payment result;
        var op=work.operation();
        boolean mutationInvoked=false,mutationReturned=false;
        try {
            if(op.kind().equals("CREATE")) {
                mutationInvoked=true;
                result=gateway.create(work.provider().order(),work.provider().cents(),work.email());
            }
            else {
                String paymentId=work.review()==null?work.provider().paymentId():Long.toString(work.review().paymentId());
                result=gateway.status(paymentId,work.provider().order(),work.provider().cents());
                mutationInvoked=(op.kind().equals("CAPTURE") || op.kind().equals("VOID")) && result.state()==GoPayPaymentGateway.State.AUTHORIZED
                        || op.kind().equals("REFUND") && result.state()==GoPayPaymentGateway.State.PAID;
                if(mutationInvoked) {
                    switch(op.kind()) {
                        case "CAPTURE" -> gateway.capture(result.id());
                        case "VOID" -> gateway.voidAuthorization(result.id());
                        case "REFUND" -> gateway.refund(result.id(),op.cents());
                        default -> throw new IllegalStateException("Unexpected GoPay mutation");
                    }
                    mutationReturned=true;
                    result=gateway.status(paymentId,work.provider().order(),work.provider().cents());
                }
            }
        } catch(RuntimeException unavailable) {
            // An interrupted exchange leaves the durable lease for the existing restart recovery.
            if(Thread.currentThread().isInterrupted())return;
            if(unavailable instanceof GoPayPaymentGateway.BoundaryFailure failure)
                logBoundary(work,failure.boundary().name(),failure.providerHttpStatus(),failure.code());
            boolean invalidPreflight=unavailable instanceof GoPayPaymentGateway.PreflightValidation;
            boolean notSent=!mutationInvoked || !mutationReturned
                    && (invalidPreflight
                    || unavailable instanceof GoPayPaymentGateway.BoundaryFailure failure
                        && failure.sendCertainty()==GoPayPaymentGateway.SendCertainty.NOT_SENT);
            transactions.executeWithoutResult(tx->{
                accounts.lockExistingAccount(work.intent().owner());lockBooking(work.intent().id());
                var i=intents.own(work.intent().id(),work.intent().owner(),true).orElseThrow();
                var p=operations.provider(i.id(),true);
                if(!operations.ownsLease(op))return;
                var receipt=lockReceipt(i);
                restoreCapture(i,p,receipt,now());
                if(op.kind().equals("STATUS")) {
                    operations.finishReview(work.review(),null);
                    if(work.review()!=null || op.reviewReason()!=null || needsRecovery(i))continueStatus(work,i,"EVIDENCE_UNVERIFIED");
                    else operations.finishStatus(op,false);
                } else if(confirmed(p,op.kind())) {
                    operations.finish(op,"FINISHED");
                } else if(notSent && !invalidPreflight
                        && op.attempts()<(op.kind().equals("CREATE")?3:GoPayOperationRepository.UNSENT_ATTEMPTS))operations.retryNotSent(op);
                else if(notSent && op.kind().equals("CREATE") && p.paymentId()==null && i.status().equals("UNKNOWN")) {
                    operations.failNotSent(op,invalidPreflight?"PREFLIGHT_VALIDATION":"NOT_SENT_EXHAUSTED");
                    intents.change(i,"REJECTED",null,null,null,null);
                    intents.event(i,"AUTHORIZE_RESULT","REJECTED",i.key(),now());
                } else if(notSent || op.kind().equals("CREATE")) {
                    operations.review(op,notSent?(invalidPreflight?"PREFLIGHT_VALIDATION":"NOT_SENT_EXHAUSTED"):"MISSING_PROVIDER_ID",notSent);
                    operations.disposition(i.id(),"REVIEW");
                }
                else {
                    operations.finish(op,"UNKNOWN");
                    if(receipt!=null && p.captured()==null && p.voided()==null)
                        records.financial(receipt,"RECONCILIATION_REQUIRED",i.owner(),op.id(),now());
                    operations.status(i.id(),10);
                }
            });
            return;
        }
        final var response=result;
        boolean bindAuthorized=Boolean.TRUE.equals(transactions.execute(tx->{
            accounts.lockExistingAccount(work.intent().owner());lockBooking(work.intent().id());
            var i=intents.own(work.intent().id(),work.intent().owner(),true).orElseThrow();
            var p=operations.provider(i.id(),true);
            if(!operations.ownsLease(op))return false;
            var receipt=lockReceipt(i);
            if(work.review()!=null && paymentIdBoundElsewhere(p,work.review().paymentId())) {
                operations.finishReview(work.review(),null);
                continueStatus(work,i,"EVIDENCE_UNVERIFIED");
                return false;
            }
            Instant at=now();UUID observation=operations.observe(op,p,response,at);
            operations.finishReview(work.review(),observation);
            if(op.kind().equals("CREATE")) {
                operations.verified(p,response,observation,at,null,null,null,0,
                        response.state()==GoPayPaymentGateway.State.PAID?"REVIEW":"OPEN");
                operations.finish(op,"FINISHED");
                operations.status(i.id(),0);
                return false;
            }
            if(op.kind().equals("STATUS"))operations.resolved(i.id(),"CREATE","FINISHED");
            if(olderOrConflicting(p,response.state())) {
                if(p.captured()!=null && response.state()==GoPayPaymentGateway.State.CANCELED
                        || p.voided()!=null && java.util.Set.of(GoPayPaymentGateway.State.PAID,GoPayPaymentGateway.State.REFUNDED,
                            GoPayPaymentGateway.State.PARTIALLY_REFUNDED).contains(response.state()))
                    operations.disposition(i.id(),"REVIEW");
                restoreCapture(i,p,receipt,at);
                finishFinancialWork(work,i,p,null);
                return false;
            }
            if(!op.kind().equals("STATUS") || i.booking()!=null || p.authorized()!=null && closedWithoutBooking(i)) {
                financialResult(work,i,p,receipt,response,observation,at);return false;
            }
            if(i.status().equals("AUTHORIZED") && response.state()!=GoPayPaymentGateway.State.AUTHORIZED) {
                if(response.state()==GoPayPaymentGateway.State.CREATED || response.state()==GoPayPaymentGateway.State.PAYMENT_METHOD_CHOSEN) {
                    operations.verified(p,response,observation,at,p.authorized(),p.captured(),p.voided(),p.refunded(),p.disposition());
                    continueStatus(work,i,"STATUS_INCONCLUSIVE");return false;
                }
                operations.verified(p,response,observation,at,p.authorized(),p.captured(),p.voided(),p.refunded(),response.state()==GoPayPaymentGateway.State.PAID?"REVIEW":"VOID_REQUIRED");
                expire(i);if(response.state()!=GoPayPaymentGateway.State.PAID)voidRequired(i,p.cents());operations.finishStatus(op,false);return false;
            }
            Instant authorized=p.authorized();String disposition=p.disposition();
            if(response.state()==GoPayPaymentGateway.State.AUTHORIZED && authorized==null)authorized=at;
            if(java.util.Set.of(GoPayPaymentGateway.State.PAID,GoPayPaymentGateway.State.REFUNDED,
                    GoPayPaymentGateway.State.PARTIALLY_REFUNDED).contains(response.state()))disposition="REVIEW";
            else if(disposition.equals("REVIEW") && java.util.Set.of(GoPayPaymentGateway.State.AUTHORIZED,
                    GoPayPaymentGateway.State.CANCELED,GoPayPaymentGateway.State.TIMEOUTED).contains(response.state()))disposition="OPEN";
            operations.verified(p,response,observation,at,authorized,null,null,0,disposition);
            // Late evidence for a checkout that was already closed: the hold cannot become a ride any more.
            if(authorized!=null && closedWithoutBooking(i))voidRequired(i,p.cents());
            if(i.status().equals("UNKNOWN")) {
                String status=response.state()==GoPayPaymentGateway.State.AUTHORIZED?(at.isBefore(i.expires()) && accounts.isActiveCustomer(i.owner())?"AUTHORIZED":"EXPIRED"):
                        response.state()==GoPayPaymentGateway.State.CANCELED || response.state()==GoPayPaymentGateway.State.TIMEOUTED?"REJECTED":"UNKNOWN";
                intents.change(i,status,authorized,null,null,null);
                intents.event(i,"RECONCILE_RESULT",authorized!=null?"SUCCESS":status.equals("REJECTED")?"REJECTED":"UNKNOWN",hash(op.lease().toString()),at);
                if(status.equals("EXPIRED") && authorized!=null)voidRequired(i,p.cents());
            }
            var current=intents.own(i.id(),i.owner(),false).orElseThrow();
            if(current.status().equals("UNKNOWN"))continueStatus(work,i,"STATUS_INCONCLUSIVE");
            else operations.finishStatus(op,current.status().equals("AUTHORIZED"));
            return current.status().equals("AUTHORIZED") && response.state()==GoPayPaymentGateway.State.AUTHORIZED;
        }));
        if(bindAuthorized)bind(work);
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
                && (closedWithoutBooking(i) || i.booking()!=null && java.util.Set.of("CANCELLED","EXPIRED","ABORTED").contains(bookingReads.read(i.booking(),null,false).status())
                    || i.booking()!=null && holds.find(i.booking()).filter(h->"RELEASE".equals(h.decision())).isPresent());
        if(i.booking()==null || !bookingReads.read(i.booking(),null,false).status().equals("COMPLETED"))return false;
        if(op.kind().equals("CAPTURE"))return holds.find(i.booking()).filter(h->!"CAPTURE".equals(h.decision())).isEmpty() && p.captured()==null && p.voided()==null && now().isBefore(i.created().plusSeconds(4*86400));
        return op.kind().equals("REFUND") && p.captured()!=null && p.refunded()==0 && op.actor()!=null && op.approval()!=null;
    }
    private static boolean closedWithoutBooking(Intent i) {
        return i.booking()==null && java.util.Set.of("EXPIRED","REJECTED").contains(i.status());
    }
    private PaymentView lockReceipt(Intent i) {
        return i.booking()==null?null:records.find(i.booking(),true).orElseThrow();
    }
    private void restoreCapture(Intent i,Provider p,PaymentView receipt,Instant at) {
        if(receipt!=null && receipt.status().equals("RECONCILIATION_REQUIRED") && receipt.settledAt()!=null
                && p.captured()!=null && p.refunded()==0)
            records.restoreCapture(receipt,i.owner(),at);
    }
    private static boolean confirmed(Provider p,String kind) {
        return switch(kind) {
            case "CAPTURE" -> p.captured()!=null;
            case "VOID" -> p.voided()!=null;
            case "REFUND" -> p.refunded()>0;
            default -> false;
        };
    }
    private static boolean olderOrConflicting(Provider p,GoPayPaymentGateway.State state) {
        if(p.refunded()>0)return state!=GoPayPaymentGateway.State.REFUNDED;
        if(p.voided()!=null)return state!=GoPayPaymentGateway.State.CANCELED;
        return p.captured()!=null && state!=GoPayPaymentGateway.State.PAID
                && state!=GoPayPaymentGateway.State.REFUNDED && state!=GoPayPaymentGateway.State.PARTIALLY_REFUNDED;
    }
    private void financialResult(Work work,Intent i,Provider p,PaymentView receipt,GoPayPaymentGateway.Payment result,UUID observation,Instant at) {
        var op=work.operation();
        Instant captured=p.captured(),voided=p.voided();long refunded=p.refunded();String disposition=p.disposition();String record=null;
        String kind=switch(result.state()) {
            case PAID -> "CAPTURE";
            case CANCELED -> "VOID";
            case REFUNDED -> "REFUND";
            default -> null;
        };
        UUID mutation=kind==null?null:kind.equals(op.kind())?op.id():operations.unresolvedOperation(i.id(),kind).orElse(null);
        // A hold GoPay cancelled or expired without our release request: final, and nothing was charged.
        if((result.state()==GoPayPaymentGateway.State.CANCELED && mutation==null || result.state()==GoPayPaymentGateway.State.TIMEOUTED)
                && receipt!=null && p.authorized()!=null && captured==null && voided==null) {
            lost(work,i,p,receipt,result,observation,at);return;
        }
        if(mutation!=null && !confirmed(p,kind)) {
            if(kind.equals("CAPTURE") && receipt!=null && bookingReads.read(i.booking(),null,false).status().equals("COMPLETED")) {
                captured=at;record="CAPTURED";
            } else if(kind.equals("VOID") && captured==null) {
                voided=at;record="VOIDED";
            } else if(kind.equals("REFUND") && captured!=null) {
                refunded=p.cents();record="REFUNDED";
            }
        }
        // Refunded outside TAXIDO: the observation itself is the evidence, no refund is requested here.
        if(mutation==null && result.state()==GoPayPaymentGateway.State.REFUNDED && captured!=null && refunded==0) {
            refunded=p.cents();record="REFUNDED";mutation=observation;
        }
        if(record!=null)disposition="OPEN";
        else if(!(kind!=null && confirmed(p,kind)) && (captured==null || result.state()==GoPayPaymentGateway.State.PARTIALLY_REFUNDED)
                && !java.util.Set.of(GoPayPaymentGateway.State.CREATED,GoPayPaymentGateway.State.PAYMENT_METHOD_CHOSEN,
                    GoPayPaymentGateway.State.AUTHORIZED).contains(result.state()))disposition="REVIEW";
        operations.verified(p,result,observation,at,p.authorized(),captured,voided,refunded,disposition);
        if(record!=null && receipt!=null) {
            if(!records.financial(receipt,record,i.owner(),mutation,at))
                throw new IllegalStateException("Verified GoPay effect cannot advance receipt");
        } else restoreCapture(i,p,receipt,at);
        finishFinancialWork(work,i,p,record!=null || kind!=null && confirmed(p,kind)?kind:null);
    }
    private void lost(Work work,Intent i,Provider p,PaymentView receipt,GoPayPaymentGateway.Payment result,UUID observation,Instant at) {
        var op=work.operation();
        String ride=bookingReads.read(i.booking(),null,false).status();
        operations.verified(p,result,observation,at,p.authorized(),null,null,0,"REVIEW");
        operations.lose(i.id(),observation,ride,at);
        LOG.warn("GOPAY_RESERVATION_LOST booking={} ride={} providerState={}",i.booking(),ride,result.state());
        if(java.util.Set.of("CANCELLED","EXPIRED","ABORTED").contains(ride)) {
            operations.releaseLost(i.id(),at);
            records.financial(receipt,"VOIDED",i.owner(),observation,at);
        } else if(java.util.Set.of("IN_PROGRESS","COMPLETED").contains(ride)) {
            records.financial(receipt,"RECONCILIATION_REQUIRED",i.owner(),observation,at);
        }
        // Earlier uncertain mutations are answered: a cancelled or expired authorization was never captured.
        operations.resolved(i.id(),"CAPTURE","FINISHED");
        operations.resolved(i.id(),"VOID","FINISHED");
        if(op.kind().equals("STATUS"))operations.finishStatus(op,false);
        else operations.finish(op,"FAILED");
    }
    private void finishFinancialWork(Work work,Intent i,Provider p,String confirmedKind) {
        var op=work.operation();
        boolean status=op.kind().equals("STATUS");
        boolean matched=op.kind().equals(confirmedKind) || confirmed(p,op.kind());
        if(!status)operations.finish(op,matched?"FINISHED":"UNKNOWN");
        if(confirmedKind!=null)operations.resolved(i.id(),confirmedKind,"FINISHED");
        if(status) {
            if(financialRecoveryPending(i.id()))continueStatus(work,i,"STATUS_INCONCLUSIVE");
            else operations.finishStatus(op,false);
        } else if(!matched || financialRecoveryPending(i.id()))operations.status(i.id(),10);
    }
    private boolean financialRecoveryPending(UUID intent) {
        return operations.unresolved(intent,"CAPTURE") || operations.unresolved(intent,"VOID") || operations.unresolved(intent,"REFUND");
    }
    private boolean needsRecovery(Intent i) {
        return (i.status().equals("UNKNOWN") || i.status().equals("AUTHORIZED")) || financialRecoveryPending(i.id());
    }
    private String budgetExhaustion(Operation op) {
        if(operations.statusDeadlineReached(op))return "STATUS_DEADLINE";
        return op.recoveryAttempts()>=GoPayOperationRepository.STATUS_ATTEMPTS?"STATUS_ATTEMPTS":null;
    }
    private String reviewReason(Operation op,ReviewRequest review) {
        if(op.reviewReason()!=null)return op.reviewReason();
        return review!=null?"EVIDENCE_UNVERIFIED":budgetExhaustion(op);
    }
    private long statusBackoff(Operation op) {
        return Math.min(30,3L << Math.min(4,Math.max(0,op.recoveryAttempts()-1)));
    }
    private void continueStatus(Work work,Intent i,String evidenceOutcome) {
        var op=work.operation();
        String reason=work.review()!=null && op.reviewReason()==null?evidenceOutcome:reviewReason(op,work.review());
        if(reason==null)operations.retryStatus(op,statusBackoff(op));
        else statusReview(op,i,reason);
    }
    private void statusReview(Operation op,Intent i,String reason) {
        operations.review(op,reason,false);
        if(!needsRecovery(i))return;
        operations.reviewUncertainMutations(op.intent(),reason);
        operations.disposition(op.intent(),"REVIEW");
    }
    private void bind(Work work) {
        UUID id=work.intent().id(),owner=work.intent().owner();
        try {
            transactions.executeWithoutResult(tx->{
                accounts.lockExistingAccount(owner);var i=intents.own(id,owner,true).orElseThrow();
                if(!i.status().equals("AUTHORIZED"))return;
                var p=operations.provider(id,true);
                if(!now().isBefore(i.expires()) || !accounts.isActiveCustomer(owner)) {expire(i);voidRequired(i,p.cents());operations.bindingComplete(id);return;}
                if(config.strictStagingSandbox() && !operations.stagingOperationApproved(id,"CAPTURE",p.cents())) {
                    expire(i);voidRequired(i,p.cents());operations.bindingComplete(id);return;
                }
                var booking=bookings.createAuthorizedCard(i.quote(),i.id());
                intents.change(i,"BOOKING_CREATED",i.authorized(),booking.bookingId(),null,null);
                intents.event(i,"BOOKING_CREATED",null,i.key(),now());
                operations.bindingComplete(id);
            });
        } catch(eu.taxido.backend.pricing.application.PricingException | eu.taxido.backend.customers.application.CustomerException invalidated) {
            logBoundary(work,"BOOKING_BIND",null,"BOOKING_BIND_REJECTED");
            transactions.executeWithoutResult(tx->{
                accounts.lockExistingAccount(owner);var i=intents.own(id,owner,true).orElseThrow();
                var p=operations.provider(id,true);if(i.status().equals("AUTHORIZED")) {expire(i);voidRequired(i,p.cents());operations.bindingComplete(id);}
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
