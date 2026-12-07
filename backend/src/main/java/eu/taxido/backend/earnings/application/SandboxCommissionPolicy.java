package eu.taxido.backend.earnings.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import eu.taxido.backend.earnings.repository.EarningsRepository;
import eu.taxido.backend.payments.application.PaymentService;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

@Component
public final class SandboxCommissionPolicy {
    private final boolean isolated;
    private final Instant activatedAt;
    private final String reference;
    private final short version;

    SandboxCommissionPolicy(Environment environment,PaymentService payments,EarningsRepository repository) {
        boolean local=environment.acceptsProfiles(Profiles.of("(local | test) & !staging & !prod & !production"));
        boolean staging=java.util.Arrays.equals(environment.getActiveProfiles(),new String[]{"staging"});
        isolated=local || staging;
        boolean enabled=environment.getProperty("taxido.earnings.sandbox.enabled",Boolean.class,false);
        if(!enabled) {
            activatedAt=null;
            reference=null;
            version=0;
            return;
        }
        if(!(local && payments.sandboxCheckoutEnabled() || staging && payments.stagingSandboxEnabled()))
            throw new IllegalArgumentException("Sandbox earnings require an isolated runtime and approved Sandbox payments.");
        activatedAt=Instant.parse(environment.getRequiredProperty("taxido.earnings.sandbox.activation-at")).truncatedTo(ChronoUnit.MICROS);
        reference=environment.getRequiredProperty("taxido.earnings.sandbox.activation-reference");
        if(!reference.matches("[A-Za-z0-9_./:-]{8,150}"))
            throw new IllegalArgumentException("Sandbox earnings require an explicit activation reference.");
        version=Short.parseShort(environment.getRequiredProperty("taxido.earnings.sandbox.policy-version"));
        if(!repository.hasSandboxCommissionPolicy(version))
            throw new IllegalArgumentException("Sandbox earnings require a defined commission policy version.");
    }
    boolean admits(Instant bookedAt) {return activatedAt!=null && !bookedAt.isBefore(activatedAt);}
    boolean isolated() {return isolated;}
    public Instant activatedAt() {return activatedAt;}
    public String reference() {return reference;}
    public short version() {return version;}
    public static BigDecimal commission(BigDecimal gross,BigDecimal storedRate,RoundingMode storedRounding) {
        return gross.multiply(storedRate).setScale(2,storedRounding);
    }
}
