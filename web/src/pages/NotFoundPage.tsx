import { ActionLink } from '../shared/ui/ActionLink';

export function NotFoundPage() {
  return <div className="container not-found-page"><p className="error-number" aria-hidden="true">404</p><div><p className="eyebrow">Táto cesta nikam nevedie</p><h1 id="page-heading" tabIndex={-1}>Stránku sme nenašli.</h1><p className="lead">Adresa môže byť nesprávna alebo stránka neexistuje. Na úvode sa môžete vydať správnym smerom.</p><ActionLink to="/">Späť na úvod</ActionLink></div></div>;
}
