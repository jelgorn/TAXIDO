import { Navigate, Outlet, useLocation } from 'react-router';
import { useAuth } from './AuthProvider';
import type { Role } from './session';
import { ActionLink } from '../../shared/ui/ActionLink';

export function RequireRole({ role }: { role?: Role }) {
  const { status, identity, generation, issue, session, logoutPending } = useAuth();
  const location = useLocation();
  if (status === 'anonymous') return <Navigate to="/prihlasenie" replace state={{ from: location.pathname }} />;
  if (status === 'authenticated' && identity) {
    if (!role || identity.roles.includes(role)) return <Outlet key={`${generation}:${identity.accountId}`} />;
    return <div className="container unavailable-page"><section className="unavailable-panel">
      <p className="eyebrow">TAXIDO / 403</p><h1 id="page-heading" tabIndex={-1}>Prístup nie je povolený.</h1>
      <p>Váš účet nemá oprávnenie pre túto časť.</p><ActionLink to="/prihlasenie">Prejsť na účet</ActionLink>
    </section></div>;
  }
  return <div className="container unavailable-page"><section className="unavailable-panel" aria-busy={status !== 'error'}>
    <h1 id="page-heading" tabIndex={-1}>{status === 'error' ? 'Prihlásenie nemožno overiť.' : status === 'logging-out' ? 'Odhlasujeme vás.' : 'Overujeme prihlásenie.'}</h1>
    {issue && <p role="alert">{issue}</p>}
    {status === 'error' && <button className="action" onClick={() => { void (logoutPending ? session.logout() : session.bootstrap()); }}>Skúsiť znovu</button>}
  </section></div>;
}
