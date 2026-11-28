package eu.taxido.backend.dispatch.application;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.dispatch.repository.AutomaticDispatchRepository;
import eu.taxido.backend.dispatch.repository.DispatchRepository;
import eu.taxido.backend.pricing.application.GoogleUsageBudget;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AutomaticDispatchCoordination {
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
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public boolean reserveEta(AutomaticDispatchClaim claim,int elements,boolean round) {
        if(elements<1 || elements>eta.candidates()) return false;
        offers.commandLockTimeout();
        var state=repository.state(claim.bookingId(),true,false);
        if(state.isEmpty() || !repository.owns(state.get(),claim)) {count("FENCED",1);return false;}
        boolean allowed=repository.reserve(claim,elements,round,eta.maxRounds(),eta.bookingElements(),eta.callsPerMinute(),eta.elementsPerMinute());
        if(allowed && eta.provider().equals("GOOGLE")) {
            usage.reserveMatrix(elements);
            if(!repository.owns(state.get(),claim)) throw fenced();
        }
        count(allowed?"BUDGET_RESERVED":"BUDGET_EXHAUSTED",1);return allowed;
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
