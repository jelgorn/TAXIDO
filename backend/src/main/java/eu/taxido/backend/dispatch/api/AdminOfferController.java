package eu.taxido.backend.dispatch.api;

import java.util.UUID;
import eu.taxido.backend.dispatch.application.AdminOfferReceipt;
import eu.taxido.backend.dispatch.application.DispatchService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/dispatch/offers")
class AdminOfferController {
    private final DispatchService dispatch;
    AdminOfferController(DispatchService dispatch) {this.dispatch=dispatch;}
    @PostMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<AdminOfferReceipt> create(@Valid @RequestBody Request request) {
        var receipt=dispatch.createAdminOffer(UUID.fromString(request.bookingId()),UUID.fromString(request.driverId()));
        return ResponseEntity.status(receipt.created()?201:200).cacheControl(CacheControl.noStore()).body(receipt);
    }
    record Request(@NotNull @Pattern(regexp="[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}") String bookingId,
            @NotNull @Pattern(regexp="[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}") String driverId) { }
}
