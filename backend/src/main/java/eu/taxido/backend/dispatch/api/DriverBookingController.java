package eu.taxido.backend.dispatch.api;

import java.util.UUID;
import eu.taxido.backend.dispatch.application.DispatchService;
import eu.taxido.backend.dispatch.application.DriverBookingView;
import eu.taxido.backend.dispatch.application.CompletionView;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/drivers/me")
class DriverBookingController {
    private final DispatchService dispatch;
    DriverBookingController(DispatchService dispatch) {this.dispatch=dispatch;}
    @GetMapping("/active-booking") ResponseEntity<DriverBookingView> active() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.activeBooking());
    }
    @PostMapping("/bookings/{bookingId}/arrive") ResponseEntity<DriverBookingView> arrive(@PathVariable UUID bookingId,@Valid @RequestBody(required=false) ArrivalRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.arrive(bookingId));
    }
    record ArrivalRequest() { }
    @PostMapping("/bookings/{bookingId}/start") ResponseEntity<DriverBookingView> start(@PathVariable UUID bookingId,@Valid @RequestBody(required=false) StartRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.startRide(bookingId));
    }
    record StartRequest() { }
    @PostMapping("/bookings/{bookingId}/complete") ResponseEntity<CompletionView> complete(@PathVariable UUID bookingId,@Valid @RequestBody(required=false) CompletionRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.completeRide(bookingId));
    }
    record CompletionRequest() { }
}
