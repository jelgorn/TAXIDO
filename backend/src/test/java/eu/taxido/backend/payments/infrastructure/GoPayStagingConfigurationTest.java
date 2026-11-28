package eu.taxido.backend.payments.infrastructure;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.*;

class GoPayStagingConfigurationTest {
    private static final String PREFIX="taxido.payments.gopay.";

    @Test void stagingIsOffByDefaultAndMixedProfilesAreRejected() {
        var env=new MockEnvironment();env.setActiveProfiles("staging");
        assertThat(new GoPayConfiguration(env).enabled()).isFalse();
        for(String mixed:new String[]{"local","test","prod","production"}) {
            env.setActiveProfiles("staging",mixed);
            assertThatThrownBy(()->new GoPayConfiguration(env)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test void requiresExplicitMatchingMerchantAndKeepsDrainSeparateFromNewCheckout() {
        var env=new MockEnvironment();env.setActiveProfiles("staging");
        env.setProperty(PREFIX+"enabled","true");
        env.setProperty(PREFIX+"worker-enabled","true");
        env.setProperty(PREFIX+"v3-preauthorization-confirmed","true");
        env.setProperty(PREFIX+"verification-reference","CONTROLLED_TRANSPORT");
        env.setProperty(PREFIX+"sandbox.goid","12345");
        env.setProperty(PREFIX+"sandbox.client-id","controlled-id");
        env.setProperty(PREFIX+"sandbox.client-secret","controlled-secret");
        env.setProperty(PREFIX+"return-url","https://staging.example.test/platba/navrat");
        env.setProperty(PREFIX+"notification-url","https://staging.example.test/api/v1/payments/gopay/notifications");
        assertRejected(env);
        env.setProperty(PREFIX+"staging-approval-reference","CONTROLLED_STAGE_ONLY");
        env.setProperty(PREFIX+"staging-approved-goid","54321");assertRejected(env);
        env.setProperty(PREFIX+"staging-approved-goid","12345");
        assertThat(new GoPayConfiguration(env).enabled()).isTrue();
        assertThat(new GoPayConfiguration(env).checkoutEnabled()).isFalse();
        env.setProperty(PREFIX+"checkout-enabled","true");assertRejected(env);
        env.setProperty(PREFIX+"native-admission-file",Path.of("native-admission.json").toAbsolutePath().toString());
        assertThat(new GoPayConfiguration(env).checkoutEnabled()).isTrue();
        env.setProperty(PREFIX+"approved-quote-id","11111111-1111-1111-1111-111111111111");assertRejected(env);
        env.setProperty(PREFIX+"approved-quote-id","");
        env.setProperty(PREFIX+"worker-enabled","false");assertRejected(env);
        env.setProperty(PREFIX+"worker-enabled","true");
        env.setProperty(PREFIX+"production-approved","true");assertRejected(env);
        env.setProperty(PREFIX+"production-approved","false");
        env.setProperty(PREFIX+"environment","PRODUCTION");assertRejected(env);
        env.setProperty(PREFIX+"environment","SANDBOX");
        env.setActiveProfiles("local","test");assertRejected(env);
    }

    private static void assertRejected(MockEnvironment env) {
        assertThatThrownBy(()->new GoPayConfiguration(env)).isInstanceOf(IllegalArgumentException.class);
    }
}
