package eu.taxido.backend.pricing.application;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Single-instance public budget, independent of authenticated provider budgets. No route retention. */
@Component
public class PublicEstimateAdmission {
    private final boolean enabled;
    private final int maximum,perClient,concurrent;
    private final ArrayDeque<Long> requests=new ArrayDeque<>();
    private final Map<String,ArrayDeque<Long>> clients=new HashMap<>();
    private int active,failures;
    private long circuitUntil;
    private final java.util.function.LongSupplier ticker;
    @org.springframework.beans.factory.annotation.Autowired
    public PublicEstimateAdmission(@Value("${taxido.pricing.public.enabled:false}") boolean enabled,
            @Value("${taxido.pricing.public.verified-instance-count:0}") int instances,
            @Value("${taxido.pricing.public.requests-per-minute:10}") int maximum,
            @Value("${taxido.pricing.public.client-requests-per-minute:3}") int perClient,
            @Value("${taxido.pricing.public.max-concurrent:1}") int concurrent) {
        this(enabled,instances,maximum,perClient,concurrent,System::nanoTime);
    }
    PublicEstimateAdmission(boolean enabled,int instances,int maximum,int perClient,int concurrent,java.util.function.LongSupplier ticker) {
        if((enabled && instances!=1) || maximum<1 || maximum>10 || perClient<1 || perClient>maximum || concurrent<1 || concurrent>2)
            throw new IllegalArgumentException("Public estimates require verified single-instance deployment and bounded limits");
        this.enabled=enabled;this.maximum=maximum;this.perClient=perClient;this.concurrent=concurrent;this.ticker=ticker;
    }
    public synchronized void acquire(String client) {
        if(!enabled) throw new PricingException(HttpStatus.SERVICE_UNAVAILABLE,"PUBLIC_ESTIMATES_DISABLED","Public estimates are disabled.");
        long now=ticker.getAsLong();
        if(circuitUntil!=0 && now-circuitUntil<0) throw new PricingException(HttpStatus.SERVICE_UNAVAILABLE,"PUBLIC_ESTIMATES_UNAVAILABLE","Public estimates are temporarily unavailable.");
        prune(requests,now);clients.values().forEach(q->prune(q,now));clients.values().removeIf(ArrayDeque::isEmpty);
        if(requests.size()>=maximum || active>=concurrent || (clients.containsKey(client) && clients.get(client).size()>=perClient))
            throw new PricingException(HttpStatus.TOO_MANY_REQUESTS,"PUBLIC_BUDGET_EXHAUSTED","Public estimate limit reached.");
        // Map cardinality cannot exceed the hard aggregate request budget in this rolling window.
        clients.computeIfAbsent(client,key->new ArrayDeque<>()).addLast(now);requests.addLast(now);active++;
    }
    public synchronized void release(boolean failed) {
        active--;
        if(failed) {if(++failures>=3) circuitUntil=ticker.getAsLong()+TimeUnit.SECONDS.toNanos(30);}
        else failures=0;
    }
    private void prune(ArrayDeque<Long> queue,long now) {while(!queue.isEmpty() && now-queue.getFirst()>=TimeUnit.MINUTES.toNanos(1)) queue.removeFirst();}
}
