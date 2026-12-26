package eu.taxido.backend.drivers.application;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.drivers.domain.Driver;
import eu.taxido.backend.drivers.domain.DriverVehicleAssignment;
import eu.taxido.backend.drivers.repository.DriverRepository;
import eu.taxido.backend.drivers.repository.DriverAuditRepository;
import eu.taxido.backend.drivers.repository.DriverVehicleAssignmentRepository;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.drivers.repository.OperationalContextLock;
import eu.taxido.backend.vehicles.application.VehicleService;
import eu.taxido.backend.vehicles.application.VehicleView;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true)
public class DriverService {
    private final DriverRepository drivers;
    private final DriverVehicleAssignmentRepository assignments;
    private final VehicleService vehicles;
    private final IdentityAccountAccess accounts;
    private final Clock clock;
    private final EntityManager entityManager;
    private final DriverAuditRepository audit;
    private final OperationalContextLock contextLock;
    private final DriverRideCapacity rideCapacity;
    public DriverService(DriverRepository drivers, DriverVehicleAssignmentRepository assignments,
                         VehicleService vehicles, IdentityAccountAccess accounts, Clock clock, EntityManager entityManager,
                         DriverAuditRepository audit,OperationalContextLock contextLock,DriverRideCapacity rideCapacity) {
        this.drivers=drivers; this.assignments=assignments; this.vehicles=vehicles; this.accounts=accounts; this.clock=clock;
        this.entityManager=entityManager;
        this.audit=audit;
        this.contextLock=contextLock;
        this.rideCapacity=rideCapacity;
    }

