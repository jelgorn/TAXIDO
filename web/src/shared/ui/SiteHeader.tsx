import { useEffect, useRef, useState } from 'react';
import { NavLink, useLocation } from 'react-router';
import { Wordmark } from './Wordmark';
import { MobileNavigation } from './MobileNavigation';
import { useAuth } from '../../features/auth/AuthProvider';

export function SiteHeader() {
  const { status, identity } = useAuth();
  const [open, setOpen] = useState(false);
  const trigger = useRef<HTMLButtonElement>(null);
  const { pathname } = useLocation();

  useEffect(() => { setOpen(false); }, [pathname]);
  useEffect(() => {
    // Matches the centralized lg breakpoint. CSS custom properties cannot drive media queries.
    const desktop = window.matchMedia('(min-width: 1024px)');
    const closeOnDesktop = () => { if (desktop.matches) setOpen(false); };
    const escape = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && open) {
        setOpen(false);
        trigger.current?.focus();
      }
    };
    desktop.addEventListener('change', closeOnDesktop);
    document.addEventListener('keydown', escape);
    return () => {
      desktop.removeEventListener('change', closeOnDesktop);
      document.removeEventListener('keydown', escape);
    };
  }, [open]);

  return <header className="site-header">
    <div className="container header-inner">
      <Wordmark />
      <nav className="desktop-navigation" aria-label="Hlavná navigácia">
        <NavLink to="/ako-to-funguje">Ako to funguje</NavLink>
        <NavLink to="/pre-vodicov">Pre vodičov</NavLink>
        {status === 'authenticated' && identity?.roles.includes('CUSTOMER') && <NavLink to="/moje-jazdy">Moje jazdy</NavLink>}
        {status === 'authenticated' && identity?.roles.includes('ADMIN') && <NavLink to="/admin/dispecing">Dispečing</NavLink>}
        {status === 'authenticated' && identity?.roles.includes('DRIVER') && <NavLink to="/vodic">Vodič</NavLink>}
        <NavLink to="/prihlasenie">{status === 'authenticated' ? 'Účet' : 'Prihlásenie'}</NavLink>
      </nav>
      <button ref={trigger} className="menu-trigger" aria-expanded={open} aria-controls="mobile-navigation" onClick={() => setOpen(!open)}>
        {open ? 'Zavrieť' : 'Menu'}<span aria-hidden="true">{open ? '−' : '+'}</span>
      </button>
      <NavLink to="/jazda" className="action header-action" onClick={() => setOpen(false)}>Objednať jazdu<span aria-hidden="true">↗</span></NavLink>
      <MobileNavigation open={open} onNavigate={() => setOpen(false)} />
    </div>
  </header>;
}
