package eu.taxido.backend.fleet.api;

import java.util.UUID;
import eu.taxido.backend.fleet.application.FleetAuditView;
import eu.taxido.backend.fleet.application.FleetPage;
import eu.taxido.backend.fleet.application.FleetService;
import eu.taxido.backend.fleet.domain.Fleet;
import eu.taxido.backend.fleet.domain.FleetAffiliation.Resource;
import eu.taxido.backend.fleet.domain.FleetMembership;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/fleets")
class FleetController {
    private final FleetService fleets;
    FleetController(FleetService fleets) { this.fleets=fleets; }
    @GetMapping
    ResponseEntity<FleetPage<Fleet>> list(@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        return ok(fleets.list(page,size));
    }
    @GetMapping("/{id}") ResponseEntity<Fleet> get(@PathVariable UUID id) { return ok(fleets.get(id)); }
    @GetMapping("/{id}/members")
    ResponseEntity<FleetPage<FleetMembership>> members(@PathVariable UUID id,@RequestParam(defaultValue="false") boolean history,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) { return ok(fleets.members(id,history,page,size)); }
    @PostMapping(value="/{id}/members",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<FleetMembership> member(@PathVariable UUID id,@Valid @RequestBody FleetRequests.Account request) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(fleets.addMember(id,request.accountId()));
    }
    @PostMapping(value="/{id}/members/{membershipId}/end",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> endMember(@PathVariable UUID id,@PathVariable UUID membershipId,@Valid @RequestBody FleetRequests.Reason request) {
        fleets.endMember(id,membershipId,request.reason());return noContent();
    }
    @GetMapping("/{id}/drivers")
    ResponseEntity<FleetPage<FleetService.DriverAffiliationView>> drivers(@PathVariable UUID id,@RequestParam(defaultValue="false") boolean history,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) { return ok(fleets.drivers(id,history,page,size)); }
    @GetMapping("/{id}/vehicles")
    ResponseEntity<FleetPage<FleetService.VehicleAffiliationView>> vehicles(@PathVariable UUID id,@RequestParam(defaultValue="false") boolean history,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) { return ok(fleets.vehicles(id,history,page,size)); }
    @PostMapping(value="/{id}/drivers/{affiliationId}/end",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> endDriver(@PathVariable UUID id,@PathVariable UUID affiliationId,@Valid @RequestBody FleetRequests.Reason request) {
        fleets.endAffiliation(id,Resource.DRIVER,affiliationId,request.reason());return noContent();
    }
    @PostMapping(value="/{id}/vehicles/{affiliationId}/end",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> endVehicle(@PathVariable UUID id,@PathVariable UUID affiliationId,@Valid @RequestBody FleetRequests.Reason request) {
        fleets.endAffiliation(id,Resource.VEHICLE,affiliationId,request.reason());return noContent();
    }
    @GetMapping("/{id}/audit")
    ResponseEntity<FleetPage<FleetAuditView>> audit(@PathVariable UUID id,@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size) { return ok(fleets.audit(id,page,size)); }
    private <T> ResponseEntity<T> ok(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
    private ResponseEntity<Void> noContent() { return ResponseEntity.noContent().header("Cache-Control","no-store").build(); }
}
