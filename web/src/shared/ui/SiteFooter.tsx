import { Link } from 'react-router';
import { Wordmark } from './Wordmark';

export function SiteFooter() {
  return <footer className="site-footer"><div className="container footer-inner">
    <div><Wordmark /><p className="footer-tagline">VIAC NEŽ LEN JAZDA</p></div>
    <nav aria-label="Navigácia v pätičke">
      <Link to="/ako-to-funguje">Ako to funguje</Link><Link to="/pre-vodicov">Pre vodičov</Link>
      <Link to="/prihlasenie">Prihlásenie</Link><Link to="/registracia">Registrácia · pripravujeme</Link>
    </nav>
    <p className="footer-status">Službu pripravujeme.<br />Tešíme sa na spoločné cesty.</p>
  </div></footer>;
}
