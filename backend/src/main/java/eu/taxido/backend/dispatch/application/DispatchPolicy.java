package eu.taxido.backend.dispatch.application;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class DispatchPolicy {
    public static final Duration AUTOMATIC_RESPONSE_WINDOW=Duration.ofSeconds(15);
    /** How far the driver may move from the origin of a computed ETA before it must be bought again. */
    static final double AUTOMATIC_ORIGIN_DRIFT_METERS=100;
    private final boolean enabled;
    private final int batchSize;
    public DispatchPolicy(@Value("${taxido.dispatch.offers.enabled:false}") boolean enabled,
            @Value("${taxido.dispatch.offers.batch-size:100}") int batchSize) {
        this.enabled=enabled;
        if(batchSize<1 || batchSize>500) throw new IllegalArgumentException("Dispatch batch size must be between 1 and 500");
        this.batchSize=batchSize;
    }
    public boolean enabled() {return enabled;}
    public int batchSize() {return batchSize;}
}
