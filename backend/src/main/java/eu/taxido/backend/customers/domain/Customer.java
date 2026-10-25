package eu.taxido.backend.customers.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "customer_profile", schema = "taxido")
public class Customer {

    @Id
    private UUID id;
    @Column(name = "account_id", nullable = false, unique = true, updatable = false)
    private UUID accountId;
    @Column(name = "first_name", nullable = false, length = 100)
    private String firstName;
    @Column(name = "last_name", nullable = false, length = 100)
    private String lastName;
    @Column(name = "phone_number", nullable = false, length = 16)
    private String phoneNumber;
    @Column(name = "preferred_language", nullable = false, length = 2)
    private String preferredLanguage;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Customer() { }

    public Customer(UUID accountId, String firstName, String lastName, String phoneNumber,
                    String preferredLanguage, Instant now) {
        this.id = UUID.randomUUID();
        this.accountId = accountId;
        this.firstName = firstName;
        this.lastName = lastName;
        this.phoneNumber = phoneNumber;
        this.preferredLanguage = preferredLanguage;
        this.createdAt = now.truncatedTo(ChronoUnit.MICROS);
        this.updatedAt = this.createdAt;
    }

    public void update(String firstName, String lastName, String phoneNumber, String language, Instant now) {
        if (!Objects.equals(this.firstName, firstName) || !Objects.equals(this.lastName, lastName)
                || !Objects.equals(this.phoneNumber, phoneNumber) || !Objects.equals(this.preferredLanguage, language)) {
            this.firstName = firstName;
            this.lastName = lastName;
            this.phoneNumber = phoneNumber;
            this.preferredLanguage = language;
            this.updatedAt = now.truncatedTo(ChronoUnit.MICROS);
        }
    }

    public UUID id() { return id; }
    public UUID accountId() { return accountId; }
    public String firstName() { return firstName; }
    public String lastName() { return lastName; }
    public String phoneNumber() { return phoneNumber; }
    public String preferredLanguage() { return preferredLanguage; }
    public Instant createdAt() { return createdAt; }
    public Instant updatedAt() { return updatedAt; }

    @Override public String toString() { return "Customer[id=" + id + "]"; }
}
