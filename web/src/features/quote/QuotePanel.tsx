import { useEffect, useRef, useState, type RefObject } from 'react';
import { Link } from 'react-router';
import { useAuth } from '../auth/AuthProvider';
import { getProfile } from '../profile/api';
import { toQuoteRequest, vehicleCategories, type RouteDraft } from '../route/draft';
import { kilometres, money, quoteMessage, requestQuote, travelMinutes, validityTime, type QuoteView } from './api';
import './quote.css';
import { CashConfirmation } from '../booking/CashConfirmation';

export function QuotePanel({ draft, revision, onQuote }: { draft: RouteDraft; revision: RefObject<number>; onQuote: (id: string | null) => void }) {
  const { session, status, identity } = useAuth();
  const [quote, setQuote] = useState<QuoteView | null>(null);
  const [busy, setBusy] = useState(false);
  const [expired, setExpired] = useState(false);
  const [error, setError] = useState('');
  const [profile, setProfile] = useState<'loading' | 'ready' | 'missing' | 'unavailable'>('loading');
  const request = useRef(0), pending = useRef<AbortController | null>(null), inFlight = useRef(false);
  const callback = useRef(onQuote);
  const body = toQuoteRequest(draft), customer = status === 'authenticated' && identity?.roles.includes('CUSTOMER');
  useEffect(() => { callback.current = onQuote; }, [onQuote]);
  // RouteEditor keys this component by draft revision; unmount also covers identity changes.
  useEffect(() => () => { request.current++; pending.current?.abort(); }, []);
  useEffect(() => {
    if (!quote) return;
    const timer = setTimeout(() => { setExpired(true); callback.current(null); }, Math.max(0, Date.parse(quote.expiresAt) - Date.now()));
    return () => clearTimeout(timer);
  }, [quote]);

  async function obtain(existingId?: string) {
    if (!body || !customer || !identity || inFlight.current) return;
    inFlight.current = true; pending.current?.abort();
    const controller = new AbortController(); pending.current = controller;
    const generation = ++request.current, accountId = identity.accountId, sessionGeneration = session.getSnapshot().generation, draftVersion = revision.current;
    const current = () => request.current === generation && revision.current === draftVersion && !controller.signal.aborted
      && session.getSnapshot().status === 'authenticated' && session.getSnapshot().generation === sessionGeneration && session.getSnapshot().identity?.accountId === accountId;
    setBusy(true); setError(''); setQuote(null); setExpired(false); onQuote(null); setProfile('loading');
    try {
      const result = await requestQuote(session, body, accountId, controller.signal, existingId);
      if (!current()) return;
      setQuote(result); const elapsed = Date.parse(result.expiresAt) <= Date.now(); setExpired(elapsed); onQuote(elapsed ? null : result.quoteId);
      // Profile is a separate future Booking prerequisite, not a Pricing API prerequisite.
      void getProfile(session, accountId, controller.signal).then(value => { if (current()) setProfile(value ? 'ready' : 'missing'); })
        .catch(() => { if (current()) setProfile('unavailable'); });
    } catch (failure) { if (current()) setError(quoteMessage(failure)); }
    finally { if (current()) { setBusy(false); inFlight.current = false; } }
  }
  return <section className="quote-panel" aria-labelledby="quote-heading">
    <h2 id="quote-heading">Cenová ponuka</h2>
    <button type="button" className="action price-button" disabled={!body || !customer || busy} aria-describedby="price-help" onClick={() => { void obtain(); }}>{busy ? 'Získavame cenu…' : 'Zistiť cenu'}<span aria-hidden="true">→</span></button>
    <p className="field-note field-hint" id="price-help">{!body ? 'Najprv vyplňte platnú trasu.' : !customer ? 'Cenu môže získať prihlásený zákazník.' : 'Cenu a cestné metriky overí server podľa platnej tarify.'}</p>
    {status === 'anonymous' && <Link className="text-link" to="/prihlasenie" state={{ from: '/jazda' }}>Prihlásiť sa pre cenu →</Link>}
    {status === 'authenticated' && !customer && <p className="field-hint">Tento účet nemá oprávnenie CUSTOMER.</p>}
    {error && <p className="auth-feedback" role="alert">{error}</p>}
    {quote && <div className="quote-result" role="status">
      {expired ? <p><strong>Cenová ponuka už neplatí.</strong> Vyžiadajte novú cenu tlačidlom Zistiť cenu.</p> : <>
        <p className="quote-total">{money(quote.grossTotal, quote.currency)} <span>s DPH</span></p>
        <dl className="quote-details">
          <div><dt>Kategória</dt><dd>{vehicleCategories[quote.vehicleCategory]}</dd></div>
          <div><dt>Cestná vzdialenosť</dt><dd>{kilometres(quote.distanceMeters)}</dd></div>
          <div><dt>Odhad cestovania</dt><dd>{travelMinutes(quote.durationSeconds)}</dd></div>
          <div><dt>Bez DPH</dt><dd>{money(quote.netTotal, quote.currency)}</dd></div>
          <div><dt>DPH ({new Intl.NumberFormat('sk-SK').format(quote.vatPercent)} %)</dt><dd>{money(quote.vatTotal, quote.currency)}</dd></div>
          <div><dt>Platí do</dt><dd><time dateTime={quote.expiresAt}>{validityTime(quote.expiresAt)}</time></dd></div>
        </dl>
        <button type="button" className="text-button" disabled={busy} onClick={() => { void obtain(quote.quoteId); }}>Overiť ponuku</button>
      </>}
      <p className="field-hint">Trvanie je odhad cestovania, nie čas príjazdu vodiča. Ponuka nepotvrdzuje dostupnosť auta.</p>
      {profile === 'missing' && <p className="field-hint">Cenová ponuka nevyžaduje zákaznícky profil. Pred objednávkou <Link className="text-link" to="/profil">doplňte zákaznícky profil</Link>.</p>}
      {profile === 'unavailable' && <p className="field-hint">Stav profilu sa nepodarilo overiť. Pred objednávkou <Link className="text-link" to="/profil">skontrolujte profil</Link>.</p>}
    </div>}
    {quote && !expired && profile === 'ready' && customer && <CashConfirmation quote={quote} draft={draft} revision={revision} />}
    <p className="field-hint">Zmena trasy alebo kategórie zruší cenovú ponuku.</p>
  </section>;
}
