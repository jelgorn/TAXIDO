package eu.taxido.backend.payments.application;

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
    private final eu.taxido.backend.payments.repository.GoPayOperationRepository operations;private final eu.taxido.backend.payments.infrastructure.GoPayConfiguration config;
    private final NativeCheckoutAdmission admission;
    private final java.time.Clock clock;
    private final java.time.Duration voidAfter;
    public PaymentService(PaymentRepository repository,BookingPaymentAccess bookings,IdentityAccountAccess accounts,eu.taxido.backend.payments.repository.GoPayOperationRepository operations,eu.taxido.backend.payments.infrastructure.GoPayConfiguration config,NativeCheckoutAdmission admission,
            java.time.Clock clock,@org.springframework.beans.factory.annotation.Value("${taxido.payments.capture-hold.void-after:PT72H}") java.time.Duration voidAfter) {
        this.repository=repository;this.bookings=bookings;this.accounts=accounts;this.operations=operations;this.config=config;
        this.admission=admission;this.clock=clock;this.voidAfter=voidAfter;
        // Capture is possible for four days from the intent; a later release would only follow the provider expiry.
        if(voidAfter.compareTo(java.time.Duration.ofHours(1))<0 || voidAfter.compareTo(java.time.Duration.ofHours(95))>0)
            throw new IllegalArgumentException("Capture hold must be released within 1 to 95 hours.");
    }
    // Provider provisioning and the durable lifecycle must be verified before this can change.
    public boolean cardEnabled() {return config.checkoutEnabled();}
    public boolean sandboxCheckoutEnabled() {return cardEnabled() && "SANDBOX".equals(config.environment());}
    public boolean stagingSandboxEnabled() {return config.strictStagingSandbox() && config.enabled();}
    /** Trusted read during creation of an accounting snapshot for the already bound booking. */
    public UUID sandboxAuthorization(UUID booking) {
        return repository.find(booking,false).filter(p->"GOPAY".equals(p.mode()) && "SANDBOX".equals(p.environment())
                && "AUTHORIZED".equals(p.status())).orElseThrow(()->new IllegalStateException("Missing authorized Sandbox payment")).paymentId();
    }
    public boolean cardAdvertised() {return cardEnabled() && config.scenarioAJournal()==null && admission.available(accounts.requireAuthenticatedAccount());}
    public boolean dispatchAuthorized(UUID booking) {return repository.authorized(booking);}
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void bindAuthorized(UUID booking,AuthorizedIntentAccess.Authorization authorization) {
        if(!cardEnabled() && !stagingSandboxEnabled())throw cardUnavailable();
        var b=bookings.read(booking,null,false);
        repository.bind(b,authorization,b.createdAt());
    }
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void lifecycle(UUID booking,String status) {lifecycle(booking,status,java.util.List.of());}
    /** A completed ride. With hold reasons the authorization is kept for review instead of being captured. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void completed(UUID booking,java.util.List<String> holdReasons) {lifecycle(booking,"COMPLETED",holdReasons);}
    private void lifecycle(UUID booking,String status,java.util.List<String> holdReasons) {
        var b=bookings.read(booking,null,false);
        if(!b.status().equals(status))return;
        var bound=repository.boundIntent(booking);if(bound.isEmpty())return;
        var p=operations.provider(bound.get(),true);
        if(p.authorized()==null || p.captured()!=null || p.voided()!=null)return;
        String kind=status.equals("COMPLETED")?"CAPTURE":java.util.Set.of("CANCELLED","EXPIRED","ABORTED").contains(status)?"VOID":null;
        if(kind==null)return;
        if(kind.equals("VOID") && ("PAID".equals(p.state()) || operations.capturePending(p.intent()))) {
            operations.disposition(p.intent(),"REVIEW");
            return;
        }
        if(kind.equals("CAPTURE") && !holdReasons.isEmpty()) {
            var now=clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
            operations.hold(p.intent(),booking,String.join(",",holdReasons),now,now.plus(voidAfter));
            operations.disposition(p.intent(),"REVIEW");
            return;
        }
        operations.disposition(p.intent(),kind.equals("CAPTURE")?"CAPTURE_REQUIRED":"VOID_REQUIRED");
        operations.enqueue(p.intent(),kind,p.cents(),null,GoPayLifecycle.hash(kind+":"+p.intent()),null);
    }
    public record HoldDecision(UUID bookingId,String reasons,String decision) { }
    /** Explicit operator decision about a held ride payment. The first decision is final. */
    @Transactional
    public HoldDecision decideHold(UUID booking,String decision,String approval) {
        UUID actor=accounts.requireAdministrator();accounts.lockExistingAccount(actor);accounts.requireAdministrator();
        if(decision==null || !java.util.Set.of("CAPTURE","VOID").contains(decision) || approval==null || !approval.matches("[A-Za-z0-9_./:-]{8,150}"))
            throw new PaymentException(HttpStatus.BAD_REQUEST,"INVALID_HOLD_DECISION","CAPTURE or VOID and an explicit approval reference are required.");
        bookings.read(booking,null,true);
        var id=repository.boundIntent(booking).orElseThrow(PaymentService::noHold);
        var p=operations.provider(id,true);
        var hold=operations.captureHold(id,true).orElseThrow(PaymentService::noHold);
        if(hold.decision()!=null) {
            if(!hold.decision().equals(decision))
                throw new PaymentException(HttpStatus.CONFLICT,"HOLD_ALREADY_DECIDED","The held payment was already decided.");
            return new HoldDecision(booking,hold.reasons(),hold.decision());
        }
        if(p.captured()!=null || p.voided()!=null || !clock.instant().isBefore(hold.voidAfter()))
            throw new PaymentException(HttpStatus.CONFLICT,"HOLD_NOT_ACTIONABLE","The held payment can no longer be decided.");
        operations.decideHold(id,decision,clock.instant(),actor,approval);
        operations.disposition(id,decision.equals("CAPTURE")?"CAPTURE_REQUIRED":"VOID_REQUIRED");
        operations.enqueue(id,decision,p.cents(),null,GoPayLifecycle.hash(decision+":"+id),null);
        return new HoldDecision(booking,hold.reasons(),decision);
    }
    private static PaymentException noHold() {return new PaymentException(HttpStatus.NOT_FOUND,"HOLD_NOT_FOUND","No held payment exists for this ride.");}
    public record Refund(UUID operationId,UUID bookingId,String status,long amountCents,String currency) { }
    public record Backlog(java.util.List<eu.taxido.backend.payments.repository.GoPayOperationRepository.Backlog> operations,long expiringHolds) { }
    public Backlog backlog() {accounts.requireAdministrator();return new Backlog(operations.backlog(),operations.expiringHolds());}
    public eu.taxido.backend.payments.repository.GoPayOperationRepository.Evidence evidence(UUID intent) {
        accounts.requireAdministrator();return operations.evidence(intent).orElseThrow(()->new PaymentException(HttpStatus.NOT_FOUND,"INTENT_NOT_FOUND","Payment intent was not found."));
    }
    @Transactional
    public Refund refund(UUID booking,String key,String approval) {
        UUID actor=accounts.requireAdministrator();accounts.lockExistingAccount(actor);accounts.requireAdministrator();
        if(key==null || !key.matches("[A-Za-z0-9_-]{16,128}") || approval==null || !approval.matches("[A-Za-z0-9_./:-]{8,150}"))throw new PaymentException(HttpStatus.BAD_REQUEST,"INVALID_REFUND_REQUEST","An idempotency key and explicit business approval reference are required.");
        var b=bookings.read(booking,null,true);var id=repository.boundIntent(booking).orElseThrow(()->new PaymentException(HttpStatus.CONFLICT,"REFUND_NOT_ALLOWED","A verified captured card payment is required."));
        var p=operations.provider(id,true);byte[] hash=GoPayLifecycle.hash(key);var replay=operations.request(actor,hash);
        if(replay.isPresent()) {
            if(!replay.get().intent().equals(id) || !replay.get().kind().equals("REFUND") || !approval.equals(replay.get().approval()))throw new PaymentException(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT","Refund key is already used.");
            return new Refund(replay.get().id(),booking,replay.get().state(),replay.get().cents(),"EUR");
        }
        if(config.strictStagingSandbox() || !b.status().equals("COMPLETED") || p.captured()==null || p.refunded()!=0 || !"PAID".equals(p.state()))throw new PaymentException(HttpStatus.CONFLICT,"REFUND_NOT_ALLOWED","Only one explicitly approved full captured-fare refund is supported.");
        operations.disposition(id,"REFUND_REQUIRED");operations.enqueue(id,"REFUND",p.cents(),actor,hash,approval);
        var op=operations.request(actor,hash).orElseThrow();return new Refund(op.id(),booking,op.state(),op.cents(),"EUR");
    }
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public PaymentView own(UUID booking) {
        UUID owner=accounts.requireAuthenticatedAccount();accounts.requireActiveCustomer(owner);bookings.read(booking,owner,false);
        return repository.find(booking,false).map(payment->"GOPAY".equals(payment.mode())?payment.withReconciliation(reconciliation(booking)):payment)
                .orElseThrow();
    }
    /** Trusted Dispatch read after historical driver attribution. No provider operation or payment identifiers. */
    public HistoryReceipt historyReceipt(UUID booking) {
        return repository.find(booking,false).map(payment->new HistoryReceipt(payment.status(),payment.mode(),payment.environment(),
                        reconciliation(booking)))
                .orElseThrow();
    }
    private String reconciliation(UUID booking) {return repository.boundIntent(booking).map(operations::historyReconciliation).orElse(null);}
    /** Trusted SQL projection for dispatch to intersect with its own reservation attribution. */
    public static String recoveryBookingRelation() {
        return eu.taxido.backend.payments.repository.PaymentIntentRepository.recoveryBookingRelation();
    }
    public record HistoryReceipt(String status,String mode,String environment,String reconciliation) { }
    static PaymentException cardUnavailable() {return new PaymentException(HttpStatus.SERVICE_UNAVAILABLE,"GOPAY_CHECKOUT_DISABLED","Card checkout awaits confirmed GoPay v3 capabilities and verified durable payment lifecycle.");}
}
