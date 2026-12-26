import { useEffect, useRef, useState, type Dispatch } from "react";
import type { RouteDraft, RouteAction, RouteField } from "./draft";
import type { GoogleRuntime } from "./useGoogleMaps";
import type { Point } from "../../lib/api/contracts";
import { Feedback } from "../../components/design/Feedback";
import { feedback } from "../../lib/feedback";
import { decodePolyline } from "./polyline";
import { readGoogleOverlayColors } from "./google-overlay-colors";
import { keepMap, takeMap } from "./map-instance";
const loadingMessage = "Načítavame mapu…";
const defaultCenter = { lat: 48.1486, lng: 17.1077 };
export type MapEdit = { field: RouteField; revision: number; returnFocus: HTMLElement | null };
export function GoogleRouteMap({ runtime, draft, dispatch, encodedPolyline, operational, edit, onClose, onReady, onRetry }: {
  runtime: GoogleRuntime; draft: RouteDraft; dispatch: Dispatch<RouteAction>; encodedPolyline?: string | null;
  operational?: { pickup: Point; dropoff: Point };
  edit: MapEdit | null; onClose: () => void; onReady: (ready: boolean) => void; onRetry: () => void;
}) {
  const container = useRef<HTMLDivElement>(null), instance = useRef<google.maps.Map | null>(null);
  const markers = useRef<(google.maps.marker.AdvancedMarkerElement | null)[]>([null, null]), line = useRef<google.maps.Polyline | null>(null);
  const [overview, setOverview] = useState(false);
  const expanded = !!edit || overview;
  const [pending, setPending] = useState<{ field: RouteField; point: { latitude: number; longitude: number }; revision: number } | null>(null);
  const dialog = useRef<HTMLDialogElement>(null);
  const overviewButton = useRef<HTMLButtonElement>(null);
  const editedPoint = edit ? draft[edit.field] : null;
  const previewOnly = editedPoint?.source === "places" && !editedPoint.temporaryPlace;
  const startingPoint = edit && (edit.field === "pickup" ? operational?.pickup : operational?.dropoff) || editedPoint?.coordinates;
  const current = useRef({ edit, previewOnly });
  useEffect(() => { current.current = { edit, previewOnly }; }, [edit, previewOnly]);
  function close() {
    setPending(null);
    setOverview(false);
    onClose();
  }
  useEffect(() => {
    const modal = dialog.current;
    if (!modal) return;
    if (!expanded) {
      // Inline map rendering should leave focus on the form.
      modal.setAttribute("open", "");
      return () => modal.removeAttribute("open");
    }
    const previous = overview ? overviewButton.current : document.activeElement as HTMLElement | null;
    const field = edit?.returnFocus;
    const overflow = document.body.style.overflow;
    modal.showModal();
    modal.querySelector<HTMLButtonElement>("[data-close]")?.focus({ preventScroll: true });
    document.body.style.overflow = "hidden";
    return () => {
      modal.close();
      document.body.style.overflow = overflow;
      queueMicrotask(() => {
        if (field) {
          field.querySelector<HTMLElement>(".address-edit, .place-detail[tabindex], gmp-basic-place-autocomplete:not([hidden] *), input")?.focus({ preventScroll: true });
        } else if (previous?.isConnected) previous.focus({ preventScroll: true });
      });
    };
  }, [edit, expanded, overview]);
  const fit = useRef<() => void>(() => {});
  const failed = useRef(false);
  const [message, setMessage] = useState(loadingMessage);
  const { maps, marker, config } = runtime;
  useEffect(() => {
    if (!maps || !marker || !config || !container.current) return;
    const element = container.current;
    failed.current = false;
    let taken: ReturnType<typeof takeMap>;
    try {
      taken = takeMap(maps, config, element, { center: defaultCenter, zoom: 13,
        mapTypeControl: false, fullscreenControl: false, clickableIcons: false });
      instance.current = taken.map;
    } catch { element.replaceChildren(); queueMicrotask(() => { failed.current = true; onReady(false); setMessage("Mapu sa nepodarilo zobraziť. Použite polohu zariadenia."); }); return; }
    const { map } = taken;
    const shownMarkers = markers.current;
    let working = taken.reused;
    if (working) queueMicrotask(() => { if (instance.current === map) { setMessage(""); onReady(true); } });
    const timeout = working ? undefined : setTimeout(() => { failed.current = true; onReady(false); setMessage("Mapa momentálne nie je dostupná. Použite polohu zariadenia."); }, 15_000);
    const tiles = map.addListener("tilesloaded", () => { clearTimeout(timeout); if (!failed.current) { working = true; setMessage(""); onReady(true); } });
    const capabilities = map.addListener("mapcapabilities_changed", () => {
      if (!map.getMapCapabilities().isAdvancedMarkersAvailable) { failed.current = true; onReady(false); setMessage("Mapa momentálne nie je dostupná. Použite polohu zariadenia."); }
    });
    const click = map.addListener("click", (event: google.maps.MapMouseEvent) => {
      const { edit } = current.current;
      if (failed.current || !event.latLng || !edit) return;
      const location = { lat: event.latLng.lat(), lng: event.latLng.lng() };
      map.setCenter(location);
      setPending({ field: edit.field, revision: edit.revision, point: { latitude: location.lat, longitude: location.lng } });
    });
    const center = map.addListener("center_changed", () => {
      const active = current.current.edit;
      const location = map.getCenter();
      if (active && location && !failed.current) {
        if (current.current.previewOnly && Math.abs(location.lat() - defaultCenter.lat) < 1e-7
          && Math.abs(location.lng() - defaultCenter.lng) < 1e-7) return;
        setPending({ field: active.field, revision: active.revision, point: { latitude: location.lat(), longitude: location.lng() } });
      }
    });
    const observer = new ResizeObserver(() => { if (!current.current.edit) fit.current(); }); observer.observe(element);
    return () => { clearTimeout(timeout); observer.disconnect(); tiles.remove(); capabilities.remove(); click.remove(); center.remove(); instance.current = null; fit.current = () => {};
      line.current?.setMap(null); line.current = null;
      shownMarkers.forEach((item, index) => { if (item) { item.map = null; item.remove(); } shownMarkers[index] = null; });
      if (working && !failed.current) keepMap(taken);
      element.replaceChildren(); };
  }, [maps, marker, config, onReady]);
  useEffect(() => {
    if (!edit || !startingPoint) return;
    const { latitude, longitude } = startingPoint;
    instance.current?.setCenter(previewOnly ? defaultCenter : { lat: latitude, lng: longitude });
  }, [edit, startingPoint, previewOnly]);
  useEffect(() => {
    const map = instance.current;
    if (!map || !marker) return;
    const points = [edit ? draft.pickup.coordinates : operational?.pickup ?? draft.pickup.coordinates,
      edit ? draft.dest.coordinates : operational?.dropoff ?? draft.dest.coordinates];
    const bounds = new google.maps.LatLngBounds();
    let shown = 0;
    try {
      const colors = readGoogleOverlayColors();
      if (encodedPolyline && !edit) {
        const path = decodePolyline(encodedPolyline);
        path.forEach(point => bounds.extend(point));
        line.current ??= new maps!.Polyline({ strokeWeight: 5, clickable: false });
        line.current.setOptions({ map, path, strokeColor: colors.route });
      } else line.current?.setMap(null);
      const hasLine = !!encodedPolyline && !edit;
      points.forEach((point, index) => {
        let item = markers.current[index];
        if (!point || edit?.field === (index === 0 ? "pickup" : "dest")) { if (item) item.map = null; return; }
        const position = { lat: point.latitude, lng: point.longitude };
        bounds.extend(position);
        shown++;
        if (item) { item.position = position; item.map = map; return; }
        item = new marker.AdvancedMarkerElement({ map, position, title: index === 0 ? "Miesto vyzdvihnutia" : "Cieľ cesty" });
        const pin = document.createElement("span");
        pin.className = "booking-map-marker " + (index === 0 ? "pickup" : "destination");
        pin.setAttribute("aria-hidden", "true");
        item.append(pin);
        markers.current[index] = item;
      });
      fit.current = () => {
        if (hasLine || shown > 1) map.fitBounds(bounds, { top: 48, right: 28, bottom: 48, left: 28 });
        else if (shown === 1) { map.setCenter(bounds.getCenter()); map.setZoom(15); }
        else { map.setCenter(defaultCenter); map.setZoom(13); }
      };
      if (!edit) fit.current();
    } catch { failed.current = true; queueMicrotask(() => { onReady(false); setMessage("Mapa momentálne nie je dostupná. Použite polohu zariadenia."); }); }
    return () => { fit.current = () => {}; };
  }, [draft.pickup.coordinates, draft.dest.coordinates, maps, marker, config, encodedPolyline, operational, edit, onReady]);
  const title = edit?.field === "pickup" ? "Vyberte miesto nástupu" : edit ? "Vyberte cieľ cesty" : "Mapa trasy";
  const currentPoint = edit && edit.revision === draft.revision && !message
    ? pending ?? (previewOnly ? null : { field: edit.field, revision: edit.revision, point: null }) : null;
  return <dialog ref={dialog} onCancel={event => { event.preventDefault(); close(); }} className={"map real-route-map" + (expanded ? " map-expanded" : "") + (message && message !== loadingMessage && !expanded ? " map-inactive" : "")}
    aria-modal={expanded || undefined} aria-label={title}>
    {expanded && <div className="map-view-actions">
      <h2>{title}</h2>
      {overview && !message && encodedPolyline && <button type="button" className="textbtn" onClick={() => fit.current()}>Zobraziť celú trasu</button>}
      <button type="button" className="textbtn" data-close onClick={close}>{edit ? "Zrušiť výber" : "Zavrieť mapu"}</button>
    </div>}
    <div className="map-view-actions" hidden={expanded || !!message}>
      <button ref={overviewButton} type="button" className="textbtn" aria-haspopup="dialog" onClick={() => setOverview(true)}>Zväčšiť mapu</button>
      {encodedPolyline && <button type="button" className="textbtn" onClick={() => fit.current()}>Zobraziť celú trasu</button>}
    </div>
    <div className="route-map-viewport"><div ref={container} className="google-map-canvas" role="region" aria-label="Mapa vybraných bodov Google" />{edit && !message && <span className={"map-center-marker booking-map-marker " + (edit.field === "pickup" ? "pickup" : "destination")} aria-hidden="true" />}</div>
    {message && <div className="map-feedback">
      <Feedback tone={message === loadingMessage ? "info" : "error"}
        action={message !== loadingMessage ? { label: feedback.maps.action!, run: onRetry } : undefined}>{message}</Feedback>
    </div>}
    {edit && !message && <div className="map-selection-controls">
      <p role="status">{currentPoint?.point ? "Bod je označený na mape." : "Posuňte mapu pod značku alebo kliknite na požadované miesto."}</p>
      <button type="button" className="btn" disabled={!currentPoint} onClick={() => {
        const center = instance.current?.getCenter();
        const point = currentPoint?.point ?? (center && { latitude: center.lat(), longitude: center.lng() });
        if (currentPoint && point && !failed.current) dispatch({ type: "select", ...currentPoint, point, source: "map" });
        close();
      }}>{edit.field === "pickup" ? "Potvrdiť miesto nástupu" : "Potvrdiť cieľ"}</button>
    </div>}
  </dialog>;
}
