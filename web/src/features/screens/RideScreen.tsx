"use client";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { RidePicker } from "@/components/design/RidePicker";
import { RouteMap } from "@/components/design/RouteMap";
import { useGoogleMaps } from "@/features/route/useGoogleMaps";
import { RouteTools } from "@/features/route/RouteTools";
import { GoogleRouteMap } from "@/features/route/GoogleRouteMap";
import { routeReady } from "@/features/route/draft";
export function RideScreen() {
  const { backendEnabled } = useExperience();
  return backendEnabled ? <RealRideScreen /> : <RideContent />;
}
function RealRideScreen() {
  const { routeDraft, dispatchRoute } = useExperience();
  const { runtime, retry } = useGoogleMaps();
  const message = runtime.status === "loading" ? "Načítavame mapu a vyhľadávanie Google…" : runtime.status === "disabled" ? "Google mapa je vypnutá. Použite súradnice alebo polohu zariadenia." : runtime.status === "error" ? "Google mapa nie je dostupná. Použite súradnice alebo polohu zariadenia." : runtime.placesError ? "Vyhľadávanie Google nie je dostupné. Použite súradnice alebo polohu zariadenia." : "Mapa zobrazuje vybrané body. Cestná trasa ani cena zatiaľ nie sú overené.";
  return <RideContent tools={<><p className="small" role="status">{message}</p>{runtime.status === "error" && <button type="button" className="textbtn" onClick={retry}>Znova načítať Google mapu</button>}<RouteTools draft={routeDraft} dispatch={dispatchRoute} runtime={runtime} /></>}
    realMap={runtime.status === "ready" ? <GoogleRouteMap runtime={runtime} draft={routeDraft} dispatch={dispatchRoute} /> : <div className="map route-map-empty" role="status"><p>{message}</p><p>Overené body sú uvedené vo formulári. Cestná trasa sa nezobrazuje.</p></div>} />;
}
function RideContent({ tools, realMap }: { tools?: React.ReactNode; realMap?: React.ReactNode }) {
  const {
    pickup,
    dest,
    setPickup,
    setDest,
    car,
    setCar,
    go,
    rideStep,
    setRideStep,
    backendEnabled,
    routeDraft,
    dispatchRoute,
    estimate,
    requestPrices,
    selectCategory,
    continueEstimate,
    logged,
    notice,
  } = useExperience();
  return (
    <>{backendEnabled && notice && <p className="alert" role="alert">{notice}</p>}<RidePicker
      pickup={pickup}
      dest={dest}
      setPickup={setPickup}
      setDest={setDest}
      car={car}
      setCar={setCar}
      onContinue={backendEnabled ? continueEstimate : () => go("confirm")}
      map={backendEnabled ? realMap : <RouteMap />}
      step={rideStep}
      onStepChange={setRideStep}
      backendEnabled={backendEnabled}
      verifiedRoute={routeReady(routeDraft)}
      routeTools={tools}
      onSwap={backendEnabled ? () => dispatchRoute({ type: "swap" }) : undefined}
      estimate={estimate}
      onRequestPrices={requestPrices}
      onSelectCategory={selectCategory}
      logged={logged}
    /></>
  );
}
