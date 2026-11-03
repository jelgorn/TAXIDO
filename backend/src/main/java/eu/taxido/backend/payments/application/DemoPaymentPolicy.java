package eu.taxido.backend.payments.application;

import java.util.Arrays;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Both deployment profile and private server configuration must authorize simulation. */
@Component
public class DemoPaymentPolicy {
    private final Environment environment;
    public DemoPaymentPolicy(Environment environment) {this.environment=environment;}
    public boolean enabled() {
        var profiles=Arrays.asList(environment.getActiveProfiles());
        return !profiles.isEmpty() && profiles.stream().allMatch(p->p.equals("demo") || p.equals("uat") || p.equals("test"))
                && (profiles.contains("demo") || profiles.contains("uat"))
                && environment.getProperty("taxido.payments.demo.enabled",Boolean.class,false);
    }
    public void requireEnabled() {
        if(!enabled()) throw new PaymentException(org.springframework.http.HttpStatus.NOT_FOUND,"DEMO_PAYMENT_UNAVAILABLE","Demo payment processing is unavailable.");
    }
}
