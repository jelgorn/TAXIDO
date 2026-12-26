import { memo, useCallback, useEffect, useRef, useState } from "react";
import type { Booking } from "../../lib/api/bookings";
import type { DriverLocation } from "../../lib/api/driver-location";
import { decodePolyline } from "../route/polyline";
import { readGoogleOverlayColors } from "../route/google-overlay-colors";
import { keepMap, takeMap } from "../route/map-instance";
import { useGoogleMaps, type GoogleRuntime } from "../route/useGoogleMaps";

const fresh = (location: DriverLocation | null) => location && Date.parse(location.expiresAt) > Date.now() ? location : null;
type Points = { stops: Booking["stops"]; location: DriverLocation | null; pickup?: boolean; history?: boolean; geometry?: Booking["routeGeometry"] };
export function DriverTrackingMap({ stops, location, history, geometry }: Points) {
  const [open, setOpen] = useState(false);
  return <div className="driver-tracking-map">
    <p>Mapa Google je externá služba. Jej otvorením sa jej sprístupní zobrazená oblasť a body jazdy.</p>
    <button type="button" className="btn outline" aria-expanded={open} onClick={() => setOpen(!open)}>{open ? "Zavrieť mapu" : history ? "Zobraziť mapu jazdy" : "Zobraziť vodiča na mape"}</button>
    {open && <TrackingProvider stops={stops} location={location} history={history} geometry={geometry} />}
  </div>;
}
export const PickupMap = memo(function PickupMap({ stop }: { stop: Booking["stops"][number] }) {
  const { runtime } = useGoogleMaps(false);
  if (runtime.status === "loading") return <p role="status" className="map-skeleton">Načítavame mapu…</p>;
  if (runtime.status !== "ready") return <p role="status">Mapa nástupu nie je dostupná.</p>;
  return <TrackingCanvas runtime={runtime} stops={[stop]} location={null} pickup />;
}, (a, b) => a.stop.latitude === b.stop.latitude && a.stop.longitude === b.stop.longitude);
function TrackingProvider(props: Points) {
  const { runtime } = useGoogleMaps(false);
  if (runtime.status !== "ready") return <p role="status">{runtime.status === "loading" ? "Načítavame mapu Google…" : runtime.status === "disabled" ? "Mapa Google nie je nakonfigurovaná. Textové sledovanie zostáva dostupné." : "Mapu Google sa nepodarilo načítať. Overte konfiguráciu, oprávnenia a kvótu poskytovateľa. Textové sledovanie zostáva dostupné."}</p>;
  return <TrackingCanvas {...props} runtime={runtime} />;
}
function TrackingCanvas({ runtime, stops, location, history, geometry, pickup }: Points & { runtime: GoogleRuntime }) {
  const container = useRef<HTMLDivElement>(null), map = useRef<google.maps.Map | null>(null);
  const driver = useRef<google.maps.marker.AdvancedMarkerElement | null>(null);
  const route = useRef<google.maps.marker.AdvancedMarkerElement[]>([]);
  const fitted = useRef(false), failed = useRef(false);
  const [message, setMessage] = useState("Načítavame mapu…");
  const { maps, marker, config } = runtime;
  const lat = pickup ? stops[0]?.latitude : null;
  const lng = pickup ? stops[0]?.longitude : null;
  useEffect(() => {
    if (!maps || !marker || !config || !container.current) return;
    const element = container.current;
    failed.current = false; fitted.current = false;
    let taken: ReturnType<typeof takeMap>;
    try {
      taken = takeMap(maps, config, element, { center: lat != null && lng != null ? { lat, lng } : { lat: 48.7, lng: 19.7 }, zoom: pickup ? 16 : 7 });
      map.current = taken.map;
    } catch { queueMicrotask(() => setMessage("Mapu sa nepodarilo zobraziť. Textový detail je naďalej dostupný.")); return; }
    const instance = taken.map;
    let working = taken.reused;
    if (working) queueMicrotask(() => { if (map.current === instance && !failed.current) setMessage(""); });
    const fail = () => {
      failed.current = true;
      driver.current?.remove(); if (driver.current) { driver.current.map = null; driver.current.position = null; } driver.current = null;
      route.current.forEach(item => { item.map = null; item.remove(); }); route.current = [];
      setMessage("Mapa alebo značky nie sú dostupné. Overte Map ID, oprávnenia a kvótu poskytovateľa. Textový detail je naďalej dostupný.");
    };
    const deadline = working ? undefined : setTimeout(fail, 15_000);
    const idle = instance.addListener("idle", () => { clearTimeout(deadline); if (!failed.current) { working = true; setMessage(""); } });
    const capabilities = instance.addListener("mapcapabilities_changed", () => { if (!instance.getMapCapabilities().isAdvancedMarkersAvailable) fail(); });
    return () => {
      clearTimeout(deadline); idle.remove(); capabilities.remove();
      if (driver.current) { driver.current.map = null; driver.current.position = null; driver.current.remove(); driver.current = null; }
      route.current.forEach(item => { item.map = null; item.position = null; item.remove(); }); route.current = [];
      map.current = null;
      if (working && !failed.current) keepMap(taken);
      element.replaceChildren();
    };
  }, [maps, marker, config, lat, lng, pickup]);
  // Reads and location events hand over new arrays with the same stops; only a real change may redraw them.
  const stopsKey = JSON.stringify(stops.map(s => [s.latitude, s.longitude, s.kind]));
  const [shownStops, setShownStops] = useState({ key: stopsKey, stops });
  if (shownStops.key !== stopsKey) setShownStops({ key: stopsKey, stops });
  const routeStops = shownStops.stops, encodedPolyline = geometry?.encodedPolyline;
  const latest = useRef(location);
  const drawingFailed = useCallback(() => {
    failed.current = true;
    if (driver.current) { driver.current.map = null; driver.current.position = null; driver.current.remove(); driver.current = null; }
    route.current.forEach(item => { item.map = null; item.position = null; item.remove(); }); route.current = [];
    queueMicrotask(() => setMessage("Značky mapy nie sú dostupné. Textový detail je naďalej dostupný."));
  }, []);
  // The driver marker moves on its own: a location event never rebuilds the stops or the route line.
  useEffect(() => {
    latest.current = location;
    const instance = map.current;
    if (!instance || !marker || failed.current) return;
    try {
      const point = fresh(location);
      if (point) {
        if (!driver.current) {
          driver.current = new marker.AdvancedMarkerElement({ title: "Posledná overená poloha vodiča", zIndex: 10 });
          driver.current.append(new marker.PinElement(readGoogleOverlayColors().pin()));
        }
        driver.current.position = { lat: point.latitude, lng: point.longitude }; driver.current.map = instance;
      } else if (driver.current) { driver.current.map = null; driver.current.position = null; }
    } catch { drawingFailed(); }
  }, [location, maps, marker, config, lat, lng, pickup, drawingFailed]);
  useEffect(() => {
    const instance = map.current;
    if (!instance || !marker || failed.current) return;
    let line: google.maps.Polyline | undefined;
    try {
      const colors = readGoogleOverlayColors();
      const precise = routeStops.flatMap(s=>s.latitude === null || s.longitude === null ? [] :
        [{...s, latitude: s.latitude, longitude: s.longitude}]);
      for (const stop of precise) {
        const item = new marker.AdvancedMarkerElement({ map: instance, position: { lat: stop.latitude, lng: stop.longitude }, title: stop.kind === "PICKUP" ? "Vyzdvihnutie" : stop.kind === "DROPOFF" ? "Cieľ" : "Zastávka" });
        if (pickup) {
          const dot = document.createElement("span");
          dot.className = "pickup-pulse";
          item.append(dot);
        } else item.append(new marker.PinElement(colors.pin(stop.kind === "DROPOFF")));
        route.current.push(item);
      }
      const path = encodedPolyline ? decodePolyline(encodedPolyline) : [];
      if (path.length && maps) line = new maps.Polyline({ map: instance, path, clickable: false, strokeColor: colors.route, strokeWeight: 5 });
      if (!pickup && !fitted.current && precise.length) {
        const point = fresh(latest.current);
        const bounds = new google.maps.LatLngBounds(); precise.forEach(p => bounds.extend({ lat: p.latitude, lng: p.longitude }));
        path.forEach(position => bounds.extend(position));
        if (point) bounds.extend({ lat: point.latitude, lng: point.longitude });
        instance.fitBounds(bounds, 50); fitted.current = true;
      }
    } catch { drawingFailed(); }
    return () => {
      line?.setMap(null);
      route.current.forEach(item => { item.map = null; item.position = null; item.remove(); }); route.current = [];
    };
  }, [routeStops, encodedPolyline, maps, marker, config, lat, lng, pickup, drawingFailed]);
  if (pickup) return <div className="pickup-map">
    <div ref={container} role="region" aria-label="Mapa miesta nástupu" />
    {message && <p role="status" className={message === "Načítavame mapu…" ? undefined : "pickup-error"}>{message === "Načítavame mapu…" ? message : "Mapa nástupu nie je dostupná."}</p>}
  </div>;
  return <section aria-label={history ? "Mapa dokončenej jazdy" : "Mapa sledovania vodiča"}>
    {!history && <button type="button" className="textbtn" disabled={!!message || !location} onClick={() => {
      if (!map.current || !location || failed.current || Date.parse(location.expiresAt) <= Date.now()) return;
      map.current.setCenter({ lat: location.latitude, lng: location.longitude }); map.current.setZoom(15);
    }}>Vycentrovať vodiča</button>}
    <div ref={container} className="driver-map-canvas" role="region" aria-label={history ? "Google mapa jazdy" : "Google mapa poslednej overenej polohy vodiča"} />
    {message && <p role="status">{message}</p>}
    {history && geometry && <p>Plánovaná trasa · zdroj {geometry.provider}</p>}
    {!history && <p>Poloha môže byť oneskorená.</p>}
  </section>;
}
