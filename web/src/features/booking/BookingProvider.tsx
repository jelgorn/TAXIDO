import { createContext, useContext, useEffect, useState, useSyncExternalStore, type ReactNode } from 'react';
import { Navigate } from 'react-router';
import { useAuth } from '../auth/AuthProvider';
import { BookingRecovery } from './recovery';
import './booking.css';

const Context = createContext<BookingRecovery | null>(null);
export function BookingProvider({ children }: { children: ReactNode }) {
  const { session } = useAuth();
  const [recovery] = useState(() => new BookingRecovery(session, {
    getItem: key => sessionStorage.getItem(key), setItem: (key, value) => sessionStorage.setItem(key, value), removeItem: key => sessionStorage.removeItem(key),
  }));
  useEffect(() => recovery.connect(), [recovery]);
  return <Context.Provider value={recovery}>{children}</Context.Provider>;
}
export function useBookingRecovery() {
  const recovery = useContext(Context);
  if (!recovery) throw new Error('BookingProvider is required.');
  const state = useSyncExternalStore(recovery.subscribe, recovery.getSnapshot);
  return { recovery, ...state };
}
export function PendingBookingNotice() {
  const { recovery, pending, sending, message } = useBookingRecovery();
  useEffect(() => () => recovery.pause(), [recovery]);
  if (pending?.bookingId) return <Navigate to={`/jazdy/${pending.bookingId}`} replace />;
  return <section className="booking-card" aria-labelledby="pending-heading">
    <h2 id="pending-heading">{sending ? 'Odosielame objednávku…' : 'Overenie pôvodnej objednávky'}</h2>
    <p role="status">{sending ? 'Počkajte na potvrdenie služby.' : message}</p>
    <p>Obnoviť možno iba tento zámer v tejto karte a účte. Cena ani trasa sa pri obnove nemenia. Zoznam všetkých jázd zatiaľ nie je dostupný.</p>
    <button className="action" type="button" disabled={sending} onClick={() => { void recovery.recover(); }}>Overiť výsledok pôvodnej objednávky</button>
  </section>;
}
