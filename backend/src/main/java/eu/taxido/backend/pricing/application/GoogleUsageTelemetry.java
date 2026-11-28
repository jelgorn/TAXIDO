package eu.taxido.backend.pricing.application;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

@Component
public class GoogleUsageTelemetry {
    public enum Unit { ROUTES_HTTP_ATTEMPT, MATRIX_ELEMENT }
    public record Capacity(Unit unit, String period, String allocation, long reserved, long limit) {
        Tags tags() { return Tags.of("unit",unit.name(),"period",period,"allocation",allocation); }
    }

    private final MeterRegistry meters;
    private final MultiGauge limits, used, remaining;

    public GoogleUsageTelemetry(MeterRegistry meters) {
        this.meters = meters;
        limits = MultiGauge.builder("taxido.google.usage.limit").register(meters);
        used = MultiGauge.builder("taxido.google.usage.reserved").register(meters);
        remaining = MultiGauge.builder("taxido.google.usage.remaining").register(meters);
    }

    public void capacity(List<Capacity> rows) {
        limits.register(rows.stream().map(row -> MultiGauge.Row.of(row.tags(), row.limit())).toList(), true);
        used.register(rows.stream().map(row -> MultiGauge.Row.of(row.tags(), row.reserved())).toList(), true);
        remaining.register(rows.stream().map(row -> MultiGauge.Row.of(row.tags(), row.limit()-row.reserved())).toList(), true);
    }

    public void reserved(Unit unit, long units) {
        meters.counter("taxido.google.usage.reservation.units","unit",unit.name()).increment(units);
    }

    public void rejected(Unit unit, String reason) {
        meters.counter("taxido.google.usage.rejected","unit",unit.name(),"reason",reason).increment();
    }

    public void account(String decision) {
        meters.counter("taxido.google.quote.admission","decision",decision).increment();
        if (!"allowed".equals(decision)) rejected(Unit.ROUTES_HTTP_ATTEMPT, "limit".equals(decision) ? "account_limit" : "account_unavailable");
    }

    public HttpResponse<byte[]> attempt(Unit unit, int attempt, int units, Supplier<HttpResponse<byte[]>> send,
            Function<RuntimeException,String> failureResult) {
        String kind = attempt == 0 ? "initial" : "retry";
        meters.counter("taxido.google.provider.attempts","unit",unit.name(),"attempt",kind).increment();
        meters.counter("taxido.google.provider.dispatched.units","unit",unit.name(),"attempt",kind).increment(units);
        var timer = Timer.start(meters);
        String result = "transport";
        try {
            var response = send.get();
            int status = response.statusCode();
            result = status == 429 ? "http_429" : "http_" + status / 100 + "xx";
            return response;
        } catch (RuntimeException failure) {
            result = failureResult.apply(failure);
            throw failure;
        } finally {
            meters.counter("taxido.google.provider.results","unit",unit.name(),"result",result).increment();
            timer.stop(meters.timer("taxido.google.provider.latency","unit",unit.name()));
        }
    }
}
