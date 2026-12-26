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
        if(action.startsWith("/booking-life-payment-"))throw new IllegalStateException("Synthetic payment controls retired; GoPay Sandbox gate is not implemented.");
        followWallClock(app);
        if(action.equals("/booking-life-release")) {
            // No offer worker runs here: close the offer a lost ASSIGN/CANCEL race can leave open.
            app.getBean(DispatchService.class).reconcileBatch();
            for(var id:sql.queryForList("SELECT booking_id FROM taxido.dispatch_capacity_reservation WHERE driver_id=? AND status='ACTIVE'",UUID.class,driverId))
                actor(app,sql,accounts.get("driver"),()->{
                    var service=app.getBean(DispatchService.class);
                    String status=sql.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,id);
                    if(status.equals("ASSIGNED")) service.arrive(id,eu.taxido.backend.bookings.application.ArrivalCheck.Mode.MANUAL);
                    if(!status.equals("IN_PROGRESS")) service.startRide(id);
                    return service.completeRide(id);
                });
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
            offer=actor(app,sql,administrator,()->eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,booking,driverId).offerId());return;
        }
        actor(app,sql,accounts.get("driver"),()->{
            switch(action) {
                case "/booking-life-accept" -> {
                    try { dispatch.accept(offer); } catch(eu.taxido.backend.dispatch.application.DispatchException rejected) {
                        if(!"CANCELLED".equals(sql.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,booking))) throw rejected;
                    }
                }
                case "/booking-life-arrive" -> dispatch.arrive(booking,eu.taxido.backend.bookings.application.ArrivalCheck.Mode.MANUAL);
                case "/booking-life-start" -> dispatch.startRide(booking);
                case "/booking-life-complete" -> dispatch.completeRide(booking);
                default -> throw new IllegalArgumentException("Unknown lifecycle control");
            }return true;
        });
    }
    /** Acceptance and GPS samples are stamped with the database clock, so the frozen fixture clock must not lag behind it. */
    static void followWallClock(ConfigurableApplicationContext app) {
        var clock=app.getBean(PublicRideOptionsBrowserFixture.FixtureClock.class);
        var wall=java.time.Instant.now().plusSeconds(1).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        if(clock.now.isBefore(wall))clock.now=wall;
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
