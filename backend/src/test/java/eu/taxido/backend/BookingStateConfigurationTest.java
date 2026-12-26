package eu.taxido.backend;

import java.time.Instant;
import eu.taxido.backend.bookings.application.BookingSearchPolicy;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.bookings.domain.BookingStateMachine;
import eu.taxido.backend.bookings.domain.BookingStatus;
import eu.taxido.backend.bookings.infrastructure.BookingExpirationWorker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class BookingStateConfigurationTest {
    private final ApplicationContextRunner runner=new ApplicationContextRunner().withUserConfiguration(BookingSearchPolicy.class,BookingExpirationWorker.class)
            .withBean(BookingService.class,()->mock(BookingService.class));
    @Test void defaultsDoNotInventDeadlineOrStartWorker() {
        runner.run(c->{assertThat(c).hasNotFailed();var policy=c.getBean(BookingSearchPolicy.class);
            assertThat(policy.enabled()).isFalse();assertThat(policy.deadline(Instant.now())).isNull();assertThat(c).doesNotHaveBean(BookingExpirationWorker.class);});
    }
    @Test void enablingSearchRequiresExplicitTimeout() {
        runner.withPropertyValues("taxido.bookings.search.enabled=true").run(c->assertThat(c).hasFailed());
    }
    @ParameterizedTest @ValueSource(strings={"PT0S","-PT1S","P2D","PT0.000000001S","invalid"})
    void unsafeTimeoutFailsStartup(String timeout) {
        runner.withPropertyValues("taxido.bookings.search.enabled=true","taxido.bookings.search.timeout="+timeout).run(c->assertThat(c).hasFailed());
    }
    @ParameterizedTest @ValueSource(ints={0,-1,501})
    void unboundedOrEmptyBatchIsRejected(int size) {
        runner.withPropertyValues("taxido.bookings.search.batch-size="+size).run(c->assertThat(c).hasFailed());
    }
    @Test void workerCannotBeEnabledWithoutSearchPolicy() {
        runner.withPropertyValues("taxido.bookings.search.worker-enabled=true").run(c->assertThat(c).hasFailed());
    }
    @Test void explicitPolicyStampsDeadlineAndWorkerUsesApplicationOperation() {
        runner.withPropertyValues("taxido.bookings.search.enabled=true","taxido.bookings.search.timeout=PT10M","taxido.bookings.search.worker-enabled=true")
                .run(c->{assertThat(c).hasNotFailed();Instant now=Instant.parse("2026-10-24T00:00:00Z");
                    assertThat(c.getBean(BookingSearchPolicy.class).deadline(now)).isEqualTo(now.plusSeconds(600));
                    c.getBean(BookingExpirationWorker.class).expire();verify(c.getBean(BookingService.class)).expireDueBatch();});
    }
    @Test void fullStateMatrixContainsOnlyTheImplementedEdges() {
        var edges=new java.util.HashSet<String>();
        for(var from:BookingStatus.values()) for(var to:BookingStatus.values()) {
            if(BookingStateMachine.permits(from,to)) edges.add(from+":"+to);
        }
        assertThat(edges).containsExactlyInAnyOrder("SEARCHING:CANCELLED","SEARCHING:EXPIRED","SEARCHING:ASSIGNED","ASSIGNED:ARRIVED","ARRIVED:IN_PROGRESS","IN_PROGRESS:COMPLETED","ASSIGNED:ABORTED","ARRIVED:ABORTED","IN_PROGRESS:ABORTED",
                "ASSIGNED:SEARCHING","ARRIVED:SEARCHING","ASSIGNED:CANCELLED","ARRIVED:CANCELLED");
    }
}
