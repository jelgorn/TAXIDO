package eu.taxido.backend.dispatch.application;

/** In-process capability issued only inside the dispatch application package after provider correlation/ranking.
 * Never deserialized, exposed in a controller or accepted from a browser. */
public final class AutomaticOfferDecision {
    private final DriverPickupEtaProvider.Eta eta;
    private final AutomaticDispatchClaim claim;
    private AutomaticOfferDecision(DriverPickupEtaProvider.Eta eta,AutomaticDispatchClaim claim) {this.eta=eta;this.claim=claim;}
    static AutomaticOfferDecision ranked(DriverPickupEtaProvider.Eta eta) {return new AutomaticOfferDecision(eta,null);}
    static AutomaticOfferDecision ranked(DriverPickupEtaProvider.Eta eta,AutomaticDispatchClaim claim) {return new AutomaticOfferDecision(eta,claim);}
    DriverPickupEtaProvider.Eta eta() {return eta;}
    AutomaticDispatchClaim claim() {return claim;}
    @Override public String toString() {return "AutomaticOfferDecision[redacted]";}
}
