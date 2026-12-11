package eu.taxido.backend.drivers.infrastructure;

import eu.taxido.backend.drivers.application.DriverLocationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class DriverLocationRetentionWorker {
    private final DriverLocationService locations;
    private final boolean enabled;
    public DriverLocationRetentionWorker(DriverLocationService locations,@Value("${taxido.drivers.location.cleanup-enabled:true}") boolean enabled) {this.locations=locations;this.enabled=enabled;}
    @Scheduled(fixedDelayString="${taxido.drivers.location.cleanup-delay:PT1M}",initialDelayString="${taxido.drivers.location.cleanup-delay:PT1M}",scheduler="taskScheduler")
    public void cleanup() {if(enabled) locations.removeExpiredBatch();}
}
