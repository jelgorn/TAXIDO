import { Link } from 'react-router';
import { RideRoutePlaceholder } from '../features/ride/RideRoutePlaceholder';
import { MapPlaceholder } from '../features/ride/MapPlaceholder';

export function RideShellPage() {
  return <div className="container ride-page">
    <div className="page-intro"><p className="eyebrow">Váš objednávací priestor</p><h1 id="page-heading" tabIndex={-1}>Objednať jazdu</h1><p className="lead">Online objednávanie pripravujeme. Na tejto stránke zatiaľ nemožno získať cenu ani objednať jazdu.</p></div>
    <div className="ride-grid"><RideRoutePlaceholder /><MapPlaceholder /></div>
    <Link className="text-link return-link" to="/">← Späť na úvod</Link>
  </div>;
}
