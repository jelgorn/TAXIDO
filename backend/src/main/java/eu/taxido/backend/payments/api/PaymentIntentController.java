package eu.taxido.backend.payments.api;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.payments.application.PaymentIntentService;
import eu.taxido.backend.payments.application.PaymentIntentView;
import eu.taxido.backend.payments.application.PaymentException;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/payment-intents")
public class PaymentIntentController {
    private final PaymentIntentService intents;
    public PaymentIntentController(PaymentIntentService intents) {this.intents=intents;}
    @PostMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<PaymentIntentView> create(@RequestBody Request body,@RequestHeader(value="Idempotency-Key",required=false) List<String> keys) {
        var result=intents.create(body.intentId(),body.quoteId(),key(keys));
        return ResponseEntity.ok().location(URI.create("/api/v1/payment-intents/"+result.intentId())).cacheControl(CacheControl.noStore()).body(result);
    }
    @GetMapping("/{id}") ResponseEntity<PaymentIntentView> read(@PathVariable UUID id) {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(intents.own(id));}
    @PostMapping(value="/{id}/reconcile",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<PaymentIntentView> reconcile(@PathVariable UUID id,@RequestBody PaymentController.Empty body,@RequestHeader(value="Idempotency-Key",required=false) List<String> keys) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(intents.reconcile(id,key(keys)));
    }
    static String key(List<String> keys) {if(keys==null || keys.size()!=1)throw new PaymentException(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY","One valid Idempotency-Key is required.");return keys.getFirst();}
    record Request(UUID intentId,UUID quoteId) { }
}
