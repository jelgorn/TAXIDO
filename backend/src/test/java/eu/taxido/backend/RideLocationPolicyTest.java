package eu.taxido.backend;

import java.time.Duration;
import eu.taxido.backend.dispatch.application.RideLocationPolicy;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class RideLocationPolicyTest {
    @Test void rejectsAnIntervalThatCannotPublishWithinFreshness() {
        assertThatThrownBy(()->new RideLocationPolicy(Duration.ofSeconds(10),Duration.ofSeconds(2),100,Duration.ofSeconds(10),Duration.ofMinutes(5)))
                .isInstanceOf(IllegalArgumentException.class);
    }
    @Test void rejectsRetentionThatCannotCoverTheSampleWindow() {
        assertThatThrownBy(()->new RideLocationPolicy(Duration.ofSeconds(45),Duration.ofSeconds(2),100,Duration.ofSeconds(10),Duration.ofSeconds(46)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
