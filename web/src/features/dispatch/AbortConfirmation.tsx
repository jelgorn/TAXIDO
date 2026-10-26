import { useEffect, useRef, useState } from 'react';
import { useAuth } from '../auth/AuthProvider';
import { ApiError } from '../../shared/api/http';
import { abortBooking, errorText, reasons, type AbortReason, type AbortView, type RecoveryView } from './api';
import { clearPending, loadPending, savePending, type PendingAbort } from './pending';
import { time } from './QueuePanel';

export function AbortConfirmation({ detail, onDenied, onChanged, onBusy }: { detail: RecoveryView | null; onDenied: (message: string) => void; onChanged: () => void; onBusy: (busy: boolean) => void }) {
  const { identity, session } = useAuth(), accountId = identity!.accountId;
  const [initial] = useState(() => { try { return { pending: loadPending('abort', accountId), error: '' }; } catch (e) { return { pending: null, error: errorText(e) }; } });
  const [pending, setPending] = useState(initial.pending), [reason, setReason] = useState<AbortReason | ''>(''), [confirmation, setConfirmation] = useState<RecoveryView | null>(null);
  const [error, setError] = useState(initial.error), [result, setResult] = useState<AbortView | null>(null), [busy, setBusy] = useState(false);
  const flight = useRef(false), controller = useRef<AbortController | null>(null);
  useEffect(() => { const c = new AbortController(); controller.current = c; return () => c.abort(); }, []);
  async function send(operation: PendingAbort) {
    if (flight.current || initial.error || operation.blockedCode) return;
    try { savePending(operation); } catch (e) { setError(errorText(e)); return; }
    flight.current = true; setBusy(true); onBusy(true); setPending(operation); setConfirmation(null); setError(''); setResult(null);
    const c = controller.current!;
    try {
      const receipt = await abortBooking(session, operation, c.signal);
      if (c.signal.aborted) return;
      setResult(receipt); clearPending(operation); setPending(null); onChanged();
    } catch (e) {
      if (c.signal.aborted) return;
      setError(errorText(e)); onChanged();
      if (e instanceof ApiError && ['IDEMPOTENCY_CONFLICT', 'RECOVERY_STATE_INCONSISTENT'].includes(e.code)) {
        const blocked = { ...operation, blockedCode: e.code as PendingAbort['blockedCode'] };
        setPending(blocked);
        try { savePending(blocked); } catch (storageError) { setError(`${errorText(e)} ${errorText(storageError)}`); }
      }
      if (e instanceof ApiError && [401, 403].includes(e.status)) onDenied(errorText(e));
    } finally { flight.current = false; if (!c.signal.aborted) { setBusy(false); onBusy(false); } }
  }
  const confirmed = confirmation && detail && confirmation === detail;
  return <div className="dispatch-abort" aria-labelledby="abort-heading">
    <h3 id="abort-heading">ADMIN abort — ukončenie jazdy</h3><p>Prevádzkový zásah je oddelený od ponúk vodičom. Server znova overí aktuálny stav.</p>
    {error && <p role="alert">{error}</p>}
    {pending && <div className="dispatch-confirm" role="region" aria-label="Nepotvrdený abort">
      <p role="status">{busy ? 'Odosielame abort…' : 'Výsledok abortu sa nepodarilo potvrdiť.'}</p>
      <p>Booking ID <code>{pending.bookingId}</code></p><p>Dôvod: {reasons[pending.reasonCode]} ({pending.reasonCode})</p>
      <p>GET 404 nie je dôkaz úspechu. Overenie používa pôvodný payload a stabilný Idempotency-Key.</p>
      {pending.blockedCode ? <p role="alert">{pending.blockedCode}: retry aj nový zámer sú zablokované do manuálneho preverenia.</p> : <button className="action action-secondary" disabled={busy || !!initial.error} onClick={() => { void send(pending); }}>Overiť abort opakovaním</button>}
    </div>}
    {!pending && !initial.error && detail && <>
      <label htmlFor="abort-reason">Dôvod ukončenia</label><select id="abort-reason" value={reason} disabled={busy} onChange={event => { setReason(event.target.value as AbortReason | ''); setConfirmation(null); }}>
        <option value="">Vyberte dôvod</option>{Object.entries(reasons).map(([code, label]) => <option key={code} value={code}>{label} ({code})</option>)}
      </select>
      {!confirmed && <button className="action action-secondary" disabled={!reason || busy} onClick={() => setConfirmation(detail)}>Pripraviť ukončenie jazdy</button>}
      {confirmed && reason && <div className="dispatch-confirm" role="region" aria-label="Potvrdenie abortu"><h4>Potvrďte ukončenie jazdy</h4>
        <p>Booking ID <code>{detail.bookingId}</code></p><p>Overený stav: {detail.status}</p><p>Dôvod: {reasons[reason]} ({reason})</p>
        <p>Zásah ukončí jazdu a uvoľní rezervovanú kapacitu, pokiaľ ho backend úspešne vykoná.</p>
        <div className="dispatch-actions"><button className="action dispatch-danger" disabled={busy} onClick={() => { void send({ type: 'abort', accountId, bookingId: detail.bookingId, reasonCode: reason, key: crypto.randomUUID(), createdAt: new Date().toISOString(), blockedCode: '' }); }}>Potvrdiť abort</button><button className="action action-secondary" disabled={busy} onClick={() => setConfirmation(null)}>Späť bez zásahu</button></div>
      </div>}
    </>}
    {result && <div role="status" className="dispatch-receipt"><h4>Abort potvrdený: {result.status}</h4><dl>{Object.entries({ 'Booking ID': result.bookingId, 'Predchádzajúci stav': result.previousStatus, 'Čas ukončenia': time(result.abortedAt), 'Kapacita uvoľnená': String(result.capacityReleased), 'Decision ID': result.decisionId }).map(([key, value]) => <div key={key}><dt>{key}</dt><dd>{value}</dd></div>)}</dl></div>}
  </div>;
}
