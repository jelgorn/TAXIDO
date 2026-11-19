package eu.taxido.backend.dispatch.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.math.BigDecimal;

public record DispatchOffer(UUID id,UUID bookingId,UUID driverId,UUID vehicleId,UUID assignmentId,String status,
        Instant createdAt,Instant expiresAt,Instant respondedAt,Instant closedAt,String reasonCode,String vehicleCategory,List<AreaPoint> routePreview,boolean automatic) {
    public DispatchOffer {routePreview=List.copyOf(routePreview);}
    public record AreaPoint(int position,String kind,BigDecimal latitude,BigDecimal longitude) {
        @Override public String toString() {return "AreaPoint[position="+position+"]";}
    }
    @Override public String toString() {return "DispatchOffer[id="+id+"]";}
}
