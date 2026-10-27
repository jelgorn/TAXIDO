package eu.taxido.backend.notifications.infrastructure;

import eu.taxido.backend.notifications.application.PushDelivery;
import eu.taxido.backend.notifications.application.PushSettings;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import jakarta.annotation.PreDestroy;

@Component
@ConditionalOnProperty(name="taxido.notifications.push.enabled",havingValue="true")
public class PushWorker {
    private final PushDelivery delivery;
    private final PushSettings settings;
    private final MeterRegistry metrics;
    private volatile boolean stopped;
    public PushWorker(PushDelivery delivery,PushSettings settings,MeterRegistry metrics) {this.delivery=delivery;this.settings=settings;this.metrics=metrics;}
    @Scheduled(fixedDelayString="${taxido.notifications.push.poll-delay:PT1S}",scheduler="pushScheduler")
    public void tick() {
        try {for(int i=0;i<settings.batchSize() && !stopped;i++) if(!delivery.processOne()) break;}
        catch(RuntimeException unavailable) {metrics.counter("taxido.notifications.worker_unavailable").increment();}
    }
    @PreDestroy public void close() {stopped=true;}
}
