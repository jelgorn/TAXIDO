package eu.taxido.backend.pricing.domain;

import java.time.Instant;
import java.util.UUID;
import eu.taxido.backend.pricing.domain.RoutingProvider.VerifiedRoute;

public record PriceQuote(UUID quoteId,UUID ownerAccountId,VerifiedRoute route,TariffVersion tariff,String currency,
                         PriceBreakdown breakdown,Instant createdAt,Instant expiresAt,
                         @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String availability) {
    public PriceQuote(UUID quoteId,UUID ownerAccountId,VerifiedRoute route,TariffVersion tariff,String currency,
                      PriceBreakdown breakdown,Instant createdAt,Instant expiresAt) {
        this(quoteId,ownerAccountId,route,tariff,currency,breakdown,createdAt,expiresAt,null);
    }
    @Override public String toString() { return "PriceQuote[quoteId="+quoteId+"]"; }
}
