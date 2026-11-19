package eu.taxido.backend.drivers.api;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.drivers.application.AssignedVehicleView;
import eu.taxido.backend.drivers.application.DriverAuditView;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.drivers.application.DriverView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/drivers")
class DriverAdministrationController {
    private final DriverService drivers;
    private final eu.taxido.backend.drivers.application.DriverCustomerProfile profiles;
    DriverAdministrationController(DriverService drivers,eu.taxido.backend.drivers.application.DriverCustomerProfile profiles) { this.drivers=drivers;this.profiles=profiles; }
    @PostMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<DriverView> create(@Valid @RequestBody OnboardingRequest request) {
        var driver=profiles.onboard(request.accountId(),request.displayName());
        return ResponseEntity.created(URI.create("/api/v1/admin/drivers/"+driver.driverId())).cacheControl(CacheControl.noStore()).body(driver);
    }
    @GetMapping("/{id}")
    ResponseEntity<DriverView> get(@PathVariable UUID id) { return ok(drivers.administration(id)); }
    @GetMapping("/{id}/audit")
    ResponseEntity<List<DriverAuditView>> audit(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(drivers.administrationHistory(id));
    }
    @PostMapping("/{id}/approve")
    ResponseEntity<DriverView> approve(@PathVariable UUID id) { return ok(drivers.approve(id)); }
    @PostMapping(value="/{id}/reject",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<DriverView> reject(@PathVariable UUID id,@Valid @RequestBody ReasonRequest request) {
        return ok(drivers.reject(id,request.reason()));
    }
    @PostMapping(value="/{id}/suspend",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<DriverView> suspend(@PathVariable UUID id,@Valid @RequestBody ReasonRequest request) {
        return ok(drivers.suspend(id,request.reason()));
    }
    @PostMapping(value="/{id}/vehicle-assignments",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<AssignedVehicleView> assign(@PathVariable UUID id,@Valid @RequestBody AssignmentRequest request) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(drivers.assignVehicle(id,request.vehicleId()));
    }
    @PostMapping("/{id}/vehicle-assignments/current/end")
    ResponseEntity<Void> end(@PathVariable UUID id) {
        drivers.endAssignment(id); return ResponseEntity.noContent().header("Cache-Control","no-store").build();
    }
    private ResponseEntity<DriverView> ok(DriverView driver) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(driver); }
    record OnboardingRequest(@NotNull UUID accountId,String displayName) {@Override public String toString(){return "OnboardingRequest[redacted]";} }
    record AssignmentRequest(@NotNull UUID vehicleId) { }
    record ReasonRequest(@NotBlank @Size(max=500) @Pattern(regexp="[^\\p{Cc}]+") String reason) {
        ReasonRequest { reason=reason==null?null:reason.strip(); }
        @Override public String toString() { return "ReasonRequest[redacted]"; }
    }
}
