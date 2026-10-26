package eu.taxido.backend.pricing.application;

import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Shared per-process HTTP guard for Pricing and Matrix, not a Google project/distributed quota. */
@Component
public class GoogleCallBudget {
    private final int maximum;
    private final int pricingReserve;
    private final ArrayDeque<Long> calls=new ArrayDeque<>();
    public GoogleCallBudget(@Value("${taxido.google.calls-per-minute:120}") int maximum,
            @Value("${taxido.google.pricing-reserve:20}") int pricingReserve) {
        if(maximum<1 || maximum>600 || pricingReserve<0 || pricingReserve>=maximum) throw new IllegalArgumentException("Invalid shared Google budget");
        this.maximum=maximum;this.pricingReserve=pricingReserve;
    }
    public synchronized boolean acquire(boolean pricing) {
        long now=System.nanoTime();while(!calls.isEmpty() && now-calls.getFirst()>=TimeUnit.MINUTES.toNanos(1)) calls.removeFirst();
        if(calls.size()>=(pricing?maximum:maximum-pricingReserve)) return false;
        calls.addLast(now);return true;
    }
}
