package eu.taxido.backend.dispatch.application;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class DispatchPolicy {
    private final boolean enabled;
    private final Duration ttl;
    private final int batchSize;
    public DispatchPolicy(@Value("${taxido.dispatch.offers.enabled:false}") boolean enabled,
            @Value("${taxido.dispatch.offers.ttl:}") String ttl,@Value("${taxido.dispatch.offers.batch-size:100}") int batchSize) {
        this.enabled=enabled;this.ttl=ttl.isBlank()?null:Duration.parse(ttl);
        if((enabled && this.ttl==null) || (this.ttl!=null && (this.ttl.isZero() || this.ttl.isNegative() || this.ttl.compareTo(Duration.ofDays(1))>0 || this.ttl.toNanosPart()%1000!=0))) {
            throw new IllegalArgumentException("Enabled Dispatch offers require an explicit positive TTL, at most one day, with microsecond precision");
        }
        if(batchSize<1 || batchSize>500) throw new IllegalArgumentException("Dispatch batch size must be between 1 and 500");
        this.batchSize=batchSize;
    }
    public boolean enabled() {return enabled;}
    public Duration ttl() {return ttl;}
    public int batchSize() {return batchSize;}
}
