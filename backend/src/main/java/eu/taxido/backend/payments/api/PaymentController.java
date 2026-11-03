package eu.taxido.backend.payments.api;

import java.util.List;
import java.util.UUID;
import eu.taxido.backend.payments.application.PaymentService;
import eu.taxido.backend.payments.application.PaymentView;
import eu.taxido.backend.payments.application.PaymentException;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;

@RestController
public class PaymentController {
    private final PaymentService payments;
    public PaymentController(PaymentService payments) {this.payments=payments;}
    @GetMapping("/api/v1/payments/methods")
    ResponseEntity<Methods> methods() {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Methods(payments.demoEnabled()));}
    @GetMapping("/api/v1/bookings/{id}/payment")
    ResponseEntity<PaymentView> read(@PathVariable UUID id) {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(payments.own(id));}
    @PostMapping(value="/api/v1/admin/demo-payments/{id}/{operation}",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<PaymentView> process(@PathVariable UUID id,@PathVariable String operation,@RequestHeader(value="Idempotency-Key",required=false) List<String> keys,@RequestBody Empty request) {
        if(keys==null || keys.size()!=1)throw new PaymentException(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY","One valid Idempotency-Key is required.");
        String action=switch(operation){case "authorize"->"AUTHORIZE";case "settle"->"SETTLE";case "reconcile"->"RECONCILE";default->throw new PaymentException(HttpStatus.NOT_FOUND,"NOT_FOUND","Payment operation was not found.");};
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(payments.process(id,action,keys.getFirst()));
    }
    public record Methods(boolean demoCard) { }
    public record Empty() { }
}
