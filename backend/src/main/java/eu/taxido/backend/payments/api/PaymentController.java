package eu.taxido.backend.payments.api;

import java.util.UUID;
import eu.taxido.backend.payments.application.GoPayLifecycle;
import eu.taxido.backend.payments.application.PaymentService;
import eu.taxido.backend.payments.application.PaymentView;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;

@RestController
public class PaymentController {
    private final PaymentService payments;
    private final GoPayLifecycle goPay;
    public PaymentController(PaymentService payments,GoPayLifecycle goPay) {this.payments=payments;this.goPay=goPay;}
    @GetMapping("/api/v1/payments/methods")
    ResponseEntity<Methods> methods() {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Methods(payments.cardAdvertised(),"GOPAY"));}
    @GetMapping("/api/v1/bookings/{id}/payment")
    ResponseEntity<PaymentView> read(@PathVariable UUID id) {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(payments.own(id));}
    @PostMapping(value="/api/v1/admin/bookings/{id}/refund",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<PaymentService.Refund> refund(@PathVariable UUID id,@RequestHeader(value="Idempotency-Key",required=false) java.util.List<String> keys,@RequestBody RefundRequest body) {
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(payments.refund(id,PaymentIntentController.key(keys),body.approvalReference()));
    }
    public record RefundRequest(String approvalReference) { }
    @PostMapping(value="/api/v1/admin/bookings/{id}/payment-hold",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<PaymentService.HoldDecision> decideHold(@PathVariable UUID id,@RequestBody HoldRequest body) {
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(payments.decideHold(id,body.decision(),body.approvalReference()));
    }
    public record HoldRequest(String decision,String approvalReference) { }
    @GetMapping("/api/v1/admin/payments/gopay/backlog")
    ResponseEntity<PaymentService.Backlog> backlog() {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(payments.backlog());}
    @GetMapping("/api/v1/admin/payments/gopay/intents/{id}")
    ResponseEntity<eu.taxido.backend.payments.repository.GoPayOperationRepository.Evidence> evidence(@PathVariable UUID id) {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(payments.evidence(id));}
    @PostMapping(value="/api/v1/admin/payments/gopay/operations/{id}/review",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<GoPayLifecycle.RecoveryReview> review(@PathVariable UUID id,
            @RequestHeader(value="Idempotency-Key",required=false) java.util.List<String> keys,@RequestBody ReviewRequest body) {
        var result=goPay.review(id,PaymentIntentController.key(keys),body.reason(),body.evidenceReference(),body.providerPaymentId());
        return ResponseEntity.status(result.outcome().equals("QUEUED")?202:200).cacheControl(CacheControl.noStore()).body(result);
    }
    public record ReviewRequest(String reason,String evidenceReference,Long providerPaymentId) { }
    public record Methods(boolean card,String provider) { }
    public record Empty() { }
}
