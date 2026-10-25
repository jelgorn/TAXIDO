package eu.taxido.backend.fleet.application;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.fleet.domain.Fleet;
import eu.taxido.backend.fleet.domain.FleetMembership;
import eu.taxido.backend.fleet.domain.FleetMembership.Role;
import eu.taxido.backend.fleet.domain.FleetAffiliation;
import eu.taxido.backend.fleet.domain.FleetAffiliation.Resource;
import eu.taxido.backend.fleet.repository.FleetRepository;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

@Service
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class FleetService {
    private final FleetRepository fleets;
    private final FleetPolicy policy;
    private final IdentityAccountAccess accounts;
    private final FleetResources resources;
    private final Clock clock;
    public FleetService(FleetRepository fleets,FleetPolicy policy,IdentityAccountAccess accounts,FleetResources resources,Clock clock) {
        this.fleets=fleets;this.policy=policy;this.accounts=accounts;this.resources=resources;this.clock=clock;
    }
    @Transactional public Fleet create(String name) {
        UUID actor=accounts.requireAdministrator();
        if(name==null || name.strip().isEmpty() || name.strip().length()>160 || !name.strip().matches("[^\\p{Cc}]+")) throw invalid();
        UUID id=UUID.randomUUID();Instant now=now();fleets.create(id,name.strip(),now);
        fleets.audit(id,"CREATE",id,null,"INACTIVE",actor,now,null);return fleets.fleet(id).orElseThrow();
    }
    public Fleet get(UUID id) { return policy.requireScope(id); }
    public FleetPage<Fleet> list(int page,int size) {
        int offset=offset(page,size);UUID actor=accounts.requireAuthenticatedAccount();
        return page(fleets.fleets(actor,accounts.isAdministrator(),offset,size+1),page,size);
    }
    @Transactional public Fleet activity(UUID id,boolean active,String reason) {
        accounts.requireAdministrator();policy.lockContext();UUID actor=accounts.requireAdministrator();var fleet=policy.requireScope(id);
        if(!active) reason=reason(reason);
        if(fleet.active()==active) return fleet;
        Instant now=now();fleets.activity(id,active,now);
        fleets.audit(id,active?"ACTIVATE":"DEACTIVATE",id,fleet.active()?"ACTIVE":"INACTIVE",active?"ACTIVE":"INACTIVE",actor,now,reason);
        return fleets.fleet(id).orElseThrow();
    }
    @Transactional public FleetMembership grantManager(UUID fleet,UUID account) {
        accounts.requireAdministrator();policy.lockContext();UUID actor=accounts.requireAdministrator();policy.requireScope(fleet);accounts.lockVerifiedAccount(account);
        var previous=fleets.currentMember(fleet,account);Instant now=now();
        if(previous.isPresent() && previous.get().role()==Role.MANAGER) return previous.get();
        previous.ifPresent(m->fleets.endMember(m.membershipId(),actor,now));
        var member=fleets.addMember(fleet,account,Role.MANAGER,actor,now);
        fleets.audit(fleet,"MANAGER_GRANTED",account,previous.map(m->m.role().name()).orElse(null),"MANAGER",actor,now,null);
        return member;
    }
    @Transactional public void revokeManager(UUID fleet,UUID account,String reason) {
        accounts.requireAdministrator();policy.lockContext();UUID actor=accounts.requireAdministrator();policy.requireScope(fleet);reason=reason(reason);
        var member=fleets.currentMember(fleet,account).filter(m->m.role()==Role.MANAGER).orElseThrow(this::missing);
        Instant now=now();fleets.endMember(member.membershipId(),actor,now);
        fleets.audit(fleet,"MANAGER_REVOKED",account,"MANAGER","ENDED",actor,now,reason);
    }
    @Transactional public FleetMembership addMember(UUID fleet,UUID account) {
        writeScope(fleet);UUID actor=accounts.requireAuthenticatedAccount();accounts.lockVerifiedAccount(account);
        if(fleets.currentMember(fleet,account).isPresent()) throw conflict("MEMBERSHIP_EXISTS");
        Instant now=now();var member=fleets.addMember(fleet,account,Role.MEMBER,actor,now);
        fleets.audit(fleet,"MEMBER_ADDED",account,null,"MEMBER",actor,now,null);return member;
    }
    @Transactional public void endMember(UUID fleet,UUID membership,String reason) {
        writeScope(fleet);UUID actor=accounts.requireAuthenticatedAccount();reason=reason(reason);
        var member=fleets.membership(fleet,membership).orElseThrow(this::missing);
        if(member.role()==Role.MANAGER) accounts.requireAdministrator();
        if(member.endedAt()!=null) return;
        Instant now=now();fleets.endMember(membership,actor,now);
        fleets.audit(fleet,member.role()==Role.MANAGER?"MANAGER_REVOKED":"MEMBERSHIP_ENDED",member.accountId(),member.role().name(),"ENDED",actor,now,reason);
    }
    public FleetPage<FleetMembership> members(UUID fleet,boolean history,int page,int size) {
        policy.requireScope(fleet);return page(fleets.members(fleet,history,offset(page,size),size+1),page,size);
    }
    @Transactional public FleetAffiliation affiliate(UUID fleet,Resource type,UUID resource) {
        accounts.requireAdministrator();policy.lockContext();UUID actor=accounts.requireAdministrator();policy.requireScope(fleet);
        if(type==Resource.DRIVER) {var driver=resources.driver(resource);accounts.requireActiveDriver(driver.accountId());}
        else resources.vehicle(resource);
        if(assigned(type,resource)) throw conflict("RESOURCE_ASSIGNED");
        if(fleets.currentFleet(type,resource).isPresent()) throw conflict("AFFILIATION_EXISTS");
        Instant now=now();var affiliation=fleets.affiliate(type,fleet,resource,actor,now);
        fleets.audit(fleet,type.name()+"_ADDED",resource,"UNAFFILIATED","AFFILIATED",actor,now,null);return affiliation;
    }
    @Transactional public void endAffiliation(UUID fleet,Resource type,UUID affiliation,String reason) {
        writeScope(fleet);UUID actor=accounts.requireAuthenticatedAccount();reason=reason(reason);
        var existing=fleets.affiliation(type,fleet,affiliation).orElseThrow(this::missing);
        if(existing.endedAt()!=null) return;
        if(assigned(type,existing.resourceId())) throw conflict("RESOURCE_ASSIGNED");
        Instant now=now();fleets.endAffiliation(type,affiliation,actor,now);
        fleets.audit(fleet,type.name()+"_ENDED",existing.resourceId(),"AFFILIATED","UNAFFILIATED",actor,now,reason);
    }
    public FleetPage<DriverAffiliationView> drivers(UUID fleet,boolean history,int page,int size) {
        policy.requireScope(fleet);
        var rows=fleets.affiliations(Resource.DRIVER,fleet,history,offset(page,size),size+1);
        return page(rows.stream().map(a->new DriverAffiliationView(a,a.endedAt()==null?resources.driver(a.resourceId()):null)).toList(),page,size);
    }
    public FleetPage<VehicleAffiliationView> vehicles(UUID fleet,boolean history,int page,int size) {
        policy.requireScope(fleet);
        var rows=fleets.affiliations(Resource.VEHICLE,fleet,history,offset(page,size),size+1);
        return page(rows.stream().map(a->new VehicleAffiliationView(a,a.endedAt()==null?resources.vehicle(a.resourceId()):null)).toList(),page,size);
    }
    public FleetPage<FleetAuditView> audit(UUID fleet,int page,int size) {
        policy.requireScope(fleet);return page(fleets.audit(fleet,offset(page,size),size+1),page,size);
    }
    private boolean assigned(Resource type,UUID id) { return type==Resource.DRIVER?resources.driverAssigned(id):resources.vehicleAssigned(id); }
    private void writeScope(UUID id) { policy.requireScope(id);policy.lockContext();policy.requireScope(id); }
    private int offset(int page,int size) { if(page<0 || page>10000 || size<1 || size>100) throw invalid();return page*size; }
    private <T> FleetPage<T> page(List<T> rows,int page,int size) { return new FleetPage<>(List.copyOf(rows.subList(0,Math.min(size,rows.size()))),page,size,rows.size()>size); }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
    private String reason(String text) {
        if(text==null || text.strip().isEmpty() || text.strip().length()>500 || !text.strip().matches("[^\\p{Cc}]+")) throw invalid();return text.strip();
    }
    private FleetException invalid() { return new FleetException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Request data is invalid."); }
    private FleetException missing() { return new FleetException(HttpStatus.NOT_FOUND,"FLEET_RESOURCE_NOT_FOUND","Fleet resource was not found."); }
    private FleetException conflict(String code) { return new FleetException(HttpStatus.CONFLICT,code,"The requested fleet change conflicts with the current state."); }
    public record DriverAffiliationView(FleetAffiliation affiliation,FleetResources.DriverDetails driver) { }
    public record VehicleAffiliationView(FleetAffiliation affiliation,FleetResources.VehicleDetails vehicle) { }
}
