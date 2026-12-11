package eu.taxido.backend.payments.infrastructure;

import eu.taxido.backend.payments.application.GoPayLifecycle;
import eu.taxido.backend.payments.repository.GoPayOperationRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="taxido.payments.gopay.worker-enabled",havingValue="true")
public class GoPayWorker {
    private final GoPayLifecycle lifecycle;private final GoPayOperationRepository operations;private final MeterRegistry metrics;
    private final java.util.concurrent.atomic.AtomicLong unknownCreates=new java.util.concurrent.atomic.AtomicLong(),pendingMutations=new java.util.concurrent.atomic.AtomicLong(),expiringHolds=new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong oldestPending=new java.util.concurrent.atomic.AtomicLong(),stuckAuthorizations=new java.util.concurrent.atomic.AtomicLong();
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(GoPayWorker.class);
    public GoPayWorker(GoPayLifecycle lifecycle,GoPayOperationRepository operations,MeterRegistry metrics) {
        this.lifecycle=lifecycle;this.operations=operations;this.metrics=metrics;
        metrics.gauge("taxido.gopay.unknown.creates",unknownCreates);metrics.gauge("taxido.gopay.pending.mutations",pendingMutations);metrics.gauge("taxido.gopay.expiring.holds",expiringHolds);
        metrics.gauge("taxido.gopay.oldest.pending.seconds",oldestPending);metrics.gauge("taxido.gopay.stuck.authorizations",stuckAuthorizations);
    }
    @Scheduled(fixedDelayString="${taxido.payments.gopay.poll-delay:PT1S}",scheduler="goPayScheduler")
    public void tick() {
        try {
            lifecycle.runBatch();
            if(Thread.currentThread().isInterrupted())return;
            var backlog=operations.backlog();
            unknownCreates.set(backlog.stream().filter(b->b.operation().equals("CREATE") && b.state().equals("UNKNOWN")).mapToLong(GoPayOperationRepository.Backlog::count).sum());
            pendingMutations.set(backlog.stream().filter(b->java.util.Set.of("CAPTURE","VOID","REFUND").contains(b.operation()) && !java.util.Set.of("FINISHED","FAILED").contains(b.state())).mapToLong(GoPayOperationRepository.Backlog::count).sum());
            expiringHolds.set(operations.expiringHolds());
            oldestPending.set(backlog.stream().filter(b->!java.util.Set.of("FINISHED","FAILED").contains(b.state())).mapToLong(b->Math.max(0,java.time.Duration.between(b.oldest(),java.time.Instant.now()).toSeconds())).max().orElse(0));
            stuckAuthorizations.set(operations.stuckAuthorizations());
        } catch(RuntimeException unavailable) {
            metrics.counter("taxido.gopay.worker.errors").increment();LOG.warn("GoPay worker failed; durable operations retained for reconciliation");
        }
    }
}
