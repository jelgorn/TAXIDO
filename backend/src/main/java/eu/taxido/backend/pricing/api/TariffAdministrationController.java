package eu.taxido.backend.pricing.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import eu.taxido.backend.pricing.application.TariffService;
import eu.taxido.backend.pricing.domain.TariffVersion;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/pricing/tariffs")
class TariffAdministrationController {
    private final TariffService tariffs;
    TariffAdministrationController(TariffService tariffs) {this.tariffs=tariffs;}
    @PostMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<TariffVersion> draft(@Valid @RequestBody Draft request) {
        var created=tariffs.createDraft(new TariffService.Draft(request.versionNumber(),request.regionCode(),request.serviceType(),request.vehicleCategory(),request.currency(),
                BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,request.perKmNet(),request.outsidePerKmNet(),request.minimumNet(),request.vatPercent(),request.validFrom(),request.validUntil()));
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(created);
    }
    @PostMapping("/{id}/activate")
    ResponseEntity<TariffVersion> activate(@PathVariable UUID id) {return ok(tariffs.activate(id));}
    @PostMapping("/{id}/retire")
    ResponseEntity<TariffVersion> retire(@PathVariable UUID id) {return ok(tariffs.retire(id));}
    @GetMapping("/{id}")
    ResponseEntity<TariffVersion> get(@PathVariable UUID id) {return ok(tariffs.get(id));}
    private ResponseEntity<TariffVersion> ok(TariffVersion value) {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
    record Draft(@Min(1) long versionNumber,@Pattern(regexp="[A-Z0-9_-]{1,32}") String regionCode,
                 @NotNull @Pattern(regexp="TAXI") String serviceType,
                 @NotNull @Pattern(regexp="ECONOMY|BUSINESS|FIRST_CLASS|XX7") String vehicleCategory,
                 @NotNull @Pattern(regexp="EUR") String currency,
                 @NotNull @DecimalMin("0") @Digits(integer=8,fraction=4) BigDecimal perKmNet,
                 @NotNull @DecimalMin("0") @Digits(integer=8,fraction=4) BigDecimal outsidePerKmNet,
                 @NotNull @DecimalMin("0") @Digits(integer=8,fraction=4) BigDecimal minimumNet,
                 @NotNull @DecimalMin("0") @DecimalMax("100") @Digits(integer=3,fraction=4) BigDecimal vatPercent,
                 @NotNull Instant validFrom,@NotNull Instant validUntil) { }
}
