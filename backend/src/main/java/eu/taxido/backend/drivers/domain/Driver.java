package eu.taxido.backend.drivers.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name="driver_profile", schema="taxido")
public class Driver {
    public enum Approval { PENDING, APPROVED, REJECTED, SUSPENDED }
    @Id private UUID id;
    @Column(name="account_id", nullable=false, unique=true, updatable=false) private UUID accountId;
    @Enumerated(EnumType.STRING) @Column(name="approval_status", nullable=false, length=16) private Approval approval;
    @Column(nullable=false) private boolean online;
    @Column(name="approved_by") private UUID approvedBy;
    @Column(name="approved_at") private Instant approvedAt;
    @Column(name="created_at", nullable=false, updatable=false) private Instant createdAt;
    @Column(name="updated_at", nullable=false) private Instant updatedAt;

    protected Driver() { }
    public Driver(UUID accountId, Instant now) {
        id=UUID.randomUUID(); this.accountId=accountId; approval=Approval.PENDING; online=false;
        createdAt=now.truncatedTo(ChronoUnit.MICROS); updatedAt=createdAt;
    }
    public void approve(UUID actor, Instant now) {
        if (actor.equals(accountId)) throw new IllegalArgumentException("Self approval is forbidden.");
        if (approval!=Approval.APPROVED) {
            approval=Approval.APPROVED; approvedBy=actor; approvedAt=now.truncatedTo(ChronoUnit.MICROS); touch(approvedAt);
        }
    }
    public void suspend(Instant now) {
        approval=Approval.SUSPENDED; online=false; touch(now);
    }
    public void reject(Instant now) {
        approval=Approval.REJECTED; online=false; touch(now);
    }
    public void setOnline(boolean value, Instant now) {
        if (value && approval!=Approval.APPROVED) throw new IllegalStateException("Driver must be approved before going online.");
        if (online!=value) { online=value; touch(now); }
    }
    private void touch(Instant now) {
        Instant timestamp=now.truncatedTo(ChronoUnit.MICROS);
        if(timestamp.isAfter(updatedAt))updatedAt=timestamp;
    }
    public UUID id() { return id; }
    public UUID accountId() { return accountId; }
    public Approval approval() { return approval; }
    public boolean online() { return online; }
    public Instant approvedAt() { return approvedAt; }
    public Instant createdAt() { return createdAt; }
    public Instant updatedAt() { return updatedAt; }
    @Override public String toString() { return "Driver[id="+id+"]"; }
}
