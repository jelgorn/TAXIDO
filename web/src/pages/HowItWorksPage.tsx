import { ActionLink } from '../shared/ui/ActionLink';
import { AvailabilityNotice } from '../shared/ui/AvailabilityNotice';

export function HowItWorksPage() {
  return <div className="container information-page">
    <div className="page-intro"><p className="eyebrow">Ako to bude fungovať</p><h1 id="page-heading" tabIndex={-1}>Od trasy k objednávke.</h1><p className="lead">Pripravujeme jednoduchý postup, v ktorom budete mať pred potvrdením prehľad o svojej ceste aj cene.</p><AvailabilityNotice>Online objednávanie zatiaľ nie je spustené.</AvailabilityNotice></div>
    <ol className="explanation-list">
      <li><span aria-hidden="true">01</span><div><h2>Zadáte svoju trasu</h2><p>Vyberiete miesto vyzdvihnutia, cieľ a prípadné medzizastávky. Priestor dostane aj výber kategórie vozidla.</p></div></li>
      <li><span aria-hidden="true">02</span><div><h2>Prejdete si cenovú ponuku</h2><p>Cenu poskytne TAXIDO podľa zadanej trasy. Ponuku si budete môcť skontrolovať pred objednaním.</p></div></li>
      <li><span aria-hidden="true">03</span><div><h2>Výslovne potvrdíte objednávku</h2><p>Samotné zadanie trasy jazdu nevytvorí. Po potvrdení uvidíte ďalší priebeh objednávky.</p></div></li>
    </ol>
    <ActionLink to="/jazda">Pozrieť objednávací priestor</ActionLink>
  </div>;
}
