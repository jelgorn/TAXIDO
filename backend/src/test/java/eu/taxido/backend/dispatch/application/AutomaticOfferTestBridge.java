package eu.taxido.backend.dispatch.application;

/** Test-only in-process bridge. No production endpoint or scheduler, and no SQL business inserts. */
public final class AutomaticOfferTestBridge {
    private AutomaticOfferTestBridge() { }
    public static AutomaticOfferDecision decision(DriverPickupEtaProvider.Eta eta) {return AutomaticOfferDecision.ranked(eta);}
    public static AutomaticOfferDecision decision(DriverPickupEtaProvider.Eta eta,AutomaticDispatchClaim claim) {return AutomaticOfferDecision.ranked(eta,claim);}
}
