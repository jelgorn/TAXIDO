package eu.taxido.backend.payments.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record PaymentIntentView(UUID intentId,UUID quoteId,String method,String mode,BigDecimal amount,String currency,
        String status,Instant createdAt,Instant expiresAt,Instant authorizedAt,UUID bookingId,int revision,String gwUrl,String environment,String providerState,boolean checkoutResolved) {
    @Override public String toString() {return "PaymentIntentView[redacted]";}
}
