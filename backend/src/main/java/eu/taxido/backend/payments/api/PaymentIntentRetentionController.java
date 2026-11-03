package eu.taxido.backend.payments.api;

import java.util.List;
import eu.taxido.backend.payments.application.PaymentIntentService;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/demo-payment-intents")
public class PaymentIntentRetentionController {
    private final PaymentIntentService intents;
    public PaymentIntentRetentionController(PaymentIntentService intents) {this.intents=intents;}
    @GetMapping("/backlog")
    ResponseEntity<List<PaymentIntentService.Backlog>> backlog() {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(intents.backlog());}
    @PostMapping(value="/cleanup",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<PaymentIntentService.Cleanup> cleanup(@RequestHeader(value="Idempotency-Key",required=false) List<String> keys,@RequestBody PaymentController.Empty request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(intents.cleanup(PaymentIntentController.key(keys)));
    }
}
