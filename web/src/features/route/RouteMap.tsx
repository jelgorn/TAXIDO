import { useEffect, useMemo, useRef, useState } from 'react';
import { routeEntries, validPoint, type PointId, type RouteDraft, type RoutePoint } from './draft';
import type { GoogleRuntime } from './useGoogleMaps';

type Props = { draft: RouteDraft; active: PointId; onActive: (id: PointId) => void; onPoint: (id: PointId, point: RoutePoint) => void; runtime: GoogleRuntime; retry: () => void };
type MarkerView = { marker: google.maps.marker.AdvancedMarkerElement; label: HTMLSpanElement; dispose: () => void };
const slovakia = { west: 16.8, south: 47.6, east: 22.7, north: 49.7 };

export function RouteMap({ draft, active, onActive, onPoint, runtime, retry }: Props) {
  const container = useRef<HTMLDivElement>(null);
  const map = useRef<google.maps.Map | null>(null);
  const markers = useRef(new Map<PointId, MarkerView>());
  const handlers = useRef({ active, onActive, onPoint });
  const [mapState, setMapState] = useState<'loading' | 'ready' | 'error'>('loading');
  const [instance, setInstance] = useState(0);
  const entries = useMemo(() => routeEntries(draft), [draft]);
  const selected = entries.find(entry => entry.id === active)!;
  const status = runtime.status === 'ready' ? mapState : runtime.status;
  useEffect(() => { handlers.current = { active, onActive, onPoint }; }, [active, onActive, onPoint]);

  useEffect(() => {
    if (!runtime.maps || !runtime.marker || !runtime.config) return;
    const element = container.current!, currentMarkers = markers.current;
    let current: google.maps.Map;
    let failed = false;
    try { current = new runtime.maps.Map(element, {
      center: { lat: 48.7, lng: 19.5 }, zoom: 7, mapId: runtime.config.mapId, colorScheme: 'FOLLOW_SYSTEM',
      mapTypeControl: false, streetViewControl: false, fullscreenControl: false,
      clickableIcons: false, keyboardShortcuts: true, gestureHandling: 'cooperative', minZoom: 2,
    }); } catch { setMapState('error'); element.replaceChildren(); return; }
    map.current = current;
    current.fitBounds(slovakia, 24);
    const click = current.addListener('click', (event: google.maps.MapMouseEvent) => {
      if (event.latLng) handlers.current.onPoint(handlers.current.active, { latitude: event.latLng.lat(), longitude: event.latLng.lng() });
    });
    const ready = current.addListener('idle', () => { clearTimeout(deadline); if (!failed) setMapState('ready'); });
    const capabilities = current.addListener('mapcapabilities_changed', () => {
      if (!current.getMapCapabilities().isAdvancedMarkersAvailable) { failed = true; clearTimeout(deadline); setMapState('error'); }
    });
    const deadline = setTimeout(() => setMapState('error'), 15_000);
    setInstance(value => value + 1);
    return () => {
      clearTimeout(deadline); click.remove(); ready.remove(); capabilities.remove();
      currentMarkers.forEach(view => view.dispose()); currentMarkers.clear();
      google.maps.event.clearInstanceListeners(current);
      map.current = null; element.replaceChildren();
    };
  }, [runtime.maps, runtime.marker, runtime.config]);

  useEffect(() => {
    if (!map.current || !runtime.marker) return;
    const ids = new Set<PointId>();
    for (const entry of entries) {
      const point = validPoint(entry.point);
      if (!point) continue;
      ids.add(entry.id);
      let view = markers.current.get(entry.id);
      if (!view) {
        const label = document.createElement('span');
        label.className = `route-marker route-marker-${entry.id === 'pickup' ? 'pickup' : entry.id === 'dropoff' ? 'dropoff' : 'stop'}`;
        label.setAttribute('aria-hidden', 'true');
        const marker = new runtime.marker.AdvancedMarkerElement({ map: map.current, position: { lat: point.latitude, lng: point.longitude }, gmpDraggable: true, gmpClickable: true });
        marker.append(label);
        const select = () => handlers.current.onActive(entry.id);
        marker.addEventListener('gmp-click', select);
        const drag = marker.addListener('dragend', (event: google.maps.MapMouseEvent) => {
          if (event.latLng) handlers.current.onPoint(entry.id, { latitude: event.latLng.lat(), longitude: event.latLng.lng() });
        });
        view = { marker, label, dispose: () => { drag.remove(); marker.removeEventListener('gmp-click', select); marker.map = null; marker.remove(); } };
        markers.current.set(entry.id, view);
      }
      view.marker.position = { lat: point.latitude, lng: point.longitude };
      view.marker.title = `Upraviť bod: ${entry.label}`;
      view.label.textContent = entry.symbol;
      view.label.dataset.selected = String(entry.id === active);
    }
    markers.current.forEach((view, id) => { if (!ids.has(id)) { view.dispose(); markers.current.delete(id); } });
  }, [entries, active, instance, runtime.marker]);

  function fit() {
    const points = entries.flatMap(entry => { const point = validPoint(entry.point); return point ? [{ lat: point.latitude, lng: point.longitude }] : []; });
    if (!points.length) { map.current?.fitBounds(slovakia, 24); return; }
    const bounds = new google.maps.LatLngBounds(); points.forEach(point => bounds.extend(point));
    map.current?.fitBounds(bounds, 48);
  }
  return <section className="route-map-panel" aria-labelledby="map-heading">
    <div className="panel-topline"><h2 id="map-heading" tabIndex={-1}>Vyberte bod na mape</h2><span className="small-label">{entries.filter(entry => validPoint(entry.point)).length} / {entries.length} bodov</span></div>
    <p className="map-selection" role="status">Vyberáte: <strong>{selected.label}</strong> <span aria-hidden="true">({selected.symbol})</span></p>
    <p id="map-help" className="field-hint">Kliknutím nastavíte vybraný bod. Značku môžete presunúť aj klávesnicou podľa pokynov Google. Súradnice sa dajú zadať aj vo formulári.</p>
    <div ref={container} className="route-map" data-map-state={status} role="region" aria-label="Interaktívna mapa výberu bodov" aria-describedby="map-help" />
    {status === 'ready' && <button type="button" className="route-tool" onClick={fit}>Zobraziť všetky body</button>}
    {status === 'loading' && <p className="map-note" role="status">Načítavame Google mapu a adresné vyhľadávanie…</p>}
    {status === 'missing' && <p className="map-note" role="status">Google mapa a adresné vyhľadávanie nie sú nakonfigurované. Trasu môžete zostaviť zadaním súradníc.</p>}
    {status === 'error' && <div className="map-failure"><p role="alert">Google mapa nie je dostupná. Overte pripojenie, oprávnenia a kvóty. Pokračujte ručným zadaním súradníc.</p><button type="button" className="text-button" onClick={() => { setMapState('loading'); retry(); }}>Znovu načítať mapu</button></div>}
    <p className="map-note">Mapa zobrazuje body návrhu, nie priebeh cestnej trasy. Cenu a cestné metriky poskytuje samostatná serverová ponuka; dostupnosť auta nepotvrdzuje.</p>
  </section>;
}
