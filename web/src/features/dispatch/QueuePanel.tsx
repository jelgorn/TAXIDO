import { useCallback, useState } from 'react';
import { useAuth } from '../auth/AuthProvider';
import { readQueue, reasonText, type QueueItem } from './api';
import { useDispatchPage } from './useDispatchPage';

export const time = (value: string | null) => value === null ? 'Server neurčil' : new Date(value).toLocaleString('sk-SK');
const id = (item: QueueItem) => item.bookingId;
export function BookingId({ value }: { value: string }) {
  const [copied, setCopied] = useState('');
  async function copy() {
    try { await navigator.clipboard.writeText(value); setCopied('ID skopírované.'); }
    catch { setCopied(`Kopírovanie nie je dostupné. ID: ${value}`); }
  }
  return <span className="dispatch-id"><abbr title={value}>{value.slice(0, 8)}…{value.slice(-4)}</abbr><button type="button" className="text-link" aria-label={`Kopírovať ID ${value}`} onClick={() => { void copy(); }}>Kopírovať ID</button>{copied && <span role="status">{copied}</span>}</span>;
}
export function QueuePanel({ selected, onSelect, onDenied }: { selected: string; onSelect: (id: string) => void; onDenied: (message: string) => void }) {
  const { session } = useAuth();
  const read = useCallback((signal: AbortSignal, cursor?: string) => readQueue(session, signal, cursor), [session]);
  const state = useDispatchPage(read, id, onDenied);
  return <section className="dispatch-panel" aria-labelledby="queue-heading">
    <div className="dispatch-toolbar"><h2 id="queue-heading">Čakajúce objednávky</h2><button className="action action-secondary" disabled={state.busy} onClick={() => { onSelect(''); state.refresh(); }}>Obnoviť objednávky</button></div>
    <p>Serverový snapshot SEARCHING. Pripravenosť sa pri odoslaní znovu overuje.</p>
    {state.busy && <p role="status">Načítavame objednávky…</p>}
    {state.error && <p role="alert">{state.error} Predchádzajúci snapshot už nie je aktuálny.</p>}
    {state.page?.items.length === 0 && <p role="status">Žiadne čakajúce objednávky.</p>}
    <ul className="dispatch-list">{state.page?.items.map(item => <li key={item.bookingId} className={selected === item.bookingId ? 'is-selected' : ''}>
      <BookingId value={item.bookingId} />
      <dl><div><dt>Vytvorená</dt><dd>{time(item.createdAt)}</dd></div><div><dt>Kategória / platba</dt><dd>{item.vehicleCategory} / {item.paymentMethod}</dd></div><div><dt>Deadline hľadania</dt><dd>{time(item.searchDeadline)}</dd></div></dl>
      <p>{item.ready ? 'Pripravená pri poslednom čítaní' : reasonText(item.unavailableReason)}</p>
      <button className="action action-secondary" aria-pressed={selected === item.bookingId} aria-label={`Vybrať objednávku ${item.bookingId}`} onClick={() => onSelect(item.bookingId)}>Vybrať objednávku</button>
    </li>)}</ul>
    {state.page?.nextCursor && <button className="action action-secondary" disabled={state.busy} onClick={state.more}>Ďalšie objednávky</button>}
  </section>;
}
