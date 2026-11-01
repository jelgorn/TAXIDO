import { useEffect, useRef, useState } from "react";
import type { RouteDraft } from "./draft";
import type { GoogleRuntime } from "./useGoogleMaps";
export function GoogleRouteMap({ runtime, draft }: { runtime: GoogleRuntime; draft: RouteDraft }) {
  const container = useRef<HTMLDivElement>(null), instance = useRef<google.maps.Map | null>(null);
  const fit = useRef<() => void>(() => {});
  const failed = useRef(false);
  const [message, setMessage] = useState("Načítavame mapu…");
  const { maps, marker, config } = runtime;
  useEffect(() => {
    if (!maps || !marker || !config || !container.current) return;
    const element = container.current;
    let map: google.maps.Map;
    try {
      map = new maps.Map(element, { mapId: config.mapId, center: { lat: 48.7, lng: 19.7 }, zoom: 7, keyboardShortcuts: true, gestureHandling: "cooperative", streetViewControl: false });
      instance.current = map;
    } catch { element.replaceChildren(); queueMicrotask(() => setMessage("Mapu sa nepodarilo zobraziť. Súradnice môžete zadať vo formulári.")); return; }
    const timeout = setTimeout(() => setMessage("Mapa nie je dostupná. Použite súradnice alebo GPS."), 15_000);
    const idle = map.addListener("idle", () => { clearTimeout(timeout); if (!failed.current) setMessage(""); });
    const capabilities = map.addListener("mapcapabilities_changed", () => {
      if (!map.getMapCapabilities().isAdvancedMarkersAvailable) { failed.current = true; setMessage("Značky mapy nie sú dostupné. Overené body zostávajú vo formulári."); }
    });
    const observer = new ResizeObserver(() => fit.current()); observer.observe(element);
    return () => { clearTimeout(timeout); observer.disconnect(); idle.remove(); capabilities.remove(); google.maps.event.clearInstanceListeners(map); instance.current = null; fit.current = () => {}; element.replaceChildren(); };
  }, [maps, marker, config]);
  useEffect(() => {
    const map = instance.current;
    if (!map || !marker) return;
    const points = [draft.pickup.coordinates, draft.dest.coordinates];
    const markers: google.maps.marker.AdvancedMarkerElement[] = [];
    const bounds = new google.maps.LatLngBounds();
    try {
      points.forEach((point, index) => {
        if (!point) return;
        const position = { lat: point.latitude, lng: point.longitude }; bounds.extend(position);
        markers.push(new marker.AdvancedMarkerElement({ map, position, title: index === 0 ? "Miesto vyzdvihnutia" : "Cieľ cesty" }));
      });
      const visible = points.filter(point => point !== null);
      fit.current = () => {
        if (visible.length === 1) { map.setCenter(bounds.getCenter()); map.setZoom(15); }
        else if (visible.length > 1) map.fitBounds(bounds, 60);
        else { map.setCenter({ lat: 48.7, lng: 19.7 }); map.setZoom(7); }
      };
      fit.current();
    } catch { failed.current = true; queueMicrotask(() => setMessage("Značky sa nepodarilo zobraziť. Overené body zostávajú vo formulári.")); }
    return () => { markers.forEach(item => { google.maps.event.clearInstanceListeners(item); item.map = null; item.remove(); }); fit.current = () => {}; };
  }, [draft.pickup.coordinates, draft.dest.coordinates, maps, marker, config]);
  return <div className="map real-route-map"><div ref={container} className="google-map-canvas" role="region" aria-label="Mapa vybraných bodov Google" />{message && <p className="map-feedback" role="status">{message}</p>}</div>;
}
