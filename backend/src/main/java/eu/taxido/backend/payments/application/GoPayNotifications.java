package eu.taxido.backend.payments.application;

import eu.taxido.backend.bookings.application.BookingPaymentAccess;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.payments.infrastructure.GoPayConfiguration;
import eu.taxido.backend.payments.repository.GoPayOperationRepository;
import eu.taxido.backend.payments.repository.PaymentIntentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** An unauthenticated notification may only schedule a bounded authenticated status read. */
@Service
public class GoPayNotifications {
    private final GoPayConfiguration config;private final GoPayOperationRepository operations;private final PaymentIntentRepository intents;
    private final IdentityAccountAccess accounts;private final BookingPaymentAccess bookings;
    public GoPayNotifications(GoPayConfiguration config,GoPayOperationRepository operations,PaymentIntentRepository intents,IdentityAccountAccess accounts,BookingPaymentAccess bookings) {
        this.config=config;this.operations=operations;this.intents=intents;this.accounts=accounts;this.bookings=bookings;
    }
    @Transactional(timeout=2)
    public void received(long payment) {
        if(!config.enabled())throw PaymentService.cardUnavailable();
        var target=operations.notificationTarget(config.environment(),config.merchantGoId(),payment);
        if(target.isEmpty())return;
        var hint=target.get();accounts.lockExistingAccount(hint.owner());
        var existing=intents.byId(hint.intent()).orElseThrow();if(existing.booking()!=null)bookings.read(existing.booking(),null,true);
        var i=intents.own(hint.intent(),hint.owner(),true).orElseThrow();operations.provider(i.id(),true);
        operations.notification(config.environment(),config.merchantGoId(),payment);operations.status(i.id(),java.time.Instant.now());
    }
}
