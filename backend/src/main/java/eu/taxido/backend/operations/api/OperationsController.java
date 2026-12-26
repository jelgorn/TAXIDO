package eu.taxido.backend.operations.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import eu.taxido.backend.operations.application.OperationsService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Off unless explicitly enabled: MFA and network restrictions are preconditions for production. */
@RestController
@RequestMapping("/api/v1/admin/operations")
@ConditionalOnProperty(name="taxido.operations.enabled",havingValue="true")
class OperationsController {
    private final OperationsService operations;
    OperationsController(OperationsService operations) {this.operations=operations;}
    @GetMapping("/overview") ResponseEntity<Map<String,Object>> overview() {return ok(operations.overview());}
    @GetMapping("/rides") ResponseEntity<List<Map<String,Object>>> rides(@RequestParam(required=false) String status,
            @RequestParam(required=false) String q,@RequestParam(defaultValue="0") int page) {return ok(operations.rides(status,q,page));}
    @GetMapping("/rides/{bookingId}") ResponseEntity<Map<String,Object>> ride(@PathVariable UUID bookingId) {return ok(operations.ride(bookingId));}
    @GetMapping("/incidents") ResponseEntity<List<Map<String,Object>>> incidents(@RequestParam(defaultValue="false") boolean resolved,
            @RequestParam(defaultValue="0") int page) {return ok(operations.incidents(resolved,page));}
    @GetMapping("/payments") ResponseEntity<List<Map<String,Object>>> payments(@RequestParam(defaultValue="UNRESOLVED") String filter,
            @RequestParam(defaultValue="0") int page) {return ok(operations.payments(filter,page));}
    @GetMapping("/holds") ResponseEntity<List<Map<String,Object>>> holds(@RequestParam(defaultValue="OPEN") String state,
            @RequestParam(defaultValue="0") int page) {return ok(operations.holds(state,page));}
    @GetMapping("/audit") ResponseEntity<List<Map<String,Object>>> audit(@RequestParam(defaultValue="0") int page) {return ok(operations.audit(page));}
    @PostMapping("/rides/{bookingId}/actions")
    ResponseEntity<OperationsService.Result> act(@PathVariable UUID bookingId,@RequestHeader(value="Idempotency-Key",required=false) String key,
            @RequestHeader(value="X-Correlation-Id",required=false) UUID correlation,@Valid @RequestBody ActionRequest request) {
        UUID id=correlation==null?UUID.randomUUID():correlation;
        var command=new OperationsService.Command(OperationsService.Action.valueOf(request.action()),request.expectedStatus(),
                request.incidentId(),request.reason(),request.abortReason());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Correlation-Id",id.toString())
                .body(operations.act(bookingId,command,key,id));
    }
    record ActionRequest(@NotNull @Pattern(regexp="CANCEL|RELEASE_ASSIGNMENT|RESUME_SEARCH|END_STUCK_RIDE|MARK_REVIEW|RESOLVE_INCIDENT|CAPTURE_HELD|RELEASE_HELD") String action,
            @Pattern(regexp="SEARCHING|ASSIGNED|ARRIVED|IN_PROGRESS") String expectedStatus,UUID incidentId,
            @NotBlank @Size(max=500) @Pattern(regexp="[^\\p{Cntrl}]*") String reason,String abortReason) { }
    private static <T> ResponseEntity<T> ok(T body) {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);}
}
