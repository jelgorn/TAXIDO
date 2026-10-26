import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router';
import { useAuth } from '../auth/AuthProvider';
import { ApiError, TransportError } from '../../shared/api/http';
import { money, validityTime } from '../quote/api';
import { vehicleCategories } from '../route/draft';
import { statusText } from './api';
import { useBookingRecovery } from './BookingProvider';
import { listMessage, listProtocolError, readBookingList, type BookingListItem, type BookingScope } from './list-api';
import './list.css';

export function BookingListPage() {
  const [scope, setScope] = useState<BookingScope>('ACTIVE');
  const [denied, setDenied] = useState('');
  const { pending } = useBookingRecovery(), { identity, session } = useAuth();
  const tabs: { scope: BookingScope; label: string }[] = [{ scope: 'ACTIVE', label: 'Aktívne' }, { scope: 'HISTORY', label: 'História' }];
  return <div className="container ride-page my-rides">
    <div className="page-intro"><p className="eyebrow">Vaše objednávky</p><h1 id="page-heading" tabIndex={-1}>Moje jazdy</h1><p className="lead">Aktuálne objednávky a história zo služby. Nájdete ich aj po prihlásení na inom zariadení.</p></div>
    {pending && pending.accountId === identity?.accountId && <aside className="rides-notice"><p>Výsledok jednej objednávky ešte nebol overený. Prázdny zoznam jej výsledok nepotvrdzuje.</p><Link className="text-link" to="/jazda">Overiť pôvodný zámer</Link></aside>}
    {denied ? <div><p role="alert">{denied}</p><button className="action" type="button" onClick={() => { void session.bootstrap(); }}>Overiť prihlásenie</button></div> : <><div className="rides-tabs" role="tablist" aria-label="Zoznam jázd">{tabs.map((tab, index) => <button key={tab.scope} id={`rides-tab-${tab.scope}`} role="tab" type="button" aria-selected={scope === tab.scope} aria-controls={`rides-panel-${tab.scope}`} tabIndex={scope === tab.scope ? 0 : -1}
      onClick={() => setScope(tab.scope)} onKeyDown={event => {
        const next = event.key === 'ArrowRight' || event.key === 'ArrowLeft' ? 1 - index : event.key === 'Home' ? 0 : event.key === 'End' ? 1 : null;
        if (next !== null) { event.preventDefault(); setScope(tabs[next].scope); document.getElementById(`rides-tab-${tabs[next].scope}`)?.focus(); }
      }}>{tab.label}</button>)}</div>
    {tabs.map(tab => <ScopeList key={tab.scope} scope={tab.scope} active={scope === tab.scope} onDenied={setDenied} />)}</>}
  </div>;
}

