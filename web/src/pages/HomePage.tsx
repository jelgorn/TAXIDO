import { Link } from 'react-router';
import { ActionLink } from '../shared/ui/ActionLink';
import { AvailabilityNotice } from '../shared/ui/AvailabilityNotice';
import { useAuth } from '../features/auth/AuthProvider';

export function HomePage() {
  const { status, identity } = useAuth();
  return <>
    <section className="container home-hero" aria-labelledby="page-heading">
      <div className="hero-copy">
        <p className="eyebrow">Viac než len jazda</p>
        <h1 id="page-heading" tabIndex={-1}>Vaša cesta sa začína tu.</h1>
        <p className="lead">Pripravujeme TAXIDO, taxi platformu pre Slovensko. Od výberu trasy po potvrdenie jazdy, prehľadne na jednom mieste.</p>
        <ActionLink to="/jazda">Objednať jazdu</ActionLink>
        <AvailabilityNotice>Verejná taxi služba zatiaľ nie je spustená.</AvailabilityNotice>
        {status === 'authenticated' && identity?.roles.includes('CUSTOMER') && <p className="customer-rides-link"><Link className="text-link" to="/moje-jazdy">Vaše aktívne objednávky →</Link></p>}
        <Link className="text-link" to="/ako-to-funguje">Ako bude TAXIDO fungovať <span aria-hidden="true">→</span></Link>
      </div>
      <aside className="journey-panel" aria-labelledby="journey-heading">
        <div className="panel-topline"><span className="small-label">Od nápadu k jazde</span><span className="small-label">Pripravujeme</span></div>
        <h2 id="journey-heading">Menej starostí.<br />Jasný postup.</h2>
        <ol className="journey-list">
          <li><span className="step-number" aria-hidden="true">01</span><div><h3>Vyberiete trasu</h3><p>Odkiaľ, kam a kde sa potrebujete zastaviť.</p></div></li>
          <li><span className="step-number" aria-hidden="true">02</span><div><h3>Skontrolujete cenu</h3><p>Cenovú ponuku uvidíte pred potvrdením.</p></div></li>
          <li><span className="step-number" aria-hidden="true">03</span><div><h3>Potvrdíte objednávku</h3><p>O ďalšom priebehu vás bude informovať TAXIDO.</p></div></li>
        </ol>
        <p className="panel-note">Takto bude vyzerať objednávanie po spustení služby.</p>
      </aside>
    </section>
    <section className="how-section" aria-labelledby="home-how-heading"><div className="container how-grid">
      <div><p className="small-label">Premyslené od začiatku</p><h2 id="home-how-heading">Vaša trasa.<br />Váš ďalší krok.</h2></div>
      <div className="section-copy"><p className="lead">Najprv zadáte cestu. Potom si prejdete cenovú ponuku a až následne potvrdíte objednávku.</p><p>Prihlásený zákazník môže zostaviť trasu, overiť serverovú cenu a potvrdiť hotovostnú objednávku. Verejnú prevádzku služby ešte pripravujeme.</p><Link className="text-link" to="/jazda">Pozrieť priestor pre objednávku <span aria-hidden="true">→</span></Link></div>
    </div></section>
    <section className="container driver-section" aria-labelledby="home-driver-heading">
      <div><p className="small-label">Za volantom TAXIDO</p><h2 id="home-driver-heading">Jazdíte ako vodič?</h2><p>Pripravujeme samostatnú vodičskú časť pre ponuky a priebeh jazdy. Jej spustenie ešte len príde.</p></div>
      <ActionLink secondary to="/pre-vodicov">Informácie pre vodičov</ActionLink>
    </section>
  </>;
}
