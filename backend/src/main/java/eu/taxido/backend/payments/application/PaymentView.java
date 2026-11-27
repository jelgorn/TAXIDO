package eu.taxido.backend.payments.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record PaymentView(UUID paymentId,UUID bookingId,String method,String mode,String status,BigDecimal amount,String currency,Instant createdAt,Instant authorizedAt,Instant settledAt,String environment,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String reconciliation) {
    public PaymentView(UUID paymentId,UUID bookingId,String method,String mode,String status,BigDecimal amount,String currency,Instant createdAt,Instant authorizedAt,Instant settledAt,String environment) {
        this(paymentId,bookingId,method,mode,status,amount,currency,createdAt,authorizedAt,settledAt,environment,null);
    }
    PaymentView withReconciliation(String value) {
        return new PaymentView(paymentId,bookingId,method,mode,status,amount,currency,createdAt,authorizedAt,settledAt,environment,value);
    }
    @Override public String toString() {return "PaymentView[redacted]";}
}
