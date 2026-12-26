package eu.taxido.backend.dispatch.api;

import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingView;
import eu.taxido.backend.dispatch.application.RideRecovery;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Customer self-service recovery. Lives in Dispatch because it releases driver capacity. */
@RestController
@RequestMapping("/api/v1/bookings")
class CustomerRideController {
    private final RideRecovery recovery;
    CustomerRideController(RideRecovery recovery) {this.recovery=recovery;}
    @PostMapping("/{bookingId}/cancel")
    ResponseEntity<BookingView> cancel(@PathVariable UUID bookingId,@Valid @RequestBody(required=false) EmptyRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(recovery.customerCancel(bookingId));
    }
    @PostMapping("/{bookingId}/replacement")
    ResponseEntity<BookingView> replacement(@PathVariable UUID bookingId,@Valid @RequestBody(required=false) EmptyRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(recovery.customerReplacement(bookingId));
    }
    record EmptyRequest() { }
}
