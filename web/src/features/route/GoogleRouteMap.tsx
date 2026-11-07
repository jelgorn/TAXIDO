import { useEffect, useRef, useState, type Dispatch } from "react";
import type { RouteDraft, RouteAction } from "./draft";
import type { GoogleRuntime } from "./useGoogleMaps";
import { decodePolyline } from "./polyline";
export function GoogleRouteMap({ runtime, draft, dispatch, encodedPolyline }: { runtime: GoogleRuntime; draft: RouteDraft; dispatch: Dispatch<RouteAction>; encodedPolyline?: string | null }) {
  const container = useRef<HTMLDivElement>(null), instance = useRef<google.maps.Map | null>(null);
  const current = useRef({ draft, dispatch });
  useEffect(() => { current.current = { draft, dispatch }; }, [draft, dispatch]);
  const fit = useRef<() => void>(() => {});
  const failed = useRef(false);
  const [message, setMessage] = useState("Načítavame mapu…");
  const { maps, marker, config } = runtime;
  useEffect(() => {
    if (!maps || !marker || !config || !container.current) return;
    const element = container.current;
    failed.current = false;
    let map: google.maps.Map;
    try {
      map = new maps.Map(element, { mapId: config.mapId, center: { lat: 48.1486, lng: 17.1077 }, zoom: 13, keyboardShortcuts: true, gestureHandling: "cooperative", streetViewControl: false });
      instance.current = map;
    } catch { element.replaceChildren(); queueMicrotask(() => setMessage("Mapu sa nepodarilo zobraziť. Súradnice môžete zadať vo formulári.")); return; }
    const timeout = setTimeout(() => { failed.current = true; setMessage("Mapa nie je dostupná. Použite súradnice alebo GPS."); }, 15_000);
    const idle = map.addListener("idle", () => { clearTimeout(timeout); if (!failed.current) setMessage(""); });
    const capabilities = map.addListener("mapcapabilities_changed", () => {
      if (!map.getMapCapabilities().isAdvancedMarkersAvailable) { failed.current = true; setMessage("Značky mapy nie sú dostupné. Overené body zostávajú vo formulári."); }
    });
    const click = map.addListener("click", (event: google.maps.MapMouseEvent) => {
      if (failed.current || !event.latLng) return;
      const { draft, dispatch } = current.current;
      dispatch({ type: "select", field: draft.mapTarget, source: "map", revision: draft.revision,
        point: { latitude: event.latLng.lat(), longitude: event.latLng.lng() } });
    });
    const observer = new ResizeObserver(() => fit.current()); observer.observe(element);
    return () => { clearTimeout(timeout); observer.disconnect(); idle.remove(); capabilities.remove(); click.remove(); google.maps.event.clearInstanceListeners(map); instance.current = null; fit.current = () => {}; element.replaceChildren(); };
  }, [maps, marker, config]);
  useEffect(() => {
    const map = instance.current;
    if (!map || !marker) return;
    const points = [draft.pickup.coordinates, draft.dest.coordinates];
    const markers: google.maps.marker.AdvancedMarkerElement[] = [];
    const drags: (() => void)[] = [];
    const bounds = new google.maps.LatLngBounds();
    let line: google.maps.Polyline | undefined;
    try {
      if (encodedPolyline) {
        const path = decodePolyline(encodedPolyline);
        path.forEach(point => bounds.extend(point));
        line = new maps!.Polyline({ map, path, strokeColor: "#18a878", strokeWeight: 5, clickable: false });
      }
      points.forEach((point, index) => {
        if (!point) return;
        const position = { lat: point.latitude, lng: point.longitude }; bounds.extend(position);
        const item = new marker.AdvancedMarkerElement({ map, position, gmpDraggable: true, title: index === 0 ? "Miesto vyzdvihnutia" : "Cieľ cesty" });
        const drag = () => {
          if (failed.current || !item.position) return;
          const point = item.position;
          const { draft, dispatch } = current.current;
          dispatch({ type: "select", field: index === 0 ? "pickup" : "dest", source: "map", revision: draft.revision,
            point: { latitude: typeof point.lat === "function" ? point.lat() : point.lat, longitude: typeof point.lng === "function" ? point.lng() : point.lng } });
        };
        item.addEventListener("gmp-dragend", drag);
        drags.push(() => item.removeEventListener("gmp-dragend", drag));
        markers.push(item);
      });
      const visible = points.filter(point => point !== null);
      fit.current = () => {
        if (visible.length === 1) { map.setCenter(bounds.getCenter()); map.setZoom(15); }
        else if (visible.length > 1) map.fitBounds(bounds, 60);
        else { map.setCenter({ lat: 48.1486, lng: 17.1077 }); map.setZoom(13); }
      };
      fit.current();
    } catch { failed.current = true; queueMicrotask(() => setMessage("Značky sa nepodarilo zobraziť. Overené body zostávajú vo formulári.")); }
    return () => { line?.setMap(null); drags.forEach(remove => remove()); markers.forEach(item => { google.maps.event.clearInstanceListeners(item); item.map = null; item.remove(); }); fit.current = () => {}; };
  }, [draft.pickup.coordinates, draft.dest.coordinates, maps, marker, config, encodedPolyline]);
  return <div className="map real-route-map"><div className="map-selection-controls" role="group" aria-label="Výber bodu na mape">
    {(["pickup", "dest"] as const).map(field => <button key={field} type="button" className="btn outline" aria-pressed={draft.mapTarget === field}
      onClick={() => dispatch({ type: "map-target", field })}>{field === "pickup" ? "Nástup na mape" : "Cieľ na mape"}</button>)}
    <button type="button" className="textbtn" onClick={() => fit.current()}>Zobraziť celú trasu</button>
    <button type="button" className="textbtn" disabled={!!message} onClick={() => {
      const point = instance.current?.getCenter();
      if (!point || failed.current) return;
      dispatch({ type: "select", field: draft.mapTarget, source: "map", revision: draft.revision, point: { latitude: point.lat(), longitude: point.lng() } });
    }}>Použiť stred mapy</button>
    <p role="status">Vyberáte {draft.mapTarget === "pickup" ? "nástup" : "cieľ"}. Kliknite na mapu, presuňte marker alebo použite stred mapy. Bod neoveruje poštovú adresu.</p>
    </div><div ref={container} className="google-map-canvas" role="region" aria-label="Mapa vybraných bodov Google" />{message && <p className="map-feedback" role="status">{message}</p>}</div>;
}
