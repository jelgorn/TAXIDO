package eu.taxido.backend.dispatch.infrastructure;

import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import eu.taxido.backend.dispatch.application.*;
import eu.taxido.backend.bookings.application.BookingSearchPolicy;
import eu.taxido.backend.drivers.application.DriverLocationPolicy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import jakarta.annotation.PreDestroy;

@Component
@ConditionalOnProperty(name="taxido.dispatch.automatic.worker-enabled",havingValue="true")
public class AutomaticDispatchWorker {
    private final AutomaticDispatchCoordination coordination;
    private final AutomaticDispatchOrchestrator orchestrator;
    private final Semaphore permits;
    private final java.util.concurrent.ExecutorService executor;
    public AutomaticDispatchWorker(AutomaticDispatchCoordination coordination,AutomaticDispatchOrchestrator orchestrator,AutomaticOrchestrationSettings policy,
            AutomaticDispatchSettings automatic,DispatchPolicy offers,BookingSearchPolicy search,DriverLocationPolicy gps,Environment environment) {
        if(!automatic.enabled() || !java.util.Set.of("GOOGLE","OSRM").contains(automatic.provider()) || !offers.enabled() || !search.enabled()
                || search.deadline(java.time.Instant.EPOCH).isBefore(java.time.Instant.EPOCH.plus(policy.responseWindow()).plus(automatic.roundDeadline()))
                || gps.freshness().compareTo(automatic.roundDeadline())<=0 || policy.leaseDuration().compareTo(automatic.roundDeadline())<=0
                || !environment.getProperty("taxido.bookings.search.worker-enabled",Boolean.class,false)
                || !environment.getProperty("taxido.dispatch.offers.worker-enabled",Boolean.class,false)) throw new IllegalArgumentException("Automatic worker requires bounded search, expiration/reconciliation, offers and an enabled ETA provider");
        this.coordination=coordination;this.orchestrator=orchestrator;coordination.requireStorage();
        permits=new Semaphore(policy.maxConcurrentEvaluations());executor=Executors.newFixedThreadPool(policy.maxConcurrentEvaluations());
    }
    @Scheduled(fixedDelayString="${taxido.dispatch.automatic.poll-delay:PT1S}",scheduler="taskScheduler")
    public void tick() {
        if(!orchestrator.dispatchEnabled()) return;
        try {
            for(var id:coordination.due()) {
                if(!permits.tryAcquire()) break;
                try {executor.execute(()->{try {orchestrator.process(id);} finally {permits.release();}});}
                catch(java.util.concurrent.RejectedExecutionException shuttingDown) {permits.release();break;}
            }
        } catch(RuntimeException unavailable) {coordination.count("SCAN_UNAVAILABLE",1);}
    }
    @PreDestroy public void close() {executor.shutdownNow();}
}
