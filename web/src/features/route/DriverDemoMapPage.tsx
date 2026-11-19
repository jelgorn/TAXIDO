import { useEffect, useRef, useState } from "react";
import { createRoot } from "react-dom/client";
import { decodePolyline } from "./polyline";
import { useGoogleMaps } from "./useGoogleMaps";

type Point = { lat: number; lng: number };
type State = {
  vehicle: (Point & { heading?: number }) | null;
  stops: Point[];
  route: string | null;
  routeUnavailable: boolean;
  recenter: number;
};
const initial: State = { vehicle: null, stops: [], route: null, routeUnavailable: false, recenter: 0 };
const center = { lat: 48.1486, lng: 17.1077 };
const point = (p: Point | null): p is Point => !!p && Number.isFinite(p.lat) && Number.isFinite(p.lng) &&
  Math.abs(p.lat) <= 90 && Math.abs(p.lng) <= 180;
type MapWindow = Window & { taxidoMapMessage?: string };

export default function DriverDemoMap() {
  const { runtime } = useGoogleMaps(false);
  const { maps, marker, config } = runtime;
  const viewport = useRef<HTMLDivElement>(null);
  const map = useRef<google.maps.Map | null>(null);
  const vehicle = useRef<google.maps.marker.AdvancedMarkerElement | null>(null);
  const following = useRef(false);
  const recenter = useRef(0);
  const [state, setState] = useState(initial);
  const [tiles, setTiles] = useState(false);
  const [tilesFailed, setTilesFailed] = useState(false);

  useEffect(() => {
    const read = (data: unknown) => {
      if (typeof data !== "string" || data.length > 102_000) return;
      try {
        const value: State = JSON.parse(data);
        if (!Array.isArray(value.stops) || value.stops.length > 10 || !value.stops.every(point) ||
          (value.vehicle !== null && !point(value.vehicle)) || !Number.isSafeInteger(value.recenter) ||
          (value.route !== null && typeof value.route !== "string") || typeof value.routeUnavailable !== "boolean") return;
        setState(old => ({
          ...value, stops: JSON.stringify(old.stops) === JSON.stringify(value.stops) ? old.stops : value.stops,
        }));
      } catch { /* Invalid messages are ignored. */ }
    };
    const receive = (event: MessageEvent) => {
      if (event.source === null || (event.source === window && event.origin === location.origin)) read(event.data);
    };
    window.addEventListener("message", receive);
    read((window as MapWindow).taxidoMapMessage);
    return () => window.removeEventListener("message", receive);
  }, []);

  useEffect(() => {
    if (!maps || !marker || !config || !viewport.current) return;
    const instance = new maps.Map(viewport.current, { center, zoom: 14, mapId: config.mapId,
      disableDefaultUI: true, clickableIcons: false, gestureHandling: "greedy" });
    map.current = instance;
    vehicle.current = new marker.AdvancedMarkerElement({ title: "Vozidlo vodiča" });
    const tileListener = instance.addListener("tilesloaded", () => setTiles(true));
    const dragListener = instance.addListener("dragstart", () => { following.current = false; });
    const timeout = window.setTimeout(() => setTilesFailed(true), 15_000);
    return () => {
      clearTimeout(timeout); tileListener.remove(); dragListener.remove();
      if (vehicle.current) vehicle.current.map = null;
      vehicle.current = null; map.current = null;
    };
  }, [maps, marker, config]);

  useEffect(() => {
    const instance = map.current;
    if (!instance || !maps || !marker || !state.stops.length) return;
    const pins = state.stops.map((position, i) => new marker.AdvancedMarkerElement({
      map: instance, position, title: i === 0 ? "Nástup" : i === state.stops.length - 1 ? "Cieľ" : "Zastávka",
      content: new marker.PinElement({ glyphText: i === 0 ? "A" : i === state.stops.length - 1 ? "B" : String(i) }).element,
    }));
    let path: Point[] = [];
    try { if (state.route) path = decodePolyline(state.route); } catch { /* Keep stops visible without a road line. */ }
    const line = path.length ? new maps.Polyline({ map: instance, path, strokeColor: "#4b39a8", strokeWeight: 6 }) : null;
    const node = viewport.current;
    node?.setAttribute("data-road-points", String(path.length));
    const bounds = new google.maps.LatLngBounds();
    [...state.stops, ...path].forEach(p => bounds.extend(p));
    following.current = false;
    instance.fitBounds(bounds, 42);
    return () => { line?.setMap(null); pins.forEach(pin => { pin.map = null; }); node?.removeAttribute("data-road-points"); };
  }, [maps, marker, state.stops, state.route]);

  useEffect(() => {
    const instance = map.current;
    const pin = vehicle.current;
    if (!instance || !pin) return;
    const p = state.vehicle;
    pin.map = p ? instance : null;
    if (p) {
      pin.position = p;
      const glyph = document.createElement("span");
      glyph.textContent = Number.isFinite(p.heading) ? "▲" : "●";
      glyph.style.cssText = "display:block;color:white;background:#4b39a8;border:2px solid white;border-radius:50%;width:30px;line-height:30px;text-align:center;font: bold 20px/30px sans-serif";
      if (Number.isFinite(p.heading)) glyph.style.transform = `rotate(${p.heading}deg)`;
      pin.replaceChildren(glyph);
    }
    if (state.recenter !== recenter.current) {
      recenter.current = state.recenter;
      following.current = true;
      if (!p && !state.stops.length) instance.panTo(center);
    }
    if (following.current && p) instance.panTo(p);
  }, [maps, marker, state.vehicle, state.recenter, state.stops.length]);

  const error = runtime.status === "error" || runtime.status === "disabled" || (!tiles && tilesFailed);
  return <>
    <div style={{ position: "fixed", inset: 0, background: "#e9edf0" }}>
      <div ref={viewport} aria-label="Google mapa vodiča" data-map={error ? "error" : tiles ? "tiles" : "loading"}
        style={{ width: "100%", height: "100%" }} />
    </div>
    {(!tiles || error || state.routeUnavailable) && <p role="status" style={{ position: "fixed", top: 8, left: 8, right: 8, margin: 0,
      padding: 8, background: "white", font: "14px sans-serif" }}>
      {error ? "Google mapa je nedostupná." : !tiles ? "Načítavame Google mapu…" : "Cestná trasa nie je dostupná."}
    </p>}
    <span aria-hidden="true" data-route={state.route ? "google" : "none"} data-stops={state.stops.length}
      data-vehicle={state.vehicle ? "present" : "none"} hidden />
  </>;
}

const root = document.getElementById("driver-demo-map");
if (root) createRoot(root).render(<DriverDemoMap />);
