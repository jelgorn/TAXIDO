package eu.taxido.backend;

import java.math.BigDecimal;
import eu.taxido.backend.earnings.application.DemoCommissionPolicy;
import eu.taxido.backend.payments.application.PaymentService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.*;

class DemoCommissionPolicyTest {
    MockEnvironment configured() {
        var env=new MockEnvironment().withProperty("taxido.earnings.demo.enabled","true")
                .withProperty("taxido.payments.demo.enabled","true").withProperty("taxido.earnings.demo.policy-version","SYNTHETIC_TEST_V1")
                .withProperty("taxido.earnings.demo.commission-rate","0.12345678");
        env.setActiveProfiles("demo","test");return env;
    }
    DemoCommissionPolicy policy(MockEnvironment env) {return new DemoCommissionPolicy(env,org.mockito.Mockito.mock(PaymentService.class));}
    @Test void disabledByDefaultAndNeverActivatedInProductionOrMixedProfiles() {
        assertThat(policy(new MockEnvironment()).enabled()).isFalse();
        assertThat(policy(new MockEnvironment().withProperty("taxido.earnings.demo.commission-rate","unused-invalid-value")).enabled()).isFalse();
        for(String[] profiles:new String[][]{{},{"test"},{"local"},{"production"},{"prod"},{"demo","production"},{"uat","local"}}) {
            var env=configured();env.setActiveProfiles(profiles);
            assertThatThrownBy(()->policy(env)).isInstanceOf(IllegalArgumentException.class);
        }
        for(String profile:new String[]{"demo","uat"}) {
            var env=configured();env.setActiveProfiles(profile);assertThatThrownBy(()->policy(env)).isInstanceOf(IllegalArgumentException.class);
        }
        var env=configured().withProperty("taxido.payments.demo.enabled","false");
        assertThatThrownBy(()->policy(env)).isInstanceOf(IllegalArgumentException.class);
    }
    // Explicit unit-test double preserves historical arithmetic/validation checks without a runtime simulator.
    DemoCommissionPolicy historicalPolicy(MockEnvironment env) {
        var payments=org.mockito.Mockito.mock(PaymentService.class);
        org.mockito.Mockito.when(payments.cardEnabled()).thenReturn(true);
        return new DemoCommissionPolicy(env,payments);
    }
    @Test void activationRequiresExplicitVersionAndRateAndRejectsInvalidPrecision() {
        for(String rate:new String[]{"","-0.01","1.01","0.123456789","NaN"}) {
            var env=configured().withProperty("taxido.earnings.demo.commission-rate",rate);
            assertThatThrownBy(()->historicalPolicy(env)).isInstanceOf(IllegalArgumentException.class);
        }
        for(String version:new String[]{"","invalid version","x".repeat(65)}) {
            var env=configured().withProperty("taxido.earnings.demo.policy-version",version);
            assertThatThrownBy(()->historicalPolicy(env)).isInstanceOf(IllegalArgumentException.class);
        }
        for(String rate:new String[]{"0","1","0.00000001"}) assertThat(historicalPolicy(configured().withProperty("taxido.earnings.demo.commission-rate",rate)).enabled()).isFalse();
    }
    @Test void roundsCommissionHalfUpAndPreservesEveryCentOfGross() {
        var policy=historicalPolicy(configured().withProperty("taxido.earnings.demo.commission-rate","0.1"));
        var gross=new BigDecimal("0.05");var commission=policy.commission(gross);
        assertThat(commission).isEqualByComparingTo("0.01");
        assertThat(gross.subtract(commission)).isEqualByComparingTo("0.04");
        assertThat(historicalPolicy(configured()).commission(new BigDecimal("9999999999999999.99"))).isEqualByComparingTo("1234567800000000.00");
    }
}
