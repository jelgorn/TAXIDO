package eu.taxido.backend.customers.repository;

import java.util.Optional;
import java.util.UUID;

import eu.taxido.backend.customers.domain.Customer;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CustomerRepository extends JpaRepository<Customer, UUID> {
    Optional<Customer> findByAccountId(UUID accountId);
    boolean existsByAccountId(UUID accountId);
}
