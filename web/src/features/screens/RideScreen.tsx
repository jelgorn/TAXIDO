"use client";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { RidePicker } from "@/components/design/RidePicker";
import { RouteMap } from "@/components/design/RouteMap";
import { useGoogleMaps } from "@/features/route/useGoogleMaps";
import { RouteTools } from "@/features/route/RouteTools";
import { GoogleRouteMap } from "@/features/route/GoogleRouteMap";
import { PlaceSearch } from "@/features/route/PlaceSearch";
import { routeReady } from "@/features/route/draft";
export function RideScreen() {
  const { backendEnabled } = useExperience();
  return backendEnabled ? <RealRideScreen /> : <RideContent />;
}
function RealRideScreen() {
  const { routeDraft, dispatchRoute, estimate, rideStep } = useExperience();
  const { runtime, retry } = useGoogleMaps();
  const message = runtime.status === "loading" ? "Načítavame mapu a vyhľadávanie Google…" : runtime.status === "disabled" ? "Google mapa je vypnutá. Použite polohu zariadenia." : runtime.status === "error" ? "Google mapa nie je dostupná. Použite polohu zariadenia." : runtime.placesError ? "Vyhľadávanie adries nie je dostupné. Vyberte bod na mape alebo použite polohu zariadenia." : "";
  const routeInputs = runtime.status === "ready" && runtime.places && runtime.config ? Object.fromEntries((["pickup", "dest"] as const).map(field => [field,
    <PlaceSearch key={field + routeDraft[field].searchEpoch} library={runtime.places!} config={runtime.config!} label={field === "pickup" ? "Miesto vyzdvihnutia" : "Cieľ cesty"}
      selectedId={routeDraft[field].placeId} confirmedLabel={routeDraft[field].source === "map" || routeDraft[field].source === "gps" ? routeDraft[field].text : undefined} revision={routeDraft.revision} onEdit={() => dispatchRoute({ type: "text", field, value: "" })}
      onPoint={(place, revision) => dispatchRoute({ type: "select", field, ...place, source: "places", revision })} />])) as { pickup: React.ReactNode; dest: React.ReactNode } : undefined;
  return <RideContent routeInputs={routeInputs} tools={<>{message && <p className="small" role="status">{message}</p>}{runtime.status === "error" && <button type="button" className="textbtn" onClick={retry}>Znova načítať Google mapu</button>}{(routeDraft.pickup.source === "places" || routeDraft.dest.source === "places") && <p className="small" role="status">Pre výpočet ceny vyberte bod na mape alebo použite polohu zariadenia.</p>}<RouteTools draft={routeDraft} dispatch={dispatchRoute} runtime={runtime} /></>}
    realMap={runtime.status === "ready" ? <GoogleRouteMap editable={rideStep === 1 || !routeReady(routeDraft)} runtime={runtime} draft={routeDraft} dispatch={dispatchRoute} encodedPolyline={estimate.status === "ready" ? estimate.result?.route.encodedPolyline : null} /> : <div className="map route-map-empty" role="status"><p>{message}</p><p>Overené body sú uvedené vo formulári. Cestná trasa sa nezobrazuje.</p></div>} />;
}
function RideContent({ tools, realMap, routeInputs }: { tools?: React.ReactNode; realMap?: React.ReactNode; routeInputs?: { pickup: React.ReactNode; dest: React.ReactNode } }) {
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
      routeInputs={routeInputs}
      routeTools={tools}
      onSwap={backendEnabled ? () => dispatchRoute({ type: "swap" }) : undefined}
      estimate={estimate}
      onRequestPrices={requestPrices}
      onSelectCategory={selectCategory}
      logged={logged}
    /></>
  );
}
