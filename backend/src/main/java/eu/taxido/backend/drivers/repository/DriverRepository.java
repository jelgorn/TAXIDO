package eu.taxido.backend.drivers.repository;

import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.drivers.domain.Driver;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface DriverRepository extends JpaRepository<Driver, UUID> {
    Optional<Driver> findByAccountId(UUID accountId);
    @Query("select d.accountId from Driver d where d.id=:id")
    Optional<UUID> accountIdFor(UUID id);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from Driver d where d.id=:id")
    Optional<Driver> lockById(UUID id);
}
