package eu.taxido.backend.pricing.domain;

import java.time.Instant;
import java.util.UUID;
import eu.taxido.backend.pricing.domain.RoutingProvider.VerifiedRoute;

public record PriceQuote(UUID quoteId,UUID ownerAccountId,VerifiedRoute route,TariffVersion tariff,String currency,
                         PriceBreakdown breakdown,Instant createdAt,Instant expiresAt) {
    @Override public String toString() { return "PriceQuote[quoteId="+quoteId+"]"; }
}
