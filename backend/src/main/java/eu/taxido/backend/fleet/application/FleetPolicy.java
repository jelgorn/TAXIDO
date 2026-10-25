package eu.taxido.backend.fleet.application;

import java.util.UUID;
import eu.taxido.backend.fleet.domain.Fleet;
import eu.taxido.backend.fleet.domain.FleetAffiliation.Resource;
import eu.taxido.backend.fleet.repository.FleetRepository;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true)
public class FleetPolicy {
    private final FleetRepository fleets;
    private final IdentityAccountAccess accounts;
    public FleetPolicy(FleetRepository fleets,IdentityAccountAccess accounts) { this.fleets=fleets;this.accounts=accounts; }
    public Fleet requireScope(UUID id) {
        UUID actor=accounts.requireAuthenticatedAccount();
        boolean admin=accounts.isAdministrator();
        var fleet=fleets.fleet(id);
        if(fleet.isEmpty() || (!admin && (!fleet.get().active() || !fleets.manager(id,actor)))) throw missing();
        return fleet.get();
    }
    public boolean manages(UUID fleet) {
        UUID actor=accounts.requireAuthenticatedAccount();
        return fleets.fleet(fleet).map(f->f.active() && fleets.manager(fleet,actor)).orElse(false);
    }
    /** All operational-context writers acquire this before account/driver/vehicle row locks. */
    @Transactional(propagation=Propagation.MANDATORY)
    public void lockContext() { fleets.lockContext(); }
    /** Dispatch readers coexist; affiliation/assignment writers retain the exclusive context lock. */
    @Transactional(propagation=Propagation.MANDATORY)
    public void lockDispatchContext() { fleets.lockDispatchContext(); }
    /** Trusted internal read for future Dispatch; approval/capacity remain the owning modules' responsibility. */
    public OperationalContext operationalContext(UUID driverId,UUID vehicleId) {
        UUID driverFleet=fleets.currentFleet(Resource.DRIVER,driverId).orElse(null);
        UUID vehicleFleet=fleets.currentFleet(Resource.VEHICLE,vehicleId).orElse(null);
        boolean same=java.util.Objects.equals(driverFleet,vehicleFleet);
        boolean active=driverFleet==null || fleets.fleet(driverFleet).map(Fleet::active).orElse(false);
        return new OperationalContext(driverId,vehicleId,driverFleet,vehicleFleet,same && active);
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void requireOperationalContext(UUID driverId,UUID vehicleId) {
        if(!operationalContext(driverId,vehicleId).allowed()) {
            throw new FleetException(HttpStatus.CONFLICT,"FLEET_CONTEXT_CONFLICT","Driver and vehicle need a shared active fleet or both must be independent.");
        }
    }
    public record OperationalContext(UUID driverId,UUID vehicleId,UUID driverFleetId,UUID vehicleFleetId,boolean allowed) { }
    private FleetException missing() { return new FleetException(HttpStatus.NOT_FOUND,"FLEET_NOT_FOUND","Fleet was not found."); }
}
