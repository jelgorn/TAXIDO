# CUST-02 — referencia → komponent → interakcia → súbor → test

| Zdroj | Komponent / interakcia | Implementácia v Customer Android | Overenie |
|---|---|---|---|
| 03M §1–3 | Jeden mapový kontext, krokový panel, Back bez novej mutácie | app/CustomerAppShell.kt, feature/route/CustomerRouteLayout.kt, RouteScreen.kt | CustomerRouteDeviceTest, RoutePresentationTest, reálny RouteE2eDeviceTest |
| 03M §2 snap/IME | Textový úchyt + drag iba na úchyte; scroll viditeľného panela, focus a klávesnica | CustomerRouteLayout.kt, core/ui/design/TaxidoTextField.kt | addressFocusImeBackAndSheetGesture, CustomerShellDeviceTest |
| 04B2 select PNG | Neutrálna mapa nad rounded panelom, Lato heading a dominantné CTA | CustomerRouteLayout.kt, TaxidoDesignTheme | routeStatesAndQuoteMatrix, screenshots 360/384/landscape |
| 04C PickupDestination/TextField | Aktívny route point, wrapping adresa, explicitný search + Details | RouteComponents.kt: RoutePointsEditor/AddressPicker, RouteScreen.kt | RouteUiDeviceTest routeMapTargetViaReorderRemovalAndCategory, PlacesAndLocationTest, GooglePlacesAdapterDeviceTest (iba offline NOT_CONFIGURED) |
| 04C SelectableRow/RideOptionCard | Kategória ako radio row, selected text/fill/border, presné wire enumy | RouteComponents.kt: VehicleCategorySelector | routeStatesAndQuoteMatrix, RouteDraftTest, RouteViewModelTest |
| 04C PriceQuoteSummary | Gross dominuje, server breakdown a expiresAt, pravdivé chyby | RouteComponents.kt: QuoteReview/PriceSummary, RoutePresentation.kt | RoutePresentationTest, QuoteTest, RouteUiDeviceTest, Spring/PostgreSQL fixture |
| 03M §3 / 04C status | Expired, unknown loss, unavailable, protocol/session | RouteState.quotePresentation(), RouteStatusPanel | RoutePresentationTest, expiryUnavailableAndResponseLossAreTruthful, reálny TTL/loss |
| 03M permission recovery | Denied a approximate text; target+epoch+generation fencing | RouteViewModel.kt: locationPermissionRequest/Result, RouteScreen.kt lifecycle | RoutePresentationTest permission tests, RouteViewModelTest, deniedLocationAndEightStableStopsHaveTextRecoveryAtLargeFont |
| 04C route list / DS-01 | Stabilné VIA, explicitný reorder/remove, max 8 | RoutePointsEditor + pôvodný RouteDraft/RouteViewModel | pôvodný RouteUiDeviceTest, nový large-font test, RouteDraftTest |
| 04B2 search PNG | Referencia zobrazuje hľadanie vodiča, ktoré je mimo CUST-02 | Žiadny runtime SEARCHING booking state | Dokumentované API_GAP; žiadny booking POST |

Cesty v tabuľke sú pod `mobile/customer-android/app/src/main/java/eu/taxido/customer/`;
JVM testy sú v `src/test`, device v `src/androidTest`. Existujúce PlaceSearchController,
QuoteRepository/QuoteJson a RouteDraft sa nezduplikovali.

## Vlastníci

- Activity: existujúce ViewModely, nie ďalší navigation owner.
- AuthRepository: jediná autorita session/role/bearer; žiadna zmena.
- RouteViewModel: návrh, target, krok, requesty, TTL, epoch, cancellation a permission ticket.
- CustomerShellViewModel: destinácia a Home sheet, bez quote mutácií.
- CustomerRouteLayout: route sheet/scroll; výlučný voči Home hostu.
- Map adapter: jedna memory-only route kamera, explicitný SDK load, žiadna cena.
- AddressPicker/selection/review: iba prezentácia a vstupné callbacky.
