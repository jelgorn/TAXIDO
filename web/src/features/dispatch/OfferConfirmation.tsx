import { useEffect, useRef, useState } from 'react';
import { useAuth } from '../auth/AuthProvider';
import { ApiError } from '../../shared/api/http';
import { createOffer, errorText, reasonText, type OfferIntent, type OfferReceipt } from './api';
import { clearPending, loadPending, savePending, type PendingOffer } from './pending';
import { time } from './QueuePanel';

export function OfferConfirmation({ intent, onCancel, onDenied, onChanged, onLocked }: { intent: OfferIntent | null; onCancel: () => void; onDenied: (message: string) => void; onChanged: () => void; onLocked: (locked: boolean) => void }) {
  const { identity, session } = useAuth(), accountId = identity!.accountId;
  const [initial] = useState(() => { try { return { pending: loadPending('offer', accountId), error: '' }; } catch (e) { return { pending: null, error: errorText(e) }; } });
  const [pending, setPending] = useState(initial.pending), [error, setError] = useState(initial.error), [receipt, setReceipt] = useState<OfferReceipt | null>(null), [busy, setBusy] = useState(false);
  const flight = useRef(false), controller = useRef<AbortController | null>(null);
  useEffect(() => { const c = new AbortController(); controller.current = c; return () => c.abort(); }, []);
  useEffect(() => { onLocked(!!pending || !!initial.error); }, [pending, initial.error, onLocked]);
  async function send(pair: OfferIntent) {
    if (flight.current || initial.error) return;
    const recovery = pending !== null;
    const operation: PendingOffer = pending ?? { type: 'offer', accountId, bookingId: pair.bookingId, driverId: pair.driverId, createdAt: new Date().toISOString() };
    try { savePending(operation); } catch (e) { setError(errorText(e)); onLocked(true); return; }
    flight.current = true; setBusy(true); setPending(operation); setReceipt(null); setError(''); onLocked(true); onCancel();
    const c = controller.current!;
    try {
      const result = await createOffer(session, operation, c.signal);
      if (c.signal.aborted) return;
      setReceipt(result);
      clearPending(operation); setPending(null); onLocked(false); onChanged();
    } catch (e) {
      if (c.signal.aborted) return;
      setError(errorText(e));
      if (e instanceof ApiError && [401, 403].includes(e.status)) { onDenied(errorText(e)); return; }
      if (e instanceof ApiError && e.status >= 400 && e.status < 500 && !recovery) {
        try { clearPending(operation); setPending(null); onLocked(false); } catch (storageError) { setError(errorText(storageError)); }
      }
      onChanged();
    } finally { flight.current = false; if (!c.signal.aborted) setBusy(false); }
  }
  return <section className="dispatch-panel dispatch-offer" aria-labelledby="offer-heading">
    <h2 id="offer-heading">Ponuka vodičovi</h2><p>OFFERED nie je ASSIGNED. Ponuka sama nerezervuje kapacitu ani nepotvrdzuje prijatie jazdy.</p>
    {error && <p role="alert">{error}</p>}
    {pending && <div className="dispatch-confirm" role="region" aria-label="Nepotvrdená ponuka">
      <p role="status">{busy ? 'Odosielame ponuku…' : 'Výsledok odoslania ponuky sa nepodarilo potvrdiť.'}</p>
      <p>Booking ID <code>{pending.bookingId}</code></p><p>Driver ID <code>{pending.driverId}</code></p>
      <p>Pôvodná dvojica zostáva uzamknutá do overenia. Obnova čítania nepotvrdzuje výsledok POST.</p>
      <button className="action" disabled={busy || !!initial.error} onClick={() => { void send(pending); }}>Overiť opakovaním</button>
    </div>}
    {!pending && !initial.error && intent && <div className="dispatch-confirm" role="region" aria-label="Potvrdenie ponuky">
      <h3>Potvrďte odoslanie ponuky</h3><p>Booking ID <code>{intent.bookingId}</code></p><p>Driver ID <code>{intent.driverId}</code></p>
      <div className="dispatch-actions"><button className="action" disabled={busy} onClick={() => { void send({ ...intent }); }}>Odoslať ponuku</button><button className="action action-secondary" disabled={busy} onClick={onCancel}>Zrušiť výber vodiča</button></div>
    </div>}
    {!pending && !intent && !receipt && !error && <p>Vyberte objednávku a vodiča. Odoslanie vyžaduje samostatné potvrdenie.</p>}
    {receipt && <div role="status" className="dispatch-receipt"><h3>{receipt.created ? 'Nová ponuka vytvorená (201)' : 'Existujúca ponuka overená (200 replay)'}</h3>
      <dl>{Object.entries({ 'Offer ID': receipt.offerId, 'Booking ID': receipt.bookingId, 'Driver ID': receipt.driverId, 'Vehicle ID': receipt.vehicleId, Status: receipt.status, 'Effective status': receipt.effectiveStatus, Actionable: String(receipt.actionable), 'Vytvorená': time(receipt.createdAt), 'Expirácia': time(receipt.expiresAt), 'Dôvod': reasonText(receipt.unavailabilityReason) }).map(([key, value]) => <div key={key}><dt>{key}</dt><dd>{value}</dd></div>)}</dl>
      {!receipt.created && <p>Replay neznamená nové upozornenie vodičovi.</p>}
      <button className="action action-secondary" disabled={busy || !!pending} onClick={() => { void send({ bookingId: receipt.bookingId, driverId: receipt.driverId }); }}>Overiť túto ponuku opakovaním</button>
    </div>}
  </section>;
}
