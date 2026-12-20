package eu.taxido.backend.dispatch.application;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("taxido.dispatch.automatic")
public record AutomaticDispatchSettings(@DefaultValue("false") boolean enabled,
        @DefaultValue("5") int candidates,@DefaultValue({"5000","10000","20000"}) List<Integer> radiiMeters,
        @DefaultValue("3") int maxRounds,@DefaultValue("60") int bookingElements,
        @DefaultValue("120") int elementsPerMinute,@DefaultValue("60") int callsPerMinute,
        @DefaultValue("2") int concurrentRequests,@DefaultValue("PT0.5S") Duration connectTimeout,
        @DefaultValue("PT2.5S") Duration responseTimeout,@DefaultValue("PT4S") Duration roundDeadline,
        @DefaultValue("1") int retries,@DefaultValue("65536") int maxResponseBytes,
        @DefaultValue("PT5S") Duration etaTtl,@DefaultValue("5") int breakerSamples,
        @DefaultValue("PT30S") Duration breakerWindow,@DefaultValue("PT30S") Duration breakerOpen,
        @DefaultValue("10000") int trackedBookings,@DefaultValue("GOOGLE") String provider,
        @DefaultValue("") String apiKey,@DefaultValue("https://routes.googleapis.com/distanceMatrix/v2:computeRouteMatrix") String endpoint,
        @DefaultValue("false") boolean isolatedTest,@DefaultValue("TRAFFIC_AWARE") String routingPreference,
        @DefaultValue("-1") int gpsFreshnessReserveSeconds) {
    public AutomaticDispatchSettings {
        if(candidates<1 || candidates>5 || maxRounds<1 || maxRounds>3 || radiiMeters==null || radiiMeters.isEmpty()
                || radiiMeters.size()>maxRounds || bookingElements<1 || bookingElements>60 || elementsPerMinute<1 || elementsPerMinute>120
                || callsPerMinute<1 || callsPerMinute>120 || concurrentRequests<1 || concurrentRequests>2
                || !duration(connectTimeout,Duration.ofMillis(50),Duration.ofMillis(500))
                || !duration(responseTimeout,connectTimeout,Duration.ofMillis(2500))
                || !duration(roundDeadline,responseTimeout,Duration.ofSeconds(4)) || !duration(etaTtl,Duration.ofMillis(1),Duration.ofSeconds(5))
                || retries<0 || retries>1 || maxResponseBytes<1024 || maxResponseBytes>262144
                || breakerSamples<2 || breakerSamples>100 || !duration(breakerWindow,Duration.ofSeconds(1),Duration.ofMinutes(1))
                || !duration(breakerOpen,Duration.ofSeconds(1),Duration.ofMinutes(1)) || trackedBookings<1 || trackedBookings>100000
                || !List.of("GOOGLE","DISABLED").contains(provider) || !List.of("TRAFFIC_AWARE","TRAFFIC_UNAWARE").contains(routingPreference)
                || !List.of(-1,0,2,5).contains(gpsFreshnessReserveSeconds))
            throw new IllegalArgumentException("Invalid automatic dispatch limits");
        int previous=0;
        for(Integer radius:radiiMeters) {if(radius==null || radius<=previous || radius>20000) throw new IllegalArgumentException("Invalid dispatch radii");previous=radius;}
        radiiMeters=List.copyOf(radiiMeters);
    }
    public boolean gpsFreshnessReserveEnabled() {return gpsFreshnessReserveSeconds>=0;}
    Instant minimumGpsExpiry(Instant offerExpiry) {return offerExpiry.plusSeconds(gpsFreshnessReserveSeconds);}
    boolean gpsCoversOffer(Instant gpsExpiry,Instant offerExpiry) {
        return !gpsFreshnessReserveEnabled() || !gpsExpiry.isBefore(minimumGpsExpiry(offerExpiry));
    }
    private static boolean duration(Duration value,Duration min,Duration max) {return value!=null && value.compareTo(min)>=0 && value.compareTo(max)<=0 && value.toNanosPart()%1000000==0;}
    @Override public String toString() {return "AutomaticDispatchSettings[redacted]";}
}