    /** Dispatch readers coexist; assignment writers hold the exclusive lock. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void lockDispatchContext() { contextLock.shared(); }

    @Transactional
    public DriverView create(UUID accountId) {
        UUID actor=accounts.requireAdministrator(); accounts.lockDriverAccount(accountId);
        if (drivers.findByAccountId(accountId).isPresent()) throw conflict("DRIVER_EXISTS", "Driver profile already exists.");
        var driver=drivers.saveAndFlush(new Driver(accountId, clock.instant()));
        audit.append(driver.id(),"CREATE",null,driver.approval().name(),null,false,actor,clock.instant(),null,null,null);
        return view(driver);
    }
    @Transactional
    public DriverView onboard(UUID accountId) {
        accounts.provisionDriverRole(accountId);
        return create(accountId); // Same transaction: role, profile and both audits commit or roll back together.
    }
    /** Self-registration creates the usual PENDING profile; an existing profile keeps its state. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public UUID registerSelf(UUID accountId) {
        accounts.grantRegisteredDriverRole(accountId);
        var existing=drivers.findByAccountId(accountId);
        if (existing.isPresent()) return existing.get().id();
        var driver=drivers.saveAndFlush(new Driver(accountId, clock.instant()));
        record(driver,"CREATE",null,false,accountId,null,null,null);
        return driver.id();
    }
    @Transactional
    public DriverView approve(UUID id) {
        UUID actor=accounts.requireAdministrator(); var driver=lock(id);
        if (actor.equals(driver.accountId())) throw new IdentityException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Self approval is forbidden.");
        accounts.requireActiveDriver(driver.accountId());
        if (driver.approval()==Driver.Approval.APPROVED) return view(driver);
        String before=driver.approval().name(); boolean online=driver.online();
        driver.approve(actor, clock.instant()); drivers.flush();
        record(driver,"APPROVE",before,online,actor,null,null,null); return view(driver);
    }
    @Transactional
    public DriverView suspend(UUID id) {
        return suspend(id,"Administrative suspension.");
    }
    @Transactional
    public DriverView suspend(UUID id,String reason) {
        UUID actor=accounts.requireAdministrator(); requireReason(reason); var driver=lock(id);
        if (driver.approval()==Driver.Approval.SUSPENDED) return view(driver);
        String before=driver.approval().name(); boolean online=driver.online();
        driver.suspend(clock.instant()); drivers.flush();
        record(driver,"SUSPEND",before,online,actor,reason.strip(),null,null); return view(driver);
    }
    @Transactional
    public DriverView reject(UUID id,String reason) {
        UUID actor=accounts.requireAdministrator(); requireReason(reason); var driver=lock(id);
        if (driver.approval()==Driver.Approval.APPROVED) throw conflict("INVALID_DRIVER_TRANSITION","Suspend an approved driver instead of rejecting it.");
        if (driver.approval()==Driver.Approval.REJECTED) return view(driver);
        String before=driver.approval().name(); boolean online=driver.online();
        driver.reject(clock.instant()); drivers.flush();
        record(driver,"REJECT",before,online,actor,reason.strip(),null,null); return view(driver);
    }
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public DriverView setOnline(UUID id, boolean online) {
        UUID actor=accounts.requireAdministrator(); var driver=lock(id);
        return changeOnline(driver,online,actor);
    }
    /** Self-service locks Account before Driver, like Dispatch and administrative eligibility writers. */
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public DriverView setOwnOnline(boolean online) {
        UUID actor=accounts.requireAuthenticatedAccount();
        // NO KEY UPDATE serializes Identity writers without blocking audit actor FK checks.
        accounts.lockExistingAccountForDispatch(actor);
        accounts.requireAuthenticatedAccount(); accounts.requireActiveDriver(actor);
        var own=drivers.findByAccountId(actor).orElseThrow(() -> missing("DRIVER_NOT_FOUND", "Driver profile has not been created."));
        var driver=drivers.lockById(own.id()).orElseThrow(() -> missing("DRIVER_NOT_FOUND", "Driver profile has not been created."));
        entityManager.refresh(driver,LockModeType.PESSIMISTIC_WRITE);
        accounts.requireAuthenticatedAccount(); accounts.requireActiveDriver(actor);
        return changeOnline(driver,online,actor);
    }
    private DriverView changeOnline(Driver driver,boolean online,UUID actor) {
        // ACCEPT and terminal writers hold the same driver lock until capacity commits.
        if (driver.online()!=online && rideCapacity.hasActiveReservation(driver.id())) {
            throw conflict("DRIVER_ACTIVE_RESERVATION","Availability cannot change during an active reservation.");
        }
        if (online) {
            accounts.requireActiveDriver(driver.accountId());
            if (driver.approval()!=Driver.Approval.APPROVED) throw conflict("DRIVER_NOT_APPROVED", "Driver is not approved.");
        }
        if (driver.online()==online) return view(driver);
        boolean before=driver.online();
        driver.setOnline(online, clock.instant()); drivers.flush();
        record(driver,"ONLINE_CHANGED",driver.approval().name(),before,actor,null,null,null); return view(driver);
    }
    /** Location writes share the existing Account -> Driver order and recheck live permissions after waiting. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public UUID lockOwnLocationDriver() {
        UUID actor=accounts.requireAuthenticatedAccount();accounts.lockExistingAccountForDispatch(actor);
        accounts.requireAuthenticatedAccount();accounts.requireActiveDriver(actor);
        var own=drivers.findByAccountId(actor).orElseThrow(()->missing("DRIVER_NOT_FOUND","Driver profile has not been created."));
        var driver=drivers.lockById(own.id()).orElseThrow(()->missing("DRIVER_NOT_FOUND","Driver profile has not been created."));
        entityManager.refresh(driver,LockModeType.PESSIMISTIC_WRITE);
        accounts.requireAuthenticatedAccount();accounts.requireActiveDriver(actor);
        if(driver.approval()!=Driver.Approval.APPROVED || !driver.online()) throw conflict("DRIVER_NOT_ELIGIBLE","An approved online driver is required for location updates.");
        return driver.id();
    }
    @Transactional
    public AssignedVehicleView assignVehicle(UUID driverId, UUID vehicleId) {
        UUID actor=accounts.requireAdministrator(); contextLock.exclusive(); var driver=lock(driverId);
        accounts.requireActiveDriver(driver.accountId());
        var vehicle=vehicles.lockForAdministrativeAssignment(vehicleId);
        if (driver.approval()!=Driver.Approval.APPROVED || !vehicle.eligible()) {
            throw conflict("ASSIGNMENT_NOT_ELIGIBLE", "Approved driver and active approved vehicle are required.");
        }
        if (assignments.findByDriverIdAndEndedAtIsNull(driverId).isPresent()
                || assignments.existsByVehicleIdAndEndedAtIsNull(vehicleId)) {
            throw conflict("ACTIVE_ASSIGNMENT_EXISTS", "Driver or vehicle already has an active assignment.");
        }
        var assignment=assignments.saveAndFlush(new DriverVehicleAssignment(driverId, vehicleId, actor, clock.instant()));
        record(driver,"ASSIGN_VEHICLE",driver.approval().name(),driver.online(),actor,null,vehicleId,assignment.id());
        return assignmentView(assignment, vehicle);
    }
    @Transactional
    public void endAssignment(UUID driverId) {
        UUID actor=accounts.requireAdministrator(); contextLock.exclusive(); var driver=lock(driverId);
        var assignment=assignments.findByDriverIdAndEndedAtIsNull(driverId)
                .orElseThrow(() -> missing("ACTIVE_VEHICLE_NOT_FOUND", "No active vehicle assignment exists."));
        vehicles.lockForAdministrativeAssignment(assignment.vehicleId());
        assignment.end(actor, clock.instant()); assignments.flush();
        audit.append(driver.id(),"END_ASSIGNMENT",driver.approval().name(),driver.approval().name(),driver.online(),driver.online(),
                actor,assignment.endedAt(),null,assignment.vehicleId(),assignment.id());
    }

    public DriverView me(UUID accountId) { return view(own(accountId)); }
    public UUID currentDriverId() {return own(accounts.requireAuthenticatedAccount()).id();}
    public DriverView administration(UUID id) {
        accounts.requireAdministrator();
        return view(drivers.findById(id).orElseThrow(() -> missing("DRIVER_NOT_FOUND","Driver was not found.")));
    }
    public List<DriverAuditView> administrationHistory(UUID id) {
        administration(id); return audit.history(id);
    }
    public List<AssignedVehicleView> ownVehicles(UUID accountId) {
        var driver=own(accountId);
        return assignments.findByDriverIdOrderByAssignedAtAscIdAsc(driver.id()).stream()
                .map(a -> assignmentView(a, vehicles.get(a.vehicleId()))).toList();
    }
    public VehicleView ownActiveVehicle(UUID accountId) {
        return ownActiveVehicleIfAssigned(accountId)
                .orElseThrow(() -> missing("ACTIVE_VEHICLE_NOT_FOUND", "No active vehicle assignment exists."));
    }

    public Optional<VehicleView> ownActiveVehicleIfAssigned(UUID accountId) {
        var driver=own(accountId);
        return assignments.findByDriverIdAndEndedAtIsNull(driver.id()).map(assignment -> vehicles.get(assignment.vehicleId()));
    }
    /** Basic readiness read only. Dispatch must later recheck and reserve occupancy separately. */
    public DriverEligibility eligibility(UUID driverId) {
        var found=drivers.findById(driverId);
        if (found.isEmpty()) return new DriverEligibility(driverId, false, false, false, false, null, false, false, false);
        var driver=found.get();
        boolean accountEligible=accounts.isActiveDriver(driver.accountId());
        boolean approved=driver.approval()==Driver.Approval.APPROVED;
        var active=assignments.findByDriverIdAndEndedAtIsNull(driverId);
        var vehicle=active.map(a -> vehicles.eligibility(a.vehicleId()));
        return new DriverEligibility(driverId, true, accountEligible, approved, driver.online(),
                active.map(DriverVehicleAssignment::vehicleId).orElse(null),
                vehicle.map(VehicleService.VehicleEligibility::approved).orElse(false),
                vehicle.map(VehicleService.VehicleEligibility::active).orElse(false),
                accountEligible && approved && driver.online() && vehicle.map(VehicleService.VehicleEligibility::eligible).orElse(false));
    }
    private Driver own(UUID accountId) {
        accounts.requireActiveDriver(accountId);
        return drivers.findByAccountId(accountId).orElseThrow(() -> missing("DRIVER_NOT_FOUND", "Driver profile has not been created."));
    }
    /** Accepted-ride contact reads require today's live DRIVER role and approval, independent of online/assignment. */
    public java.util.Optional<UUID> currentApprovedDriver() {
        UUID actor=accounts.requireAuthenticatedAccount();accounts.requireActiveDriver(actor);
        return drivers.findByAccountId(actor).filter(d->d.approval()==Driver.Approval.APPROVED).map(Driver::id);
    }
    /** Accepted ride privacy gate: today's approval/role and the sample's live source session. */
    public boolean authorizedRideLocationSource(UUID driverId,UUID sessionId) {
        return drivers.findById(driverId).filter(d->d.approval()==Driver.Approval.APPROVED)
                .filter(d->accounts.activeDriverSession(d.accountId(),sessionId)).isPresent();
    }
    /** Trusted detached context. Online/eligible never means unoccupied ride capacity. */
    public DispatchCandidate dispatchCandidate(UUID id) {
        var found=drivers.findById(id);
        if(found.isEmpty()) return new DispatchCandidate(id,null,null,null,null,false);
        var d=found.get();var assignment=assignments.findByDriverIdAndEndedAtIsNull(id);
        if(assignment.isEmpty()) return new DispatchCandidate(id,d.accountId(),null,null,null,false);
        var a=assignment.get();var v=vehicles.get(a.vehicleId());
        return new DispatchCandidate(id,d.accountId(),v.vehicleId(),a.id(),v.category(),
                accounts.isActiveDriver(d.accountId()) && d.approval()==Driver.Approval.APPROVED && d.online()
                        && v.eligible());
    }
    /** Caller already holds the operational context lock, sorted Accounts and Booking; never acquire an Account here. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public DispatchCandidate lockForDispatch(UUID id,String category) {
        var driver=drivers.lockById(id).orElseThrow(()->missing("DRIVER_NOT_FOUND","Driver was not found."));
        entityManager.refresh(driver,LockModeType.PESSIMISTIC_WRITE);
        var assignment=assignments.findByDriverIdAndEndedAtIsNull(id).orElseThrow(()->conflict("DRIVER_NOT_ELIGIBLE","An active vehicle assignment is required."));
        vehicles.lockForDispatch(assignment.vehicleId());
        var candidate=dispatchCandidate(id);
        if(!candidate.eligible() || !category.equals(candidate.category())) throw conflict("DRIVER_NOT_ELIGIBLE","Driver and vehicle are not eligible for this offer.");
        return candidate;
    }
    public record DispatchCandidate(UUID driverId,UUID accountId,UUID vehicleId,UUID assignmentId,String category,boolean eligible) { }
    /** Arrival and START use the accepted reservation, not today's administrative vehicle assignment or online flag.
     * Caller holds the driver's Account and Booking; never acquire an earlier lock here. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public boolean lockForBookingAction(UUID id) {
        var driver=drivers.lockById(id).orElseThrow(()->missing("DRIVER_NOT_FOUND","Driver was not found."));
        entityManager.refresh(driver,LockModeType.PESSIMISTIC_WRITE);
        if(driver.approval()!=Driver.Approval.APPROVED) throw conflict("DRIVER_NOT_ELIGIBLE","An approved driver is required for this booking action.");
        return driver.online();
    }
    public UUID accountOf(UUID id) {
        return drivers.accountIdFor(id).orElseThrow(()->missing("DRIVER_NOT_FOUND","Driver was not found."));
    }
    /** Incident end of a ride: the Driver may be suspended or offline. Caller holds the driver's Account and Booking. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void lockForIncident(UUID id) {
        var driver=drivers.lockById(id).orElseThrow(()->missing("DRIVER_NOT_FOUND","Driver was not found."));
        entityManager.refresh(driver,LockModeType.PESSIMISTIC_WRITE);
    }
    /** After an incident the Driver returns online only by their own action. Call once the reservation is released. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void takeOfflineAfterIncident(UUID id,UUID actor) {
        changeOnline(drivers.lockById(id).orElseThrow(()->missing("DRIVER_NOT_FOUND","Driver was not found.")),false,actor);
    }
    private Driver lock(UUID id) {
        UUID accountId=drivers.accountIdFor(id).orElseThrow(() -> missing("DRIVER_NOT_FOUND", "Driver was not found."));
        accounts.lockExistingAccount(accountId);
        var driver=drivers.lockById(id).orElseThrow(() -> missing("DRIVER_NOT_FOUND", "Driver was not found."));
        entityManager.refresh(driver, LockModeType.PESSIMISTIC_WRITE);
        return driver;
    }
    private DriverView view(Driver d) {
        return new DriverView(d.id(), d.accountId(), d.approval().name(), d.online(), d.approvedAt(), d.createdAt(), d.updatedAt());
    }
    private void record(Driver driver,String operation,String before,boolean oldOnline,UUID actor,String reason,UUID vehicle,UUID assignment) {
        audit.append(driver.id(),operation,before,driver.approval().name(),oldOnline,driver.online(),actor,clock.instant(),reason,vehicle,assignment);
    }
    private void requireReason(String reason) {
        if (reason==null || reason.strip().isEmpty() || reason.strip().length()>500 || !reason.strip().matches("[^\\p{Cc}]+")) {
            throw new DriverException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","A valid administrative reason is required.");
        }
    }
    private AssignedVehicleView assignmentView(DriverVehicleAssignment assignment, VehicleView vehicle) {
        return new AssignedVehicleView(assignment.id(), vehicle, assignment.assignedAt(), assignment.endedAt());
    }
    private DriverException conflict(String code, String message) { return new DriverException(HttpStatus.CONFLICT, code, message); }
    private DriverException missing(String code, String message) { return new DriverException(HttpStatus.NOT_FOUND, code, message); }
    public record DriverEligibility(UUID driverId, boolean exists, boolean accountEligible, boolean approved,
            boolean online, UUID activeVehicleId, boolean vehicleApproved, boolean vehicleActive, boolean eligible) { }
}
