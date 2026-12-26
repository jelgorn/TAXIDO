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
    /** Billed SKUs with the first paid tier of the Google list price (USD per 1,000 units, checked 2026-12-26). */
    public enum Sku {
        COMPUTE_ROUTES_ESSENTIALS(5), ROUTE_MATRIX_ESSENTIALS(5), ROUTE_MATRIX_PRO(10);
        private final double usdPerThousand;
        Sku(double usdPerThousand) { this.usdPerThousand = usdPerThousand; }
        public static Sku matrix(String routingPreference) {
            return "TRAFFIC_UNAWARE".equals(routingPreference) ? ROUTE_MATRIX_ESSENTIALS : ROUTE_MATRIX_PRO;
        }
    }
    public enum Purpose { PUBLIC_ESTIMATE, QUOTE, DEMO, DISPATCH }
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

    /** An identical request that joined one already in flight, so it cost nothing. */
    public void deduplicated(Unit unit, Purpose purpose) {
        meters.counter("taxido.google.deduplicated","unit",unit.name(),"purpose",purpose.name()).increment();
    }

    /** Whether a customer quote reused the priced estimate or needed its own route, and why. */
    public void quoteRoute(String source, String reason) {
        meters.counter("taxido.google.quote.route","source",source,"reason",reason).increment();
    }

    public HttpResponse<byte[]> attempt(Unit unit, Sku sku, Purpose purpose, int attempt, int units, Supplier<HttpResponse<byte[]>> send,
            Function<RuntimeException,String> failureResult) {
        String kind = attempt == 0 ? "initial" : "retry";
        meters.counter("taxido.google.provider.attempts","unit",unit.name(),"attempt",kind).increment();
        meters.counter("taxido.google.provider.dispatched.units","unit",unit.name(),"attempt",kind).increment(units);
        meters.counter("taxido.google.sku.units","sku",sku.name(),"purpose",purpose.name(),"attempt",kind).increment(units);
        // Upper bound: free monthly allowance and unbilled failures are not deducted.
        meters.counter("taxido.google.sku.list.cost.usd","sku",sku.name(),"purpose",purpose.name()).increment(units * sku.usdPerThousand / 1000);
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
