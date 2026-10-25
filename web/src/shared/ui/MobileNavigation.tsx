import { NavLink } from 'react-router';

export function MobileNavigation({ open, onNavigate }: { open: boolean; onNavigate: () => void }) {
  return <nav id="mobile-navigation" className="mobile-navigation" aria-label="Mobilná navigácia" hidden={!open}>
    <NavLink to="/ako-to-funguje" onClick={onNavigate}>Ako to funguje</NavLink>
    <NavLink to="/pre-vodicov" onClick={onNavigate}>Pre vodičov</NavLink>
    <NavLink to="/prihlasenie" onClick={onNavigate}>Prihlásenie</NavLink>
  </nav>;
}
