import { useEffect, useMemo, useRef, useState } from 'react';
import type { Map as LibreMap, Marker } from 'maplibre-gl';
import workerUrl from 'maplibre-gl/dist/maplibre-gl-worker.mjs?worker&url';
import 'maplibre-gl/dist/maplibre-gl.css';
import { routeEntries, validPoint, type PointId, type RouteDraft, type RoutePoint } from './draft';
import { loadMapStyle } from './map-config';

type Props = { draft: RouteDraft; active: PointId; onActive: (id: PointId) => void; onPoint: (id: PointId, point: RoutePoint) => void };
export function RouteMap({ draft, active, onActive, onPoint }: Props) {
  const container = useRef<HTMLDivElement>(null);
  const map = useRef<LibreMap | null>(null);
  const library = useRef<typeof import('maplibre-gl') | null>(null);
  const markers = useRef(new Map<PointId, Marker>());
  const handlers = useRef({ active, onActive, onPoint });
  const [status, setStatus] = useState<'loading' | 'ready' | 'missing' | 'error'>('loading');
  const [reload, setReload] = useState(0);
  const [instance, setInstance] = useState(0);
  const entries = useMemo(() => routeEntries(draft), [draft]);
  const selected = entries.find(entry => entry.id === active)!;
  useEffect(() => { handlers.current = { active, onActive, onPoint }; }, [active, onActive, onPoint]);

  useEffect(() => {
    const abort = new AbortController();
    const currentMarkers = markers.current;
    let current: LibreMap | undefined;
    let deadline: ReturnType<typeof setTimeout> | undefined;
    let failed = false;
    void (async () => {
      try {
        const style = await loadMapStyle(AbortSignal.any([abort.signal, AbortSignal.timeout(8_000)]));
        if (abort.signal.aborted) return;
        if (!style) { setStatus('missing'); return; }
        const module = await import('maplibre-gl');
        if (abort.signal.aborted) return;
        library.current = module; module.setWorkerUrl(workerUrl);
        current = new module.Map({ container: container.current!, style, bounds: [[16.8, 47.6], [22.7, 49.7]],
          fitBoundsOptions: { padding: 24 }, minZoom: 1, maxZoom: 19, maxPitch: 0, renderWorldCopies: false,
          dragRotate: false, pitchWithRotate: false, attributionControl: false,
          locale: { 'NavigationControl.ZoomIn': 'Priblížiť mapu', 'NavigationControl.ZoomOut': 'Oddialiť mapu', 'Map.Title': 'Mapa na výber bodov trasy' } });
        map.current = current;
        current.addControl(new module.NavigationControl({ showCompass: false }), 'top-right');
        current.addControl(new module.AttributionControl({ compact: false }), 'bottom-right');
        current.getCanvas().setAttribute('aria-label', 'Interaktívna mapa výberu bodov');
        current.getCanvas().setAttribute('aria-describedby', 'map-help');
        current.on('click', event => {
          const point = event.lngLat.wrap();
          handlers.current.onPoint(handlers.current.active, { latitude: point.lat, longitude: point.lng });
        });
        current.once('load', () => { clearTimeout(deadline); if (!failed && !abort.signal.aborted) setStatus('ready'); });
        current.on('error', () => { failed = true; if (!abort.signal.aborted) setStatus('error'); });
        deadline = setTimeout(() => { if (!abort.signal.aborted) setStatus('error'); }, 15_000);
        setInstance(value => value + 1);
      } catch { if (!abort.signal.aborted) setStatus('error'); }
    })();
    return () => { abort.abort(); clearTimeout(deadline); currentMarkers.forEach(marker => marker.remove()); currentMarkers.clear(); current?.remove(); map.current = null; };
  }, [reload]);

  useEffect(() => {
    if (!map.current || !library.current) return;
    const ids = new Set<PointId>();
    for (const entry of entries) {
      const point = validPoint(entry.point);
      if (!point) continue;
      ids.add(entry.id);
      let marker = markers.current.get(entry.id);
      if (!marker) {
        const button = document.createElement('button'); button.type = 'button';
        button.className = `route-marker route-marker-${entry.id === 'pickup' ? 'pickup' : entry.id === 'dropoff' ? 'dropoff' : 'stop'}`;
        button.addEventListener('click', event => { event.stopPropagation(); handlers.current.onActive(entry.id); });
        marker = new library.current.Marker({ element: button, draggable: true }).setLngLat([point.longitude, point.latitude]).addTo(map.current);
        const created = marker;
        marker.on('dragend', () => { const moved = created.getLngLat().wrap(); handlers.current.onPoint(entry.id, { latitude: moved.lat, longitude: moved.lng }); });
        markers.current.set(entry.id, marker);
      }
      marker.setLngLat([point.longitude, point.latitude]);
      const element = marker.getElement();
      element.textContent = entry.symbol;
      element.setAttribute('aria-label', `Upraviť bod: ${entry.label}`);
      element.setAttribute('aria-pressed', String(entry.id === active));
    }
    markers.current.forEach((marker, id) => { if (!ids.has(id)) { marker.remove(); markers.current.delete(id); } });
  }, [entries, active, instance]);

  return <section className="route-map-panel" aria-labelledby="map-heading">
    <div className="panel-topline"><h2 id="map-heading" tabIndex={-1}>Vyberte bod na mape</h2><span className="small-label">{entries.filter(entry => validPoint(entry.point)).length} / {entries.length} bodov</span></div>
    <p className="map-selection" role="status">Vyberáte: <strong>{selected.label}</strong> <span aria-hidden="true">({selected.symbol})</span></p>
    <p id="map-help" className="field-hint">Kliknutím nastavíte vybraný bod. Značku môžete presunúť. Súradnice sa dajú zadať aj vo formulári.</p>
    <div ref={container} className="route-map" data-map-state={status} />
    {status === 'loading' && <p className="map-note" role="status">Načítavame mapový podklad…</p>}
    {status === 'missing' && <p className="map-note" role="status">Mapový podklad ešte nie je nakonfigurovaný. Trasu môžete zostaviť zadaním súradníc.</p>}
    {status === 'error' && <div className="map-failure"><p role="alert">Mapu sa nepodarilo načítať. Pokračujte ručným zadaním súradníc alebo skúste mapu znovu.</p><button type="button" className="text-button" onClick={() => { setStatus('loading'); setReload(value => value + 1); }}>Znovu načítať mapu</button></div>}
    <p className="map-note">Zobrazené značky sú body vášho návrhu. Cestná trasa, cena ani dostupnosť vozidiel zatiaľ nie sú vypočítané.</p>
  </section>;
}
