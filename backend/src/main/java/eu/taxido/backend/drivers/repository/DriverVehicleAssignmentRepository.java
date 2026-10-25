package eu.taxido.backend.drivers.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.drivers.domain.DriverVehicleAssignment;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DriverVehicleAssignmentRepository extends JpaRepository<DriverVehicleAssignment, UUID> {
    Optional<DriverVehicleAssignment> findByDriverIdAndEndedAtIsNull(UUID driverId);
    boolean existsByVehicleIdAndEndedAtIsNull(UUID vehicleId);
    List<DriverVehicleAssignment> findByDriverIdOrderByAssignedAtAscIdAsc(UUID driverId);
}
