package eu.taxido.backend.drivers.application;

import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Configurable AD01 policy, not a measured GPS/provider SLA. */
@Component
public record DriverLocationPolicy(Duration freshness,Duration futureSkew,double maxAccuracyMeters,Duration minInterval,Duration retention) {
    public DriverLocationPolicy(
            @Value("${taxido.drivers.location.freshness:PT30S}") Duration freshness,
            @Value("${taxido.drivers.location.future-skew:PT2S}") Duration futureSkew,
            @Value("${taxido.drivers.location.max-accuracy-meters:100}") double maxAccuracyMeters,
            @Value("${taxido.drivers.location.min-interval:PT2S}") Duration minInterval,
            @Value("${taxido.drivers.location.retention:PT5M}") Duration retention) {
        if(!between(freshness,Duration.ofSeconds(5),Duration.ofMinutes(2)) || !between(futureSkew,Duration.ZERO,Duration.ofSeconds(5))
                || !Double.isFinite(maxAccuracyMeters) || maxAccuracyMeters<=0 || maxAccuracyMeters>10000
                || !between(minInterval,Duration.ofSeconds(1),Duration.ofSeconds(30))
                || !between(retention,freshness.plus(futureSkew),Duration.ofDays(1)))
            throw new IllegalArgumentException("Invalid driver location policy");
        this.freshness=freshness;this.futureSkew=futureSkew;this.maxAccuracyMeters=maxAccuracyMeters;this.minInterval=minInterval;this.retention=retention;
    }
    private static boolean between(Duration value,Duration min,Duration max) {return value!=null && value.compareTo(min)>=0 && value.compareTo(max)<=0 && value.toNanosPart()%1000==0;}
    public void validate(double latitude,double longitude,double accuracy,Instant observed,Instant now) {
        if(!Double.isFinite(latitude) || Math.abs(latitude)>90 || !Double.isFinite(longitude) || Math.abs(longitude)>180
                || !Double.isFinite(accuracy) || accuracy<=0 || observed==null)
            throw new DriverException(HttpStatus.BAD_REQUEST,"INVALID_LOCATION","Location data is invalid.");
        if(accuracy>maxAccuracyMeters) throw new DriverException(HttpStatus.UNPROCESSABLE_ENTITY,"LOCATION_INACCURATE","Location accuracy is insufficient.");
        if(!observed.isAfter(now.minus(freshness))) throw new DriverException(HttpStatus.UNPROCESSABLE_ENTITY,"LOCATION_STALE","Location is too old.");
        if(observed.isAfter(now.plus(futureSkew))) throw new DriverException(HttpStatus.UNPROCESSABLE_ENTITY,"LOCATION_IN_FUTURE","Location timestamp is too far in the future.");
    }
    public Instant expiresAt(Instant observed,Instant received) {return (observed.isBefore(received)?observed:received).plus(freshness);}
}
