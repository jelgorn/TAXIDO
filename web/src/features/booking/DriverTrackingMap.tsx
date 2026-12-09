import { useEffect, useRef, useState } from "react";
import type { Booking } from "../../lib/api/bookings";
import type { DriverLocation } from "../../lib/api/driver-location";
import { useGoogleMaps, type GoogleRuntime } from "../route/useGoogleMaps";

type Points = { stops: Booking["stops"]; location: DriverLocation | null };
export function DriverTrackingMap({ stops, location }: Points) {
  const [open, setOpen] = useState(false);
  return <div className="driver-tracking-map">
    <p>Mapa Google je externá služba. Jej otvorením sa jej sprístupní zobrazená oblasť a body jazdy.</p>
    <button type="button" className="btn outline" aria-expanded={open} onClick={() => setOpen(!open)}>{open ? "Zavrieť mapu" : "Zobraziť vodiča na mape"}</button>
    {open && <TrackingProvider stops={stops} location={location} />}
  </div>;
}
function TrackingProvider(props: Points) {
  const { runtime } = useGoogleMaps(false);
  if (runtime.status !== "ready") return <p role="status">{runtime.status === "loading" ? "Načítavame mapu Google…" : runtime.status === "disabled" ? "Mapa Google nie je nakonfigurovaná. Textové sledovanie zostáva dostupné." : "Mapu Google sa nepodarilo načítať. Overte konfiguráciu, oprávnenia a kvótu poskytovateľa. Textové sledovanie zostáva dostupné."}</p>;
  return <TrackingCanvas {...props} runtime={runtime} />;
}
function TrackingCanvas({ runtime, stops, location }: Points & { runtime: GoogleRuntime }) {
  const container = useRef<HTMLDivElement>(null), map = useRef<google.maps.Map | null>(null);
  const driver = useRef<google.maps.marker.AdvancedMarkerElement | null>(null);
  const route = useRef<google.maps.marker.AdvancedMarkerElement[]>([]);
  const fitted = useRef(false), failed = useRef(false);
  const [message, setMessage] = useState("Načítavame mapu…");
  const { maps, marker, config } = runtime;
  useEffect(() => {
    if (!maps || !marker || !config || !container.current) return;
    const element = container.current;
    failed.current = false; fitted.current = false;
    let instance: google.maps.Map;
    try {
      instance = new maps.Map(element, { mapId: config.mapId, center: { lat: 48.7, lng: 19.7 }, zoom: 7, keyboardShortcuts: true, gestureHandling: "cooperative", streetViewControl: false });
      map.current = instance;
    } catch { queueMicrotask(() => setMessage("Mapu sa nepodarilo zobraziť. Textový detail je naďalej dostupný.")); return; }
    const fail = () => {
      failed.current = true;
      driver.current?.remove(); if (driver.current) { driver.current.map = null; driver.current.position = null; } driver.current = null;
      route.current.forEach(item => { item.map = null; item.remove(); }); route.current = [];
      setMessage("Mapa alebo značky nie sú dostupné. Overte Map ID, oprávnenia a kvótu poskytovateľa. Textový detail je naďalej dostupný.");
    };
    const deadline = setTimeout(fail, 15_000);
    const idle = instance.addListener("idle", () => { clearTimeout(deadline); if (!failed.current) setMessage(""); });
    const capabilities = instance.addListener("mapcapabilities_changed", () => { if (!instance.getMapCapabilities().isAdvancedMarkersAvailable) fail(); });
    return () => {
      clearTimeout(deadline); idle.remove(); capabilities.remove(); google.maps.event.clearInstanceListeners(instance);
      if (driver.current) { driver.current.map = null; driver.current.position = null; driver.current.remove(); driver.current = null; }
      route.current.forEach(item => { item.map = null; item.position = null; item.remove(); }); route.current = [];
      map.current = null; element.replaceChildren();
    };
  }, [maps, marker, config]);
  useEffect(() => {
    const instance = map.current;
    if (!instance || !marker || failed.current) return;
    route.current.forEach(item => { item.map = null; item.position = null; item.remove(); }); route.current = [];
    try {
      const precise = stops.flatMap(s=>s.latitude === null || s.longitude === null ? [] :
        [{...s, latitude: s.latitude, longitude: s.longitude}]);
      for (const stop of precise) route.current.push(new marker.AdvancedMarkerElement({ map: instance, position: { lat: stop.latitude, lng: stop.longitude }, title: stop.kind === "PICKUP" ? "Vyzdvihnutie" : stop.kind === "DROPOFF" ? "Cieľ" : "Zastávka" }));
      const point = location && Date.parse(location.expiresAt) > Date.now() ? location : null;
      if (point) {
        if (!driver.current) driver.current = new marker.AdvancedMarkerElement({ title: "Posledná overená poloha vodiča", zIndex: 10 });
        driver.current.position = { lat: point.latitude, lng: point.longitude }; driver.current.map = instance;
      } else if (driver.current) { driver.current.map = null; driver.current.position = null; }
      if (!fitted.current && precise.length) {
        const bounds = new google.maps.LatLngBounds(); precise.forEach(p => bounds.extend({ lat: p.latitude, lng: p.longitude }));
        if (point) bounds.extend({ lat: point.latitude, lng: point.longitude });
        instance.fitBounds(bounds, 50); fitted.current = true;
      }
    } catch {
      failed.current = true;
      if (driver.current) { driver.current.map = null; driver.current.position = null; driver.current.remove(); driver.current = null; }
      route.current.forEach(item => { item.map = null; item.position = null; item.remove(); }); route.current = [];
      queueMicrotask(() => setMessage("Značky mapy nie sú dostupné. Textový detail je naďalej dostupný."));
    }
  }, [stops, location, maps, marker, config]);
  return <section aria-label="Mapa sledovania vodiča">
    <button type="button" className="textbtn" disabled={!!message || !location} onClick={() => {
      if (!map.current || !location || failed.current || Date.parse(location.expiresAt) <= Date.now()) return;
      map.current.setCenter({ lat: location.latitude, lng: location.longitude }); map.current.setZoom(15);
    }}>Vycentrovať vodiča</button>
    <div ref={container} className="driver-map-canvas" role="region" aria-label="Google mapa poslednej overenej polohy vodiča" />
    {message && <p role="status">{message}</p>}
    <p>Poloha môže byť oneskorená.</p>
  </section>;
}
