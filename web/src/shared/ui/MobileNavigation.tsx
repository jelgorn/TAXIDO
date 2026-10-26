import { NavLink } from 'react-router';
import { useAuth } from '../../features/auth/AuthProvider';

export function MobileNavigation({ open, onNavigate }: { open: boolean; onNavigate: () => void }) {
  const { status, identity } = useAuth();
  return <nav id="mobile-navigation" className="mobile-navigation" aria-label="Mobilná navigácia" hidden={!open}>
    <NavLink to="/ako-to-funguje" onClick={onNavigate}>Ako to funguje</NavLink>
    <NavLink to="/pre-vodicov" onClick={onNavigate}>Pre vodičov</NavLink>
    {status === 'authenticated' && identity?.roles.includes('CUSTOMER') && <NavLink to="/moje-jazdy" onClick={onNavigate}>Moje jazdy</NavLink>}
    {status === 'authenticated' && identity?.roles.includes('ADMIN') && <NavLink to="/admin/dispecing" onClick={onNavigate}>Dispečing</NavLink>}
    {status === 'authenticated' && identity?.roles.includes('DRIVER') && <NavLink to="/vodic" onClick={onNavigate}>Vodičská zóna</NavLink>}
    <NavLink to="/prihlasenie" onClick={onNavigate}>{status === 'authenticated' ? 'Účet' : 'Prihlásenie'}</NavLink>
  </nav>;
}
