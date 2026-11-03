package eu.taxido.backend.payments.application;

import eu.taxido.backend.payments.repository.PaymentRepository;

public final class PaymentDispatchEligibility {
    private PaymentDispatchEligibility() { }
    public static String relationSql() {return PaymentRepository.authorizedBookingsSql();}
}
