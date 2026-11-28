package eu.taxido.backend.earnings.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import eu.taxido.backend.payments.application.PaymentService;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

@Component
public final class SandboxCommissionPolicy {
    public static final int VERSION=1;
    public static final BigDecimal RATE=new BigDecimal("0.10");
    public static final String BASIS="GROSS_TOTAL";
    public static final RoundingMode ROUNDING=RoundingMode.HALF_UP;
    private final boolean isolated;
    private final Instant activatedAt;
    private final String reference;

    SandboxCommissionPolicy(Environment environment,PaymentService payments) {
        boolean local=environment.acceptsProfiles(Profiles.of("(local | test) & !staging & !prod & !production"));
        boolean staging=java.util.Arrays.equals(environment.getActiveProfiles(),new String[]{"staging"});
        isolated=local || staging;
        boolean enabled=environment.getProperty("taxido.earnings.sandbox.enabled",Boolean.class,false);
        if(!enabled) {
            activatedAt=null;
            reference=null;
            return;
        }
        if(!(local && payments.sandboxCheckoutEnabled() || staging && payments.stagingSandboxEnabled()))
            throw new IllegalArgumentException("Sandbox earnings require an isolated runtime and approved Sandbox payments.");
        activatedAt=Instant.parse(environment.getRequiredProperty("taxido.earnings.sandbox.activation-at")).truncatedTo(ChronoUnit.MICROS);
        reference=environment.getRequiredProperty("taxido.earnings.sandbox.activation-reference");
        if(!reference.matches("[A-Za-z0-9_./:-]{8,150}"))
            throw new IllegalArgumentException("Sandbox earnings require an explicit activation reference.");
    }
    boolean admits(Instant bookedAt) {return activatedAt!=null && !bookedAt.isBefore(activatedAt);}
    boolean isolated() {return isolated;}
    public Instant activatedAt() {return activatedAt;}
    public String reference() {return reference;}
    public static BigDecimal commission(BigDecimal gross,BigDecimal storedRate,RoundingMode storedRounding) {
        return gross.multiply(storedRate).setScale(2,storedRounding);
    }
}
