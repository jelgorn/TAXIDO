"use client";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { RidePicker } from "@/components/design/RidePicker";
import { RouteMap } from "@/components/design/RouteMap";
import { useGoogleMaps } from "@/features/route/useGoogleMaps";
import { useState } from "react";
import { PointTools } from "@/features/route/RouteTools";
import { GoogleRouteMap, type MapEdit } from "@/features/route/GoogleRouteMap";
import { PlaceSearch } from "@/features/route/PlaceSearch";
import { routeReady } from "@/features/route/draft";

export function RideScreen() {
  const { backendEnabled } = useExperience();
  return backendEnabled ? <RealRideScreen /> : <RideContent />;
}
function RealRideScreen() {
  const { routeDraft, dispatchRoute, estimate } = useExperience();
  const { runtime, retry } = useGoogleMaps();
  const [edit, setEdit] = useState<MapEdit | null>(null);
  const [mapReady, setMapReady] = useState(false);
  const message = runtime.status === "loading" ? "Načítavame mapu…" : runtime.status === "disabled"
    ? "Mapa je vypnutá. Body môžete zadať pomocou polohy zariadenia."
    : "Mapa momentálne nie je dostupná. Body môžete zadať pomocou polohy zariadenia.";
  const [pickupMissing, destMissing] = [routeDraft.pickup, routeDraft.dest].map(point => !point.coordinates || point.source === "places");
  const hint = routeReady(routeDraft) ? "" : pickupMissing && destMissing ? "Potvrďte nástup aj cieľ."
    : pickupMissing ? "Potvrďte miesto nástupu." : destMissing ? "Potvrďte cieľ cesty." : "Nástup a cieľ musia byť rozdielne.";
  const routeInputs = runtime.status === "ready" && runtime.places && runtime.config ? Object.fromEntries((["pickup", "dest"] as const).map(field => [field,
    <PlaceSearch key={field + routeDraft[field].searchEpoch} library={runtime.places!} config={runtime.config!} label={field === "pickup" ? "Miesto vyzdvihnutia" : "Cieľ cesty"}
      selectedId={routeDraft[field].placeId} confirmedLabel={routeDraft[field].source === "map" || routeDraft[field].source === "gps" ? routeDraft[field].text : undefined} revision={routeDraft.revision} onEdit={() => dispatchRoute({ type: "text", field, value: "" })}
      onPoint={(place, revision) => dispatchRoute({ type: "select", field, ...place, source: "places", revision })} />])) as { pickup: React.ReactNode; dest: React.ReactNode } : undefined;
  const actions = (field: "pickup" | "dest") => <PointTools draft={routeDraft} dispatch={dispatchRoute} field={field}
    onMap={runtime.status === "ready" && mapReady ? () => setEdit({ field, revision: routeDraft.revision }) : undefined} />;
  return <RideContent routeInputs={routeInputs} pickupActions={actions("pickup")} destActions={actions("dest")} routeHint={hint}
    searchNotice={runtime.status === "ready" && runtime.placesError ? "Vyhľadávanie adries nie je dostupné. Použite mapu alebo polohu zariadenia." : undefined}
    realMap={runtime.status === "ready" ? <GoogleRouteMap runtime={runtime} draft={routeDraft} dispatch={dispatchRoute}
      edit={edit} onClose={() => setEdit(null)} onReady={setMapReady}
      encodedPolyline={estimate.status === "ready" ? estimate.result?.route.encodedPolyline : null} />
      : <div className="route-map-empty"><p role="status">{message}</p>
        {runtime.status === "error" && <button type="button" className="textbtn" onClick={() => { setEdit(null); setMapReady(false); retry(); }}>Znova načítať mapu</button>}
      </div>} />;
}
function RideContent({ realMap, routeInputs, pickupActions, destActions, routeHint, searchNotice }: {
  realMap?: React.ReactNode; routeInputs?: { pickup: React.ReactNode; dest: React.ReactNode };
  pickupActions?: React.ReactNode; destActions?: React.ReactNode; routeHint?: string; searchNotice?: string;
}) {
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
      pickupActions={pickupActions}
      destActions={destActions}
      routeHint={routeHint}
      searchNotice={searchNotice}
      onSwap={backendEnabled ? () => dispatchRoute({ type: "swap" }) : undefined}
      estimate={estimate}
      onRequestPrices={requestPrices}
      onSelectCategory={selectCategory}
      logged={logged}
    /></>
  );
}
