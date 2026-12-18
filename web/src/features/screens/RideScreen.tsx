"use client";
import { Feedback } from "@/components/design/Feedback";
import { feedback } from "@/lib/feedback";
import { SessionUnavailable } from "@/features/experience/SessionUnavailable";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { RouteFields } from "@/components/design/RouteControls";
import { RidePicker } from "@/components/design/RidePicker";
import { RouteMap } from "@/components/design/RouteMap";
import { useGoogleMaps } from "@/features/route/useGoogleMaps";
import { useState } from "react";
import { PointTools } from "@/features/route/RouteTools";
import { GoogleRouteMap, type MapEdit } from "@/features/route/GoogleRouteMap";
import { PlaceSearch } from "@/features/route/PlaceSearch";
import { routePointReady, routeReady } from "@/features/route/draft";

export function RideScreen() {
  const { backendEnabled } = useExperience();
  return backendEnabled ? <RealRideScreen /> : <RideContent />;
}
export function RealRideScreen({ landing = false }: { landing?: boolean }) {
  const { routeDraft, dispatchRoute, estimate, pickup, dest, setPickup, setDest, setRideStep, paymentLocked, notice, authSession } = useExperience();
  const [active, setActive] = useState(!landing || !!routeDraft.pickup.placeId || !!routeDraft.dest.placeId);
  const { runtime, retry } = useGoogleMaps(true, active);
  const [edit, setEdit] = useState<MapEdit | null>(null);
  const [mapReady, setMapReady] = useState(false);
  const mapAvailable = runtime.status === "ready" && (landing || mapReady);
  const combinedOutage = runtime.status === "error" && !runtime.places;
  const message = runtime.status === "loading" ? "Načítavame mapu…" : runtime.status === "disabled"
    ? "Mapa je vypnutá. Vyhľadávanie adries nie je dostupné."
    : (combinedOutage ? feedback.mapsAndPlaces.text : feedback.maps.text);
  const [pickupMissing, destMissing] = [routeDraft.pickup, routeDraft.dest].map(point => !routePointReady(point));
  const hint = !pickup && !dest && !routeDraft.search ? "" : routeDraft.search === "pickup" ? "Potvrďte miesto nástupu." : routeDraft.search === "dest" ? "Potvrďte cieľ cesty."
    : routeReady(routeDraft) ? "" : pickupMissing && destMissing ? "Potvrďte nástup aj cieľ."
    : pickupMissing ? "Potvrďte miesto nástupu." : destMissing ? "Potvrďte cieľ cesty." : "Nástup a cieľ musia byť rozdielne.";
  const routeInputs = runtime.places && runtime.config ? Object.fromEntries((["pickup", "dest"] as const).map(field => [field,
    <PlaceSearch key={field + routeDraft[field].searchEpoch} library={runtime.places!} config={runtime.config!} label={field === "pickup" ? "Miesto vyzdvihnutia" : "Cieľ cesty"}
      selectedId={routeDraft[field].placeId} confirmedLabel={routeDraft[field].coordinates ? routeDraft[field].text : undefined}
      editing={routeDraft.search === field} revision={routeDraft.revision} mapAvailable={mapAvailable}
      onEdit={() => dispatchRoute({ type: "search", field })}
      onInput={value => dispatchRoute({ type: "text", field, value })}
      onPoint={(place, revision) => dispatchRoute({ type: "select", field, ...place, source: "places", revision, expectedPoint: routeDraft[field],
        temporaryPlace: runtime.config?.temporaryPlaces })} />])) as { pickup: React.ReactNode; dest: React.ReactNode } : undefined;
  const actions = (field: "pickup" | "dest") => <PointTools draft={routeDraft} dispatch={dispatchRoute} field={field}
    onMap={mapAvailable ? returnFocus => {
      setEdit({ field, revision: routeDraft.revision, returnFocus });
    } : undefined} />;
  const searchNotice = runtime.placesError && !combinedOutage
    ? feedback.places.text + (mapReady ? " Môžete vybrať bod na mape." : "") : undefined;
  const cancelAddress = (field: "pickup" | "dest") => {
    if (routeDraft.search === field) dispatchRoute({ type: "cancel-search" });
  };
  const retryMap = () => { setEdit(null); setMapReady(false); retry(); };
  const map = runtime.status === "ready" ? <GoogleRouteMap runtime={runtime} draft={routeDraft} dispatch={dispatchRoute}
      edit={edit} onClose={() => setEdit(null)} onReady={setMapReady} onRetry={retryMap}
      encodedPolyline={estimate.status === "ready" ? estimate.result?.route.encodedPolyline : null}
      operational={estimate.status === "ready" ? estimate.result?.route.operationalRequest : undefined} />
      : <div className="route-map-empty"><Feedback tone={runtime.status === "error" ? "error" : "info"}
        urgent={runtime.status === "error"} action={runtime.status === "error"
          ? { label: combinedOutage ? feedback.mapsAndPlaces.action! : feedback.maps.action!, run: retryMap } : undefined}>{message}</Feedback></div>;
  if (authSession.status === "unavailable") return landing
    ? <div className="booking" id="objednat"><h2>Kam sa dnes vyberiete?</h2><SessionUnavailable /></div>
    : <SessionUnavailable />;
  if (landing) return <>
    <form className="booking live-booking" id="objednat" onFocus={event => {
      if (!active && event.target instanceof HTMLInputElement) event.currentTarget.dataset.focusField = event.target.getAttribute("aria-label") ?? "";
      setActive(true);
    }} onSubmit={event => {
      event.preventDefault();
      if (routeReady(routeDraft)) setRideStep(2);
    }}>
      <h2>Kam sa dnes vyberiete?</h2>
      <fieldset disabled={paymentLocked || !["authenticated", "anonymous", "expired"].includes(authSession.status)}>
        <RouteFields pickup={pickup} dest={dest} setPickup={setPickup} setDest={setDest} suggestions={false}
          pickupInput={routeInputs?.pickup} destInput={routeInputs?.dest} pickupActions={actions("pickup")} destActions={actions("dest")}
          onCancelAddress={cancelAddress}
          onSwap={() => dispatchRoute({ type: "swap" })} />
      </fieldset>
      {active && runtime.status !== "ready" && map}
      {searchNotice && <Feedback tone="error">{searchNotice}</Feedback>}
      {notice && <Feedback tone="error" urgent>{notice}</Feedback>}
      {pickup && dest && hint && <p role="status">{hint}</p>}
      <p className="route-departure">Odchod teraz</p>
      <button className="btn" type="submit" disabled={paymentLocked || !routeReady(routeDraft)}>
        Zobraziť ceny <span aria-hidden="true">→</span>
      </button>
    </form>
    {edit && runtime.status === "ready" && <div className="tax customer-experience">{map}</div>}
  </>;
  return <RideContent routeInputs={routeInputs} pickupActions={actions("pickup")} destActions={actions("dest")}
    routeHint={hint} searchNotice={searchNotice} realMap={map} onCancelAddress={cancelAddress} />;
}
function RideContent({ realMap, routeInputs, pickupActions, destActions, routeHint, searchNotice, onCancelAddress }: {
  realMap?: React.ReactNode; routeInputs?: { pickup: React.ReactNode; dest: React.ReactNode };
  onCancelAddress?: (field: "pickup" | "dest") => void;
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
    authSession,
    paymentLocked,
    notice,
  } = useExperience();
  return (
    <>{backendEnabled && notice && <Feedback tone="error" urgent>{notice}</Feedback>}<RidePicker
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
      onCancelAddress={onCancelAddress}
      pickupActions={pickupActions}
      destActions={destActions}
      routeHint={routeHint}
      searchNotice={searchNotice}
      onSwap={backendEnabled ? () => dispatchRoute({ type: "swap" }) : undefined}
      estimate={estimate}
      onRequestPrices={requestPrices}
      onSelectCategory={selectCategory}
      logged={backendEnabled ? logged && authSession.identity?.roles.includes("CUSTOMER") : logged}
      paymentLocked={paymentLocked}
    /></>
  );
}
