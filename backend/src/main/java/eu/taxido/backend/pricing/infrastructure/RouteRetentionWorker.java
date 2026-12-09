package eu.taxido.backend.pricing.infrastructure;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class RouteRetentionWorker {
    private final JdbcTemplate jdbc;
    private final MeterRegistry metrics;

    RouteRetentionWorker(JdbcTemplate jdbc,MeterRegistry metrics) {
        this.jdbc=jdbc;
        this.metrics=metrics;
    }

    // The first scheduled run starts at startup. Each run commits at most one bounded batch.
    @Scheduled(fixedDelayString="PT10S")
    public void cleanup() {
        try {
            int removed=jdbc.queryForObject("SELECT taxido.remove_expired_operational_routes()",Integer.class);
            metrics.counter("taxido.pricing.route_retention.removed").increment(removed);
        } catch(RuntimeException unavailable) {
            metrics.counter("taxido.pricing.route_retention.unavailable").increment();
        }
    }
}
