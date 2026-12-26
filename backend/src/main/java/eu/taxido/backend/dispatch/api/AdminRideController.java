package eu.taxido.backend.dispatch.api;

import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingService.AbortReason;
import eu.taxido.backend.dispatch.application.AbortView;
import eu.taxido.backend.dispatch.application.DispatchService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Administrative ride commands: the ADR-003 incident abort and held payments. No panel, queue or takeover. */
@RestController
@RequestMapping("/api/v1/admin/bookings")
class AdminRideController {
    private final DispatchService dispatch;
    AdminRideController(DispatchService dispatch) {this.dispatch=dispatch;}
    @PostMapping("/{bookingId}/incident-abort")
    ResponseEntity<AbortView> abort(@PathVariable UUID bookingId,@RequestHeader(value="Idempotency-Key",required=false) String key,
            @Valid @RequestBody IncidentAbortRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.abortByOperator(bookingId,
                request.expectedStatus(),AbortReason.valueOf(request.reason()),request.note(),key));
    }
    @PostMapping("/{bookingId}/payment-decision")
    ResponseEntity<DispatchService.PaymentDecision> decide(@PathVariable UUID bookingId,@Valid @RequestBody PaymentDecisionRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.decideHeldRide(bookingId,
                "CAPTURE".equals(request.decision()),request.note()));
    }
    record PaymentDecisionRequest(@NotNull @Pattern(regexp="CAPTURE|RELEASE") String decision,
            @NotBlank @Size(max=500) @Pattern(regexp="[^\\p{Cntrl}]*") String note) { }
    record IncidentAbortRequest(@NotNull @Pattern(regexp="ASSIGNED|ARRIVED|IN_PROGRESS") String expectedStatus,
            @NotNull @Pattern(regexp="DRIVER_UNAVAILABLE|VEHICLE_BREAKDOWN|SAFETY_INCIDENT|OPERATIONAL_FAILURE|OTHER") String reason,
            @NotBlank @Size(max=500) @Pattern(regexp="[^\\p{Cntrl}]*") String note) { }
}
