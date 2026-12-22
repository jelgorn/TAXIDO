package eu.taxido.backend.dispatch.application;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.fasterxml.jackson.annotation.JsonInclude;
import eu.taxido.backend.bookings.application.BookingService.OfferPayment;
import eu.taxido.backend.bookings.application.BookingService.OfferTripEstimate;
import eu.taxido.backend.dispatch.domain.DispatchOffer.AreaPoint;
public record OfferView(UUID offerId,UUID bookingId,UUID vehicleId,String status,String effectiveStatus,boolean actionable,
        Instant createdAt,Instant expiresAt,Instant respondedAt,String reasonCode,String unavailabilityReason,String vehicleCategory,
        String routePrecision,List<AreaPoint> routePreview,Instant serverNow,
        @JsonInclude(JsonInclude.Include.NON_NULL) OfferTripEstimate tripEstimate,
        @JsonInclude(JsonInclude.Include.NON_NULL) OfferPayment payment) {
    public OfferView {routePreview=List.copyOf(routePreview);}
    @Override public String toString() {return "OfferView[offerId="+offerId+"]";}
}
