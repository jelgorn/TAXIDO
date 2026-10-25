package eu.taxido.backend;
import eu.taxido.backend.dispatch.application.DispatchPolicy;
import eu.taxido.backend.dispatch.application.DispatchService;
import eu.taxido.backend.dispatch.infrastructure.DispatchReconciliationWorker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
class DispatchConfigurationTest {
    private final ApplicationContextRunner runner=new ApplicationContextRunner().withUserConfiguration(DispatchPolicy.class,DispatchReconciliationWorker.class)
            .withBean(DispatchService.class,()->mock(DispatchService.class));
    @Test void defaultsDisableCreationAndWorkerWithoutInventedTtl() {runner.run(c->{assertThat(c).hasNotFailed();assertThat(c.getBean(DispatchPolicy.class).enabled()).isFalse();assertThat(c.getBean(DispatchPolicy.class).ttl()).isNull();assertThat(c).doesNotHaveBean(DispatchReconciliationWorker.class);});}
    @Test void enabledRequiresExplicitTtl() {runner.withPropertyValues("taxido.dispatch.offers.enabled=true").run(c->assertThat(c).hasFailed());}
    @ParameterizedTest @ValueSource(strings={"PT0S","-PT1S","P2D","PT0.000000001S","bad"}) void invalidTtlFailsStartup(String ttl) {runner.withPropertyValues("taxido.dispatch.offers.enabled=true","taxido.dispatch.offers.ttl="+ttl).run(c->assertThat(c).hasFailed());}
    @ParameterizedTest @ValueSource(ints={0,-1,501}) void batchIsBounded(int size) {runner.withPropertyValues("taxido.dispatch.offers.batch-size="+size).run(c->assertThat(c).hasFailed());}
    @Test void configuredTtlIsUsed() {runner.withPropertyValues("taxido.dispatch.offers.enabled=true","taxido.dispatch.offers.ttl=PT2M").run(c->{assertThat(c).hasNotFailed();assertThat(c.getBean(DispatchPolicy.class).ttl().toSeconds()).isEqualTo(120);});}
    @Test void cleanupWorkerCanRunWhileNewOffersAreDisabled() {runner.withPropertyValues("taxido.dispatch.offers.worker-enabled=true").run(c->{assertThat(c).hasNotFailed();c.getBean(DispatchReconciliationWorker.class).reconcile();verify(c.getBean(DispatchService.class)).reconcileBatch();});}
}
