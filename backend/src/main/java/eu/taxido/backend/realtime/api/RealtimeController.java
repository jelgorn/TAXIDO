package eu.taxido.backend.realtime.api;

import java.io.IOException;
import java.util.UUID;

import eu.taxido.backend.identity.api.ApiError;
import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.realtime.application.RealtimeDelivery;
import eu.taxido.backend.realtime.application.RealtimeProjections;
import eu.taxido.backend.realtime.application.RealtimeReplay;
import eu.taxido.backend.realtime.application.RealtimeReplay.Role;
import eu.taxido.backend.realtime.application.RealtimeSettings;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/api/v1/realtime")
class RealtimeController {
    private static final String CURSOR = "X-Realtime-Cursor";
    private final RealtimeDelivery delivery;
    private final RealtimeProjections projections;
    private final RealtimeSettings settings;

    RealtimeController(RealtimeDelivery delivery,RealtimeProjections projections,RealtimeSettings settings) {
        this.delivery=delivery;
        this.projections=projections;
        this.settings=settings;
    }

    @GetMapping("/{role:driver|customer}/stream")
    void stream(@PathVariable String role,@RequestHeader(name="Last-Event-ID",required=false) String cursor,
                @RequestParam(required=false) UUID trackingBooking,HttpServletRequest request,HttpServletResponse response)
            throws IOException {
        delivery.open(role(role),cursor,trackingBooking,request,response);
    }

    @GetMapping("/{role:driver|customer}/snapshot")
    ResponseEntity<RealtimeReplay.Snapshot<?>> snapshot(@PathVariable String role) {
        return ResponseEntity.ok().header("Cache-Control","private, no-store").body(projections.snapshot(role(role)));
    }

    @GetMapping("/{role:driver|customer}/active-v2/snapshot")
    ResponseEntity<?> activeSnapshot(@PathVariable String role) {
        return ResponseEntity.ok().header("Cache-Control","private, no-store").body(projections.activeSnapshot(role(role)));
    }

    @GetMapping("/{role:driver|customer}/active-v2/events/{id}")
    ResponseEntity<?> activeChange(@PathVariable String role,@PathVariable UUID id,
            @RequestHeader(name=CURSOR,required=false) String cursor) {
        return ResponseEntity.ok().header("Cache-Control","private, no-store").body(projections.activeChange(role(role),id,cursor));
    }

    @GetMapping("/{role:driver|customer}/events/{id}")
    ResponseEntity<?> reconcile(@PathVariable String role,@PathVariable UUID id,
            @RequestHeader(name=CURSOR,required=false) String cursor) {
        return ResponseEntity.ok().header("Cache-Control","private, no-store").body(projections.reconcile(role(role),id,cursor));
    }

    @PostMapping("/driver/offers/{offer}/receipts/{id}")
    ResponseEntity<Void> receipt(@PathVariable UUID offer,@PathVariable UUID id,
            @RequestHeader(name=CURSOR,required=false) String cursor) {
        projections.acknowledge(offer,id,cursor);
        return ResponseEntity.noContent().header("Cache-Control","private, no-store").build();
    }

    @ExceptionHandler(IdentityException.class)
    ResponseEntity<ApiError> identity(IdentityException error) {
        var response=ResponseEntity.status(error.status()).contentType(MediaType.APPLICATION_JSON)
                .header("Cache-Control","no-store");
        if (error.status()==HttpStatus.TOO_MANY_REQUESTS) {
            response.header("Retry-After",Long.toString(Math.ceilDiv(settings.reconnectMillis(),1000)));
        }
        return response.body(new ApiError(error.status().value(),error.code(),error.getMessage()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiError> invalidArgument() {
        return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON)
                .header("Cache-Control","no-store").body(new ApiError(400,"INVALID_REQUEST","Request data is invalid."));
    }

    private static Role role(String value) {return value.equals("driver")?Role.DRIVER:Role.CUSTOMER;}
}
