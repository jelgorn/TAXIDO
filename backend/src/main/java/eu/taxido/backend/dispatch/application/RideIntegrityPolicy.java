package eu.taxido.backend.dispatch.application;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import eu.taxido.backend.bookings.application.BookingService.RideRoute;
import eu.taxido.backend.dispatch.repository.RideEvidenceRepository.Evidence;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Deterministic rules over what the server observed. No minimum ride distance or duration.
 * Every measured distance is reduced by the reported GPS accuracy, so doubt favours the Driver. */
@Component
public class RideIntegrityPolicy {
    private final int manualRadius;
    private final int arrivalRadius;
    private final double maxSpeed;
    private final Duration fixMaxAge;
    private final Duration trackingFreshness;
    public RideIntegrityPolicy(ArrivalSettings arrival,RideLocationPolicy tracking,
            @Value("${taxido.dispatch.integrity.manual-arrival-radius-meters:500}") int manualRadius,
            @Value("${taxido.dispatch.integrity.max-speed-meters-per-second:55}") double maxSpeed) {
        if(manualRadius<arrival.radiusMeters() || manualRadius>5000 || !(maxSpeed>=20 && maxSpeed<=100))
            throw new IllegalArgumentException("Invalid ride integrity settings");
        this.manualRadius=manualRadius;this.arrivalRadius=arrival.radiusMeters();this.maxSpeed=maxSpeed;
        this.fixMaxAge=Duration.ofSeconds(arrival.maxAgeSeconds());this.trackingFreshness=tracking.values().freshness();
    }
    public record Fix(double latitude,double longitude,double accuracyMeters,Instant observedAt,Instant receivedAt) {
        @Override public String toString() {return "Fix[redacted]";}
    }
    /** True only when this fix proves the Driver cannot be near the pickup now, even allowing for its age. */
    public boolean tooFarToArrive(Fix fix,double pickupLatitude,double pickupLongitude,Instant now) {
        double unaccounted=Math.max(0,Duration.between(fix.observedAt().plus(fixMaxAge),now).toMillis()/1000.0);
        return distance(fix.latitude(),fix.longitude(),pickupLatitude,pickupLongitude)-fix.accuracyMeters()-maxSpeed*unaccounted>manualRadius;
    }
    /** Two fixes further apart than any vehicle could travel between them. */
    public boolean impossibleJump(Fix from,Fix to) {
        double seconds=Math.max(1,Duration.between(from.observedAt(),to.observedAt()).toMillis()/1000.0);
        return distance(from.latitude(),from.longitude(),to.latitude(),to.longitude())-from.accuracyMeters()-to.accuracyMeters()>maxSpeed*seconds;
    }
    /** startedAt is null before START. A fix that is older than the tracking freshness proves nothing. */
    public Evidence evidence(Fix fix,RideRoute route,Instant startedAt,Instant now) {
        if(route.pickupLatitude()==null || fix.observedAt().isBefore(now.minus(trackingFreshness))) return Evidence.NONE;
        double fromPickup=near(fix,route.pickupLatitude(),route.pickupLongitude());
        if(startedAt==null || fix.receivedAt().isBefore(startedAt)) return new Evidence(fromPickup,null,null,null);
        Double toDestination=route.destinationLatitude()==null?null:near(fix,route.destinationLatitude(),route.destinationLongitude());
        return new Evidence(fromPickup,toDestination,fromPickup,fix.receivedAt());
    }
    /** The reason an automatic capture must wait, or empty. */
    public Optional<String> holdReason(RideRoute route,Evidence seen,Instant now) {
        if(route.pickupLatitude()==null) return Optional.empty();
        if(!route.standardArrival() && (seen.pickupProximity()==null || seen.pickupProximity()>manualRadius))
            return Optional.of("PICKUP_NOT_CONFIRMED");
        if(route.destinationLatitude()==null) return Optional.empty();
        double ordered=distance(route.pickupLatitude(),route.pickupLongitude(),route.destinationLatitude(),route.destinationLongitude());
        if(ordered<=manualRadius) return Optional.empty();
        if(seen.destinationProximity()!=null && seen.destinationProximity()<=manualRadius) return Optional.empty();
        if(seen.moved()!=null && seen.moved()>arrivalRadius) return Optional.empty();
        // Nothing recent from the ride: accept it only if the ordered trip could physically have been driven.
        boolean blind=seen.observedAfterStart()==null || seen.observedAfterStart().isBefore(now.minus(trackingFreshness));
        if(blind && Duration.between(route.startedAt(),now).toMillis()/1000.0>=ordered/maxSpeed) return Optional.empty();
        return Optional.of("NO_MOVEMENT");
    }
    /** Whether anything seen after START puts the ride at its ordered destination. */
    public boolean reachedDestination(Evidence seen) {
        return seen.destinationProximity()!=null && seen.destinationProximity()<=manualRadius;
    }
    private static double near(Fix fix,double latitude,double longitude) {
        return Math.max(0,distance(fix.latitude(),fix.longitude(),latitude,longitude)-fix.accuracyMeters());
    }
    /** Haversine metres. */
    static double distance(double lat1,double lng1,double lat2,double lng2) {
        double dLat=Math.toRadians(lat2-lat1),dLng=Math.toRadians(lng2-lng1);
        double h=Math.pow(Math.sin(dLat/2),2)+Math.cos(Math.toRadians(lat1))*Math.cos(Math.toRadians(lat2))*Math.pow(Math.sin(dLng/2),2);
        return 2*6_371_000*Math.asin(Math.min(1,Math.sqrt(h)));
    }
}
