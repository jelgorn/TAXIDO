package eu.taxido.backend.pricing.api;

import java.math.BigDecimal;
import java.net.URI;
import java.util.UUID;
import java.util.List;
import eu.taxido.backend.pricing.application.QuoteService;
import eu.taxido.backend.pricing.application.PlaceLabel;
import eu.taxido.backend.pricing.domain.PriceQuote;
import eu.taxido.backend.pricing.domain.RouteRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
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
@RequestMapping("/api/v1/quotes")
class QuoteController {
    private final QuoteService quotes;
    QuoteController(QuoteService quotes) {this.quotes=quotes;}
    @PostMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<PriceQuote> create(@Valid @RequestBody Request request) {
        var route=new RouteRequest(request.pickup().point(),request.dropoff().point());
        var quote=quotes.create(route,request.serviceType(),request.vehicleCategory(),request.labels()==null?List.of():request.labels(),request.offerToken());
        return ResponseEntity.created(URI.create("/api/v1/quotes/"+quote.quoteId())).cacheControl(CacheControl.noStore()).body(quote);
    }
    @GetMapping("/{id}")
    ResponseEntity<PriceQuote> get(@PathVariable UUID id) {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(quotes.get(id));}
    record Request(@Valid @NotNull Point pickup,@Valid @NotNull Point dropoff,
                   @NotNull @Pattern(regexp="TAXI") String serviceType,
                   @NotNull @Pattern(regexp="ECONOMY|BUSINESS|FIRST_CLASS|XXL") String vehicleCategory,
                   /** Legacy field: intermediate stops are not supported, any non-empty list is rejected. */
                   @Size(max=0) List<Object> stops,
                   @Size(max=10) List<@NotNull PlaceLabel> labels,
                   /** Optional token of the estimate the customer saw; it saves a second route for unchanged points. */
                   @Pattern(regexp="[A-Za-z0-9_-]{43}") String offerToken) {
        @Override public String toString() {return "QuoteRequest[redacted]";}
    }
    record Point(@NotNull @DecimalMin("-90") @DecimalMax("90") @Digits(integer=3,fraction=7) BigDecimal latitude,
                 @NotNull @DecimalMin("-180") @DecimalMax("180") @Digits(integer=3,fraction=7) BigDecimal longitude) {
        RouteRequest.Point point() {return new RouteRequest.Point(latitude,longitude);}
        @Override public String toString() {return "Point[redacted]";}
    }
}