type ListState = { items: BookingListItem[]; nextCursor: string | null; loaded: boolean; busy: 'first' | 'more' | null; error: string };
const empty = (): ListState => ({ items: [], nextCursor: null, loaded: false, busy: null, error: '' });
function ScopeList({ scope, active, onDenied }: { scope: BookingScope; active: boolean; onDenied: (message: string) => void }) {
  const { session, generation, identity } = useAuth(), { pending } = useBookingRecovery();
  const [state, setState] = useState<ListState>(empty);
  const saved = useRef(state), cursors = useRef(new Set<string>());
  const refresh = useRef<() => void>(() => {}), more = useRef<() => void>(() => {});
  const accountId = identity?.accountId;
  useEffect(() => {
    if (!active) return;
    let alive = true, inFlight = false;
    const controller = new AbortController();
    const current = () => alive && !controller.signal.aborted && session.getSnapshot().status === 'authenticated'
      && session.getSnapshot().generation === generation && session.getSnapshot().identity?.accountId === accountId;
    const publish = (next: ListState) => { saved.current = next; setState(next); };
    async function load(operation: 'first' | 'more') {
      if (inFlight || !current()) return;
      const before = saved.current, cursor = operation === 'more' ? before.nextCursor : undefined;
      if (operation === 'more' && (!cursor || cursors.current.has(cursor))) return;
      inFlight = true;
      if (operation === 'first') { cursors.current.clear(); publish({ ...empty(), busy: 'first' }); }
      else publish({ ...before, busy: 'more', error: '' });
      try {
        const page = await readBookingList(session, scope, controller.signal, cursor ?? undefined);
        if (!current()) return;
        if (cursor) cursors.current.add(cursor);
        if (page.nextCursor !== null && (page.nextCursor === cursor || cursors.current.has(page.nextCursor))) throw listProtocolError();
        const merged = new Map<string, BookingListItem>();
        if (operation === 'more') before.items.forEach(item => merged.set(item.bookingId, item));
        page.items.forEach(item => merged.set(item.bookingId, item));
        publish({ items: [...merged.values()], nextCursor: page.nextCursor, loaded: true, busy: null, error: '' });
      } catch (failure) {
        if (!current()) return;
        const forbidden = failure instanceof ApiError && [401, 403].includes(failure.status);
        if (forbidden) { onDenied(listMessage(failure)); return; }
        const brokenChain = failure instanceof ApiError && failure.status === 400 || failure instanceof TransportError && failure.kind === 'protocol';
        publish({ ...(operation === 'more' ? before : empty()), busy: null, error: listMessage(failure),
          ...(brokenChain ? { nextCursor: null } : {}) });
      } finally { inFlight = false; }
    }
    refresh.current = () => { void load('first'); }; more.current = () => { void load('more'); };
    if (!saved.current.loaded) void load('first');
    else if (saved.current.busy) publish({ ...saved.current, busy: null });
    return () => { alive = false; controller.abort(); refresh.current = () => {}; more.current = () => {}; };
  }, [active, scope, session, generation, accountId, onDenied]);
  return <section id={`rides-panel-${scope}`} role="tabpanel" aria-labelledby={`rides-tab-${scope}`} hidden={!active} tabIndex={0}>
    <div className="rides-toolbar"><p>Po zmene stavu jazdy obnovte zoznam. Nové objednávky sa zobrazia od začiatku.</p><button className="action action-secondary" type="button" disabled={state.busy !== null} onClick={() => refresh.current()}>Obnoviť zoznam</button></div>
    {state.busy && <p role="status">{state.busy === 'first' ? 'Načítavame jazdy…' : 'Načítavame ďalšie jazdy…'}</p>}
    {state.error && <p className="auth-feedback" role="alert">{state.error}{state.items.length > 0 && ' Doterajšie položky zostávajú z predchádzajúceho čítania.'}</p>}
    {active && state.loaded && !state.error && !state.busy && state.items.length > 0 && <p role="status">Načítané jazdy: {state.items.length}.</p>}
    {state.loaded && !state.error && !state.busy && state.items.length === 0 && <div className="rides-empty"><h2>{scope === 'ACTIVE' ? 'Nemáte žiadne aktívne objednávky.' : 'História jázd je zatiaľ prázdna.'}</h2><p>{scope === 'ACTIVE' ? 'Služba teraz nevrátila žiadnu aktívnu objednávku pre váš účet.' : 'Dokončené a ukončené objednávky sa zobrazia tu.'}</p><Link className="text-link" to="/jazda">Objednať novú jazdu →</Link></div>}
    {state.items.length > 0 && <ul className="rides-list" aria-label={scope === 'ACTIVE' ? 'Aktívne objednávky' : 'História objednávok'}>{state.items.map(item => <li key={item.bookingId}><article className="ride-list-card" aria-label={`Jazda z ${validityTime(item.createdAt)}`}>
      <p className="eyebrow"><time dateTime={item.createdAt}>{validityTime(item.createdAt)}</time></p>
      <h2>{statusText[item.status]}</h2>
      <dl><div><dt>Kategória</dt><dd>{vehicleCategories[item.vehicleCategory]}</dd></div><div><dt>Cena s DPH</dt><dd>{money(item.grossTotal, item.currency)}</dd></div><div><dt>Platba</dt><dd>Hotovosť</dd></div></dl>
      {pending && pending.accountId === accountId && pending.quoteId === item.quoteId && <p className="field-hint">Táto objednávka zodpovedá neoverenému zámeru. Aktuálny detail overí jeho výsledok.</p>}
      <Link className="text-link" to={`/jazdy/${item.bookingId}`}>Zobraziť detail <span aria-hidden="true">→</span></Link>
    </article></li>)}</ul>}
    {state.nextCursor !== null && <button className="action action-secondary rides-more" type="button" disabled={state.busy !== null} onClick={() => more.current()}>Načítať ďalšie jazdy</button>}
  </section>;
}
