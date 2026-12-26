package eu.taxido.backend.dispatch.api;

import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingService.AbortReason;
import eu.taxido.backend.bookings.application.ArrivalCheck;
import eu.taxido.backend.dispatch.application.AbortView;
import eu.taxido.backend.dispatch.application.DispatchService;
import eu.taxido.backend.dispatch.application.DriverBookingView;
import eu.taxido.backend.dispatch.application.CompletionView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/drivers/me")
class DriverBookingController {
    private final DispatchService dispatch;
    DriverBookingController(DispatchService dispatch) {this.dispatch=dispatch;}
    @GetMapping("/readiness") ResponseEntity<DispatchService.DriverReadiness> readiness() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.readiness());
    }
    @GetMapping("/active-booking") ResponseEntity<DriverBookingView> active() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.activeBooking());
    }
    @GetMapping("/bookings/{bookingId}/arrival-start-status")
    ResponseEntity<DispatchService.TerminalArrivalStartStatus> terminalArrivalStartStatus(@PathVariable UUID bookingId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.terminalArrivalStartStatus(bookingId));
    }
    @PostMapping("/bookings/{bookingId}/arrive") ResponseEntity<DriverBookingView> arrive(@PathVariable UUID bookingId,@Valid @RequestBody(required=false) ArrivalRequest request) {
        var mode=request==null || request.mode()==null?ArrivalCheck.Mode.STANDARD:ArrivalCheck.Mode.valueOf(request.mode());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.arrive(bookingId,mode));
    }
    record ArrivalRequest(@Pattern(regexp="STANDARD|MANUAL") String mode) { }
    @PostMapping("/bookings/{bookingId}/start") ResponseEntity<DriverBookingView> start(@PathVariable UUID bookingId,@Valid @RequestBody(required=false) StartRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.startRide(bookingId));
    }
    record StartRequest() { }
    @PostMapping("/bookings/{bookingId}/complete") ResponseEntity<CompletionView> complete(@PathVariable UUID bookingId,@Valid @RequestBody(required=false) CompletionRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.completeRide(bookingId));
    }
    record CompletionRequest() { }
    @PostMapping("/bookings/{bookingId}/abort") ResponseEntity<AbortView> abort(@PathVariable UUID bookingId,@Valid @RequestBody AbortRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(dispatch.abortAssignedRide(bookingId,request.driverId(),request.vehicleId(),AbortReason.valueOf(request.reason()),
                        Boolean.TRUE.equals(request.confirmIncident())));
    }
    @GetMapping("/bookings/{bookingId}/abort") ResponseEntity<AbortView> abortReceipt(@PathVariable UUID bookingId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.abortReceipt(bookingId));
    }
    record AbortRequest(@NotNull UUID driverId,@NotNull UUID vehicleId,
            @NotNull @Pattern(regexp="DRIVER_UNAVAILABLE|VEHICLE_BREAKDOWN|SAFETY_INCIDENT|CUSTOMER_NO_SHOW|PICKUP_UNREACHABLE|OTHER") String reason,
            Boolean confirmIncident) { }
}
