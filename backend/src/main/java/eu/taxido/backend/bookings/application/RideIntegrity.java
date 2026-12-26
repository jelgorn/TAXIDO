package eu.taxido.backend.bookings.application;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Decides only whether a ride may be charged automatically. It never blocks the lifecycle after arrival. */
final class RideIntegrity {
    enum Step { ACCEPT, ARRIVE, START, COMPLETE }
    /** Older positions say nothing about this pickup; equals the location retention. */
    private static final int PRESENCE_MAX_AGE_SECONDS=300;
    private RideIntegrity() { }

    /** True only when even the most favourable reading of the sample leaves the Driver away from the pickup. */
    static boolean tooFarToArrive(RideEvidence e,RideIntegritySettings s) {
        return e.pickupMeters()!=null && e.pickupMeters()-e.accuracyMeters()
                -(long)s.maxSpeedMetersPerSecond()*e.ageSeconds()>s.nearbyRadiusMeters();
    }

    static List<String> holdReasons(Map<Step,RideEvidence> steps,boolean standardArrival,RideIntegritySettings s) {
        var reasons=new ArrayList<String>();
        var end=steps.get(Step.COMPLETE);
        boolean freshEnd=end!=null && end.ageSeconds()<=s.sampleMaxAgeSeconds();
        if(!standardArrival && !atPickup(steps.get(Step.ARRIVE),s) && !atPickup(steps.get(Step.START),s)
                && !(freshEnd && end.dropoffMeters()!=null && end.dropoffMeters()-end.accuracyMeters()<=s.nearbyRadiusMeters()))
            reasons.add("PRESENCE_UNVERIFIED");
        RideEvidence previous=null;
        for(var step:List.of(Step.ACCEPT,Step.ARRIVE,Step.START)) {
            var next=steps.get(step);
            if(next==null || next.pickupMeters()==null) continue;
            if(previous!=null && impossible(previous,next,s)) {reasons.add("IMPOSSIBLE_MOVEMENT");break;}
            previous=next;
        }
        // Still standing at the pickup while the destination is elsewhere: no ride has been shown to happen.
        if(freshEnd && end.pickupMeters()!=null && end.dropoffMeters()!=null && end.pickupMeters()<=s.stationaryRadiusMeters()
                && end.dropoffMeters()-end.accuracyMeters()>s.stationaryRadiusMeters()) reasons.add("NO_RIDE_MOVEMENT");
        return reasons;
    }

    private static boolean atPickup(RideEvidence e,RideIntegritySettings s) {
        return e!=null && e.pickupMeters()!=null && e.ageSeconds()<=PRESENCE_MAX_AGE_SECONDS
                && e.pickupMeters()-e.accuracyMeters()<=s.nearbyRadiusMeters();
    }

    /** Distances to one point differ by at most the distance travelled. Server receipt times only. */
    private static boolean impossible(RideEvidence a,RideEvidence b,RideIntegritySettings s) {
        long seconds=Math.abs(Duration.between(a.receivedAt(),b.receivedAt()).toSeconds())+s.sampleMaxAgeSeconds();
        return Math.abs((long)b.pickupMeters()-a.pickupMeters())-a.accuracyMeters()-b.accuracyMeters()
                >s.maxSpeedMetersPerSecond()*seconds;
    }
}
