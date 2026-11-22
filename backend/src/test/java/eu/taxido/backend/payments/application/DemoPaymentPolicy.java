package eu.taxido.backend.payments.application;

import org.springframework.core.env.Environment;

/** Retired compatibility symbol for historical tests and commission validation; no flag can enable it. */
public class DemoPaymentPolicy {
    public DemoPaymentPolicy(Environment environment) { }
    public boolean enabled() {return false;}
    public void requireEnabled() {throw PaymentService.cardUnavailable();}
}
