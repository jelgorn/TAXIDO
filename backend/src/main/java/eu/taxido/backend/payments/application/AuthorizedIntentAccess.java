package eu.taxido.backend.payments.application;

import java.time.Clock;
import java.util.UUID;
import eu.taxido.backend.payments.repository.PaymentIntentRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Narrow owning-module proof for the mandatory Booking transaction; no adapter execution. */
@Service
public class AuthorizedIntentAccess {
    private final PaymentIntentRepository repository;private final Clock clock;private final DemoPaymentPolicy policy;
    public AuthorizedIntentAccess(PaymentIntentRepository repository,Clock clock,DemoPaymentPolicy policy) {this.repository=repository;this.clock=clock;this.policy=policy;}
    public Authorization require(UUID id,UUID owner,UUID quote) {
        policy.requireEnabled();
        var intent=repository.own(id,owner,true).orElseThrow(()->new PaymentException(HttpStatus.NOT_FOUND,"INTENT_NOT_FOUND","Payment intent was not found."));
        if(!intent.status().equals("AUTHORIZED") || intent.authorized()==null || !intent.quote().equals(quote) || !clock.instant().isBefore(intent.expires()) || intent.booking()!=null)
            throw new PaymentException(HttpStatus.CONFLICT,"INTENT_NOT_AUTHORIZED","A fresh authorized intent is required.");
        return new Authorization(intent.id(),intent.authorized(),intent.reference());
    }
    public record Authorization(UUID intentId,java.time.Instant authorizedAt,UUID reference) { }
    public void requireCashQuoteAvailable(UUID quote) {if(repository.conflictingQuote(quote))throw new PaymentException(HttpStatus.CONFLICT,"CARD_INTENT_UNRESOLVED","Resolve the existing card intent before changing payment method.");}
}
