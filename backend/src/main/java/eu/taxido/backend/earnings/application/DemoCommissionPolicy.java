package eu.taxido.backend.earnings.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import eu.taxido.backend.payments.application.DemoPaymentPolicy;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** A version identifies immutable DEMO terms, never a commercially approved commission. */
@Component
public class DemoCommissionPolicy {
    private final boolean enabled;
    private final String version;
    private final BigDecimal rate;

    public DemoCommissionPolicy(Environment environment,DemoPaymentPolicy payments) {
        enabled=environment.getProperty("taxido.earnings.demo.enabled",Boolean.class,false);
        version=environment.getProperty("taxido.earnings.demo.policy-version");
        var configured=environment.getProperty("taxido.earnings.demo.commission-rate");
        rate=!enabled || configured==null || configured.isBlank()?null:new BigDecimal(configured);
        if(enabled && (!payments.enabled() || version==null || !version.matches("[A-Za-z0-9_-]{1,64}")
                || rate==null || rate.signum()<0 || rate.compareTo(BigDecimal.ONE)>0 || rate.stripTrailingZeros().scale()>8)) {
            throw new IllegalArgumentException("Earnings require isolated DEMO payments and an explicit versioned DEMO commission rate (0..1, up to 8 decimals).");
        }
    }
    public boolean enabled() {return enabled;}
    public String version() {return version;}
    public BigDecimal rate() {return rate;}
    public BigDecimal commission(BigDecimal gross) {return gross.multiply(rate).setScale(2,RoundingMode.HALF_UP);}
}
