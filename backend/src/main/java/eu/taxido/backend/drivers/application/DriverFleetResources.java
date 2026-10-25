package eu.taxido.backend.drivers.application;

import java.util.UUID;
import eu.taxido.backend.drivers.repository.DriverRepository;
import eu.taxido.backend.drivers.repository.DriverVehicleAssignmentRepository;
import eu.taxido.backend.fleet.application.FleetException;
import eu.taxido.backend.fleet.application.FleetResources;
import eu.taxido.backend.vehicles.application.VehicleException;
import eu.taxido.backend.vehicles.application.VehicleService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Implements Fleet's narrow resource port without a reverse Fleet -> Drivers dependency. */
@Service
@Transactional(readOnly=true)
class DriverFleetResources implements FleetResources {
    private final DriverRepository drivers;
    private final DriverVehicleAssignmentRepository assignments;
    private final VehicleService vehicles;
    DriverFleetResources(DriverRepository drivers,DriverVehicleAssignmentRepository assignments,VehicleService vehicles) {
        this.drivers=drivers;this.assignments=assignments;this.vehicles=vehicles;
    }
    public DriverDetails driver(UUID id) {
        var d=drivers.findById(id).orElseThrow(this::missing);
        return new DriverDetails(d.id(),d.accountId(),d.approval().name(),d.online());
    }
    public VehicleDetails vehicle(UUID id) {
        try {var v=vehicles.get(id);return new VehicleDetails(v.vehicleId(),v.registrationNumber(),v.brand(),v.model(),v.approvalStatus(),v.active());}
        catch(VehicleException absent) { throw missing(); }
    }
    public boolean driverAssigned(UUID id) { return assignments.findByDriverIdAndEndedAtIsNull(id).isPresent(); }
    public boolean vehicleAssigned(UUID id) { return assignments.existsByVehicleIdAndEndedAtIsNull(id); }
    private FleetException missing() { return new FleetException(HttpStatus.NOT_FOUND,"FLEET_RESOURCE_NOT_FOUND","Fleet resource was not found."); }
}
