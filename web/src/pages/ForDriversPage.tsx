import { ActionLink } from '../shared/ui/ActionLink';
import { AvailabilityNotice } from '../shared/ui/AvailabilityNotice';

export function ForDriversPage() {
  return <div className="container information-page">
    <div className="driver-intro"><div className="page-intro"><p className="eyebrow">TAXIDO pre vodičov</p><h1 id="page-heading" tabIndex={-1}>Vaše miesto za volantom.</h1><p className="lead">Popri zákazníckom webe pripravujeme samostatnú vodičskú časť. Ponuky a priebeh jazdy v nej budú mať vlastný priestor.</p><AvailabilityNotice>Vodičská časť zatiaľ nie je spustená.</AvailabilityNotice></div>
    <aside className="plain-panel"><p className="eyebrow">Čo pripravujeme</p><h2>Prehľad počas jazdy.</h2><ul className="simple-list"><li>Vlastné ponuky jázd</li><li>Informácie o aktívnej jazde</li><li>Ovládanie jednotlivých krokov jazdy</li></ul><p>Podmienky zapojenia a spustenia zverejníme neskôr. Registrácia vodičov zatiaľ nie je otvorená.</p></aside></div>
    <ActionLink secondary to="/">Späť na úvod</ActionLink>
  </div>;
}
