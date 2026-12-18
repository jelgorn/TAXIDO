package eu.taxido.backend.dispatch.application;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.dispatch.repository.AutomaticDispatchRepository;
import eu.taxido.backend.dispatch.repository.DispatchRepository;
import eu.taxido.backend.pricing.application.GoogleUsageBudget;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class AutomaticDispatchCoordination {
    private static final Logger log=LoggerFactory.getLogger(AutomaticDispatchCoordination.class);
    private final AutomaticDispatchRepository repository;
    private final DispatchRepository offers;
    private final BookingService bookings;
    private final AutomaticDispatchSettings eta;
    private final AutomaticOrchestrationSettings policy;
    private final MeterRegistry metrics;
    private final GoogleUsageBudget usage;
    public AutomaticDispatchCoordination(AutomaticDispatchRepository repository,DispatchRepository offers,BookingService bookings,
            AutomaticDispatchSettings eta,AutomaticOrchestrationSettings policy,MeterRegistry metrics,GoogleUsageBudget usage) {
        this.repository=repository;this.offers=offers;this.bookings=bookings;this.eta=eta;this.policy=policy;this.metrics=metrics;this.usage=usage;
        metrics.gauge("taxido.dispatch.orchestration.backlog",repository,r->r.backlog());
    }
    public List<UUID> due() {var ids=repository.due(policy.maxBookingsPerBatch());count("SCANNED",ids.size());return ids;}
    public void requireStorage() {repository.requireStorage();}
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public Optional<AutomaticDispatchClaim> claim(UUID id) {
        offers.commandLockTimeout();
        if(bookings.tryLockForDispatch(id).isEmpty()) {count("CLAIM_SKIPPED",1);return Optional.empty();}
        if(repository.state(id,false,false).isEmpty()) {
            int previous=offers.countBookingOffers(id);repository.initialize(id,previous>0,previous);
        }
        var state=repository.state(id,true,true);if(state.isEmpty()) return Optional.empty();
        boolean takeover=state.get().owner()!=null;
        var claim=repository.acquire(id,policy.leaseDuration());count(claim.isPresent()?takeover?"LEASE_TAKEOVER":"CLAIM_ACQUIRED":"CLAIM_SKIPPED",1);return claim;
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public AutomaticDispatchRepository.State requireClaim(AutomaticDispatchClaim claim) {
        var state=repository.state(claim.bookingId(),true,false).orElseThrow(this::fenced);
        if(!repository.owns(state,claim)) {count("FENCED",1);throw fenced();}return state;
    }
    public record EtaReservation(boolean allowed, LocalDate billingMonth) { }

    public boolean canSendLocalMatrix(AutomaticDispatchClaim claim) {
        return dispatchReady(claim) && repository.dispatchLease(claim).isPresent();
    }

    private boolean dispatchReady(AutomaticDispatchClaim claim) {
        return bookings.dispatchContext(claim.bookingId()).filter(BookingService.DispatchContext::ready).isPresent();
    }

    public boolean canSendGoogle(AutomaticDispatchClaim claim, LocalDate billingMonth) {
        if (!dispatchReady(claim)) {
            return false;
        }
        return repository.dispatchLease(claim)
                .filter(lease -> usage.currentMonth(billingMonth, lease))
                .isPresent();
    }

    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public EtaReservation reserveEta(AutomaticDispatchClaim claim,int elements,boolean round) {
        if(elements<1 || elements>eta.candidates()) return new EtaReservation(false,null);
        offers.commandLockTimeout();
        var state=repository.state(claim.bookingId(),true,false);
        if(state.isEmpty() || !repository.owns(state.get(),claim)) {count("FENCED",1);return new EtaReservation(false,null);}
        boolean allowed=repository.reserve(claim,elements,round,eta.maxRounds(),eta.bookingElements(),eta.callsPerMinute(),eta.elementsPerMinute());
        if(!allowed) {
            count("BUDGET_EXHAUSTED",1);
            return new EtaReservation(false,null);
        }
        LocalDate billingMonth=null;
        if(eta.provider().equals("GOOGLE")) {
            billingMonth=usage.reserveMatrix(elements);
            if(!repository.owns(state.get(),claim)) throw fenced();
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try {
                    count("BUDGET_RESERVED",1);
                } catch (RuntimeException metricFailure) {
                    log.warn("Unable to record V25 reservation metric after commit");
                }
            }
        });
        return new EtaReservation(true,billingMonth);
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void finish(AutomaticDispatchClaim claim,String outcome) {
        var state=repository.state(claim.bookingId(),true,false);
        if(state.isEmpty() || !repository.owns(state.get(),claim)) return;
        repository.finish(claim,outcome,policy.backoff(state.get().evaluations()));count("RETRY",1);
    }
    public void count(String outcome,double amount) {metrics.counter("taxido.dispatch.orchestration","outcome",outcome).increment(amount);}
    private DispatchException fenced() {return new DispatchException(HttpStatus.CONFLICT,"CLAIM_FENCED","Automatic dispatch ownership is no longer valid.");}
}
