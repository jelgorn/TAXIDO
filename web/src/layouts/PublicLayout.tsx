import { Outlet } from 'react-router';
import { SiteHeader } from '../shared/ui/SiteHeader';
import { SiteFooter } from '../shared/ui/SiteFooter';

export function PublicLayout() {
  return <div className="site-layout">
    <a className="skip-link" href="#main-content">Preskočiť na obsah</a>
    <SiteHeader />
    <main id="main-content" tabIndex={-1}><Outlet /></main>
    <SiteFooter />
  </div>;
}
