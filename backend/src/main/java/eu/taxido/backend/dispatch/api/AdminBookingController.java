package eu.taxido.backend.dispatch.api;

import java.util.List;
import java.util.UUID;
import eu.taxido.backend.bookings.application.AbortReason;
import eu.taxido.backend.dispatch.application.AbortView;
import eu.taxido.backend.dispatch.application.DispatchException;
import eu.taxido.backend.dispatch.application.DispatchService;
import eu.taxido.backend.dispatch.application.RecoveryBookingView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/bookings")
class AdminBookingController {
    private final DispatchService dispatch;
    AdminBookingController(DispatchService dispatch) {this.dispatch=dispatch;}
    @GetMapping("/{bookingId}") ResponseEntity<RecoveryBookingView> get(@PathVariable UUID bookingId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.recoveryBooking(bookingId));
    }
    @PostMapping("/{bookingId}/abort") ResponseEntity<AbortView> abort(@PathVariable UUID bookingId,@Valid @RequestBody Request request,
            @RequestHeader(value="Idempotency-Key",required=false) List<String> keys) {
        if(keys==null || keys.size()!=1) throw new DispatchException(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY","One valid Idempotency-Key is required.");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.abortRide(bookingId,request.reasonCode(),request.note(),keys.getFirst()));
    }
    record Request(@NotNull AbortReason reasonCode,@Size(max=500) String note) { }
}
