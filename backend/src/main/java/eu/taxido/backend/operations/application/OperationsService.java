package eu.taxido.backend.operations.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import eu.taxido.backend.bookings.application.BookingException;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.operations.repository.OperationsRepository;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Every read and action checks the live ADMIN role. Every action needs a reason and leaves an audit row. */
@Service
public class OperationsService {
    public enum Action { CANCEL, RELEASE_ASSIGNMENT, RESUME_SEARCH, END_STUCK_RIDE, MARK_REVIEW, RESOLVE_INCIDENT, CAPTURE_HELD, RELEASE_HELD }
    public record Command(Action action,String expectedStatus,UUID incidentId,String reason,String abortReason) { }
    public record Result(String status,UUID correlationId,boolean replayed) { }
    private static final int PAGE=50;
    private final OperationsRepository repository;
    private final RideCommands commands;
    private final IdentityAccountAccess accounts;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final ConcurrentHashMap<String,int[]> budget=new ConcurrentHashMap<>();
    public OperationsService(OperationsRepository repository,RideCommands commands,IdentityAccountAccess accounts,TransactionTemplate transactions,Clock clock) {
        this.repository=repository;this.commands=commands;this.accounts=accounts;this.transactions=transactions;this.clock=clock;
    }
    public Map<String,Object> overview() {read();return repository.overview();}
    public List<Map<String,Object>> rides(String status,String search,int page) {
        read();
        String text=search==null || search.isBlank()?null:search.strip();
        if(text!=null && text.length()>100 || status!=null && !status.matches("ACTIVE|SEARCHING|ASSIGNED|ARRIVED|IN_PROGRESS|COMPLETED|CANCELLED|EXPIRED|ABORTED")) throw invalid();
        UUID id=null;
        if(text!=null && text.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) id=UUID.fromString(text);
        return repository.rides(status,text,id,offset(page),PAGE);
    }
    public Map<String,Object> ride(UUID id) {
        read();
        var ride=repository.rideDetail(id).orElseThrow(this::missing);
        return Map.of("ride",ride,"timeline",repository.timeline(id),"incidents",repository.rideIncidents(id),"audit",repository.auditLog(id,0,PAGE),
                "holds",repository.hold(id));
    }
    public List<Map<String,Object>> holds(String state,int page) {
        read();
        if(!state.matches("OPEN|DECIDED|ALL")) throw invalid();
        return repository.holds(state,offset(page),PAGE);
    }
    public List<Map<String,Object>> incidents(boolean resolved,int page) {read();return repository.incidents(resolved,offset(page),PAGE);}
    public List<Map<String,Object>> payments(String filter,int page) {read();return repository.payments(filter,offset(page),PAGE);}
    public List<Map<String,Object>> audit(int page) {read();return repository.auditLog(null,offset(page),PAGE);}

