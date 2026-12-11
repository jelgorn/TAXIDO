package eu.taxido.backend.dispatch.infrastructure;

import eu.taxido.backend.dispatch.application.RideLocationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class RideLocationRetentionWorker {
    private final RideLocationService locations;
    private final boolean enabled;
    RideLocationRetentionWorker(RideLocationService locations,@Value("${taxido.tracking.location.cleanup-enabled:true}") boolean enabled) {this.locations=locations;this.enabled=enabled;}
    @Scheduled(fixedDelayString="${taxido.tracking.location.cleanup-delay:PT1M}",initialDelayString="${taxido.tracking.location.cleanup-delay:PT1M}",scheduler="taskScheduler")
    public void cleanup() {if(enabled) locations.removeExpiredBatch();}
}
