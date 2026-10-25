import { Link } from 'react-router';
import { ActionLink } from '../shared/ui/ActionLink';

export function UnavailablePage({ title, description, auth }: { title: string; description: string; auth?: 'login' | 'register' }) {
  return <div className="container unavailable-page"><section className="unavailable-panel" aria-labelledby="page-heading">
    <p className="eyebrow">TAXIDO / Pripravujeme</p><h1 id="page-heading" tabIndex={-1}>{title}</h1><p className="lead">{description}</p>
    <p>{auth ? 'Táto časť zatiaľ nie je aktívna. Osobné ani prihlasovacie údaje tu nezbierame.' : 'Táto časť zatiaľ nie je prístupná. Prihlásenie a overenie oprávnení doplníme pred sprístupnením údajov.'}</p>
    <ActionLink to="/">Späť na úvod</ActionLink>
    {auth && <Link className="text-link" to={auth === 'login' ? '/registracia' : '/prihlasenie'}>{auth === 'login' ? 'Registrácia · pripravujeme' : 'Prihlásenie · pripravujeme'} <span aria-hidden="true">→</span></Link>}
  </section></div>;
}
