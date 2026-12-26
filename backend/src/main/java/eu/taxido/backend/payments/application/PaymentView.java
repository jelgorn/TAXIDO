package eu.taxido.backend.payments.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record PaymentView(UUID paymentId,UUID bookingId,String mode,String status,BigDecimal amount,String currency,Instant createdAt,Instant authorizedAt,Instant settledAt,String environment,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String reconciliation,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String review,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Boolean reservationLost) {
    public PaymentView(UUID paymentId,UUID bookingId,String mode,String status,BigDecimal amount,String currency,Instant createdAt,Instant authorizedAt,Instant settledAt,String environment) {
        this(paymentId,bookingId,mode,status,amount,currency,createdAt,authorizedAt,settledAt,environment,null,null,null);
    }
    PaymentView with(String reconciliation,String review,boolean lost) {
        return new PaymentView(paymentId,bookingId,mode,status,amount,currency,createdAt,authorizedAt,settledAt,environment,reconciliation,review,lost?Boolean.TRUE:null);
    }
    @Override public String toString() {return "PaymentView[redacted]";}
}
