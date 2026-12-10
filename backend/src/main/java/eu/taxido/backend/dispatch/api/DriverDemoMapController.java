package eu.taxido.backend.dispatch.api;

import java.util.UUID;
import java.util.Optional;
import eu.taxido.backend.dispatch.application.DispatchException;
import eu.taxido.backend.dispatch.application.DispatchService;
import eu.taxido.backend.dispatch.application.DriverBookingView;
import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.application.DemoRouteGeometry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name="taxido.demo.driver.map",havingValue="true")
@RequestMapping("/api/v1/drivers/me/bookings/{bookingId}/demo-map-route")
class DriverDemoMapController {
    private final DispatchService dispatch;
    private final DemoRouteGeometry routing;

    DriverDemoMapController(DispatchService dispatch,DemoRouteGeometry routing) {
        this.dispatch=dispatch;this.routing=routing;
    }

    @GetMapping ResponseEntity<DemoRouteGeometry.Preview> route(@PathVariable UUID bookingId) {
        var booking=assigned(bookingId);
        if(booking.stops().stream().anyMatch(s->s.latitude()==null))throw unavailable();
        var points=booking.stops().stream().map(s->new DemoRouteGeometry.Point(s.latitude(),s.longitude())).toList();
        Optional<DemoRouteGeometry.Preview> result;
        try {result=routing.route(points);}
        catch(PricingException failure) {throw new DispatchException(failure.status(),failure.code(),"Demo route preview is unavailable.");}
        if(!assigned(bookingId).stops().equals(booking.stops()))throw unavailable();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(result.orElseThrow(this::unavailable));
    }

    private DispatchException unavailable() {
        return new DispatchException(HttpStatus.SERVICE_UNAVAILABLE,"DEMO_ROUTE_UNAVAILABLE","Google route preview is unavailable.");
    }

    private DriverBookingView assigned(UUID id) {
        var booking=dispatch.activeBooking();
        if(!booking.bookingId().equals(id)) throw new DispatchException(HttpStatus.NOT_FOUND,"ACTIVE_BOOKING_NOT_FOUND","Active booking was not found.");
        return booking;
    }

}
