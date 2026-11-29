package eu.taxido.backend.dispatch.application;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AutomaticDispatchOrchestrator {
    private static final Logger log=LoggerFactory.getLogger(AutomaticDispatchOrchestrator.class);
    private final AutomaticDispatchCoordination coordination;
    private final DispatchService dispatch;
    private final AutomaticDispatchEvaluation evaluation;
    private final DriverPickupEtaProvider provider;
    public AutomaticDispatchOrchestrator(AutomaticDispatchCoordination coordination,DispatchService dispatch,AutomaticDispatchEvaluation evaluation,
            DriverPickupEtaProvider provider) {
        this.coordination=coordination;this.dispatch=dispatch;this.evaluation=evaluation;this.provider=provider;
    }
    public boolean dispatchEnabled() {return provider.dispatchEnabled();}
    @Transactional(propagation=Propagation.NEVER)
    public void process(UUID booking) {
        if(!dispatchEnabled()) return;
        AutomaticDispatchClaim claim=null;
        try {
            var acquired=coordination.claim(booking);if(acquired.isEmpty()) return;claim=acquired.get();
            if(!dispatch.prepareAutomatic(claim)) return;
            var result=evaluation.evaluate(claim);coordination.count(result.status().name(),1);
            if(result.receipt()==null) coordination.finish(claim,result.status().name());
        } catch(RuntimeException failure) {
            coordination.count("WORKER_ERROR",1);log.warn("Automatic dispatch evaluation failed; bounded lease/backoff recovery applies");
            if(claim!=null) try {coordination.finish(claim,"WORKER_ERROR");} catch(RuntimeException storeFailure) { /* Lease expiry is the durable recovery boundary. */ }
        }
    }
}
