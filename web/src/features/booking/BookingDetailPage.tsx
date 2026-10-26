import { useEffect, useRef, useState } from 'react';
import { Link, useParams } from 'react-router';
import { useAuth } from '../auth/AuthProvider';
import { ApiError } from '../../shared/api/http';
import { money, validityTime } from '../quote/api';
import { vehicleCategories } from '../route/draft';
import { bookingMessage, cancelBooking, readBooking, statusText, terminal, uuid, type BookingView } from './api';
import { useBookingRecovery } from './BookingProvider';
const focusHeading = (node: HTMLHeadingElement | null) => node?.focus();

export function BookingDetailPage() {
  const { bookingId } = useParams();
  return <div className="container ride-page">
    <div className="page-intro"><p className="eyebrow">Vaša objednávka</p><h1 id="page-heading" tabIndex={-1}>Detail jazdy</h1></div>
    {uuid(bookingId) ? <BookingDetail key={bookingId} id={bookingId} /> : <p role="alert">Odkaz neobsahuje platné ID objednávky.</p>}
    <Link className="text-link return-link" to="/moje-jazdy">← Moje jazdy</Link>{' '}
    <Link className="text-link return-link" to="/jazda">← Späť na objednanie jazdy</Link>
  </div>;
}

function BookingDetail({ id }: { id: string }) {
  const { session, identity, generation } = useAuth(), { recovery } = useBookingRecovery();
  const [view, setView] = useState<BookingView | null>(null), [error, setError] = useState(''), [notice, setNotice] = useState('');
  const [fresh, setFresh] = useState(false), [busy, setBusy] = useState(false), [confirm, setConfirm] = useState(false);
  const refresh = useRef<() => void>(() => {}), cancel = useRef<() => void>(() => {});
  const accountId = identity?.accountId;
  useEffect(() => {
    let alive = true, reading: Promise<void> | null = null, mutating = false, currentView: BookingView | null = null;
    let timer: ReturnType<typeof setTimeout> | undefined, readController: AbortController | undefined, failures = 0, blocked = false;
    const lifetime = new AbortController();
    const current = () => alive && session.getSnapshot().status === 'authenticated' && session.getSnapshot().generation === generation && session.getSnapshot().identity?.accountId === accountId;
    const clear = () => { clearTimeout(timer); timer = undefined; };
    function schedule() {
      clear();
      if (current() && !document.hidden && !mutating && !blocked && (!currentView || (!terminal(currentView.status) && Object.hasOwn(statusText, currentView.status)))) {
        timer = setTimeout(() => { void read(); }, Math.min(30_000, 5_000 * 2 ** Math.min(failures, 3)));
      }
    }
    function read(): Promise<void> {
      if (reading) return reading;
      if (!current() || document.hidden || mutating) return Promise.resolve();
      clear(); const controller = new AbortController(); readController = controller;
      reading = (async () => {
        try {
          const result = await readBooking(session, id, AbortSignal.any([controller.signal, lifetime.signal]));
          if (!current() || controller.signal.aborted) return;
          currentView = result; failures = 0; blocked = false; setView(result); setFresh(true); setError('');
          if (result.status !== 'SEARCHING') setConfirm(false);
          recovery.reconciled(result.bookingId, result.quoteId);
        } catch (failure) {
          if (!current() || controller.signal.aborted) return;
          failures++; setFresh(false); setError(bookingMessage(failure));
          if (failure instanceof ApiError && [401, 403, 404].includes(failure.status)) { blocked = true; currentView = null; setView(null); }
        }
      })().finally(() => { reading = null; if (current()) schedule(); });
      return reading;
    }
    const visibility = () => {
      clear();
      if (document.hidden) { readController?.abort(); setFresh(false); }
      else { void (reading ?? Promise.resolve()).then(() => { if (current()) void read(); }); }
    };
    refresh.current = () => { blocked = false; void read(); };
    cancel.current = () => {
      if (!current() || mutating || document.hidden || currentView?.status !== 'SEARCHING') return;
      mutating = true; clear(); readController?.abort(); setBusy(true); setConfirm(false); setFresh(false); setNotice('');
      void (async () => {
        await reading;
        if (!current()) return;
        try {
          await cancelBooking(session, id, lifetime.signal);
          if (current()) setNotice('Požiadavku na zrušenie služba prijala. Overujeme aktuálny stav.');
        } catch (failure) {
          if (current()) setNotice(`${bookingMessage(failure)} Aktuálny stav overujeme čítaním; zrušenie automaticky neopakujeme.`);
        } finally {
          mutating = false;
          if (current()) { setBusy(false); await read(); }
        }
      })();
    };
    document.addEventListener('visibilitychange', visibility); void read();
    return () => { alive = false; clear(); lifetime.abort(); readController?.abort(); document.removeEventListener('visibilitychange', visibility); refresh.current = () => {}; cancel.current = () => {}; };
  }, [session, id, accountId, generation, recovery]);

  return <section className="booking-card" aria-label="Aktuálny detail objednávky" aria-busy={busy}>
    {error && <p className="auth-feedback" role="alert">{error}</p>}
    {notice && <p role="status">{notice}</p>}
    {!view && !error && <p role="status">Načítavame aktuálnu objednávku…</p>}
    {view && <>
      <p className="eyebrow">Stav zo služby · {view.status}</p>
      <h2 className="booking-status" aria-live="polite">{Object.hasOwn(statusText, view.status) ? statusText[view.status] : 'Služba vrátila stav, ktorý tu zatiaľ nemožno ovládať.'}</h2>
      {view.status === 'SEARCHING' && <p>Stav čaká na pridelenie. Sám nepotvrdzuje aktívny dispečing ani dostupnosť vodiča.</p>}
      {!fresh && <p role="status">Zobrazené údaje nemusia byť aktuálne. Zrušenie je do overenia pozastavené.</p>}
      <dl className="booking-details">
        <div><dt>Cena s DPH</dt><dd>{money(view.price.grossTotal, view.price.currency)}</dd></div>
        <div><dt>Platba</dt><dd>Hotovosť (CASH)</dd></div>
        <div><dt>Kategória</dt><dd>{vehicleCategories[view.price.vehicleCategory]}</dd></div>
        <div><dt>Bez DPH / DPH</dt><dd>{money(view.price.netTotal, view.price.currency)} / {money(view.price.vatTotal, view.price.currency)}</dd></div>
        <div><dt>Kontakt zákazníka</dt><dd>{view.contact.name}<br />{view.contact.phoneNumber}</dd></div>
        <div><dt>Vytvorené</dt><dd><time dateTime={view.createdAt}>{validityTime(view.createdAt)}</time></dd></div>
        {(['arrivedAt', 'startedAt', 'completedAt', 'abortedAt'] as const).map((key, index) => view[key] && <div key={key}><dt>{['Príchod vodiča', 'Začiatok jazdy', 'Dokončenie', 'Prevádzkové ukončenie'][index]}</dt><dd><time dateTime={view[key]}>{validityTime(view[key])}</time></dd></div>)}
      </dl>
      <h3>Objednaná trasa</h3>
      <ol className="booking-stops">{view.stops.map(stop => <li key={stop.position}><strong>{stop.kind === 'PICKUP' ? 'Vyzdvihnutie' : stop.kind === 'DROPOFF' ? 'Cieľ' : `Zastávka ${stop.position}`}</strong><span>{stop.latitude}, {stop.longitude}</span></li>)}</ol>
      <p className="field-hint">ID objednávky: {view.bookingId}</p>
      {view.status === 'SEARCHING' && <div className="booking-actions">
        {!confirm ? <button type="button" className="action action-secondary" disabled={!fresh || busy} onClick={() => setConfirm(true)}>Zrušiť objednávku</button> : <section aria-label="Potvrdenie zrušenia">
          <h3 tabIndex={-1} ref={focusHeading}>Naozaj chcete zrušiť objednávku?</h3>
          <p>Zrušenie je možné, iba kým služba eviduje stav SEARCHING.</p>
          <button type="button" className="action" disabled={!fresh || busy} onClick={() => cancel.current()}>Áno, zrušiť objednávku</button>
          <button type="button" className="text-button" onClick={() => setConfirm(false)}>Ponechať objednávku</button>
        </section>}
      </div>}
    </>}
    <button type="button" className="text-button" disabled={busy} onClick={() => refresh.current()}>Overiť aktuálny stav</button>
  </section>;
}
