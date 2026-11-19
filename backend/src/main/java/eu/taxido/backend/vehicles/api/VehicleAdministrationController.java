package eu.taxido.backend.vehicles.api;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.vehicles.application.VehicleAuditView;
import eu.taxido.backend.vehicles.application.VehicleService;
import eu.taxido.backend.vehicles.application.VehicleView;
import eu.taxido.backend.vehicles.domain.Vehicle;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/vehicles")
class VehicleAdministrationController {
    private final VehicleService vehicles;
    VehicleAdministrationController(VehicleService vehicles) { this.vehicles=vehicles; }
    @PostMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<VehicleView> create(@Valid @RequestBody VehicleRequest request) {
        var vehicle=vehicles.create(request.registrationNumber(),request.brand(),request.model(),request.passengerCapacity(),Vehicle.Category.valueOf(request.category()),request.color());
        return ResponseEntity.created(URI.create("/api/v1/admin/vehicles/"+vehicle.vehicleId())).cacheControl(CacheControl.noStore()).body(vehicle);
    }
    @PutMapping(value="/{id}/color",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> color(@PathVariable UUID id,@RequestBody Color request){vehicles.color(id,request.color());return ResponseEntity.noContent().header("Cache-Control","no-store").build();}
    record Color(String color) { }
    @GetMapping("/{id}")
    ResponseEntity<VehicleView> get(@PathVariable UUID id) { return ok(vehicles.administration(id)); }
    @GetMapping("/{id}/audit")
    ResponseEntity<List<VehicleAuditView>> audit(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(vehicles.administrationHistory(id));
    }
    @PostMapping("/{id}/approve")
    ResponseEntity<VehicleView> approve(@PathVariable UUID id) { return ok(vehicles.approve(id)); }
    @PostMapping(value="/{id}/reject",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<VehicleView> reject(@PathVariable UUID id,@Valid @RequestBody ReasonRequest request) { return ok(vehicles.reject(id,request.reason())); }
    @PostMapping(value="/{id}/suspend",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<VehicleView> suspend(@PathVariable UUID id,@Valid @RequestBody ReasonRequest request) { return ok(vehicles.suspend(id,request.reason())); }
    @PostMapping(value="/{id}/activity",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<VehicleView> activity(@PathVariable UUID id,@Valid @RequestBody ActivityRequest request) { return ok(vehicles.setActive(id,request.active())); }
    private ResponseEntity<VehicleView> ok(VehicleView vehicle) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(vehicle); }
    record VehicleRequest(@NotBlank @Size(max=32) String registrationNumber,
            @NotBlank @Size(max=100) @Pattern(regexp="[^\\p{Cc}]+") String brand,
            @NotBlank @Size(max=100) @Pattern(regexp="[^\\p{Cc}]+") String model,
            @NotNull @Min(1) @Max(8) Integer passengerCapacity,
            @NotNull @Pattern(regexp="ECONOMY|BUSINESS|FIRST_CLASS|XX7") String category,String color) {
        VehicleRequest {
            brand=brand==null?null:brand.strip(); model=model==null?null:model.strip();
        }
        @Override public String toString() { return "VehicleRequest[redacted]"; }
    }
    record ActivityRequest(@NotNull Boolean active) { }
    record ReasonRequest(@NotBlank @Size(max=500) @Pattern(regexp="[^\\p{Cc}]+") String reason) {
        ReasonRequest { reason=reason==null?null:reason.strip(); }
        @Override public String toString() { return "ReasonRequest[redacted]"; }
    }
}
