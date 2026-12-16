import { useEffect, useRef, useState, type Dispatch } from "react";
import type { RouteDraft, RouteAction, RouteField } from "./draft";
import type { GoogleRuntime } from "./useGoogleMaps";
import { decodePolyline } from "./polyline";
import { readGoogleOverlayColors } from "./google-overlay-colors";
const loadingMessage = "Načítavame mapu…";
export type MapEdit = { field: RouteField; revision: number };
export function GoogleRouteMap({ runtime, draft, dispatch, encodedPolyline, edit, onClose, onReady }: {
  runtime: GoogleRuntime; draft: RouteDraft; dispatch: Dispatch<RouteAction>; encodedPolyline?: string | null;
  edit: MapEdit | null; onClose: () => void; onReady: (ready: boolean) => void;
}) {
  const container = useRef<HTMLDivElement>(null), instance = useRef<google.maps.Map | null>(null);
  const [overview, setOverview] = useState(false);
  const expanded = !!edit || overview;
  const [pending, setPending] = useState<{ field: RouteField; point: { latitude: number; longitude: number }; revision: number } | null>(null);
  const dialog = useRef<HTMLDivElement>(null);
  const overviewButton = useRef<HTMLButtonElement>(null);
  const current = useRef({ edit, onClose });
  useEffect(() => { current.current = { edit, onClose }; }, [edit, onClose]);
  function close() {
    setPending(null);
    setOverview(false);
    onClose();
  }
  useEffect(() => {
    if (!expanded) return;
    const previous = overview ? overviewButton.current : document.activeElement as HTMLElement | null;
    const overflow = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    dialog.current?.querySelector<HTMLButtonElement>("button[data-close]")?.focus();
    const keyboard = (event: KeyboardEvent) => {
      if (event.key === "Escape") { event.preventDefault(); setPending(null); setOverview(false); current.current.onClose(); }
      if (event.key !== "Tab") return;
      const controls = Array.from(dialog.current?.querySelectorAll<HTMLElement>("button:not(:disabled), a[href], input:not(:disabled), select:not(:disabled), textarea:not(:disabled), [tabindex]:not([tabindex='-1'])") ?? []).filter(node => node.getClientRects().length);
      const first = controls[0], last = controls.at(-1);
      if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last?.focus(); }
      else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first?.focus(); }
    };
    document.addEventListener("keydown", keyboard);
    return () => {
      document.removeEventListener("keydown", keyboard);
      document.body.style.overflow = overflow;
      queueMicrotask(() => { if (previous?.isConnected) previous.focus(); });
    };
  }, [expanded, overview]);
  const fit = useRef<() => void>(() => {});
  const failed = useRef(false);
  const [message, setMessage] = useState(loadingMessage);
  const { maps, marker, config } = runtime;
  useEffect(() => {
    if (!maps || !marker || !config || !container.current) return;
    const element = container.current;
    failed.current = false;
    let map: google.maps.Map;
    try {
      map = new maps.Map(element, { mapId: config.mapId, center: { lat: 48.1486, lng: 17.1077 }, zoom: 13, keyboardShortcuts: true, gestureHandling: "cooperative", streetViewControl: false });
      instance.current = map;
    } catch { element.replaceChildren(); queueMicrotask(() => { failed.current = true; onReady(false); setMessage("Mapu sa nepodarilo zobraziť. Použite polohu zariadenia."); }); return; }
    const timeout = setTimeout(() => { failed.current = true; onReady(false); setMessage("Mapa momentálne nie je dostupná. Použite polohu zariadenia."); }, 15_000);
    const tiles = map.addListener("tilesloaded", () => { clearTimeout(timeout); if (!failed.current) { setMessage(""); onReady(true); } });
    const capabilities = map.addListener("mapcapabilities_changed", () => {
      if (!map.getMapCapabilities().isAdvancedMarkersAvailable) { failed.current = true; onReady(false); setMessage("Mapa momentálne nie je dostupná. Použite polohu zariadenia."); }
    });
    const click = map.addListener("click", (event: google.maps.MapMouseEvent) => {
      const { edit } = current.current;
      if (failed.current || !event.latLng || !edit) return;
      const point = { latitude: event.latLng.lat(), longitude: event.latLng.lng() };
      setPending({ ...edit, point });
    });
    const observer = new ResizeObserver(() => { if (!current.current.edit) fit.current(); }); observer.observe(element);
    return () => { clearTimeout(timeout); observer.disconnect(); tiles.remove(); capabilities.remove(); click.remove(); google.maps.event.clearInstanceListeners(map); instance.current = null; fit.current = () => {}; element.replaceChildren(); };
  }, [maps, marker, config, onReady]);
  const editedPoint = edit ? draft[edit.field] : null;
  useEffect(() => {
    if (!editedPoint?.coordinates || editedPoint.source === "places") return;
    const { latitude, longitude } = editedPoint.coordinates;
    instance.current?.setCenter({ lat: latitude, lng: longitude });
  }, [editedPoint]);
  useEffect(() => {
    const map = instance.current;
    if (!map || !marker) return;
    const points = [pending?.field === "pickup" ? pending.point : draft.pickup.coordinates, pending?.field === "dest" ? pending.point : draft.dest.coordinates];
    const preview = [draft.pickup.source === "places" && pending?.field !== "pickup", draft.dest.source === "places" && pending?.field !== "dest"];
    const markers: google.maps.marker.AdvancedMarkerElement[] = [];
    const drags: (() => void)[] = [];
    const bounds = new google.maps.LatLngBounds();
    let line: google.maps.Polyline | undefined;
    try {
      const colors = readGoogleOverlayColors();
      if (encodedPolyline && !pending) {
        const path = decodePolyline(encodedPolyline);
        path.forEach(point => bounds.extend(point));
        line = new maps!.Polyline({ map, path, strokeColor: colors.route, strokeWeight: 5, clickable: false });
      }
      points.forEach((point, index) => {
        if (!point) return;
        const position = { lat: point.latitude, lng: point.longitude };
        if (!preview[index]) bounds.extend(position);
        const field = index === 0 ? "pickup" : "dest";
        const item = new marker.AdvancedMarkerElement({ map, position, gmpDraggable: edit?.field === field && !preview[index], title: index === 0 ? "Miesto vyzdvihnutia" : "Cieľ cesty" });
        const pin = new marker.PinElement({ ...colors.pin(index === 1), glyphText: index === 0 ? "A" : "B" });
        item.append(pin);
        const drag = () => {
          const active = current.current.edit;
          if (preview[index] || failed.current || !item.position || active?.field !== field) return;
          const point = item.position;
          const selected = { latitude: typeof point.lat === "function" ? point.lat() : point.lat, longitude: typeof point.lng === "function" ? point.lng() : point.lng };
          setPending({ ...active, point: selected });
        };
        item.addEventListener("gmp-dragend", drag);
        drags.push(() => item.removeEventListener("gmp-dragend", drag));
        markers.push(item);
      });
      const visible = points.filter((point, index) => point !== null && !preview[index]);
      fit.current = () => {
        if (visible.length === 1) { map.setCenter(bounds.getCenter()); map.setZoom(15); }
        else if (visible.length > 1) map.fitBounds(bounds, { top: 48, right: 28, bottom: 48, left: 28 });
        else { map.setCenter({ lat: 48.1486, lng: 17.1077 }); map.setZoom(13); }
      };
      if (!edit) fit.current();
    } catch { failed.current = true; queueMicrotask(() => { onReady(false); setMessage("Mapa momentálne nie je dostupná. Použite polohu zariadenia."); }); }
    return () => { line?.setMap(null); drags.forEach(remove => remove()); markers.forEach(item => { google.maps.event.clearInstanceListeners(item); item.map = null; item.remove(); }); fit.current = () => {}; };
  }, [draft.pickup.coordinates, draft.pickup.source, draft.dest.coordinates, draft.dest.source, maps, marker, config, encodedPolyline, pending, edit, onReady]);
  const title = edit?.field === "pickup" ? "Vyberte miesto nástupu" : edit ? "Vyberte cieľ cesty" : "Mapa trasy";
  const currentPoint = pending && edit && pending.revision === draft.revision && !message ? pending : null;
  return <div ref={dialog} className={"map real-route-map" + (expanded ? " map-expanded" : "") + (message && message !== loadingMessage && !expanded ? " map-inactive" : "")}
    role={expanded ? "dialog" : undefined} aria-modal={expanded || undefined} aria-label={expanded ? title : undefined}>
    {expanded && <div className="map-view-actions">
      <h2>{title}</h2>
      {overview && !message && <button type="button" className="textbtn" onClick={() => fit.current()}>Zobraziť celú trasu</button>}
      <button type="button" className="textbtn" data-close onClick={close}>{edit ? "Zrušiť výber" : "Zavrieť mapu"}</button>
    </div>}
    <div className="map-view-actions" hidden={expanded || !!message}>
      <button ref={overviewButton} type="button" className="textbtn" aria-haspopup="dialog" onClick={() => setOverview(true)}>Zväčšiť mapu</button>
      <button type="button" className="textbtn" onClick={() => fit.current()}>Zobraziť celú trasu</button>
    </div>
    <div ref={container} className="google-map-canvas" role="region" aria-label="Mapa vybraných bodov Google" />
    {message && <p className="map-feedback" role="status">{message}</p>}
    {edit && !message && <div className="map-selection-controls">
      <p role="status">{currentPoint ? "Bod je označený na mape." : "Ťuknite na mapu alebo posuňte mapu na požadované miesto."}</p>
      <button type="button" className="textbtn" onClick={() => {
        const point = instance.current?.getCenter();
        if (point && !failed.current) setPending({ ...edit, point: { latitude: point.lat(), longitude: point.lng() } });
      }}>Použiť stred mapy</button>
      <button type="button" className="btn" disabled={!currentPoint} onClick={() => {
        if (currentPoint) dispatch({ type: "select", ...currentPoint, source: "map" });
        close();
      }}>{edit.field === "pickup" ? "Potvrdiť miesto nástupu" : "Potvrdiť cieľ"}</button>
    </div>}
  </div>;
}
