package eu.taxido.backend.payments.application;

import java.util.UUID;
import org.springframework.core.env.Environment;

/** Retired compatibility symbol. Only explicit test doubles may produce synthetic outcomes. */
public class ServerDemoPaymentAdapter implements DemoPaymentAdapter {
    public ServerDemoPaymentAdapter(DemoPaymentPolicy policy,Environment environment) { }
    public Outcome execute(UUID reference,String operation) {throw PaymentService.cardUnavailable();}
    public Outcome reconcile(UUID reference) {throw PaymentService.cardUnavailable();}
}
