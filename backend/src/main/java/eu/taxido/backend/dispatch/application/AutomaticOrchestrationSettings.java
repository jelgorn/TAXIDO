package eu.taxido.backend.dispatch.application;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("taxido.dispatch.automatic")
public record AutomaticOrchestrationSettings(@DefaultValue("false") boolean workerEnabled,
        @DefaultValue("PT1S") Duration pollDelay,@DefaultValue("20") int maxBookingsPerBatch,
        @DefaultValue("2") int maxConcurrentEvaluations,@DefaultValue("PT30S") Duration leaseDuration,
        @DefaultValue("PT2S") Duration retryBackoffMin,@DefaultValue("PT1M") Duration retryBackoffMax,
        @DefaultValue("12") int maxBookingAttempts,@DefaultValue("PT15S") Duration responseWindow,
        @DefaultValue("PT15M") Duration maxSearchAge) {
    public AutomaticOrchestrationSettings {
        if(!bounded(pollDelay,100,30000) || maxBookingsPerBatch<1 || maxBookingsPerBatch>100
                || maxConcurrentEvaluations<1 || maxConcurrentEvaluations>4 || !bounded(leaseDuration,2000,120000)
                || !bounded(retryBackoffMin,100,30000) || !bounded(retryBackoffMax,retryBackoffMin.toMillis(),300000)
                || maxBookingAttempts<1 || maxBookingAttempts>100 || !DispatchPolicy.AUTOMATIC_RESPONSE_WINDOW.equals(responseWindow)
                || !bounded(maxSearchAge,responseWindow.toMillis(),86400000)) throw new IllegalArgumentException("Invalid automatic orchestration limits");
    }
    private static boolean bounded(Duration d,long min,long max) {return d!=null && d.toMillis()>=min && d.toMillis()<=max && d.toNanosPart()%1000000==0;}
    public Duration backoff(int attempts) {return Duration.ofMillis(Math.min(retryBackoffMax.toMillis(),retryBackoffMin.toMillis()*(1L<<Math.min(20,Math.max(0,attempts-1)))));}
}
