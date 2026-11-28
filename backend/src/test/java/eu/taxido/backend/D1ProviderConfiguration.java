package eu.taxido.backend;

import eu.taxido.backend.notifications.application.PushProvider;
import eu.taxido.backend.notifications.infrastructure.FcmContractAdapter;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;

/** Test classpath only: real outbox worker, loopback HTTP provider, no Firebase identity. */
@TestConfiguration(proxyBeanMethods=false)
public class D1ProviderConfiguration {
    @Bean @Primary PushProvider d1PushProvider(Environment environment) {
        var driver=environment.getRequiredProperty("d1.provider.endpoint");
        var customer=environment.getProperty("d1.provider.customer-endpoint","");
        var timeout=java.time.Duration.ofSeconds(2);
        return customer.isEmpty()?FcmContractAdapter.create(driver,timeout):FcmContractAdapter.pair(driver,customer,timeout);
    }
}
