package eu.taxido.backend.operations.infrastructure;

import eu.taxido.backend.operations.application.RideWatch;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="taxido.recovery.worker-enabled",havingValue="true",matchIfMissing=true)
class RideWatchWorker {
    private final RideWatch watch;
    RideWatchWorker(RideWatch watch) {this.watch=watch;}
    @Scheduled(fixedDelayString="${taxido.recovery.poll-delay:PT30S}",initialDelayString="${taxido.recovery.poll-delay:PT30S}",scheduler="taskScheduler")
    void tick() {watch.scan();}
}
