package eu.taxido.backend.drivers.api;

import java.util.UUID;
import eu.taxido.backend.drivers.application.DriverCustomerProfile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/drivers/{id}/customer-profile")
class DriverCustomerProfileController {
    private final DriverCustomerProfile profiles;
    DriverCustomerProfileController(DriverCustomerProfile profiles){this.profiles=profiles;}
    @GetMapping
    ResponseEntity<DriverCustomerProfile.Profile> get(@PathVariable UUID id){return ResponseEntity.ok().header("Cache-Control","no-store").body(profiles.administration(id));}
    @PutMapping(consumes="application/json")
    ResponseEntity<Void> name(@PathVariable UUID id,@RequestBody Name request){profiles.name(id,request.displayName());return ResponseEntity.noContent().header("Cache-Control","no-store").build();}
    @PutMapping(value="/image",consumes={"image/png","image/jpeg"})
    ResponseEntity<Void> image(@PathVariable UUID id,jakarta.servlet.http.HttpServletRequest request)throws java.io.IOException {profiles.upload(id,request.getInputStream().readNBytes(524289));return ResponseEntity.noContent().header("Cache-Control","no-store").build();}
    record Name(String displayName){@Override public String toString(){return "Name[redacted]";}}
}
