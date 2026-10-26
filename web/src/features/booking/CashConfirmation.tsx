import { useState, type RefObject } from 'react';
import { routeEntries, vehicleCategories, type RouteDraft } from '../route/draft';
import { money, travelMinutes, validityTime, type QuoteView } from '../quote/api';
import { useBookingRecovery } from './BookingProvider';
const focusHeading = (node: HTMLHeadingElement | null) => node?.focus();

export function CashConfirmation({ quote, draft, revision }: { quote: QuoteView; draft: RouteDraft; revision: RefObject<number> }) {
  const [review, setReview] = useState(false), [confirmed, setConfirmed] = useState(false), [error, setError] = useState('');
  const { recovery } = useBookingRecovery();
  const version = revision.current;
  if (!review) return <button type="button" className="action" onClick={() => setReview(true)}>Pokračovať na potvrdenie jazdy</button>;
  return <section className="booking-confirmation" aria-labelledby="confirm-heading">
    <h3 id="confirm-heading" tabIndex={-1} ref={focusHeading}>Potvrdenie jazdy</h3>
    <p><strong>{money(quote.grossTotal, quote.currency)} s DPH · {vehicleCategories[quote.vehicleCategory]}</strong></p>
    <ol className="booking-stops">{routeEntries(draft).map(entry => <li key={entry.id}><strong>{entry.label}</strong><span>{entry.point.latitude}, {entry.point.longitude}</span></li>)}</ol>
    <p>Odhad cestovania: {travelMinutes(quote.durationSeconds)}. Ponuka platí do <time dateTime={quote.expiresAt}>{validityTime(quote.expiresAt)}</time>.</p>
    <p>Platba: <strong>Hotovosť (CASH)</strong>. Dostupnosť vodiča ani čas príjazdu týmto nepotvrdzujeme.</p>
    <label className="booking-consent"><input type="checkbox" checked={confirmed} onChange={event => setConfirmed(event.target.checked)} />Potvrdzujem objednávku a platbu v hotovosti.</label>
    {error && <p role="alert">{error}</p>}
    <button className="action" type="button" disabled={!confirmed} onClick={() => {
      if (!confirmed || revision.current !== version) return;
      if (Date.parse(quote.expiresAt) <= Date.now()) { setError('Cenová ponuka už neplatí. Vyžiadajte novú cenu.'); return; }
      recovery.start(quote.quoteId);
    }}>Potvrdiť objednávku s platbou v hotovosti</button>
    <button className="text-button" type="button" onClick={() => { setReview(false); setConfirmed(false); }}>Späť k ponuke</button>
  </section>;
}
