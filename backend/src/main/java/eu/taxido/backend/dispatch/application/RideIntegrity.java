package eu.taxido.backend.dispatch.application;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.dispatch.repository.RideEvidenceRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Persists what was observed, so the completion verdict survives restarts. Callers hold the Booking lock. */
@Service
@Transactional(propagation=Propagation.MANDATORY)
public class RideIntegrity {
    private final BookingService bookings;
    private final RideEvidenceRepository evidence;
    private final RideIntegrityPolicy policy;
    private final Clock clock;
    public RideIntegrity(BookingService bookings,RideEvidenceRepository evidence,RideIntegrityPolicy policy,Clock clock) {
        this.bookings=bookings;this.evidence=evidence;this.policy=policy;this.clock=clock;
    }
    public void observe(UUID booking,Optional<RideIntegrityPolicy.Fix> fix) {
        if(fix.isEmpty()) return;
        var route=bookings.rideRoute(booking);
        var seen=policy.evidence(fix.get(),route,route.startedAt(),clock.instant());
        if(!seen.equals(RideEvidenceRepository.Evidence.NONE)) evidence.add(booking,seen);
    }
    /** A newly uploaded ride point. One that no vehicle could have reached from the previous point is not evidence. */
    public void observeUpload(UUID booking,Optional<RideIntegrityPolicy.Fix> previous,RideIntegrityPolicy.Fix next) {
        if(previous.filter(p->policy.impossibleJump(p,next)).isEmpty()) observe(booking,Optional.of(next));
    }
    /** MANUAL arrival stays an exception for imprecise GPS and nearby meeting points, never a remote bypass. */
    public void requireNearEnough(UUID booking,Optional<RideIntegrityPolicy.Fix> fix) {
        var route=bookings.rideRoute(booking);
        if(route.pickupLatitude()!=null && fix.filter(f->policy.tooFarToArrive(f,route.pickupLatitude(),route.pickupLongitude(),clock.instant())).isPresent())
            throw new DispatchException(org.springframework.http.HttpStatus.CONFLICT,"ARRIVAL_TOO_FAR",
                    "You are too far from the pickup to confirm arrival.");
    }
    public Optional<String> holdReason(UUID booking,Optional<RideIntegrityPolicy.Fix> fix) {
        observe(booking,fix);
        var seen=evidence.find(booking);
        var reason=policy.holdReason(bookings.rideRoute(booking),seen,clock.instant());
        if(reason.isPresent()) return reason;
        // The customer asked to stop early: support decides the price unless the ride got where it was ordered to.
        return bookings.openIncidentKinds(booking).contains("CUSTOMER_END_REQUESTED") && !policy.reachedDestination(seen)
                ?Optional.of("EARLY_END_REQUESTED"):Optional.empty();
    }
}
