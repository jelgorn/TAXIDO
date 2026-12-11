package eu.taxido.backend.dispatch.infrastructure;
import eu.taxido.backend.dispatch.application.DispatchService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
@Component
@ConditionalOnProperty(name="taxido.dispatch.offers.worker-enabled",havingValue="true")
public class DispatchReconciliationWorker {
    private final DispatchService dispatch;
    public DispatchReconciliationWorker(DispatchService dispatch) {this.dispatch=dispatch;}
    @Scheduled(fixedDelayString="${taxido.dispatch.offers.poll-delay:PT30S}",scheduler="taskScheduler") public void reconcile() {dispatch.reconcileBatch();}
}
