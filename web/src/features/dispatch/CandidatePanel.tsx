import { useCallback, useState } from 'react';
import { useAuth } from '../auth/AuthProvider';
import { readCandidates, reasonText, type Candidate, type OfferIntent } from './api';
import { useDispatchPage } from './useDispatchPage';

const id = (item: Candidate) => item.driverId;
export function CandidatePanel({ bookingId, locked, onDenied, onChoose }: { bookingId: string; locked: boolean; onDenied: (message: string) => void; onChoose: (intent: OfferIntent | null) => void }) {
  const { session } = useAuth(), [selected, setSelected] = useState<Candidate | null>(null);
  const read = useCallback((signal: AbortSignal, cursor?: string) => readCandidates(session, bookingId, signal, cursor), [session, bookingId]);
  const state = useDispatchPage(read, id, onDenied);
  const usable = !locked && !state.busy && !state.error && state.page?.ready;
  return <section className="dispatch-panel" aria-labelledby="candidate-heading">
    <div className="dispatch-toolbar"><h2 id="candidate-heading">Kandidáti</h2><button className="action action-secondary" disabled={state.busy} onClick={() => { setSelected(null); onChoose(null); state.refresh(); }}>Obnoviť kandidátov</button></div>
    <p>Objednávka <code>{bookingId}</code></p><p>Výsledky môžu zastarať. Vodič spĺňal podmienky pri poslednom overení; nejde o živý online stav.</p>
    {state.busy && <p role="status">Načítavame kandidátov…</p>}
    {state.error && <p role="alert">{state.error} Výber nie je aktuálny.</p>}
    {state.page && !state.page.ready && <p role="status">{reasonText(state.page.unavailableReason)}</p>}
    {state.page?.ready && state.page.items.length === 0 && <p role="status">Pri čítaní nebol dostupný vhodný kandidát.</p>}
    <ul className="dispatch-list">{state.page?.items.map(item => <li key={item.driverId} className={selected?.driverId === item.driverId ? 'is-selected' : ''}>
      <dl><div><dt>Driver ID</dt><dd><code>{item.driverId}</code></dd></div><div><dt>Vehicle ID</dt><dd><code>{item.vehicleId}</code></dd></div><div><dt>Kategória</dt><dd>{item.vehicleCategory}</dd></div>{item.fleetId && <div><dt>Fleet ID</dt><dd><code>{item.fleetId}</code></dd></div>}</dl>
      <p>{item.eligibleSnapshot ? 'Spĺňal podmienky pri overení' : 'Nespĺňal podmienky pri overení'}</p>
      <button className="action action-secondary" disabled={!usable || !item.eligibleSnapshot} aria-pressed={selected?.driverId === item.driverId} aria-label={`Vybrať vodiča ${item.driverId}`} onClick={() => { setSelected(item); onChoose({ bookingId, driverId: item.driverId }); }}>Vybrať vodiča</button>
    </li>)}</ul>
    {state.page?.nextCursor && <button className="action action-secondary" disabled={state.busy} onClick={() => { setSelected(null); onChoose(null); state.more(); }}>Ďalší kandidáti</button>}
  </section>;
}
