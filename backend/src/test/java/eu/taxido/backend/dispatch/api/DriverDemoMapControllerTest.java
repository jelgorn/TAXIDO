package eu.taxido.backend.dispatch.api;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingView;
import eu.taxido.backend.dispatch.application.DispatchService;
import eu.taxido.backend.dispatch.application.DriverBookingView;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class DriverDemoMapControllerTest {
    private final DispatchService dispatch=mock(DispatchService.class);
    private final RoutingProvider routing=mock(RoutingProvider.class);
    private final UUID own=UUID.randomUUID();
    private final UUID foreign=UUID.randomUUID();
    private final List<BookingView.Stop> stops=List.of(stop(0,"PICKUP","48.1487","17.1071"),
            stop(1,"VIA","48.147","17.111"),stop(2,"DROPOFF","48.1405","17.1200"));
    private final RouteRequest request=new RouteRequest(point(0),point(2),List.of(point(1)));

    @Test void foreignBookingNeverReachesProvider() throws Exception {
        when(dispatch.activeBooking()).thenReturn(booking(own));
        mvc().perform(get(path(foreign))).andExpect(status().isNotFound());
        verifyNoInteractions(routing);
    }

    @Test void assignedRouteIncludesIntermediateStopsAndNoStore() throws Exception {
        when(dispatch.activeBooking()).thenReturn(booking(own));
        when(routing.route(request)).thenReturn(result());
        mvc().perform(get(path(own))).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.encodedPolyline").value("????")).andExpect(jsonPath("$.provider").value("google_test"));
        verify(routing).route(request);
        verify(dispatch,times(2)).activeBooking();
    }

    @Test void assignmentChangeWhileRoutingDiscardsGeometry() throws Exception {
        when(dispatch.activeBooking()).thenReturn(booking(own),booking(foreign));
        when(routing.route(request)).thenReturn(result());
        mvc().perform(get(path(own))).andExpect(status().isNotFound()).andExpect(jsonPath("$.encodedPolyline").doesNotExist());
    }

    private org.springframework.test.web.servlet.MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new DriverDemoMapController(dispatch,new eu.taxido.backend.pricing.application.DemoRouteGeometry(routing)))
                .setControllerAdvice(new DispatchExceptionHandler()).build();
    }
    private String path(UUID id) {return "/api/v1/drivers/me/bookings/"+id+"/demo-map-route";}
    private DriverBookingView booking(UUID id) {return new DriverBookingView(id,"ASSIGNED",null,null,own,own,stops);}
    private BookingView.Stop stop(int i,String kind,String lat,String lng) {
        return new BookingView.Stop(i,kind,new BigDecimal(lat),new BigDecimal(lng));
    }
    private RouteRequest.Point point(int i) {return new RouteRequest.Point(stops.get(i).latitude(),stops.get(i).longitude());}
    private RoutingProvider.VerifiedRoute result() {
        return new RoutingProvider.VerifiedRoute(request,new BigDecimal("4000"),new BigDecimal("600"),"DEMO","DEMO","DEMO","google_test","????");
    }
}
