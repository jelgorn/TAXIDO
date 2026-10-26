import { Link } from 'react-router';
import { RouteEditor } from '../features/route/RouteEditor';
import { useAuth } from '../features/auth/AuthProvider';

export function RideShellPage() {
  const { status, generation, identity } = useAuth();
  return <div className="container ride-page">
    <div className="page-intro"><p className="eyebrow">Váš objednávací priestor</p><h1 id="page-heading" tabIndex={-1}>Objednať jazdu</h1><p className="lead">Zostavte trasu a ako prihlásený zákazník si vyžiadajte serverovú cenovú ponuku. Objednávanie jazdy zatiaľ pripravujeme.</p></div>
    {status === 'authenticated' || status === 'anonymous'
      ? <RouteEditor key={`${generation}:${identity?.accountId ?? 'anonymous'}`} />
      : <p role="status">Overujeme stav účtu. Návrh trasy zatiaľ nie je dostupný.</p>}
    <Link className="text-link return-link" to="/">← Späť na úvod</Link>
  </div>;
}
