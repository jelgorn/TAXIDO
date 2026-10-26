import { useEffect, useReducer, useRef, useState, type FormEvent } from 'react';
import { newDraft, pointInput, routeEntries, toQuoteRequest, updateDraft, validateDraft, vehicleCategories, type DraftAction, type PointId, type RoutePoint } from './draft';
import { RouteMap } from './RouteMap';
import { PlaceSearch } from './PlaceSearch';
import { useGoogleMaps } from './useGoogleMaps';
import './route.css';

export function RouteEditor() {
  const [draft, dispatch] = useReducer(updateDraft, undefined, newDraft);
  const [active, setActive] = useState<PointId>('pickup');
  const [searching, setSearching] = useState<PointId | null>(null);
  const { runtime, retry } = useGoogleMaps();
  const [checked, setChecked] = useState(false);
  const [geoBusy, setGeoBusy] = useState(false);
  const [geoMessage, setGeoMessage] = useState('');
  const geoRequest = useRef(0);
  const form = useRef<HTMLFormElement>(null);
  const entries = routeEntries(draft), errors = validateDraft(draft), quoteRequest = toQuoteRequest(draft);
  useEffect(() => () => { geoRequest.current++; }, []);

  function change(action: DraftAction) {
    geoRequest.current++; setGeoBusy(false); setGeoMessage(''); setSearching(null); dispatch(action);
  }
  function choose(id: PointId) { geoRequest.current++; setGeoBusy(false); setGeoMessage(''); setSearching(null); setActive(id); }
  function chooseOnMap(id: PointId) {
    choose(id);
    const heading = document.getElementById('map-heading');
    heading?.focus({ preventScroll: true });
    if (window.matchMedia('(max-width: 1023px)').matches) heading?.scrollIntoView({ block: 'start', behavior: 'instant' });
  }
  function place(id: PointId, point: RoutePoint) { change({ type: 'point', id, point }); }
  function addStop() {
    if (draft.stops.length === 8) return;
    const id: PointId = `stop-${crypto.randomUUID()}`;
    change({ type: 'add', id }); setActive(id);
  }
  function removeStop(id: PointId) { change({ type: 'remove', id }); if (active === id) setActive('pickup'); }
  function review(event: FormEvent<HTMLFormElement>) {
    event.preventDefault(); if (searching) return;
    setChecked(true);
    const invalid = entries.find(entry => errors[entry.id]);
    if (invalid) {
      setActive(invalid.id);
      form.current?.querySelector<HTMLInputElement>(`[id="${invalid.id}-${errors[invalid.id]?.longitude && !errors[invalid.id]?.latitude ? 'longitude' : 'latitude'}"]`)?.focus();
    }
  }
  function locate() {
    setSearching(null);
    if (!navigator.geolocation) { setGeoMessage('Tento prehliadač neposkytuje polohu. Použite mapu alebo súradnice.'); return; }
    const request = ++geoRequest.current, target = active;
    setGeoBusy(true); setGeoMessage('');
    navigator.geolocation.getCurrentPosition(position => {
      if (request !== geoRequest.current) return;
      const point = { latitude: position.coords.latitude, longitude: position.coords.longitude };
      if (!pointInput(point)) { setGeoBusy(false); setGeoMessage('Poloha nie je platná. Použite mapu alebo súradnice.'); return; }
      place(target, point); setGeoMessage(`Poloha je nastavená pre bod: ${entries.find(entry => entry.id === target)!.label}.`);
    }, error => {
      if (request !== geoRequest.current) return;
      setGeoBusy(false);
      setGeoMessage(error.code === 1 ? 'Prístup k polohe ste nepovolili. Použite mapu alebo súradnice.'
        : error.code === 3 ? 'Získanie polohy trvalo príliš dlho. Použite mapu alebo súradnice.' : 'Poloha momentálne nie je dostupná. Použite mapu alebo súradnice.');
    }, { enableHighAccuracy: false, timeout: 10_000, maximumAge: 0 });
  }

  return <div className="ride-grid route-editor">
    <section className="route-panel" aria-labelledby="route-heading">
      <div className="panel-topline"><h2 id="route-heading">Vaša trasa</h2><span className="small-label">Návrh jazdy</span></div>
      <p id="route-help">Vyberte vyzdvihnutie, cieľ a prípadné zastávky. Vyhľadajte adresu, vyberte bod na mape alebo zadajte súradnice.</p>
      {runtime.placesError && <p className="field-hint" role="status">Google adresné vyhľadávanie nie je dostupné. Použite súradnice alebo dostupnú mapu.</p>}
      <form ref={form} onSubmit={review} noValidate aria-describedby="route-help">
        <div className="route-fields">
          {entries.map(entry => <fieldset className="route-point" key={entry.id} aria-describedby={checked && errors[entry.id]?.point ? `${entry.id}-error` : undefined}>
            <legend><span className={`point-symbol point-symbol-${entry.id === 'pickup' ? 'pickup' : entry.id === 'dropoff' ? 'dropoff' : 'stop'}`} aria-hidden="true">{entry.symbol}</span>{entry.label}</legend>
            {searching === entry.id && runtime.places && runtime.config
              ? <PlaceSearch id={entry.id} label={entry.label} library={runtime.places} config={runtime.config} revision={geoRequest} onPoint={place} onCancel={() => choose(entry.id)} />
              : <button type="button" className="point-select address-select" disabled={!runtime.places} onClick={() => { change({ type: 'clear', id: entry.id }); setActive(entry.id); setSearching(entry.id); }}>Vyhľadať / zmeniť adresu: {entry.label}</button>}
            <button type="button" className="point-select" aria-pressed={active === entry.id} onClick={() => chooseOnMap(entry.id)}>Vybrať na mape: {entry.label}<span aria-hidden="true">{active === entry.id ? '●' : '↗'}</span></button>
            <div className="coordinate-fields">{(['latitude', 'longitude'] as const).map(axis => <div key={axis}>
              <label htmlFor={`${entry.id}-${axis}`}>{axis === 'latitude' ? 'Zemepisná šírka' : 'Zemepisná dĺžka'}</label>
              <input id={`${entry.id}-${axis}`} name={`${entry.id}-${axis}`} type="text" inputMode="decimal" autoComplete="off" spellCheck={false} maxLength={32} value={entry.point[axis]} aria-label={`${entry.label}: ${axis === 'latitude' ? 'zemepisná šírka' : 'zemepisná dĺžka'}`} aria-invalid={checked && !!(errors[entry.id]?.[axis] || errors[entry.id]?.point)} aria-describedby={`${entry.id}-hint${checked && errors[entry.id]?.[axis] ? ` ${entry.id}-${axis}-error` : ''}`} onFocus={() => choose(entry.id)} onChange={event => change({ type: 'coordinate', id: entry.id, axis, value: event.target.value })} />
              {checked && errors[entry.id]?.[axis] && <p className="field-error" id={`${entry.id}-${axis}-error`}>{errors[entry.id]?.[axis]}</p>}
            </div>)}</div>
            <p className="field-hint" id={`${entry.id}-hint`}>Desatinná bodka, najviac 7 miest. Šírka −90 až 90, dĺžka −180 až 180.</p>
            {checked && errors[entry.id]?.point && <p className="field-error" id={`${entry.id}-error`}>{errors[entry.id]?.point}</p>}
            {entry.id.startsWith('stop-') && <div className="stop-actions">
              <button className="route-tool" type="button" aria-label={`Posunúť vyššie: ${entry.label}`} disabled={draft.stops[0].id === entry.id} onClick={() => change({ type: 'move', id: entry.id, direction: -1 })}>↑ Vyššie</button>
              <button className="route-tool" type="button" aria-label={`Posunúť nižšie: ${entry.label}`} disabled={draft.stops.at(-1)!.id === entry.id} onClick={() => change({ type: 'move', id: entry.id, direction: 1 })}>↓ Nižšie</button>
              <button className="route-tool" type="button" aria-label={`Odstrániť: ${entry.label}`} onClick={() => removeStop(entry.id)}>Odstrániť</button>
            </div>}
          </fieldset>)}
        </div>
        <button className="action action-secondary add-stop" type="button" disabled={draft.stops.length >= 8} onClick={addStop}>Pridať zastávku <span>{draft.stops.length}/8</span></button>
        <button className="text-button locate-button" type="button" disabled={geoBusy} onClick={locate}>{geoBusy ? 'Získavame polohu…' : 'Použiť moju polohu'}</button>
        {geoMessage && <p className="auth-feedback" role="status">{geoMessage}</p>}
        <fieldset className="vehicle-categories"><legend>Kategória vozidla</legend><div className="category-options">{Object.entries(vehicleCategories).map(([value, label]) => <label key={value} className="category-option"><input type="radio" name="vehicleCategory" value={value} checked={draft.vehicleCategory === value} onChange={() => change({ type: 'category', value: value as keyof typeof vehicleCategories })} /><span>{label}</span></label>)}</div></fieldset>
        <div className="route-review-actions"><button type="submit" className="action action-secondary">Skontrolovať trasu</button><button className="text-button" type="button" onClick={() => { change({ type: 'reset' }); setActive('pickup'); setChecked(false); }}>Vymazať trasu</button></div>
        {checked && <div className="route-summary" role="status">{quoteRequest ? <><strong>Návrh trasy je pripravený.</strong><p>{draft.stops.length} zastávok · {vehicleCategories[draft.vehicleCategory]}</p><p>Body a kategóriu môžete ďalej meniť. Jazda ešte nie je objednaná.</p></> : <p>Skontrolujte označené body trasy.</p>}</div>}
        <button type="button" className="action price-button" disabled aria-describedby="price-help">Zistiť cenu <span aria-hidden="true">→</span></button>
        <p className="field-note field-hint" id="price-help">Cenové ponuky pripravujeme v ďalšom kroku. Online objednávanie zatiaľ nie je spustené.</p>
      </form>
    </section>
    <RouteMap draft={draft} active={active} onActive={choose} onPoint={place} runtime={runtime} retry={retry} />
  </div>;
}
