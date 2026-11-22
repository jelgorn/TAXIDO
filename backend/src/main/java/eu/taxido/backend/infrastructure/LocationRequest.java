package eu.taxido.backend.infrastructure;

import java.time.Instant;
import jakarta.validation.constraints.NotNull;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

/** Shared wire validation only; dispatch and ride GPS retain separate business policies. */
public record LocationRequest(@NotNull @JsonDeserialize(using=LocationRequest.StrictNumber.class) Double latitude,
                              @NotNull @JsonDeserialize(using=LocationRequest.StrictNumber.class) Double longitude,
                              @NotNull @JsonDeserialize(using=LocationRequest.StrictNumber.class) Double accuracyMeters,
                              @NotNull @JsonDeserialize(using=LocationRequest.StrictInstant.class) Instant observedAt) {
    @Override public String toString() {return "LocationRequest[redacted]";}
    public static class StrictNumber extends ValueDeserializer<Double> {
        @Override public Double deserialize(JsonParser parser,DeserializationContext context) {
            if(parser.currentToken()!=JsonToken.VALUE_NUMBER_INT && parser.currentToken()!=JsonToken.VALUE_NUMBER_FLOAT)
                return context.reportInputMismatch(Double.class,"A JSON number is required.");
            return parser.getDoubleValue();
        }
    }
    public static class StrictInstant extends ValueDeserializer<Instant> {
        @Override public Instant deserialize(JsonParser parser,DeserializationContext context) {
            if(parser.currentToken()==JsonToken.VALUE_STRING) try {return Instant.parse(parser.getString());} catch(java.time.DateTimeException invalid) { /* Safe generic response. */ }
            return context.reportInputMismatch(Instant.class,"An ISO-8601 instant string is required.");
        }
    }
}
