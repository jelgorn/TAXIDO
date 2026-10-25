package eu.taxido.backend.dispatch.api;
import java.util.UUID;
import eu.taxido.backend.dispatch.application.DispatchService;
import eu.taxido.backend.dispatch.application.OfferView;
import eu.taxido.backend.dispatch.application.AcceptanceView;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/drivers/me/offers")
class DriverOfferController {
    private final DispatchService dispatch;
    DriverOfferController(DispatchService dispatch) {this.dispatch=dispatch;}
    @GetMapping ResponseEntity<DispatchService.OfferPage> list(@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.ownPage(page,size));
    }
    @GetMapping("/{offerId}") ResponseEntity<OfferView> get(@PathVariable UUID offerId) {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.own(offerId));}
    @PostMapping("/{offerId}/decline") ResponseEntity<OfferView> decline(@PathVariable UUID offerId,@Valid @RequestBody(required=false) DeclineRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.decline(offerId));
    }
    record DeclineRequest() { }
    @PostMapping("/{offerId}/accept") ResponseEntity<AcceptanceView> accept(@PathVariable UUID offerId,@Valid @RequestBody(required=false) AcceptRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.accept(offerId));
    }
    record AcceptRequest() { }
}
