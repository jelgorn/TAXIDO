import { useCallback, useEffect, useRef, useState } from 'react';
import { useAuth } from '../auth/AuthProvider';
import { ApiError } from '../../shared/api/http';
import { uuid } from '../booking/api';
import { errorText, readRecovery, type RecoveryView } from './api';
import { AbortConfirmation } from './AbortConfirmation';
import { time } from './QueuePanel';

export function RecoveryPanel({ onDenied, onChanged }: { onDenied: (message: string) => void; onChanged: () => void }) {
  const { session } = useAuth();
  const [input, setInput] = useState(''), [detail, setDetail] = useState<RecoveryView | null>(null), [error, setError] = useState(''), [busy, setBusy] = useState(false), [abortBusy, setAbortBusy] = useState(false);
  const request = useRef<AbortController | null>(null);
  useEffect(() => () => request.current?.abort(), []);
  const changed = useCallback(() => { request.current?.abort(); setDetail(null); setBusy(false); onChanged(); }, [onChanged]);
  async function load() {
    request.current?.abort(); const c = new AbortController(); request.current = c;
    setDetail(null); setError('');
    const id = input.trim().toLowerCase();
    if (!uuid(id)) { setError('Zadajte celé platné UUID objednávky.'); return; }
    setBusy(true);
    try { const result = await readRecovery(session, id, c.signal); if (!c.signal.aborted) setDetail(result); }
    catch (e) { if (!c.signal.aborted) { setError(errorText(e)); if (e instanceof ApiError && [401, 403].includes(e.status)) onDenied(errorText(e)); } }
    finally { if (!c.signal.aborted) setBusy(false); }
  }
  return <section className="dispatch-panel dispatch-recovery" aria-labelledby="recovery-heading"><h2 id="recovery-heading">Recovery aktívnej jazdy</h2>
    <p>Načítajte známu objednávku v stave ASSIGNED, ARRIVED alebo IN_PROGRESS s rezervovanou kapacitou. Nejde o históriu všetkých jázd.</p>
    <form onSubmit={event => { event.preventDefault(); void load(); }}><label htmlFor="recovery-id">Booking ID (UUID)</label><div className="dispatch-actions"><input id="recovery-id" value={input} disabled={abortBusy} onChange={event => { request.current?.abort(); setInput(event.target.value); setDetail(null); setBusy(false); }} autoComplete="off" spellCheck={false} /><button className="action action-secondary" disabled={busy || abortBusy}>Načítať recovery detail</button></div></form>
    {busy && <p role="status">Načítavame recovery…</p>}{error && <p role="alert">{error}</p>}
    {detail && <div className="dispatch-receipt"><p>Overený aktívny snapshot; pri zmene stavu obnovte čítanie.</p><dl>{Object.entries({ 'Booking ID': detail.bookingId, Status: detail.status, 'Driver ID': detail.driverId, 'Vehicle ID': detail.vehicleId, 'Vytvorená': time(detail.createdAt), 'Príchod': time(detail.arrivedAt), 'Začiatok': time(detail.startedAt), 'Kapacita rezervovaná': String(detail.capacityReserved) }).map(([key, value]) => <div key={key}><dt>{key}</dt><dd>{value}</dd></div>)}</dl></div>}
    <AbortConfirmation detail={detail} onDenied={onDenied} onChanged={changed} onBusy={setAbortBusy} />
  </section>;
}
