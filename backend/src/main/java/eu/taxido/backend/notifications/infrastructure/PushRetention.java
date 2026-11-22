package eu.taxido.backend.notifications.infrastructure;

import eu.taxido.backend.notifications.application.PushDelivery;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Retention remains active when sending is disabled, so default-off cannot grow history forever. */
@Component
public class PushRetention {
    private final PushDelivery delivery;
    private final MeterRegistry metrics;
    public PushRetention(PushDelivery delivery,MeterRegistry metrics) {this.delivery=delivery;this.metrics=metrics;}
    @Scheduled(fixedDelayString="PT1M",scheduler="pushScheduler")
    public void cleanup() {try {delivery.cleanup();} catch(RuntimeException unavailable) {metrics.counter("taxido.notifications.cleanup_unavailable").increment();}}
}
