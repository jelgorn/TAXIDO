package eu.taxido.backend.notifications.api;

import java.util.UUID;
import eu.taxido.backend.notifications.application.DeviceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/{scope:customers|drivers}/me/devices/{installationId}")
public class DeviceController {
    private final DeviceService devices;
    public DeviceController(DeviceService devices) {this.devices=devices;}
    @PutMapping(consumes="application/json")
    public ResponseEntity<DeviceService.Receipt> register(@PathVariable String scope,@PathVariable UUID installationId,@Valid @RequestBody Request request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(devices.register(scope.equals("customers"),installationId,request.applicationId(),request.environment(),request.contextId(),request.firebaseInstallationId(),request.notificationsEnabled(),request.installationSecret()));
    }
    @DeleteMapping
    public ResponseEntity<DeviceService.Receipt> revoke(@PathVariable String scope,@PathVariable UUID installationId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(devices.revoke(scope.equals("customers"),installationId));
    }
    public record Request(@NotNull @Size(max=80) String applicationId,@NotNull @Size(max=16) String environment,
            @NotNull UUID contextId,@NotNull @Size(min=22,max=22) String firebaseInstallationId,@NotNull Boolean notificationsEnabled,
            @NotNull @Size(min=43,max=43) String installationSecret) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void unknown(String name,Object value) {throw new IllegalArgumentException("Unsupported device field");}
        @Override public String toString() {return "DeviceRequest[redacted]";}
    }
}
