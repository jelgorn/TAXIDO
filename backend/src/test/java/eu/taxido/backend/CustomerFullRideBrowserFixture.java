package eu.taxido.backend;

import java.util.Map;
import java.util.UUID;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.vehicles.application.VehicleService;
import eu.taxido.backend.vehicles.domain.Vehicle;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

/** Bootstrap and read-only evidence for the explicit disposable HTTPS automatic ride gate. */
final class CustomerFullRideBrowserFixture {
    static void seed(ConfigurableApplicationContext app,JdbcTemplate sql,Map<String,UUID> accounts,String password) {
        UUID admin=PublicRideOptionsBrowserFixture.admin;
        sql.update("INSERT INTO taxido.identity_credentials VALUES (?,?)",admin,app.getBean(PasswordEncoder.class).encode(password));
        BookingLifecycleBrowserFixture.actor(app,sql,admin,()->{
            var drivers=app.getBean(DriverService.class);var vehicles=app.getBean(VehicleService.class);
            for(String name:java.util.List.of("driver","driver-two")) {
                if(!accounts.containsKey(name)) continue;
                var driver=drivers.create(accounts.get(name));drivers.approve(driver.driverId());
                var vehicle=vehicles.create(name.equals("driver")?"AUTO05C":"AUTO05CTWO","Fixture","Automatic",6,Vehicle.Category.ECONOMY);
                vehicles.approve(vehicle.vehicleId());vehicles.setActive(vehicle.vehicleId(),true);drivers.assignVehicle(driver.driverId(),vehicle.vehicleId());
            }
            return true;
        });
    }
    static Map<String,Object> evidence(JdbcTemplate sql,int matrixCalls) {
        return Map.of("matrixCalls",matrixCalls,"postgresVersion",sql.queryForObject("SHOW server_version",String.class),
            "rides",sql.queryForList("SELECT b.id,b.status,b.payment_method,b.completed_at,p.status AS payment_status,p.settled_at,"
                +"(SELECT count(*) FROM taxido.dispatch_offer o WHERE o.booking_id=b.id) AS offers,"
                +"(SELECT count(*) FROM taxido.dispatch_offer_audit a JOIN taxido.dispatch_offer o ON o.id=a.offer_id WHERE o.booking_id=b.id AND a.actor_type='SYSTEM' AND a.new_state='OFFERED') AS system_offers,"
                +"(SELECT count(*) FROM taxido.dispatch_offer_audit a JOIN taxido.dispatch_offer o ON o.id=a.offer_id WHERE o.booking_id=b.id AND a.actor_type='ADMIN' AND a.new_state='OFFERED') AS admin_offers,"
                +"(SELECT count(*) FROM taxido.payment_event e WHERE e.payment_id=p.id AND e.operation='SETTLE') AS settlements "
                +"FROM taxido.booking b JOIN taxido.payment_record p ON p.booking_id=b.id ORDER BY b.created_at,b.id"));
    }
}
