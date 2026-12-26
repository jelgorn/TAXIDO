package eu.taxido.backend.operations.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import eu.taxido.backend.operations.repository.OperationsRepository;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

/**
 * Compares what the server knows about every unfinished ride with the thresholds, keeps one incident per problem and
 * releases the assignment of a driver who has been gone too long before the ride started. Started rides are only flagged.
 */
@Service
@EnableConfigurationProperties(RecoveryPolicy.class)
public class RideWatch {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(RideWatch.class);
    private static final Set<String> CONDITIONS=Set.of("DRIVER_UNREACHABLE","DRIVER_SUSPENDED","PICKUP_OVERDUE","RIDE_OVERDUE","DRIVER_SIGNAL_LOST","PAYMENT_MISMATCH");
    private final OperationsRepository repository;
    private final RideCommands commands;
    private final RecoveryPolicy policy;
    private final Clock clock;
    /** After a restart nobody could report a location, so silence counts only from the moment the server was back. */
    private final Instant startedAt;
    public RideWatch(OperationsRepository repository,RideCommands commands,RecoveryPolicy policy,Clock clock) {
        this.repository=repository;this.commands=commands;this.policy=policy;this.clock=clock;this.startedAt=clock.instant();
    }
    public void scan() {
        var now=clock.instant().truncatedTo(ChronoUnit.MICROS);
        int stuck=repository.stuckHolds();
        if(stuck>0) LOG.warn("RIDE_HOLD_RELEASE_OVERDUE count={}",stuck);
        for(var release:repository.unreportedSafetyReleases(now.minus(Duration.ofDays(1))))
            repository.open((UUID)release[0],(int)release[1],"DRIVER_SAFETY","DRIVER",null,now);
        // ponytail: one unpaged pass over at most 1000 watched rides; page it if the fleet outgrows that.
        for(var ride:repository.watched(1000)) {
            try {watch(ride,now);}
            catch(RuntimeException failure) {LOG.warn("Ride watch skipped one booking: {}",failure.getClass().getSimpleName());}
        }
    }
    private void watch(OperationsRepository.Ride ride,Instant now) {
        var found=new HashSet<String>();
        boolean waiting=ride.status().equals("ASSIGNED") || ride.status().equals("ARRIVED");
        boolean started=ride.status().equals("IN_PROGRESS");
        if(waiting || started) {
            if("SUSPENDED".equals(ride.driverApproval())) found.add("DRIVER_SUSPENDED");
            if(waiting && silentFor(ride,now,policy.unreachableAfter())) found.add("DRIVER_UNREACHABLE");
            if(started && silentFor(ride,now,policy.signalLostAfter())) found.add("DRIVER_SIGNAL_LOST");
            if(ride.status().equals("ASSIGNED") && older(ride.assignedAt(),now,policy.pickupOverdueAfter())) found.add("PICKUP_OVERDUE");
            if(started && older(ride.startedAt(),now,policy.rideOverdueAfter())) found.add("RIDE_OVERDUE");
        }
        if(paymentMismatch(ride,now)) found.add("PAYMENT_MISMATCH");
        boolean finished=List.of("COMPLETED","CANCELLED","EXPIRED","ABORTED").contains(ride.status());
        var open=repository.openIncidents(ride.bookingId());
        for(var incident:open) {
            boolean stale=incident.attempt()<ride.attempt();
            boolean over=CONDITIONS.contains(incident.kind()) && (stale || !found.contains(incident.kind()));
            boolean requestOver=incident.kind().equals("CUSTOMER_END_REQUESTED") && finished;
            if((over || requestOver) && incident.status().equals("OPEN")) repository.status(incident.id(),"RESOLVED","SYSTEM",now);
        }
        for(var kind:found)
            if(open.stream().noneMatch(i->i.kind().equals(kind))) repository.open(ride.bookingId(),ride.attempt(),kind,"SYSTEM",null,now);
        if(waiting) {
            boolean suspended=found.contains("DRIVER_SUSPENDED");
            var after=ride.status().equals("ARRIVED")?policy.releaseArrivedAfter():policy.releaseAssignedAfter();
            if(suspended || silentFor(ride,now,after)) commands.releaseUnreachableDriver(ride.bookingId(),suspended,()->
                    repository.ride(ride.bookingId()).filter(current->current.attempt()==ride.attempt() && (suspended
                            ?"SUSPENDED".equals(current.driverApproval()):silentFor(current,clock.instant(),after))).isPresent());
        }
    }
    private boolean silentFor(OperationsRepository.Ride ride,Instant now,Duration threshold) {
        var seen=latest(latest(ride.driverSeenAt(),ride.assignedAt()),startedAt);
        return older(seen,now,threshold);
    }
    private boolean paymentMismatch(OperationsRepository.Ride ride,Instant now) {
        if("REVIEW".equals(ride.paymentDisposition()) && !ride.paymentHeld()) return true;
        var operation=ride.openPaymentOperation();
        if(operation!=null && (operation.endsWith(" UNKNOWN") || operation.endsWith(" REVIEW") || operation.endsWith(" FAILED"))) return true;
        if(ride.capturedAt()!=null) return !ride.status().equals("COMPLETED");
        boolean held=ride.authorizedAt()!=null && ride.voidedAt()==null;
        // A ride-integrity hold is waiting on purpose until its review deadline.
        if(held && ride.endedAt()!=null) return !ride.paymentHeld() && older(ride.endedAt(),now,Duration.ofMinutes(15));
        return held && ride.endedAt()==null && ("CANCELED".equals(ride.providerState()) || "TIMEOUTED".equals(ride.providerState()));
    }
    private static Instant latest(Instant first,Instant second) {
        return first==null?second:second==null || first.isAfter(second)?first:second;
    }
    private static boolean older(Instant since,Instant now,Duration threshold) {return since!=null && !now.isBefore(since.plus(threshold));}
}
