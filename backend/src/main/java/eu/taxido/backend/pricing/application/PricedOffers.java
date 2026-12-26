package eu.taxido.backend.pricing.application;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.pricing.domain.PriceBreakdown;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.domain.RoutingProvider.VerifiedRoute;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Priced estimates kept in this process, so a quote for an unchanged route needs no second Google route.
 * Holds TAXIDO prices and route points only. Google distance, duration and geometry are never kept, because the
 * EEA terms allow no caching of them. A lost or unknown token only means that the quote is routed again.
 */
@Component
public class PricedOffers {
    static final int MAX_OFFERS=10_000;
    /** Bounds quotes written without a routed-quote rate limit check. */
    static final int MAX_QUOTES=20;
    public record Price(UUID tariffId,PriceBreakdown breakdown) { }
    /** The route carries no metrics or geometry. */
    record Held(VerifiedRoute route,Price price) { }
    private static final class Entry {
        final VerifiedRoute route;final Map<Integer,String> placeIds;final Map<String,Price> prices;final Instant expiresAt;
        UUID owner;int quotes;
        Entry(VerifiedRoute route,Map<Integer,String> placeIds,Map<String,Price> prices,Instant expiresAt) {
            this.route=route;this.placeIds=placeIds;this.prices=prices;this.expiresAt=expiresAt;
        }
    }
    private final Clock clock;
    private final Duration ttl;
    private final GoogleUsageTelemetry telemetry;
    private final SecureRandom random=new SecureRandom();
    /** Insertion order is expiry order because the lifetime is constant. */
    private final LinkedHashMap<String,Entry> entries=new LinkedHashMap<>();

    public PricedOffers(Clock clock,GoogleUsageTelemetry telemetry,@Value("${taxido.pricing.public.offer-ttl:PT60M}") Duration ttl) {
        if(ttl==null || ttl.compareTo(Duration.ofMinutes(1))<0 || ttl.compareTo(Duration.ofHours(2))>0)
            throw new IllegalArgumentException("Priced offer TTL must be between one minute and two hours");
        this.clock=clock;this.telemetry=telemetry;this.ttl=ttl;
    }
    /** Returns null when this route must be verified again for a quote. */
    String hold(VerifiedRoute route,Map<Integer,String> placeIds,Map<String,Price> prices) {
        if(prices.isEmpty() || !route.google()) return null;
        var bytes=new byte[32];random.nextBytes(bytes);
        String token=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var now=clock.instant();
        synchronized(entries) {
            var oldest=entries.values().iterator();
            while(oldest.hasNext() && !now.isBefore(oldest.next().expiresAt)) oldest.remove();
            if(entries.size()>=MAX_OFFERS) entries.pollFirstEntry();
            entries.put(token,new Entry(route.withoutMetrics(),Map.copyOf(placeIds),Map.copyOf(prices),now.plus(ttl)));
        }
        return token;
    }
    /** The first account that uses a token owns it. Any difference in the route is a miss. */
    Optional<Held> find(String token,UUID owner,RouteRequest request,Map<Integer,String> placeIds,String category) {
        if(token==null) return miss("no_token");
        synchronized(entries) {
            var entry=entries.get(token);
            if(entry==null || !clock.instant().isBefore(entry.expiresAt)) return miss("expired");
            var price=entry.prices.get(category);
            if(entry.owner!=null && !entry.owner.equals(owner) || !entry.route.request().equals(request)
                    || !entry.placeIds.equals(placeIds) || price==null) return miss("mismatch");
            if(entry.quotes>=MAX_QUOTES) return miss("quote_limit");
            entry.owner=owner;entry.quotes++;
            return Optional.of(new Held(entry.route,price));
        }
    }
    private Optional<Held> miss(String reason) {telemetry.quoteRoute("routed",reason);return Optional.empty();}
}
