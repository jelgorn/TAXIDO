package eu.taxido.backend.payments.api;

import java.util.UUID;
import eu.taxido.backend.payments.application.PaymentService;
import eu.taxido.backend.payments.application.PaymentView;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;

@RestController
public class PaymentController {
    private final PaymentService payments;
    public PaymentController(PaymentService payments) {this.payments=payments;}
    @GetMapping("/api/v1/payments/methods")
    ResponseEntity<Methods> methods() {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Methods(false,payments.cardAdvertised(),"GOPAY"));}
    @GetMapping("/api/v1/bookings/{id}/payment")
    ResponseEntity<PaymentView> read(@PathVariable UUID id) {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(payments.own(id));}
    @PostMapping(value="/api/v1/admin/bookings/{id}/refund",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<PaymentService.Refund> refund(@PathVariable UUID id,@RequestHeader(value="Idempotency-Key",required=false) java.util.List<String> keys,@RequestBody RefundRequest body) {
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(payments.refund(id,PaymentIntentController.key(keys),body.approvalReference()));
    }
    public record RefundRequest(String approvalReference) { }
    @GetMapping("/api/v1/admin/payments/gopay/backlog")
    ResponseEntity<PaymentService.Backlog> backlog() {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(payments.backlog());}
    @GetMapping("/api/v1/admin/payments/gopay/intents/{id}")
    ResponseEntity<eu.taxido.backend.payments.repository.GoPayOperationRepository.Evidence> evidence(@PathVariable UUID id) {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(payments.evidence(id));}
    public record Methods(boolean cash,boolean card,String provider) { }
    public record Empty() { }
}
