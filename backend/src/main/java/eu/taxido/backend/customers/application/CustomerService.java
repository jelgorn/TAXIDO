package eu.taxido.backend.customers.application;

import java.time.Clock;
import java.util.UUID;

import eu.taxido.backend.customers.domain.Customer;
import eu.taxido.backend.customers.repository.CustomerRepository;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

@Service
@Transactional(readOnly = true)
public class CustomerService {

    private final CustomerRepository customers;
    private final IdentityAccountAccess accounts;
    private final Clock clock;

    public CustomerService(CustomerRepository customers, IdentityAccountAccess accounts, Clock clock) {
        this.customers = customers;
        this.accounts = accounts;
        this.clock = clock;
    }

    public CustomerProfile get(UUID accountId) {
        accounts.requireActiveCustomer(accountId);
        return profile(requireProfile(accountId));
    }

    @Transactional
    public Creation create(UUID accountId, String firstName, String lastName, String phone, String language) {
        accounts.lockActiveCustomer(accountId);
        var existing = customers.findByAccountId(accountId);
        if (existing.isPresent()) return new Creation(profile(existing.get()), false);
        var created = customers.saveAndFlush(new Customer(accountId, firstName, lastName, phone, language, clock.instant()));
        return new Creation(profile(created), true);
    }

    @Transactional
    public CustomerProfile update(UUID accountId, String firstName, String lastName, String phone, String language) {
        accounts.lockActiveCustomer(accountId);
        var customer = requireProfile(accountId);
        customer.update(firstName == null ? customer.firstName() : firstName,
                lastName == null ? customer.lastName() : lastName,
                phone == null ? customer.phoneNumber() : phone,
                language == null ? customer.preferredLanguage() : language, clock.instant());
        customers.flush();
        return profile(customer);
    }

    // Trusted in-process application boundary for a future Booking module, not an arbitrary-ID HTTP API.
    public boolean exists(UUID accountId) { return customers.existsByAccountId(accountId); }

    /** Current live customer identity, without exposing Identity internals to Bookings. */
    public UUID currentAccountId() {
        UUID account=accounts.requireAuthenticatedAccount();accounts.requireActiveCustomer(account);return account;
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public UUID lockCurrentAccountForBooking() {
        UUID account=currentAccountId();accounts.lockActiveCustomer(account);currentAccountId();return account;
    }

    public boolean isActive(UUID accountId) {
        return accounts.isActiveCustomer(accountId) && exists(accountId);
    }

    public BookingCustomerDetails requireActiveCustomer(UUID accountId) {
        var customer = get(accountId);
        return new BookingCustomerDetails(customer.customerId(), accountId, customer.firstName(), customer.lastName(),
                customer.phoneNumber(), customer.preferredLanguage());
    }

    private Customer requireProfile(UUID accountId) {
        return customers.findByAccountId(accountId).orElseThrow(CustomerException::new);
    }

    private CustomerProfile profile(Customer customer) {
        return new CustomerProfile(customer.id(), customer.accountId(), customer.firstName(), customer.lastName(),
                customer.phoneNumber(), customer.preferredLanguage(), customer.createdAt(), customer.updatedAt());
    }

    public record Creation(CustomerProfile profile, boolean created) { }
}
