package eu.taxido.backend.drivers.infrastructure;

import eu.taxido.backend.drivers.application.DriverRegistration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Off by default: it is safe only where the storage directory belongs to exactly one database. */
@Component
public class DriverFileCleanupWorker {
    private final DriverRegistration registrations;
    private final boolean enabled;
    public DriverFileCleanupWorker(DriverRegistration registrations,
            @Value("${taxido.driver-registration.cleanup-enabled:false}") boolean enabled) {
        this.registrations = registrations; this.enabled = enabled;
    }
    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT5M", scheduler = "taskScheduler")
    public void cleanup() { if (enabled) registrations.removeOrphanedFiles(); }
}
