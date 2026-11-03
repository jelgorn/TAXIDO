package eu.taxido.backend.payments.application;

import java.util.UUID;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public class ServerDemoPaymentAdapter implements DemoPaymentAdapter {
    private final DemoPaymentPolicy policy;private final Environment environment;
    public ServerDemoPaymentAdapter(DemoPaymentPolicy policy,Environment environment) {this.policy=policy;this.environment=environment;}
    public Outcome execute(UUID reference,String operation) {policy.requireEnabled();return outcome(operation.toLowerCase(java.util.Locale.ROOT));}
    public Outcome reconcile(UUID reference) {policy.requireEnabled();return outcome("reconcile");}
    private Outcome outcome(String operation) {
        try{return Outcome.valueOf(environment.getProperty("taxido.payments.demo."+operation+"-outcome","SUCCESS"));}
        catch(IllegalArgumentException invalid){throw new PaymentException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,"DEMO_CONFIGURATION_INVALID","Demo adapter configuration is invalid.");}
    }
}
