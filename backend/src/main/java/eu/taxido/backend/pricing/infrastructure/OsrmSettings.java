package eu.taxido.backend.pricing.infrastructure;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("taxido.pricing.osrm")
public record OsrmSettings(@DefaultValue("false") boolean enabled,@DefaultValue("") String baseUrl,
        @DefaultValue("") String allowedAddresses,@DefaultValue("false") boolean allowLoopback,
        @DefaultValue("PT1S") Duration connectTimeout,@DefaultValue("PT3S") Duration responseTimeout,
        @DefaultValue("1") int retries,@DefaultValue("262144") int maxResponseBytes,
        @DefaultValue("4") int maxConcurrent,@DefaultValue("60") int requestsPerMinute,
        @DefaultValue("100") int maxSnapMeters,@DefaultValue("") String coverageFile) {
    public OsrmSettings {
        if(connectTimeout==null || responseTimeout==null || connectTimeout.toMillis()<50 || connectTimeout.compareTo(Duration.ofSeconds(5))>0
                || responseTimeout.compareTo(connectTimeout)<0 || responseTimeout.compareTo(Duration.ofSeconds(10))>0
                || retries<0 || retries>1 || maxResponseBytes<1024 || maxResponseBytes>1048576 || maxConcurrent<1 || maxConcurrent>16
                || requestsPerMinute<1 || requestsPerMinute>600 || maxSnapMeters<1 || maxSnapMeters>1000) {
            throw new IllegalArgumentException("OSRM limits are invalid.");
        }
    }
    @Override public String toString() {return "OsrmSettings[redacted]";}
}
