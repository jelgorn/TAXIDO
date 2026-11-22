package eu.taxido.backend;
import eu.taxido.backend.dispatch.application.DispatchPolicy;
import eu.taxido.backend.dispatch.application.DispatchService;
import eu.taxido.backend.dispatch.infrastructure.DispatchReconciliationWorker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DispatchConfigurationTest {
    private final ApplicationContextRunner runner=new ApplicationContextRunner().withUserConfiguration(DispatchPolicy.class,DispatchReconciliationWorker.class)
            .withBean(DispatchService.class,()->mock(DispatchService.class));
    @Test void defaultsDisableCreationAndWorker() {runner.run(c->{assertThat(c).hasNotFailed();assertThat(c.getBean(DispatchPolicy.class).enabled()).isFalse();assertThat(c).doesNotHaveBean(DispatchReconciliationWorker.class);});}
    @Test void enabledUsesFixedFifteenSecondWindow() {runner.withPropertyValues("taxido.dispatch.offers.enabled=true").run(c->{assertThat(c).hasNotFailed();assertThat(DispatchPolicy.AUTOMATIC_RESPONSE_WINDOW.toSeconds()).isEqualTo(15);});}
    @ParameterizedTest @ValueSource(ints={0,-1,501}) void batchIsBounded(int size) {runner.withPropertyValues("taxido.dispatch.offers.batch-size="+size).run(c->assertThat(c).hasFailed());}
    @Test void cleanupWorkerCanRunWhileNewOffersAreDisabled() {runner.withPropertyValues("taxido.dispatch.offers.worker-enabled=true").run(c->{assertThat(c).hasNotFailed();c.getBean(DispatchReconciliationWorker.class).reconcile();verify(c.getBean(DispatchService.class)).reconcileBatch();});}
}
