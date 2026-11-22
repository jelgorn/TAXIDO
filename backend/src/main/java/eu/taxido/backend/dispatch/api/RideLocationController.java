package eu.taxido.backend.dispatch.api;

import java.util.UUID;
import eu.taxido.backend.dispatch.application.RideLocationService;
import eu.taxido.backend.infrastructure.LocationRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
class RideLocationController {
    private final RideLocationService locations;
    RideLocationController(RideLocationService locations) {this.locations=locations;}
    @PutMapping(value="/api/v1/drivers/me/bookings/{bookingId}/location",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RideLocationService.Receipt> update(@PathVariable UUID bookingId,@Valid @RequestBody LocationRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(locations.update(bookingId,request.latitude(),request.longitude(),request.accuracyMeters(),request.observedAt()));
    }
    @GetMapping("/api/v1/bookings/{bookingId}/driver-location")
    ResponseEntity<RideLocationService.Snapshot> read(@PathVariable UUID bookingId) {
        return locations.read(bookingId).map(point->ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(point))
                .orElseGet(()->ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build());
    }
}
