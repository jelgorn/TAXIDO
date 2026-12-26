package eu.taxido.backend;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

/** Removed manual contracts remain inaccessible; generic ADMIN and operational administration survive. */
class AdminDispatchOfferIntegrationTest {
    @Test void manualDispatchAndRecoveryRoutesAreRemovedForAdministrator() throws Exception {
        try(var env=new FullRideTestEnvironment()) {
            var admin=env.client();admin.login(env.adminEmail);
            var paths=env.app.getBean("requestMappingHandlerMapping",org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class)
                    .getHandlerMethods().keySet().toString();
            assertThat(paths).doesNotContain("/admin/dispatch");
            var bookingAdminPaths=env.app.getBean("requestMappingHandlerMapping",org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class).getHandlerMethods().keySet().stream().flatMap(mapping->mapping.getPatternValues().stream()).filter(path->path.startsWith("/api/v1/admin/bookings/")).toList();
            // ADR-003 incident exception: the only ride end an administrator has; still no dispatch or takeover.
            // RIDE-INTEGRITY-01 adds only the decision about a held capture, never a ride transition.
            assertThat(bookingAdminPaths).containsExactlyInAnyOrder("/api/v1/admin/bookings/{id}/refund","/api/v1/admin/bookings/{bookingId}/incident-abort","/api/v1/admin/bookings/{id}/payment-hold");
            assertThat(paths).contains("/admin/drivers","/admin/vehicles","/admin/pricing");
            admin.call("GET","/admin/dispatch/queue",null,404);
            admin.call("POST","/admin/dispatch/offers",Map.of("bookingId",java.util.UUID.randomUUID(),"driverId",java.util.UUID.randomUUID()),404);
            admin.call("POST","/admin/dispatch/queue/"+java.util.UUID.randomUUID()+"/manual-takeover",null,404);
            admin.call("GET","/admin/bookings/"+java.util.UUID.randomUUID(),null,404);
            admin.call("POST","/admin/bookings/"+java.util.UUID.randomUUID()+"/abort",Map.of("reasonCode","OTHER"),404);
            assertThat(eu.taxido.backend.dispatch.application.DispatchService.class.getMethods()).extracting(java.lang.reflect.Method::getName)
                    .doesNotContain("offer","createAdminOffer","manualTakeover","abortRide","recoveryBooking");
        }
    }
}
