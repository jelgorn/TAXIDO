import { useCallback, useEffect, useRef, useState } from 'react';
import { ApiError } from '../../shared/api/http';
import { useAuth } from '../auth/AuthProvider';
import { decideOffer, driverMessage, invalid, readActive, readDriver, readOffer, setPresence, type AcceptanceView, type ActiveBooking, type DriverView, type OfferView } from './api';
import { clearPending, loadPending, savePending, type DriverIntent } from './pending';
import { fulfillRide, readRide, type Completion, type Ride } from './fulfillment';

export type CommandResult = { message: string; acceptance?: AcceptanceView; active?: ActiveBooking; offer?: OfferView; profile?: DriverView; completion?: Completion };
export function useDriverCommands(onDenied: (message: string) => void, onChanged: () => void) {
  const { session, identity } = useAuth(), accountId = identity!.accountId;
  const [initial] = useState(() => { try { return { pending: loadPending(accountId), error: '' }; } catch (e) { return { pending: null, error: driverMessage(e) }; } });
  const [pending, setPending] = useState(initial.pending), [busy, setBusy] = useState(false), [error, setError] = useState(initial.error), [result, setResult] = useState<CommandResult | null>(null);
  const intentRef = useRef(initial.pending), flight = useRef(false), lifetime = useRef<AbortController | null>(null);
  const finish = useCallback((value: CommandResult) => {
    clearPending(accountId); intentRef.current = null; setPending(null); setResult(value); setError(''); onChanged();
  }, [accountId, onChanged]);
  const reconcile = useCallback(async (intent: DriverIntent, signal: AbortSignal) => {
    try {
      if (intent.kind === 'presence') {
        const profile = await readDriver(session, accountId, signal);
        if (signal.aborted) return;
        if (profile?.driverId === intent.driverId && profile.online === intent.online) { finish({ message: `Dostupnosť overená čítaním: ${profile.online ? 'ONLINE' : 'OFFLINE'}.`, profile }); return; }
      } else if (intent.kind === 'lifecycle') {
        const active = await readRide(session, signal);
        if (signal.aborted) return;
        if (intent.operation !== 'COMPLETE' && active?.bookingId === intent.bookingId && active.driverId === intent.driverId && active.vehicleId === intent.vehicleId
          && (intent.operation === 'ARRIVE' ? ['ARRIVED', 'IN_PROGRESS'].includes(active.status) : active.status === 'IN_PROGRESS')) {
          finish({ message: `Server potvrdil aktuálny stav ${active.status}. Nejde o receipt stratenej HTTP odpovede.`, active }); return;
        }
        // Neither an empty active read nor a different ride proves completion of this intent.
      } else {
        const [offer, active] = await Promise.all([readOffer(session, intent.offerId, signal), readActive(session, signal)]);
        if (signal.aborted) return;
        if (offer.bookingId !== intent.bookingId || offer.vehicleId !== intent.vehicleId) throw invalid();
        if (intent.kind === 'accept' && offer.status === 'ACCEPTED' && active?.bookingId === intent.bookingId && active.driverId === intent.driverId && active.vehicleId === intent.vehicleId) {
          finish({ message: `Prijatie overené cez ponuku a aktívnu jazdu: ${active.status}.`, active, offer }); return;
        }
        if (intent.kind === 'decline' && offer.status === 'DECLINED') { finish({ message: 'Odmietnutie overené čítaním: DECLINED.', offer }); return; }
        if (['EXPIRED', 'REVOKED', intent.kind === 'accept' ? 'DECLINED' : 'ACCEPTED'].includes(offer.status)) {
          finish({ message: `Server potvrdil stav pôvodnej ponuky ${offer.status}. Pôvodný príkaz ${intent.kind} sa tým nepotvrdil.`, offer }); return;
        }
      }
      setError('Výsledok pôvodného príkazu zostáva nepotvrdený. Čítanie 404 ani iná aktívna jazda nie sú dôkazom jeho výsledku.'); onChanged();
    } catch (e) {
      if (signal.aborted) return;
      setError(driverMessage(e)); if (e instanceof ApiError && [401, 403].includes(e.status)) onDenied(driverMessage(e));
    }
  }, [session, accountId, finish, onChanged, onDenied]);
  useEffect(() => {
    const c = new AbortController(); lifetime.current = c;
    if (initial.pending) {
      flight.current = true; setBusy(true);
      void reconcile(initial.pending, c.signal).finally(() => { flight.current = false; if (!c.signal.aborted) setBusy(false); });
    }
    return () => { c.abort(); };
  }, [initial, reconcile]);
  async function execute(intent: DriverIntent, retry = false) {
    if (flight.current || initial.error || intent.accountId !== accountId || document.hidden || !lifetime.current || (intentRef.current && !retry)) return;
    if (retry && intent !== intentRef.current) return;
    if (!retry) intent = Object.freeze({ ...intent });
    try { savePending(intent); } catch (e) { setError(driverMessage(e)); return; }
    const signal = lifetime.current.signal;
    flight.current = true; intentRef.current = intent; setPending(intent); setBusy(true); setResult(null); setError('');
    try {
      if (intent.kind === 'presence') {
        const profile = await setPresence(session, accountId, intent.driverId, intent.online, signal);
        if (!signal.aborted) finish({ message: `Dostupnosť potvrdená: ${profile.online ? 'ONLINE' : 'OFFLINE'}.`, profile });
      } else if (intent.kind === 'lifecycle') {
        const response = await fulfillRide(session, intent, signal);
        if (signal.aborted) return;
        finish(intent.operation === 'COMPLETE' ? { message: 'Dokončenie potvrdené serverom: COMPLETED.', completion: response as Completion }
          : { message: `Server potvrdil ${intent.operation === 'ARRIVE' ? 'príchod: ARRIVED' : 'začiatok jazdy: IN_PROGRESS'}.`, active: response as Ride });
      } else {
        const response = await decideOffer(session, intent, signal);
        if (signal.aborted) return;
        finish(intent.kind === 'accept' ? { message: 'Prijatie potvrdené serverom: ASSIGNED v čase potvrdenia.', acceptance: response as AcceptanceView } : { message: 'Odmietnutie potvrdené serverom: DECLINED.', offer: response as OfferView });
      }
    } catch (e) {
      if (signal.aborted) return;
      setError(driverMessage(e));
      if (e instanceof ApiError && [401, 403].includes(e.status)) { onDenied(driverMessage(e)); return; }
      await reconcile(intent, signal);
      if (signal.aborted) return;
      // A first definitive rejection is not a lost response. A previously unknown intent stays bound until reconciliation.
      if (!retry && e instanceof ApiError && e.status >= 400 && e.status < 500 && intentRef.current) {
        try { clearPending(accountId); intentRef.current = null; setPending(null); setError(driverMessage(e)); } catch (failure) { setError(driverMessage(failure)); }
      }
      onChanged();
    } finally { flight.current = false; if (!signal.aborted) setBusy(false); }
  }
  async function verify() {
    const intent = intentRef.current, c = lifetime.current;
    if (!intent || !c || flight.current) return;
    flight.current = true; setBusy(true);
    try { await reconcile(intent, c.signal); } finally { flight.current = false; if (!c.signal.aborted) setBusy(false); }
  }
  return { pending, busy, error, result, blocked: !!initial.error, execute, verify, retry: () => { if (intentRef.current) void execute(intentRef.current, true); } };
}
