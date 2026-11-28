package eu.taxido.backend.notifications.application;

import java.time.Instant;
import java.util.UUID;
import eu.taxido.backend.notifications.repository.PushRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PushEvents {
    private final PushRepository repository;
    private final PushSettings settings;
    public PushEvents(PushRepository repository,PushSettings settings) {this.repository=repository;this.settings=settings;}
    @Transactional(propagation=Propagation.MANDATORY)
    public void offerCreated(UUID offer,UUID driver,Instant expiresAt) {
        repository.offerEvent(PushEventType.OFFER_AVAILABLE,offer,driver,expiresAt,settings.applicationId(),settings.environment());
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void offerUnavailable(UUID offer,UUID driver,Instant at) {
        var type=PushEventType.OFFER_UNAVAILABLE;
        repository.offerEvent(type,offer,driver,at.plus(type.ttl()),driverUpdateApplication(),settings.environment());
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void customerRide(PushEventType type,UUID booking,UUID account,Instant at) {
        if(!type.customer()) throw new IllegalArgumentException("Expected Customer event");
        repository.bookingEvent(type,booking,account,null,null,at.plus(type.ttl()),settings.customerApplicationId(),settings.environment());
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void driverRideReleased(UUID booking,UUID driver,UUID reservation,boolean completed,Instant at) {
        var type=completed?PushEventType.DRIVER_RIDE_COMPLETED:PushEventType.DRIVER_RIDE_ABORTED;
        repository.bookingEvent(type,booking,null,driver,reservation,at.plus(type.ttl()),driverUpdateApplication(),settings.environment());
    }
    private String driverUpdateApplication() {return settings.driverUpdatesEnabled()?settings.applicationId():null;}
}
