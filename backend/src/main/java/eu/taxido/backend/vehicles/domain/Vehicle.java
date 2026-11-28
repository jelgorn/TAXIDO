package eu.taxido.backend.vehicles.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.UUID;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "vehicle", schema = "taxido")
public class Vehicle {
    public enum Category {
        ECONOMY(4), BUSINESS(4), FIRST_CLASS(3), XX7(7);
        private final int maxPassengers;
        Category(int maxPassengers) { this.maxPassengers=maxPassengers; }
    }
    public enum Approval { PENDING, APPROVED, REJECTED, SUSPENDED }

    @Id private UUID id;
    @Column(length=80) private String color;
    public String color(){return color;}
    public void color(String color,Instant now){this.color=color;this.updatedAt=now.truncatedTo(ChronoUnit.MICROS);}
    @Column(name="registration_number", nullable=false, unique=true, length=10, updatable=false) private String registrationNumber;
    @Column(nullable=false, length=100, updatable=false) private String brand;
    @Column(nullable=false, length=100, updatable=false) private String model;
    @Column(name="passenger_capacity", nullable=false, updatable=false) private int passengerCapacity;
    @Enumerated(EnumType.STRING) @Column(nullable=false, length=16, updatable=false) private Category category;
    @Enumerated(EnumType.STRING) @Column(name="approval_status", nullable=false, length=16) private Approval approval;
    @Column(nullable=false) private boolean active;
    @Column(name="approved_by") private UUID approvedBy;
    @Column(name="approved_at") private Instant approvedAt;
    @Column(name="created_at", nullable=false, updatable=false) private Instant createdAt;
    @Column(name="updated_at", nullable=false) private Instant updatedAt;

    protected Vehicle() { }

    public Vehicle(String plate, String brand, String model, int capacity, Category category, Instant now) {
        this.registrationNumber = normalizePlate(plate);
        if (!validText(brand) || !validText(model) || capacity<1 || capacity>8 || category==null) {
            throw new IllegalArgumentException("Vehicle data is invalid.");
        }
        this.id=UUID.randomUUID();
        this.brand=brand.strip(); this.model=model.strip(); this.passengerCapacity=capacity; this.category=category;
        this.approval=Approval.PENDING; this.active=false;
        this.createdAt=now.truncatedTo(ChronoUnit.MICROS); this.updatedAt=createdAt;
    }

    public static String normalizePlate(String plate) {
        String normalized=plate==null ? "" : plate.strip().replace(" ", "").replace("-", "");
        if (!normalized.matches("[A-Za-z0-9]{5,10}")) throw new IllegalArgumentException("Registration number is invalid.");
        return normalized.toUpperCase(Locale.ROOT);
    }

    private static boolean validText(String value) {
        return value!=null && !value.strip().isEmpty() && value.strip().length()<=100 && value.strip().matches("[^\\p{Cc}]+");
    }

    public void approve(UUID actor, Instant now) {
        if (approval!=Approval.APPROVED) {
            approval=Approval.APPROVED; approvedBy=actor; approvedAt=now.truncatedTo(ChronoUnit.MICROS); updatedAt=approvedAt;
        }
    }
    public void suspend(Instant now) {
        approval=Approval.SUSPENDED; updatedAt=now.truncatedTo(ChronoUnit.MICROS);
    }
    public void reject(Instant now) {
        approval=Approval.REJECTED; updatedAt=now.truncatedTo(ChronoUnit.MICROS);
    }
    public void setActive(boolean value, Instant now) {
        if (active!=value) { active=value; updatedAt=now.truncatedTo(ChronoUnit.MICROS); }
    }
    public UUID id() { return id; }
    public String registrationNumber() { return registrationNumber; }
    public String brand() { return brand; }
    public String model() { return model; }
    public int passengerCapacity() { return passengerCapacity; }
    public int servicePassengerCapacity() { return Math.min(passengerCapacity,category.maxPassengers); }
    public Category category() { return category; }
    public Approval approval() { return approval; }
    public boolean active() { return active; }
    public Instant createdAt() { return createdAt; }
    public Instant updatedAt() { return updatedAt; }
    @Override public String toString() { return "Vehicle[id="+id+"]"; }
}
