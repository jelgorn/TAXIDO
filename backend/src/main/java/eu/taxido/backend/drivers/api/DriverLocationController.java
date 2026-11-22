package eu.taxido.backend.drivers.api;

import eu.taxido.backend.infrastructure.LocationRequest;
import eu.taxido.backend.drivers.application.DriverLocationService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/drivers/me/location")
class DriverLocationController {
    private final DriverLocationService locations;
    DriverLocationController(DriverLocationService locations) {this.locations=locations;}
    @PutMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<DriverLocationService.Receipt> update(@Valid @RequestBody LocationRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(locations.update(request.latitude(),request.longitude(),request.accuracyMeters(),request.observedAt()));
    }
}
