package eu.taxido.backend.drivers.api;

import java.time.Instant;
import eu.taxido.backend.drivers.application.DriverLocationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

@RestController
@RequestMapping("/api/v1/drivers/me/location")
class DriverLocationController {
    private final DriverLocationService locations;
    DriverLocationController(DriverLocationService locations) {this.locations=locations;}
    @PutMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<DriverLocationService.Receipt> update(@Valid @RequestBody Request request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(locations.update(request.latitude(),request.longitude(),request.accuracyMeters(),request.observedAt()));
    }
    record Request(@NotNull @JsonDeserialize(using=StrictNumber.class) Double latitude,
                   @NotNull @JsonDeserialize(using=StrictNumber.class) Double longitude,
                   @NotNull @JsonDeserialize(using=StrictNumber.class) Double accuracyMeters,
                   @NotNull @JsonDeserialize(using=StrictInstant.class) Instant observedAt) {
        @Override public String toString() {return "DriverLocationRequest[redacted]";}
    }
    static class StrictNumber extends ValueDeserializer<Double> {
        @Override public Double deserialize(JsonParser parser,DeserializationContext context) {
            if(parser.currentToken()!=JsonToken.VALUE_NUMBER_INT && parser.currentToken()!=JsonToken.VALUE_NUMBER_FLOAT)
                return context.reportInputMismatch(Double.class,"A JSON number is required.");
            return parser.getDoubleValue();
        }
    }
    static class StrictInstant extends ValueDeserializer<Instant> {
        @Override public Instant deserialize(JsonParser parser,DeserializationContext context) {
            if(parser.currentToken()==JsonToken.VALUE_STRING) try {return Instant.parse(parser.getString());} catch(java.time.DateTimeException invalid) { /* Safe generic response. */ }
            return context.reportInputMismatch(Instant.class,"An ISO-8601 instant string is required.");
        }
    }
}
