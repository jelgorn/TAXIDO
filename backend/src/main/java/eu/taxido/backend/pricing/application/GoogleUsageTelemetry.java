package eu.taxido.backend.pricing.application;

import java.net.http.HttpResponse;
import java.util.function.Function;
import java.util.function.Supplier;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

@Component
public class GoogleUsageTelemetry {
    public enum Unit { ROUTES_HTTP_ATTEMPT, MATRIX_ELEMENT }
    private final MeterRegistry meters;

    public GoogleUsageTelemetry(MeterRegistry meters) {
        this.meters = meters;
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