    public Result act(UUID booking,Command command,String key,UUID correlation) {
        UUID actor=accounts.requireAdministrator();
        limit(actor,"act",30);
        if(key==null || !key.matches("[A-Za-z0-9_-]{16,128}")) throw new OperationsException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","A valid Idempotency-Key is required.");
        String reason=command.reason().strip();
        byte[] keyHash=sha256(key),requestHash=sha256("OPS_V1\n"+booking+"\n"+command.action()+"\n"+command.expectedStatus()+"\n"+command.incidentId()+"\n"+command.abortReason()+"\n"+reason);
        var replay=repository.performed(actor,keyHash);
        if(replay.isPresent()) {
            if(!MessageDigest.isEqual(replay.get().requestHash(),requestHash))
                throw new OperationsException(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT","Idempotency-Key was already used.");
            return new Result(replay.get().result(),replay.get().correlation(),true);
        }
        String before=repository.ride(booking).orElseThrow(this::missing).status();
        try {
            return transactions.execute(tx->{
                perform(booking,command,reason,key);
                var after=repository.ride(booking).orElseThrow(this::missing).status();
                record(actor,booking,command,before,after,reason,"SUCCESS",null,correlation,keyHash,requestHash);
                return new Result(after,correlation,false);
            });
        } catch(OperationsException refused) {
            refuse(actor,booking,command,before,reason,refused.code(),correlation,keyHash,requestHash);throw refused;
        } catch(BookingException refused) {
            refuse(actor,booking,command,before,reason,refused.code(),correlation,keyHash,requestHash);throw refused;
        } catch(DataAccessException refused) {
            refuse(actor,booking,command,before,reason,"OPERATION_CONFLICT",correlation,keyHash,requestHash);
            throw new OperationsException(HttpStatus.CONFLICT,"OPERATION_CONFLICT","The operation conflicts with a concurrent change. Reload the ride.");
        }
    }
    private void perform(UUID booking,Command command,String reason,String key) {
        accounts.requireAdministrator();
        var now=clock.instant().truncatedTo(ChronoUnit.MICROS);
        var ride=repository.ride(booking).orElseThrow(this::missing);
        switch(command.action()) {
            case CANCEL -> commands.cancel(booking,expected(command));
            case RELEASE_ASSIGNMENT -> commands.releaseAssignment(booking,expected(command));
            case RESUME_SEARCH -> commands.resumeSearch(booking);
            case CAPTURE_HELD -> commands.decideHeldPayment(booking,true,reason);
            case RELEASE_HELD -> commands.decideHeldPayment(booking,false,reason);
            case END_STUCK_RIDE -> {
                // Evidence first: an operator may end a ride only when something recorded says it cannot finish normally.
                if(repository.openIncidents(booking).isEmpty())
                    throw new OperationsException(HttpStatus.CONFLICT,"EVIDENCE_REQUIRED","Record an incident for this ride before ending it.");
                if(command.abortReason()==null || !command.abortReason().matches("DRIVER_UNAVAILABLE|VEHICLE_BREAKDOWN|SAFETY_INCIDENT|OPERATIONAL_FAILURE|OTHER")) throw invalid();
                commands.endStuckRide(booking,expected(command),command.abortReason(),reason,key);
            }
            case MARK_REVIEW -> {
                if(command.incidentId()==null) {
                    if(!repository.open(booking,ride.attempt(),"MANUAL_REVIEW","ADMIN",reason,now)) throw stale();
                } else if(!repository.status(incident(booking,command).id(),"REVIEW",null,now)) throw stale();
            }
            case RESOLVE_INCIDENT -> {
                if(command.incidentId()==null) throw invalid();
                if(!repository.status(incident(booking,command).id(),"RESOLVED","ADMIN",now)) throw stale();
            }
        }
    }
    private OperationsRepository.Incident incident(UUID booking,Command command) {
        return repository.lockIncident(command.incidentId()).filter(i->i.bookingId().equals(booking)).orElseThrow(this::missing);
    }
    private String expected(Command command) {
        if(command.expectedStatus()==null) throw invalid();
        return command.expectedStatus();
    }
    private void refuse(UUID actor,UUID booking,Command command,String before,String reason,String code,UUID correlation,byte[] key,byte[] request) {
        transactions.executeWithoutResult(tx->record(actor,booking,command,before,before,reason,"REFUSED",code,correlation,key,request));
    }
    private void record(UUID actor,UUID booking,Command command,String before,String after,String reason,String outcome,String code,
            UUID correlation,byte[] key,byte[] request) {
        repository.audit(new OperationsRepository.Audit(actor,clock.instant().truncatedTo(ChronoUnit.MICROS),booking,
                command.incidentId()!=null && repository.rideIncidents(booking).stream().anyMatch(i->command.incidentId().equals(i.get("id")))?command.incidentId():null,
                command.action().name(),before,after,reason,outcome,code,correlation,key,request));
    }
    private void read() {limit(accounts.requireAdministrator(),"read",240);}
    /** Per administrator and minute, in this single backend instance. */
    private void limit(UUID actor,String kind,int perMinute) {
        int minute=(int)(clock.instant().getEpochSecond()/60);
        var slot=budget.compute(kind+actor,(k,v)->v==null || v[0]!=minute?new int[]{minute,1}:new int[]{minute,v[1]+1});
        if(slot[1]>perMinute) throw new OperationsException(HttpStatus.TOO_MANY_REQUESTS,"RATE_LIMITED","Too many operations requests.");
    }
    private int offset(int page) {if(page<0 || page>10_000) throw invalid();return page*PAGE;}
    private OperationsException invalid() {return new OperationsException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Operations request is invalid.");}
    private OperationsException missing() {return new OperationsException(HttpStatus.NOT_FOUND,"NOT_FOUND","Ride or incident was not found.");}
    private OperationsException stale() {return new OperationsException(HttpStatus.CONFLICT,"INCIDENT_STATE_CONFLICT","The incident changed or already exists.");}
    private static byte[] sha256(String value) {
        try {return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));}
        catch(NoSuchAlgorithmException impossible) {throw new IllegalStateException(impossible);}
    }
}
