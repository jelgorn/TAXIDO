package eu.taxido.backend.vehicles.repository;

import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.vehicles.domain.Vehicle;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface VehicleRepository extends JpaRepository<Vehicle, UUID> {
    boolean existsByRegistrationNumber(String registrationNumber);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from Vehicle v where v.id=:id")
    Optional<Vehicle> lockById(UUID id);
}
