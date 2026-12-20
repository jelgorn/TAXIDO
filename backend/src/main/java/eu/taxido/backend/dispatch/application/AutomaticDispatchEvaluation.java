package eu.taxido.backend.dispatch.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider.Eta;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider.Outcome;
import eu.taxido.backend.drivers.application.DriverException;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** One evaluation outside business transactions; an internal orchestrator may supply a fenced claim. No public trigger. */
@Service
public class AutomaticDispatchEvaluation {
    public enum Status {CREATED,ALREADY_EXISTS,NO_MATCHABLE_DRIVERS,NO_VALID_ETA,ETA_PROVIDER_UNAVAILABLE,BUDGET_EXHAUSTED,BOOKING_NOT_READY,STALE_SNAPSHOT,CAPACITY_CONFLICT}
    public record Result(Status status,DispatchService.AutomaticOfferReceipt receipt) { }
    private final BookingService bookings;
    private final GeographicDriverDiscovery discovery;
    private final DriverPickupEtaProvider provider;
    private final DispatchService dispatch;
    private final DispatchPolicy offers;
    private final AutomaticDispatchSettings settings;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final AutomaticDispatchCoordination coordination;
    public AutomaticDispatchEvaluation(BookingService bookings,GeographicDriverDiscovery discovery,DriverPickupEtaProvider provider,DispatchService dispatch,
            DispatchPolicy offers,AutomaticDispatchSettings settings,Clock clock,MeterRegistry metrics,AutomaticDispatchCoordination coordination) {
        this.bookings=bookings;this.discovery=discovery;this.provider=provider;this.dispatch=dispatch;this.offers=offers;this.settings=settings;this.clock=clock;this.metrics=metrics;
        this.coordination=coordination;
    }
    @Transactional(propagation=Propagation.NEVER)
    public Result evaluate(UUID bookingId) {
        return evaluate(bookingId,null);
    }
    @Transactional(propagation=Propagation.NEVER)
    public Result evaluate(AutomaticDispatchClaim claim) {return evaluate(claim.bookingId(),claim);}
    private Result evaluate(UUID bookingId,AutomaticDispatchClaim claim) {
        if(bookingId==null || !settings.enabled() || !offers.enabled()) return result(Status.BOOKING_NOT_READY);
        if(settings.provider().equals("DISABLED")) return result(Status.ETA_PROVIDER_UNAVAILABLE);
        var pickup=bookings.pickupForDispatch(bookingId);if(pickup.isEmpty()) return result(Status.BOOKING_NOT_READY);
        var visited=new ArrayList<UUID>();int elements=0;Status last=Status.NO_MATCHABLE_DRIVERS;
        for(int radius:settings.radiiMeters()) {
            Instant deadline=clock.instant().plus(settings.roundDeadline());
            long hardEnd=System.nanoTime()+settings.roundDeadline().toNanos();
            var candidates=metrics.timer("taxido.dispatch.discovery").record(()->discovery.nearest(pickup.get(),radius,visited));
            metrics.summary("taxido.dispatch.discovery.candidates").record(candidates.size());
            Instant discoveredAt=clock.instant();
            for(var candidate:candidates) metrics.timer("taxido.dispatch.gps.age","stage","discovery")
                    .record(Duration.between(candidate.observedAt(),discoveredAt).isNegative()?Duration.ZERO:Duration.between(candidate.observedAt(),discoveredAt));
            if(!clock.instant().isBefore(deadline) || System.nanoTime()>=hardEnd) return result(Status.STALE_SNAPSHOT);
            if(candidates.isEmpty()) continue;
            if(elements+candidates.size()>settings.bookingElements()) return result(Status.BUDGET_EXHAUSTED);
            elements+=candidates.size();candidates.forEach(c->visited.add(c.driverId()));
            var providerDeadline=clock.instant().plusNanos(Math.min(java.time.Duration.between(clock.instant(),deadline).toNanos(),hardEnd-System.nanoTime()));
            var batch=metrics.timer("taxido.dispatch.eta").record(()->claim==null?provider.estimate(pickup.get(),candidates,providerDeadline)
                    :provider.estimateClaimed(pickup.get(),candidates,providerDeadline,claim,coordination));
            if(batch.outcome()==Outcome.BUDGET_EXHAUSTED) return result(Status.BUDGET_EXHAUSTED);
            if(batch.outcome()==Outcome.PROVIDER_DISABLED || batch.outcome()==Outcome.PROVIDER_FAILURE || batch.outcome()==Outcome.TRANSPORT_FAILURE || batch.outcome()==Outcome.TIMEOUT) return result(Status.ETA_PROVIDER_UNAVAILABLE);
            if(batch.outcome()==Outcome.STALE_SNAPSHOT) return result(Status.STALE_SNAPSHOT);
            var ranked=batch.results().stream().filter(e->e.pickup().equals(pickup.get()) && candidates.contains(e.origin())
                    && e.current(clock.instant()) && e.durationSeconds()!=null && e.durationSeconds().signum()>=0 && e.distanceMeters()>=0
                    && !e.validUntil().isAfter(e.computedAt().plus(settings.etaTtl()))
                    && !e.validUntil().isAfter(e.origin().expiresAt())
                    && (pickup.get().searchDeadline()==null || !e.validUntil().isAfter(pickup.get().searchDeadline())))
                    .sorted(ranking()).toList();
            last=Status.NO_VALID_ETA;
            for(var eta:ranked) {
                if(System.nanoTime()>=hardEnd) return result(Status.STALE_SNAPSHOT);
                Instant roundExpiry=clock.instant().plusNanos(Math.max(0,hardEnd-System.nanoTime()));
                Instant valid=eta.validUntil().isBefore(roundExpiry)?eta.validUntil():roundExpiry;
                var bounded=new Eta(eta.pickup(),eta.origin(),eta.provider(),eta.outcome(),eta.durationSeconds(),eta.distanceMeters(),eta.computedAt(),valid);
                try {var receipt=metrics.timer("taxido.dispatch.offer.transaction")
                        .record(()->dispatch.createAutomaticOffer(AutomaticOfferDecision.ranked(bounded,claim)));
                    Status status=receipt.created()?Status.CREATED:Status.ALREADY_EXISTS;
                    if(receipt.created()) {
                        long remaining=Duration.between(receipt.createdAt(),eta.origin().expiresAt()).toNanos();
                        metrics.timer("taxido.dispatch.gps.remaining_at_issue").record(Math.max(0,remaining),java.util.concurrent.TimeUnit.NANOSECONDS);
                        metrics.timer("taxido.dispatch.gps.age","stage","issue").record(
                                Math.max(0,Duration.between(eta.origin().observedAt(),receipt.createdAt()).toNanos()),java.util.concurrent.TimeUnit.NANOSECONDS);
                    }
                    metrics.counter("taxido.dispatch.evaluations","outcome",status.name()).increment();return new Result(status,receipt);
                } catch(DispatchException conflict) {
                    last=switch(conflict.code()) {
                        case "STALE_SNAPSHOT" -> Status.STALE_SNAPSHOT;
                        case "CAPACITY_UNAVAILABLE" -> Status.CAPACITY_CONFLICT;
                        case "BOOKING_NOT_READY","DISPATCH_DISABLED" -> Status.BOOKING_NOT_READY;
                        default -> Status.STALE_SNAPSHOT;
                    };
                    if(last==Status.BOOKING_NOT_READY) return result(last);
                } catch(DriverException changed) {last=Status.STALE_SNAPSHOT;}
            }
        }
        return result(last);
    }
    static Comparator<Eta> ranking() {return Comparator.comparing(Eta::durationSeconds).thenComparingLong(Eta::distanceMeters)
            .thenComparing(e->e.origin().driverId().toString());}
    private Result result(Status status) {metrics.counter("taxido.dispatch.evaluations","outcome",status.name()).increment();return new Result(status,null);}
}
