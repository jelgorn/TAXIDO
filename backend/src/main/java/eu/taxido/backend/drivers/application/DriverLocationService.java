package eu.taxido.backend.drivers.application;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import eu.taxido.backend.drivers.repository.DriverLocationRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

@Service
public class DriverLocationService {
    private final DriverService drivers;
    private final DriverLocationRepository locations;
    private final DriverLocationPolicy policy;
    private final Clock clock;
    public DriverLocationService(DriverService drivers,DriverLocationRepository locations,DriverLocationPolicy policy,Clock clock) {
        this.drivers=drivers;this.locations=locations;this.policy=policy;this.clock=clock;
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Receipt update(double latitude,double longitude,double accuracy,Instant observedAt) {
        // Account -> Driver -> latest location. Offline/suspension/Identity writers serialize before the write.
        UUID driver=drivers.lockOwnLocationDriver();
        Instant now=clock.instant().truncatedTo(ChronoUnit.MICROS),observed=observedAt==null?null:observedAt.truncatedTo(ChronoUnit.MICROS);
        policy.validate(latitude,longitude,accuracy,observed,now);
        var old=locations.current(driver);
        if(old.isPresent()) {
            var previous=old.get();
            if(observed.equals(previous.observedAt()) && latitude==previous.latitude() && longitude==previous.longitude() && accuracy==previous.accuracyMeters()) return receipt(previous);
            if(!observed.isAfter(previous.observedAt())) throw new DriverException(HttpStatus.CONFLICT,"LOCATION_OUT_OF_ORDER","A newer location has already been received.");
            if(now.isBefore(previous.receivedAt().plus(policy.minInterval()))) throw new DriverException(HttpStatus.TOO_MANY_REQUESTS,"LOCATION_RATE_LIMITED","Location updates are too frequent.");
        }
        var sample=new DriverLocationRepository.Sample(driver,latitude,longitude,accuracy,observed,now);
        if(!locations.upsert(sample)) throw new DriverException(HttpStatus.CONFLICT,"LOCATION_OUT_OF_ORDER","Location ordering conflict.");
        return receipt(sample);
    }
    public java.util.Optional<DriverLocationRepository.Sample> current(UUID driver) {return locations.current(driver);}
    @Transactional
    public int removeExpiredBatch() {return locations.removeBefore(clock.instant().minus(policy.retention()));}
    /** Caller already holds Account -> Driver -> Vehicle; retention only locks Location and uses SKIP LOCKED. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public java.util.Optional<DriverLocationRepository.Sample> lockForDispatch(UUID driver) {return locations.lockCurrent(driver);}
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public boolean hasMatchableLocation(UUID driver,boolean lock) {
        var sample=lock?lockForDispatch(driver):locations.current(driver);
        Instant now=clock.instant();
        return sample.filter(s->s.accuracyMeters()<=policy.maxAccuracyMeters() && !s.receivedAt().isAfter(now)
                && !s.observedAt().isAfter(now.plus(policy.futureSkew())) && now.isBefore(policy.expiresAt(s.observedAt(),s.receivedAt()))).isPresent();
    }

    /** Dispatch has already validated and locked this sample. Its age can increase during allocator contention. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public boolean isLocationFreshAt(UUID driver,Instant now) {
        return locations.current(driver).filter(s->now.isBefore(policy.expiresAt(s.observedAt(),s.receivedAt()))).isPresent();
    }
    private Receipt receipt(DriverLocationRepository.Sample sample) {return new Receipt(sample.driverId(),sample.observedAt(),sample.receivedAt(),policy.expiresAt(sample.observedAt(),sample.receivedAt()));}
    public record Receipt(UUID driverId,Instant observedAt,Instant receivedAt,Instant expiresAt) { }
}
