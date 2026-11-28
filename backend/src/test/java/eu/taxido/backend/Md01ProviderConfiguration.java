package eu.taxido.backend;

import eu.taxido.backend.notifications.application.PushProvider;
import eu.taxido.backend.notifications.infrastructure.FcmContractAdapter;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

@TestConfiguration(proxyBeanMethods=false)
public class Md01ProviderConfiguration {
    static volatile boolean rollbackCreates;
    static volatile java.util.UUID rolledBackOffer;
    @Bean static org.springframework.beans.factory.config.BeanPostProcessor rollbackAfterBusinessWrites() {
        return new org.springframework.beans.factory.config.BeanPostProcessor() {
            public Object postProcessBeforeInitialization(Object bean,String name) {
                if(!(bean instanceof eu.taxido.backend.dispatch.application.DispatchService dispatch)) return bean;
                var spy=org.mockito.Mockito.spy(dispatch);
                org.mockito.Mockito.doAnswer(invocation->{
                    var receipt=(eu.taxido.backend.dispatch.application.DispatchService.AutomaticOfferReceipt)invocation.callRealMethod();
                    if(rollbackCreates) {rolledBackOffer=receipt.offerId();throw new IllegalStateException("Isolated transaction rollback");}
                    return receipt;
                }).when(spy).createAutomaticOffer(org.mockito.ArgumentMatchers.any());return spy;
            }
        };
    }
    @Bean @org.springframework.context.annotation.Primary PushProvider contractPushProvider(Environment environment) {
        var driver=environment.getRequiredProperty("md01.provider.endpoint");
        var customer=environment.getProperty("md01.provider.customer-endpoint","");
        var timeout=java.time.Duration.ofSeconds(2);
        var adapter=customer.isEmpty()?FcmContractAdapter.create(driver,timeout):FcmContractAdapter.pair(driver,customer,timeout);
        return new TestProvider(adapter,environment.getProperty("md01.crash-after-accept",Boolean.class,false));
    }
    static final class TestProvider implements PushProvider,AutoCloseable {
        final eu.taxido.backend.notifications.infrastructure.FcmHttpProvider adapter;
        final boolean crash;
        TestProvider(eu.taxido.backend.notifications.infrastructure.FcmHttpProvider adapter,boolean crash) {this.adapter=adapter;this.crash=crash;}
        public Result send(String token,java.util.Map<String,String> data,java.time.Duration ttl) {
            var result=adapter.send(token,data,ttl);
            if(crash && result.outcome()==Outcome.ACCEPTED) Runtime.getRuntime().halt(72);
            return result;
        }
        public void close() {adapter.close();}
    }
}
