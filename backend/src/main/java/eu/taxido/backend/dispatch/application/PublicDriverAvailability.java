package eu.taxido.backend.dispatch.application;

import java.math.BigDecimal;
import java.time.Clock;
import eu.taxido.backend.dispatch.repository.DispatchDiscoveryRepository;
import eu.taxido.backend.drivers.application.DriverLocationPolicy;
import eu.taxido.backend.pricing.application.PublicAvailability;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PublicDriverAvailability implements PublicAvailability {
    private final DispatchPolicy offers;
    private final AutomaticDispatchSettings automatic;
    private final AutomaticOrchestrationSettings worker;
    private final DispatchDiscoveryRepository repository;
    private final DriverLocationPolicy locations;
    private final Clock clock;
    private final GeographicDiscoverySettings geography;
    public PublicDriverAvailability(DispatchPolicy offers,AutomaticDispatchSettings automatic,AutomaticOrchestrationSettings worker,
            DispatchDiscoveryRepository repository,DriverLocationPolicy locations,Clock clock,GeographicDiscoverySettings geography) {
        this.offers=offers;this.automatic=automatic;this.worker=worker;this.repository=repository;this.locations=locations;this.clock=clock;
        this.geography=geography;
    }
    @Override @Transactional(readOnly=true,timeout=1)
    public State inspect(BigDecimal latitude,BigDecimal longitude,String category) {
        if(!offers.enabled() || !automatic.enabled() || !worker.workerEnabled() || "DISABLED".equals(automatic.provider())) return State.SERVICE_NOT_READY;
        var now=clock.instant();
        boolean candidate=repository.publicCandidate(latitude.doubleValue(),longitude.doubleValue(),category,now,locations,
                automatic.radiiMeters().getLast(),geography.zonesEnabled());
        // shortcut: no authoritative worker-health signal exists; add one before returning CANDIDATE_DETECTED.
        return candidate?State.AVAILABILITY_UNKNOWN:State.NO_NEARBY_DRIVER;
    }
}
