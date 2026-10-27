import { useCallback, useEffect, useRef, useState } from 'react';
import { useAuth } from '../auth/AuthProvider';
import { readCandidates, reasonText, manualTakeover, errorText, type Candidate, type OfferIntent } from './api';
import { useDispatchPage } from './useDispatchPage';
import { ApiError } from '../../shared/api/http';

const id = (item: Candidate) => item.driverId;
type Props = { bookingId: string; locked: boolean; onDenied: (message: string) => void; onChoose: (intent: OfferIntent | null) => void };
export function CandidatePanel(props: Props) {
  const { generation } = useAuth();
  return <ScopedCandidatePanel key={`${props.bookingId}:${generation}`} {...props} />;
}
function ScopedCandidatePanel({ bookingId, locked, onDenied, onChoose }: Props) {
  const { session, generation } = useAuth(), [selected, setSelected] = useState<Candidate | null>(null);
  const read = useCallback((signal: AbortSignal, cursor?: string) => readCandidates(session, bookingId, signal, cursor), [session, bookingId]);
  const state = useDispatchPage(read, id, onDenied);
  const [takeover, setTakeover] = useState(''), [takingOver, setTakingOver] = useState(false);
  const takeoverRequest = useRef<AbortController | null>(null);
  useEffect(() => () => { takeoverRequest.current?.abort(); }, [bookingId, generation]);
  const usable = !locked && !state.busy && !state.error && state.page?.ready;
  return <section className="dispatch-panel" aria-labelledby="candidate-heading">
    <div className="dispatch-toolbar"><h2 id="candidate-heading">Kandidáti</h2><button className="action action-secondary" disabled={state.busy} onClick={() => { setSelected(null); onChoose(null); state.refresh(); }}>Obnoviť kandidátov</button></div>
    <p>Objednávka <code>{bookingId}</code></p><p>Výsledky môžu zastarať. Vodič spĺňal podmienky pri poslednom overení; nejde o živý online stav.</p>
    <p>Manuálne prevzatie trvalo pozastaví automatické oslovovanie tejto objednávky. Aktívna ponuka sa musí najprv vyriešiť.</p>
    <button className="action action-secondary" disabled={locked || takingOver} onClick={() => {
      if (takeoverRequest.current) return;
      const controller = new AbortController(); takeoverRequest.current = controller; setTakingOver(true);
      void manualTakeover(session, bookingId, controller.signal).then(() => { if (!controller.signal.aborted) setTakeover('Objednávka je v manuálnom režime.'); })
        .catch((error: unknown) => { if (!controller.signal.aborted) { setTakeover(errorText(error)); if (error instanceof ApiError && [401, 403].includes(error.status)) onDenied(errorText(error)); } }).finally(() => { if (!controller.signal.aborted) { takeoverRequest.current = null; setTakingOver(false); } });
    }}>Prevziať manuálne</button>
    {takeover && <p role="status">{takeover}</p>}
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
