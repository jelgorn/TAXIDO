package eu.taxido.backend;

import eu.taxido.backend.payments.application.DemoPaymentPolicy;
import eu.taxido.backend.payments.application.PaymentException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DemoPaymentPolicyTest {
    @Test void retiredDemoCannotBeEnabledEvenWithTheOldFlagAndIsolatedProfiles() {
        for(String profile:new String[]{"demo","uat"}) {
            var env=new MockEnvironment();env.setActiveProfiles(profile);
            assertThat(new DemoPaymentPolicy(env).enabled()).isFalse();
            env.setProperty("taxido.payments.demo.enabled","true");
            assertThat(new DemoPaymentPolicy(env).enabled()).isFalse();
            assertThatThrownBy(new DemoPaymentPolicy(env)::requireEnabled).isInstanceOf(PaymentException.class);
        }
    }
    @Test void productionAndMixedProfilesCannotEnableDemoEvenWithFlag() {
        for(String[] profiles:new String[][]{{},{"test"},{"local"},{"prod"},{"production"},{"demo","prod"},{"uat","production"},{"demo","unknown"}}) {
            var env=new MockEnvironment().withProperty("taxido.payments.demo.enabled","true");env.setActiveProfiles(profiles);
            var policy=new DemoPaymentPolicy(env);
            assertThat(policy.enabled()).isFalse();
            assertThatThrownBy(policy::requireEnabled).isInstanceOf(PaymentException.class);
        }
    }
}
