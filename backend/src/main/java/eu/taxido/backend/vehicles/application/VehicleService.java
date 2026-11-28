package eu.taxido.backend.vehicles.application;

import java.time.Clock;
import java.util.UUID;
import java.util.List;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.vehicles.domain.Vehicle;
import eu.taxido.backend.vehicles.repository.VehicleRepository;
import eu.taxido.backend.vehicles.repository.VehicleAuditRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true)
public class VehicleService {
    private final VehicleRepository vehicles;
    private final IdentityAccountAccess accounts;
    private final Clock clock;
    private final EntityManager entityManager;
    private final VehicleAuditRepository audit;
    public VehicleService(VehicleRepository vehicles, IdentityAccountAccess accounts, Clock clock, EntityManager entityManager,
                          VehicleAuditRepository audit) {
        this.vehicles=vehicles; this.accounts=accounts; this.clock=clock;
        this.entityManager=entityManager;
        this.audit=audit;
    }

    @Transactional
    public VehicleView create(String plate,String brand,String model,int capacity,Vehicle.Category category,String color){
        var vehicle=create(plate,brand,model,capacity,category);
        if(color!=null)color(vehicle.vehicleId(),color);
        return get(vehicle.vehicleId());
    }
    @Transactional
    public VehicleView create(String plate, String brand, String model, int capacity, Vehicle.Category category) {
        UUID actor=accounts.requireAdministrator();
        var vehicle=new Vehicle(plate, brand, model, capacity, category, clock.instant());
        if (vehicles.existsByRegistrationNumber(vehicle.registrationNumber())) {
            throw new VehicleException(HttpStatus.CONFLICT, "VEHICLE_EXISTS", "A vehicle with this registration number already exists.");
        }
        var saved=vehicles.saveAndFlush(vehicle);
        audit.append(saved.id(),"CREATE",null,saved.approval().name(),null,false,actor,clock.instant(),null);
        return view(saved);
    }

    @Transactional
    public VehicleView approve(UUID id) {
        UUID actor=accounts.requireAdministrator();
        var vehicle=lock(id);
        if (vehicle.approval()==Vehicle.Approval.APPROVED) return view(vehicle);
        String before=vehicle.approval().name(); boolean active=vehicle.active();
        vehicle.approve(actor, clock.instant()); vehicles.flush();
        record(vehicle,"APPROVE",before,active,actor,null); return view(vehicle);
    }
    @Transactional
    public VehicleView suspend(UUID id) {
        return suspend(id,"Administrative suspension.");
    }
    @Transactional
    public VehicleView suspend(UUID id,String reason) {
        UUID actor=accounts.requireAdministrator(); requireReason(reason); var vehicle=lock(id);
        if (vehicle.approval()==Vehicle.Approval.SUSPENDED) return view(vehicle);
        String before=vehicle.approval().name(); boolean active=vehicle.active();
        vehicle.suspend(clock.instant()); vehicles.flush();
        record(vehicle,"SUSPEND",before,active,actor,reason.strip()); return view(vehicle);
    }
    @Transactional
    public VehicleView reject(UUID id,String reason) {
        UUID actor=accounts.requireAdministrator(); requireReason(reason); var vehicle=lock(id);
        if (vehicle.approval()==Vehicle.Approval.APPROVED) throw new VehicleException(HttpStatus.CONFLICT,"INVALID_VEHICLE_TRANSITION","Suspend an approved vehicle instead of rejecting it.");
        if (vehicle.approval()==Vehicle.Approval.REJECTED) return view(vehicle);
        String before=vehicle.approval().name(); boolean active=vehicle.active();
        vehicle.reject(clock.instant()); vehicles.flush();
        record(vehicle,"REJECT",before,active,actor,reason.strip()); return view(vehicle);
    }
    @Transactional
    public VehicleView setActive(UUID id, boolean active) {
        UUID actor=accounts.requireAdministrator(); var vehicle=lock(id);
        if (vehicle.active()==active) return view(vehicle);
        boolean before=vehicle.active();
        vehicle.setActive(active, clock.instant()); vehicles.flush();
        record(vehicle,"ACTIVITY_CHANGED",vehicle.approval().name(),before,actor,null); return view(vehicle);
    }
    public VehicleView get(UUID id) { return view(vehicles.findById(id).orElseThrow(this::missing)); }
    /** Trusted fulfillment read; the caller supplies the vehicle from an accepted ACTIVE reservation. */
    public java.util.Optional<VehicleIdentification> fulfillmentIdentification(UUID id) {
        return vehicles.findById(id).map(v->new VehicleIdentification(v.id(),v.registrationNumber(),v.brand(),v.model(),v.category().name()));
    }
    @Transactional
    public void color(UUID id,String color){
        accounts.requireAdministrator();
        if(color==null || color.isBlank() || color.strip().length()>80 || color.codePoints().anyMatch(Character::isISOControl))throw new VehicleException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","A valid vehicle color is required.");
        lock(id).color(color.strip(),clock.instant());vehicles.flush();
    }
    public VehicleView administration(UUID id) { accounts.requireAdministrator(); return get(id); }
    public List<VehicleAuditView> administrationHistory(UUID id) { administration(id); return audit.history(id); }
    public VehicleEligibility eligibility(UUID id) {
        return vehicles.findById(id).map(v -> new VehicleEligibility(id, true, v.approval()==Vehicle.Approval.APPROVED,
                v.active(), v.active() && v.approval()==Vehicle.Approval.APPROVED))
                .orElse(new VehicleEligibility(id, false, false, false, false));
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public VehicleView lockForAdministrativeAssignment(UUID id) {
        accounts.requireAdministrator(); return view(lock(id));
    }
    /** Trusted resource lock after the use case's earlier context/Accounts/Booking/Driver locks. No state mutation. */
    @Transactional(propagation=Propagation.MANDATORY)
    public VehicleView lockForDispatch(UUID id) {return view(lock(id));}
    private Vehicle lock(UUID id) {
        var vehicle=vehicles.lockById(id).orElseThrow(this::missing);
        entityManager.refresh(vehicle, LockModeType.PESSIMISTIC_WRITE);
        return vehicle;
    }
    private VehicleException missing() { return new VehicleException(HttpStatus.NOT_FOUND, "VEHICLE_NOT_FOUND", "Vehicle was not found."); }
    private VehicleView view(Vehicle v) {
        return new VehicleView(v.id(), v.registrationNumber(), v.brand(), v.model(), v.servicePassengerCapacity(),
                v.category().name(), v.approval().name(), v.active(), v.createdAt(), v.updatedAt(),v.color());
    }
    private void record(Vehicle v,String operation,String before,boolean oldActive,UUID actor,String reason) {
        audit.append(v.id(),operation,before,v.approval().name(),oldActive,v.active(),actor,clock.instant(),reason);
    }
    private void requireReason(String reason) {
        if (reason==null || reason.strip().isEmpty() || reason.strip().length()>500 || !reason.strip().matches("[^\\p{Cc}]+")) {
            throw new VehicleException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","A valid administrative reason is required.");
        }
    }
    public record VehicleEligibility(UUID vehicleId, boolean exists, boolean approved, boolean active, boolean eligible) { }
}
