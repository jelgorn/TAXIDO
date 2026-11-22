package eu.taxido.backend.payments.application;

import java.util.UUID;
import eu.taxido.backend.payments.repository.PaymentIntentRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Narrow owning-module proof for the mandatory Booking transaction; no adapter execution. */
@Service
public class AuthorizedIntentAccess {
    private final PaymentIntentRepository repository;private final eu.taxido.backend.identity.application.IdentityAccountAccess accounts;private final java.time.Clock clock;
    public AuthorizedIntentAccess(PaymentIntentRepository repository,eu.taxido.backend.identity.application.IdentityAccountAccess accounts,java.time.Clock clock) {this.repository=repository;this.accounts=accounts;this.clock=clock;}
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public UUID lockOwnerForBooking(UUID id) {
        var i=repository.byId(id).orElseThrow(()->new PaymentException(HttpStatus.NOT_FOUND,"INTENT_NOT_FOUND","Payment intent was not found."));
        accounts.lockActiveCustomer(i.owner());return i.owner();
    }
    public Authorization require(UUID id,UUID owner,UUID quote) {
        var i=repository.own(id,owner,true).orElseThrow(()->new PaymentException(HttpStatus.NOT_FOUND,"INTENT_NOT_FOUND","Payment intent was not found."));
        if(!i.mode().equals("GOPAY") || !i.status().equals("AUTHORIZED") || i.authorized()==null || !i.quote().equals(quote) || i.booking()!=null || !clock.instant().isBefore(i.expires()) || !repository.verifiedAuthorization(id))
            throw new PaymentException(HttpStatus.CONFLICT,"INTENT_NOT_AUTHORIZED","Verified fresh provider authorization is required.");
        return new Authorization(i.id(),i.authorized(),i.reference());
    }
    public record Authorization(UUID intentId,java.time.Instant authorizedAt,UUID reference) { }
    public void requireCashQuoteAvailable(UUID quote) {if(repository.conflictingQuote(quote))throw new PaymentException(HttpStatus.CONFLICT,"CARD_INTENT_UNRESOLVED","Resolve the existing card intent before changing payment method.");}
}
