package eu.taxido.backend.drivers.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name="driver_vehicle_assignment", schema="taxido")
public class DriverVehicleAssignment {
    @Id private UUID id;
    @Column(name="driver_id", nullable=false, updatable=false) private UUID driverId;
    @Column(name="vehicle_id", nullable=false, updatable=false) private UUID vehicleId;
    @Column(name="assigned_by", nullable=false, updatable=false) private UUID assignedBy;
    @Column(name="assigned_at", nullable=false, updatable=false) private Instant assignedAt;
    @Column(name="ended_by") private UUID endedBy;
    @Column(name="ended_at") private Instant endedAt;

    protected DriverVehicleAssignment() { }
    public DriverVehicleAssignment(UUID driverId, UUID vehicleId, UUID actor, Instant now) {
        id=UUID.randomUUID(); this.driverId=driverId; this.vehicleId=vehicleId; assignedBy=actor;
        assignedAt=now.truncatedTo(ChronoUnit.MICROS);
    }
    public void end(UUID actor, Instant now) {
        if (endedAt!=null) throw new IllegalStateException("Assignment has already ended.");
        endedBy=actor; endedAt=now.truncatedTo(ChronoUnit.MICROS);
    }
    public UUID id() { return id; }
    public UUID driverId() { return driverId; }
    public UUID vehicleId() { return vehicleId; }
    public Instant assignedAt() { return assignedAt; }
    public Instant endedAt() { return endedAt; }
}
