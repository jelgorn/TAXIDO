package eu.taxido.backend.fleet.api;

import java.util.UUID;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

final class FleetRequests {
    private FleetRequests() { }
    record Create(@NotBlank @Size(max=160) @Pattern(regexp="[^\\p{Cc}]+") String name) {
        Create { name=name==null?null:name.strip(); }
    }
    record Account(@NotNull UUID accountId) { }
    record Driver(@NotNull UUID driverId) { }
    record Vehicle(@NotNull UUID vehicleId) { }
    record Activity(@NotNull Boolean active,@Size(max=500) @Pattern(regexp="[^\\p{Cc}]+") String reason) {
        Activity { reason=reason==null?null:reason.strip(); }
        @Override public String toString() { return "Activity[redacted]"; }
    }
    record Reason(@NotBlank @Size(max=500) @Pattern(regexp="[^\\p{Cc}]+") String reason) {
        Reason { reason=reason==null?null:reason.strip(); }
        @Override public String toString() { return "Reason[redacted]"; }
    }
}
