import { useEffect, useRef, useState, type Dispatch } from "react";
import type { RouteDraft, RouteAction, RouteField } from "./draft";
import type { GoogleRuntime } from "./useGoogleMaps";
import { decodePolyline } from "./polyline";
export function GoogleRouteMap({ runtime, draft, dispatch, encodedPolyline, editable = true }: { editable?: boolean; runtime: GoogleRuntime; draft: RouteDraft; dispatch: Dispatch<RouteAction>; encodedPolyline?: string | null }) {
  const container = useRef<HTMLDivElement>(null), instance = useRef<google.maps.Map | null>(null);
  const [expanded, setExpanded] = useState(false);
  const [pending, setPending] = useState<{ field: RouteField; point: { latitude: number; longitude: number }; revision: number } | null>(null);
  const dialog = useRef<HTMLDivElement>(null);
  const current = useRef({ draft, dispatch, expanded, editable });
  useEffect(() => { current.current = { draft, dispatch, expanded, editable }; }, [draft, dispatch, expanded, editable]);
  useEffect(() => {
    if (!expanded) return;
    const previous = document.activeElement as HTMLElement | null, element = dialog.current, overflow = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    dialog.current?.querySelector<HTMLButtonElement>("button[data-close]")?.focus();
    const keyboard = (event: KeyboardEvent) => {
      if (event.key === "Escape") { event.preventDefault(); setPending(null); setExpanded(false); }
      if (event.key !== "Tab") return;
      const controls = Array.from(dialog.current?.querySelectorAll<HTMLElement>("button:not(:disabled), a[href], input:not(:disabled), select:not(:disabled), textarea:not(:disabled), [tabindex]:not([tabindex='-1'])") ?? []).filter(node => node.getClientRects().length);
      const first = controls[0], last = controls.at(-1);
      if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last?.focus(); }
      else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first?.focus(); }
    };
    document.addEventListener("keydown", keyboard);
    return () => { document.removeEventListener("keydown", keyboard); document.body.style.overflow = overflow; queueMicrotask(() => { if (element?.isConnected) element.querySelector<HTMLButtonElement>("button[data-open]")?.focus(); else if (previous?.isConnected) previous.focus(); }); };
  }, [expanded]);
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
    const tiles = map.addListener("tilesloaded", () => { clearTimeout(timeout); if (!failed.current) setMessage(""); });
    const capabilities = map.addListener("mapcapabilities_changed", () => {
      if (!map.getMapCapabilities().isAdvancedMarkersAvailable) { failed.current = true; setMessage("Značky mapy nie sú dostupné. Overené body zostávajú vo formulári."); }
    });
    const click = map.addListener("click", (event: google.maps.MapMouseEvent) => {
      if (failed.current || !event.latLng || !current.current.editable || "placeId" in event && event.placeId) return;
      const { draft, dispatch, expanded } = current.current;
      const point = { latitude: event.latLng.lat(), longitude: event.latLng.lng() };
      if (expanded) setPending({ field: draft.mapTarget, point, revision: draft.revision });
      else dispatch({ type: "select", field: draft.mapTarget, source: "map", revision: draft.revision, point });
    });
    const observer = new ResizeObserver(() => fit.current()); observer.observe(element);
    return () => { clearTimeout(timeout); observer.disconnect(); tiles.remove(); capabilities.remove(); click.remove(); google.maps.event.clearInstanceListeners(map); instance.current = null; fit.current = () => {}; element.replaceChildren(); };
  }, [maps, marker, config]);
  useEffect(() => {
    const map = instance.current;
    if (!map || !marker) return;
    const points = [pending?.field === "pickup" ? pending.point : draft.pickup.coordinates, pending?.field === "dest" ? pending.point : draft.dest.coordinates];
    const placesPreview = [draft.pickup.source === "places", draft.dest.source === "places"];
    const markers: google.maps.marker.AdvancedMarkerElement[] = [];
    const drags: (() => void)[] = [];
    const bounds = new google.maps.LatLngBounds();
    let line: google.maps.Polyline | undefined;
    try {
      if (encodedPolyline && !pending) {
        const path = decodePolyline(encodedPolyline);
        path.forEach(point => bounds.extend(point));
        line = new maps!.Polyline({ map, path, strokeColor: "#18a878", strokeWeight: 5, clickable: false });
      }
      points.forEach((point, index) => {
        if (!point) return;
        const position = { lat: point.latitude, lng: point.longitude }; bounds.extend(position);
        const field = index === 0 ? "pickup" : "dest";
        const canDrag = editable && (pending?.field === field || !placesPreview[index]);
        const item = new marker.AdvancedMarkerElement({ map, position, gmpDraggable: canDrag, title: index === 0 ? "Miesto vyzdvihnutia" : "Cieľ cesty" });
        const pin = new marker.PinElement({ glyphText: index === 0 ? "A" : "B", background: index === 0 ? "#664B68" : "#28232B", borderColor: "#FFFFFF", glyphColor: "#FFFFFF" });
        item.append(pin);
        const drag = () => {
          if (failed.current || !item.position || !current.current.editable || !canDrag) return;
          const point = item.position;
          const { draft, dispatch, expanded } = current.current;
          const selected = { latitude: typeof point.lat === "function" ? point.lat() : point.lat, longitude: typeof point.lng === "function" ? point.lng() : point.lng };
          if (expanded) setPending({ field, point: selected, revision: draft.revision });
          else dispatch({ type: "select", field, source: "map", revision: draft.revision, point: selected });
        };
        item.addEventListener("gmp-dragend", drag);
        drags.push(() => item.removeEventListener("gmp-dragend", drag));
        markers.push(item);
      });
      const visible = points.filter(point => point !== null);
      fit.current = () => {
        if (visible.length === 1) { map.setCenter(bounds.getCenter()); map.setZoom(15); }
        else if (visible.length > 1) map.fitBounds(bounds, { top: 48, right: 28, bottom: 48, left: 28 });
        else { map.setCenter({ lat: 48.1486, lng: 17.1077 }); map.setZoom(13); }
      };
      fit.current();
    } catch { failed.current = true; queueMicrotask(() => setMessage("Značky sa nepodarilo zobraziť. Overené body zostávajú vo formulári.")); }
    return () => { line?.setMap(null); drags.forEach(remove => remove()); markers.forEach(item => { google.maps.event.clearInstanceListeners(item); item.map = null; item.remove(); }); fit.current = () => {}; };
  }, [draft.pickup.coordinates, draft.pickup.source, draft.dest.coordinates, draft.dest.source, maps, marker, config, encodedPolyline, pending, editable]);
  return <div ref={dialog} className={"map real-route-map" + (expanded ? " map-expanded" : "")} role={expanded ? "dialog" : undefined} aria-modal={expanded || undefined} aria-label={expanded ? editable ? "Výber miesta na mape" : "Mapa trasy" : undefined}>
    <div className="map-view-actions">{expanded ? <>
      <button type="button" className="textbtn" data-close onClick={() => { setPending(null); setExpanded(false); }}>{editable ? "Zrušiť výber" : "Zavrieť mapu"}</button>
      {editable && <button type="button" className="btn" disabled={!pending || pending.revision !== draft.revision} onClick={() => {
        if (pending) dispatch({ type: "select", field: pending.field, source: "map", point: pending.point, revision: pending.revision });
        setPending(null); setExpanded(false);
      }}>Potvrdiť bod</button>}
    </> : <button type="button" className="textbtn" aria-haspopup="dialog" data-open onClick={() => setExpanded(true)}>Zväčšiť mapu</button>}<button type="button" className="textbtn" onClick={() => fit.current()}>Zobraziť celú trasu</button></div>{editable && <div className="map-selection-controls" role="group" aria-label="Výber bodu na mape">
    {(["pickup", "dest"] as const).map(field => <button key={field} type="button" className="btn outline" disabled={expanded} aria-pressed={draft.mapTarget === field}
      onClick={() => dispatch({ type: "map-target", field })}>{field === "pickup" ? "Nástup na mape" : "Cieľ na mape"}</button>)}
    <button type="button" className="textbtn" disabled={!!message || draft.pickup.source === "places" || draft.dest.source === "places"} onClick={() => {
      const point = instance.current?.getCenter();
      if (!point || failed.current) return;
      const selected = { latitude: point.lat(), longitude: point.lng() };
      if (expanded) setPending({ field: draft.mapTarget, point: selected, revision: draft.revision });
      else dispatch({ type: "select", field: draft.mapTarget, source: "map", revision: draft.revision, point: selected });
    }}>Použiť stred mapy</button>
    <p role="status">Vyberáte {draft.mapTarget === "pickup" ? "nástup" : "cieľ"}. </p>
    </div>}<div ref={container} className="google-map-canvas" role="region" aria-label="Mapa vybraných bodov Google" />{message && <p className="map-feedback" role="status">{message}</p>}</div>;
}
