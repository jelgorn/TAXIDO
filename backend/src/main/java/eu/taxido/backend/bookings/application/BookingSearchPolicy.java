package eu.taxido.backend.bookings.application;

import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class BookingSearchPolicy {
    private final boolean enabled;
    private final Duration timeout;
    private final int batchSize;
    public BookingSearchPolicy(@Value("${taxido.bookings.search.enabled:false}") boolean enabled,
            @Value("${taxido.bookings.search.timeout:}") String timeout,
            @Value("${taxido.bookings.search.batch-size:100}") int batchSize) {
        this.enabled=enabled;
        this.timeout=timeout.isBlank()?null:Duration.parse(timeout);
        if((enabled && this.timeout==null) || (this.timeout!=null && (this.timeout.isNegative() || this.timeout.isZero()
                || this.timeout.compareTo(Duration.ofDays(1))>0 || this.timeout.toNanosPart()%1000!=0))) {
            throw new IllegalArgumentException("Enabled Booking search requires an explicit positive timeout, at most one day, with microsecond precision");
        }
        if(batchSize<1 || batchSize>500) throw new IllegalArgumentException("Booking expiration batch size must be between 1 and 500");
        this.batchSize=batchSize;
    }
    public boolean enabled() {return enabled;}
    public int batchSize() {return batchSize;}
    public Instant deadline(Instant createdAt) {return enabled?createdAt.plus(timeout):null;}
}
