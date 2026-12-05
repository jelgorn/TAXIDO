package eu.taxido.backend.dispatch.api;

import java.time.Instant;
import java.util.UUID;
import eu.taxido.backend.dispatch.application.RideLocationService;
import eu.taxido.backend.dispatch.application.TrackingGrantPolicy;
import eu.taxido.backend.infrastructure.LocationRequest;
import eu.taxido.backend.realtime.application.RealtimeDispatchAccess;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.annotation.JsonDeserialize;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
class RideLocationController {
    private final RideLocationService locations;
    private final TrackingGrantPolicy grants;
    RideLocationController(RideLocationService locations,TrackingGrantPolicy grants) {
        this.locations=locations;this.grants=grants;
    }

    private static final String GRANT="/api/v1/drivers/me/bookings/{bookingId}/tracking-grant";

    @PostMapping(value=GRANT,consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RideLocationService.Ticket> prepare(@PathVariable UUID bookingId,@Valid @RequestBody Start request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(locations.prepareGrant(bookingId,request.attemptId()));
    }

    @PostMapping(value=GRANT+"/confirm",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RideLocationService.Lease> confirm(@PathVariable UUID bookingId,@Valid @RequestBody Confirm request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(locations.confirmGrant(bookingId,request.ticket()));
    }

    @PostMapping(value=GRANT+"/renew",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RideLocationService.Lease> renew(@PathVariable UUID bookingId,@Valid @RequestBody Renew request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(locations.renewGrant(bookingId,request.ticket(),request.expiresAt()));
    }

    @PostMapping(value=GRANT+"/revoke",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> revoke(@PathVariable UUID bookingId,@Valid @RequestBody Confirm request) {
        locations.revokeGrant(bookingId,request.ticket());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    record Start(@NotNull UUID attemptId) { }
    record Confirm(@NotNull UUID ticket) { }
    record Renew(@NotNull UUID ticket,@NotNull Instant expiresAt) { }

    @PutMapping(value="/api/v1/drivers/me/bookings/{bookingId}/location",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RideLocationService.Receipt> update(@PathVariable UUID bookingId,@Valid @RequestBody Update request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(locations.update(bookingId,request.latitude(),request.longitude(),request.accuracyMeters(),request.observedAt(),request.trackingGrant()));
    }
    record Update(@NotNull @JsonDeserialize(using=LocationRequest.StrictNumber.class) Double latitude,
                  @NotNull @JsonDeserialize(using=LocationRequest.StrictNumber.class) Double longitude,
                  @NotNull @JsonDeserialize(using=LocationRequest.StrictNumber.class) Double accuracyMeters,
                  @NotNull @JsonDeserialize(using=LocationRequest.StrictInstant.class) Instant observedAt,UUID trackingGrant) {
        @Override public String toString() {return "RideLocationUpdate[redacted]";}
    }

    @GetMapping("/api/v1/bookings/{bookingId}/driver-location")
    ResponseEntity<RideLocationService.Snapshot> read(@PathVariable UUID bookingId) {
        var admission=locations.admit(bookingId,true);
        var response=ResponseEntity.status(admission.sample().isPresent()?200:204).cacheControl(CacheControl.noStore());
        if (grants.enabled()) response.header(RealtimeDispatchAccess.TRACKING_CAPABILITY_HEADER,RealtimeDispatchAccess.TRACKING_CAPABILITY);
        return response.body(admission.sample().orElse(null));
    }
}
