package eu.taxido.backend.drivers.api;

import java.util.List;
import java.util.UUID;
import eu.taxido.backend.drivers.application.AssignedVehicleView;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.drivers.application.DriverView;
import eu.taxido.backend.vehicles.application.VehicleView;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/drivers/me")
class DriverController {
    private final DriverService drivers;
    DriverController(DriverService drivers) { this.drivers=drivers; }
    @GetMapping
    ResponseEntity<DriverView> me(@AuthenticationPrincipal(expression="accountId()") UUID accountId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(drivers.me(accountId));
    }
    @GetMapping("/vehicles")
    ResponseEntity<List<AssignedVehicleView>> vehicles(@AuthenticationPrincipal(expression="accountId()") UUID accountId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(drivers.ownVehicles(accountId));
    }
    @GetMapping("/active-vehicle")
    ResponseEntity<VehicleView> activeVehicle(@AuthenticationPrincipal(expression="accountId()") UUID accountId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(drivers.ownActiveVehicle(accountId));
    }
}
