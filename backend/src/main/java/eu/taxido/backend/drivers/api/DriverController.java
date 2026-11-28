package eu.taxido.backend.drivers.api;

import java.util.List;
import java.util.UUID;
import eu.taxido.backend.drivers.application.AssignedVehicleView;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.drivers.application.DriverCustomerProfile;
import eu.taxido.backend.drivers.application.DriverView;
import eu.taxido.backend.vehicles.application.VehicleView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

@RestController
@RequestMapping("/api/v1/drivers/me")
class DriverController {
    private final DriverService drivers;
    private final DriverCustomerProfile profiles;
    private final DriverCustomerProfile.RatingReader ratings;
    DriverController(DriverService drivers,DriverCustomerProfile profiles,DriverCustomerProfile.RatingReader ratings) {
        this.drivers=drivers;this.profiles=profiles;this.ratings=ratings;
    }
    @GetMapping
    ResponseEntity<DriverView> me(@AuthenticationPrincipal(expression="accountId()") UUID accountId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(drivers.me(accountId));
    }
    @GetMapping("/profile")
    ResponseEntity<DriverView> ownProfile(@AuthenticationPrincipal(expression="accountId()") UUID accountId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profiles.own(accountId,ratings));
    }
    @GetMapping(value="/profile-image",produces="image/png")
    ResponseEntity<byte[]> profileImage(@AuthenticationPrincipal(expression="accountId()") UUID accountId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff").body(profiles.ownImage(accountId));
    }
    @PatchMapping(value="/presence",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<DriverView> presence(@Valid @RequestBody PresenceRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(drivers.setOwnOnline(request.online()));
    }
    record PresenceRequest(@NotNull @JsonDeserialize(using=StrictBoolean.class) Boolean online) { }
    static class StrictBoolean extends ValueDeserializer<Boolean> {
        @Override public Boolean deserialize(JsonParser parser,DeserializationContext context) {
            if(parser.currentToken()==JsonToken.VALUE_TRUE) return true;
            if(parser.currentToken()==JsonToken.VALUE_FALSE) return false;
            return context.reportInputMismatch(Boolean.class,"online must be a JSON boolean.");
        }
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
