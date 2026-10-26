import { Link } from 'react-router';
import { RouteEditor } from '../features/route/RouteEditor';
import { useAuth } from '../features/auth/AuthProvider';
import { PendingBookingNotice, useBookingRecovery } from '../features/booking/BookingProvider';

export function RideShellPage() {
  const { status, generation, identity } = useAuth();
  const { pending, message } = useBookingRecovery();
  const ownPending = status === 'authenticated' && pending?.accountId === identity?.accountId;
  return <div className="container ride-page">
    <div className="page-intro"><p className="eyebrow">Váš objednávací priestor</p><h1 id="page-heading" tabIndex={-1}>Objednať jazdu</h1><p className="lead">Zostavte trasu, overte cenu a potvrďte objednávku s platbou v hotovosti.</p></div>
    {!ownPending && status === 'authenticated' && message && <p role="alert">{message} <Link to="/profil">Skontrolovať profil</Link></p>}
    {ownPending ? <PendingBookingNotice /> : status === 'authenticated' || status === 'anonymous'
      ? <RouteEditor key={`${generation}:${identity?.accountId ?? 'anonymous'}`} />
      : <p role="status">Overujeme stav účtu. Návrh trasy zatiaľ nie je dostupný.</p>}
    <Link className="text-link return-link" to="/">← Späť na úvod</Link>
  </div>;
}
