package eu.taxido.backend;

import java.util.*;
import java.util.function.Supplier;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import eu.taxido.backend.identity.repository.IdentityRepository;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.vehicles.application.VehicleService;
import eu.taxido.backend.vehicles.domain.Vehicle;
import eu.taxido.backend.dispatch.application.DispatchService;

/** Explicit isolated lifecycle gate only; all business transitions use real transactional services. */
final class BookingLifecycleBrowserFixture {
    private static UUID administrator,driverId,offer;
    static void control(String action,ConfigurableApplicationContext app,JdbcTemplate sql,Map<String,UUID> accounts) {
        if(!"yes".equals(System.getenv("TAXIDO_NEXT_BOOKING_LIFECYCLE"))) throw new IllegalStateException("Lifecycle gate opt-in required");
        if(action.startsWith("/booking-life-payment-outcome-")) {
            if(!"yes".equals(System.getenv("TAXIDO_NEXT_DEMO_PAYMENTS")))throw new IllegalStateException("Demo payment fixture opt-in required");
            NextAuthBrowserFixture.paymentOutcome.set(eu.taxido.backend.payments.application.DemoPaymentAdapter.Outcome.valueOf(action.substring("/booking-life-payment-outcome-".length())));return;
        }
        if(action.equals("/booking-life-payment-settle")) {
            if(!"yes".equals(System.getenv("TAXIDO_NEXT_DEMO_PAYMENTS")))throw new IllegalStateException("Demo payment fixture opt-in required");
            UUID booking=sql.queryForObject("SELECT id FROM taxido.booking WHERE owner_account_id=? ORDER BY created_at DESC,id DESC LIMIT 1",UUID.class,accounts.get("one"));
            actor(app,sql,administrator,()->app.getBean(eu.taxido.backend.payments.application.PaymentService.class).process(booking,"SETTLE",UUID.randomUUID().toString()));return;
        }
        if(action.equals("/booking-life-release")) {
            for(var id:sql.queryForList("SELECT booking_id FROM taxido.dispatch_capacity_reservation WHERE driver_id=? AND status='ACTIVE'",UUID.class,driverId))
                actor(app,sql,administrator,()->app.getBean(DispatchService.class).abortRide(id,eu.taxido.backend.bookings.application.AbortReason.OPERATIONAL_FAILURE,null,UUID.randomUUID().toString()));
            return;
        }
        UUID booking=sql.queryForObject("SELECT id FROM taxido.booking WHERE owner_account_id=? ORDER BY created_at DESC,id DESC LIMIT 1",UUID.class,accounts.get("one"));
        var dispatch=app.getBean(DispatchService.class);
        if(action.equals("/booking-life-offer")) {
            if(administrator==null) {
                administrator=UUID.randomUUID();
                sql.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',now(),now())",administrator,"lifecycle-admin@example.test");
                sql.update("INSERT INTO taxido.identity_account_role VALUES (?,'ADMIN')",administrator);
                actor(app,sql,administrator,()->{
                    var drivers=app.getBean(DriverService.class);var vehicles=app.getBean(VehicleService.class);
                    driverId=drivers.create(accounts.get("driver")).driverId();drivers.approve(driverId);
                    var vehicle=vehicles.create("TEST04B","Fixture","Fixture",6,Vehicle.Category.ECONOMY);
                    vehicles.approve(vehicle.vehicleId());vehicles.setActive(vehicle.vehicleId(),true);drivers.assignVehicle(driverId,vehicle.vehicleId());return true;
                });
                actor(app,sql,accounts.get("driver"),()->app.getBean(DriverService.class).setOwnOnline(true));
            }
            offer=actor(app,sql,administrator,()->dispatch.createAdminOffer(booking,driverId).offerId());return;
        }
        actor(app,sql,accounts.get("driver"),()->{
            switch(action) {
                case "/booking-life-accept" -> {
                    try { dispatch.accept(offer); } catch(eu.taxido.backend.dispatch.application.DispatchException rejected) {
                        if(!"CANCELLED".equals(sql.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,booking))) throw rejected;
                    }
                }
                case "/booking-life-arrive" -> dispatch.arrive(booking);
                case "/booking-life-start" -> dispatch.startRide(booking);
                case "/booking-life-complete" -> dispatch.completeRide(booking);
                default -> throw new IllegalArgumentException("Unknown lifecycle control");
            }return true;
        });
    }
    static <T> T actor(ConfigurableApplicationContext app,JdbcTemplate sql,UUID account,Supplier<T> operation) {
        var now=app.getBean(PublicRideOptionsBrowserFixture.FixtureClock.class).instant();
        var tokens=app.getBean(TokenSecrets.class);byte[] hash=tokens.hash(tokens.generate());
        sql.update("INSERT INTO taxido.identity_session(id,account_id,token_hash,created_at,expires_at) VALUES (?,?,?,?,?)",UUID.randomUUID(),account,hash,java.sql.Timestamp.from(now),java.sql.Timestamp.from(now.plusSeconds(3600)));
        var principal=app.getBean(IdentityRepository.class).authenticate(hash,now).orElseThrow();
        try {
            SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal,null,principal.roles().stream().map(r->new SimpleGrantedAuthority("ROLE_"+r)).toList()));
            return operation.get();
        } catch(RuntimeException failure) {
            System.err.println("Lifecycle fixture failure: "+failure.getClass().getSimpleName());
            if(failure instanceof eu.taxido.backend.dispatch.application.DispatchException d) System.err.println(d.code());
            if(failure instanceof eu.taxido.backend.drivers.application.DriverException d) System.err.println(d.code());
            for(var frame:failure.getStackTrace()) if(frame.getClassName().startsWith("eu.taxido")) System.err.println(frame);
            throw failure;
        } finally {SecurityContextHolder.clearContext();}
    }
}
