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
    private final eu.taxido.backend.payments.repository.PaymentHoldRepository holds;
    public PaymentService(PaymentRepository repository,BookingPaymentAccess bookings,IdentityAccountAccess accounts,eu.taxido.backend.payments.repository.GoPayOperationRepository operations,eu.taxido.backend.payments.infrastructure.GoPayConfiguration config,NativeCheckoutAdmission admission,eu.taxido.backend.payments.repository.PaymentHoldRepository holds) {
        this.holds=holds;
        this.repository=repository;this.bookings=bookings;this.accounts=accounts;this.operations=operations;this.config=config;
        this.admission=admission;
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
    public void lifecycle(UUID booking,String status) {
        var b=bookings.read(booking,null,false);
        if(!b.status().equals(status))return;
        var bound=repository.boundIntent(booking);if(bound.isEmpty())return;
        var p=operations.provider(bound.get(),true);
        if(p.authorized()==null || p.captured()!=null || p.voided()!=null)return;
        var lost=operations.lostObservation(p.intent());
        if(lost.isPresent()) {
            // Nothing is left to capture or release. An unfinished ride closes as released; a completed one stays an incident.
            if(java.util.Set.of("CANCELLED","EXPIRED","ABORTED").contains(status)) releaseLost(booking,b.owner(),p.intent(),lost.get());
            return;
        }
        String kind=status.equals("COMPLETED")?"CAPTURE":java.util.Set.of("CANCELLED","EXPIRED","ABORTED").contains(status)?"VOID":null;
        if(kind==null)return;
        if(kind.equals("VOID") && ("PAID".equals(p.state()) || operations.capturePending(p.intent()))) {
            operations.disposition(p.intent(),"REVIEW");
            return;
        }
        operations.disposition(p.intent(),kind.equals("CAPTURE")?"CAPTURE_REQUIRED":"VOID_REQUIRED");
        operations.enqueue(p.intent(),kind,p.cents(),null,GoPayLifecycle.hash(kind+":"+p.intent()),null);
    }
    private void releaseLost(UUID booking,UUID owner,UUID intent,UUID observation) {
        var at=java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        operations.releaseLost(intent,at);
        repository.financial(repository.find(booking,true).orElseThrow(),"VOIDED",owner,observation,at);
    }
    /** The authorization behind this ride no longer exists. */
    public boolean reservationLost(UUID booking) {
        return repository.boundIntent(booking).flatMap(operations::lostObservation).isPresent();
    }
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
        return repository.find(booking,false).map(payment->"GOPAY".equals(payment.mode())?payment.with(reconciliation(booking),review(booking),reservationLost(booking)):payment)
                .orElseThrow();
    }
    /** Trusted Dispatch read after historical driver attribution. No provider operation or payment identifiers. */
    public HistoryReceipt historyReceipt(UUID booking) {
        return repository.find(booking,false).map(payment->new HistoryReceipt(payment.status(),payment.mode(),payment.environment(),
                        reconciliation(booking),review(booking)))
                .orElseThrow();
    }
    /** A completed ride whose charge support decides: PENDING, then CHARGED or RELEASED. Null when never held. */
    private String review(UUID booking) {
        return holds.find(booking).map(h->h.decision()==null?"PENDING":"CAPTURE".equals(h.decision())?"CHARGED":"RELEASED").orElse(null);
    }
    private String reconciliation(UUID booking) {return repository.boundIntent(booking).map(operations::historyReconciliation).orElse(null);}
    /** Trusted SQL projection for dispatch to intersect with its own reservation attribution. */
    public static String recoveryBookingRelation() {
        return eu.taxido.backend.payments.repository.PaymentIntentRepository.recoveryBookingRelation();
    }
    public record HistoryReceipt(String status,String mode,String environment,String reconciliation,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String review) { }
    static PaymentException cardUnavailable() {return new PaymentException(HttpStatus.SERVICE_UNAVAILABLE,"GOPAY_CHECKOUT_DISABLED","Card checkout awaits confirmed GoPay v3 capabilities and verified durable payment lifecycle.");}
}
