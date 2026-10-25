package eu.taxido.backend.fleet.api;

import java.net.URI;
import java.util.UUID;
import eu.taxido.backend.fleet.application.FleetService;
import eu.taxido.backend.fleet.domain.Fleet;
import eu.taxido.backend.fleet.domain.FleetAffiliation;
import eu.taxido.backend.fleet.domain.FleetAffiliation.Resource;
import eu.taxido.backend.fleet.domain.FleetMembership;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/fleets")
class FleetAdministrationController {
    private final FleetService fleets;
    FleetAdministrationController(FleetService fleets) { this.fleets=fleets; }
    @PostMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Fleet> create(@Valid @RequestBody FleetRequests.Create request) {
        var fleet=fleets.create(request.name());
        return ResponseEntity.created(URI.create("/api/v1/fleets/"+fleet.fleetId())).cacheControl(CacheControl.noStore()).body(fleet);
    }
    @PostMapping(value="/{id}/activity",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Fleet> activity(@PathVariable UUID id,@Valid @RequestBody FleetRequests.Activity request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(fleets.activity(id,request.active(),request.reason()));
    }
    @PostMapping(value="/{id}/managers",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<FleetMembership> manager(@PathVariable UUID id,@Valid @RequestBody FleetRequests.Account request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(fleets.grantManager(id,request.accountId()));
    }
    @PostMapping(value="/{id}/managers/{accountId}/revoke",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> revoke(@PathVariable UUID id,@PathVariable UUID accountId,@Valid @RequestBody FleetRequests.Reason request) {
        fleets.revokeManager(id,accountId,request.reason());return ResponseEntity.noContent().header("Cache-Control","no-store").build();
    }
    @PostMapping(value="/{id}/drivers",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<FleetAffiliation> driver(@PathVariable UUID id,@Valid @RequestBody FleetRequests.Driver request) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(fleets.affiliate(id,Resource.DRIVER,request.driverId()));
    }
    @PostMapping(value="/{id}/vehicles",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<FleetAffiliation> vehicle(@PathVariable UUID id,@Valid @RequestBody FleetRequests.Vehicle request) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(fleets.affiliate(id,Resource.VEHICLE,request.vehicleId()));
    }
}
