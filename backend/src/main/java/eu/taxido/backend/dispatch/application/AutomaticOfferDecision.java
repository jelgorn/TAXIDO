package eu.taxido.backend.dispatch.application;

/** In-process capability issued only inside the dispatch application package after provider correlation/ranking.
 * Never deserialized, exposed in a controller or accepted from a browser. */
public final class AutomaticOfferDecision {
    private final DriverPickupEtaProvider.Eta eta;
    private AutomaticOfferDecision(DriverPickupEtaProvider.Eta eta) {this.eta=eta;}
    static AutomaticOfferDecision ranked(DriverPickupEtaProvider.Eta eta) {return new AutomaticOfferDecision(eta);}
    DriverPickupEtaProvider.Eta eta() {return eta;}
    @Override public String toString() {return "AutomaticOfferDecision[redacted]";}
}
