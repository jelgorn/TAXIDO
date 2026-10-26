package eu.taxido.backend;

import java.time.*;
import eu.taxido.backend.drivers.application.DriverLocationPolicy;
import eu.taxido.backend.drivers.application.DriverException;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class DriverLocationPolicyTest {
    final DriverLocationPolicy policy=new DriverLocationPolicy(Duration.ofSeconds(30),Duration.ofSeconds(2),100,Duration.ofSeconds(2),Duration.ofMinutes(5));
    final Instant now=Instant.parse("2026-10-26T12:00:00Z");
    @Test void finiteBoundariesAndFutureSkewCannotExtendFreshness() {
        policy.validate(-90,180,100,now.plusSeconds(2),now);
        assertThat(policy.expiresAt(now.plusSeconds(2),now)).isEqualTo(now.plusSeconds(30));
        assertThat(policy.expiresAt(now.minusSeconds(25),now)).isEqualTo(now.plusSeconds(5));
        for(double invalid:new double[]{Double.NaN,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY}) {
            assertThatThrownBy(()->policy.validate(invalid,17,10,now,now)).isInstanceOf(DriverException.class);
            assertThatThrownBy(()->policy.validate(48,invalid,10,now,now)).isInstanceOf(DriverException.class);
            assertThatThrownBy(()->policy.validate(48,17,invalid,now,now)).isInstanceOf(DriverException.class);
        }
    }
    @Test void invalidConfigurationFailsClosed() {
        assertThatThrownBy(()->new DriverLocationPolicy(Duration.ZERO,Duration.ZERO,100,Duration.ofSeconds(2),Duration.ofMinutes(5))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new DriverLocationPolicy(Duration.ofSeconds(30),Duration.ofSeconds(2),Double.NaN,Duration.ofSeconds(2),Duration.ofMinutes(5))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new DriverLocationPolicy(Duration.ofSeconds(30),Duration.ofSeconds(2),100,Duration.ZERO,Duration.ofMinutes(5))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new DriverLocationPolicy(Duration.ofSeconds(30),Duration.ofSeconds(2),100,Duration.ofSeconds(2),Duration.ofSeconds(31))).isInstanceOf(IllegalArgumentException.class);
    }
}
