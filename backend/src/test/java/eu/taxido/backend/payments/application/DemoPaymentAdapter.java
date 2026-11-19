package eu.taxido.backend.payments.application;

import java.util.UUID;

/** No card data, network PSP, real settlement or automatic retry. References identify a simulated operation. */
public interface DemoPaymentAdapter {
    enum Outcome { SUCCESS, REJECTED, UNKNOWN }
    Outcome execute(UUID reference,String operation);
    Outcome reconcile(UUID reference);
}
