import { createRoot } from 'react-dom/client';
import { useState } from 'react';
import { TaxidoButton } from '../shared/ui/design-system/TaxidoButton';
import { TaxidoSurface } from '../shared/ui/design-system/TaxidoSurface';
import './design-system-fixture.css';

const params = new URLSearchParams(location.search);
const theme = params.get('theme') === 'dark' ? 'dark' : 'light';
document.documentElement.style.fontSize = params.get('scale') === '2' ? '200%' : '100%';

function Fixture() {
  const [activations, setActivations] = useState(0);
  return <TaxidoSurface theme={theme} className="tx-fixture">
    <main><h1>TAXIDO · DS-01</h1>
      <p>Izolovaný komponentový pilot · {theme} · syntetické údaje</p>
      <p className="tx-support">Ľúbivé písmo: Ä Č Ď Ĺ Ľ Ň Ô Ŕ Š Ť Ž · 26,50 €</p>
      <p className="tx-price">26,50 €</p>
      <div className="tx-examples">
        <section><h2>Predvolený stav</h2><TaxidoButton label="Pokračovať" onClick={() => setActivations(n => n + 1)} /></section>
        <section><h2>Focus · Tab</h2><TaxidoButton label="Klávesnicový focus" data-testid="focus" /></section>
        <section><h2>Loading</h2><TaxidoButton label="Potvrdiť" loading /></section>
        <section><h2>Disabled</h2><TaxidoButton label="Nedostupné" disabled /></section>
        <section><h2>Secondary</h2><TaxidoButton label="Upraviť výber" variant="secondary" /></section>
        <section><h2>Text</h2><TaxidoButton label="Zobraziť možnosti" variant="text" /></section>
        <section><h2>Destructive</h2><TaxidoButton label="Odstrániť testovací výber" variant="destructive" /></section>
        <section><h2>Dlhý text</h2><TaxidoButton label="Potvrdiť výber zastávky s veľmi dlhou slovenskou adresou" /></section>
      </div>
      <p role="status">Aktivácie: {activations}</p>
      <p className="tx-feedback tx-success">Úspech · testovací stav</p>
      <p className="tx-feedback tx-warning">Upozornenie · testovací stav</p>
      <p className="tx-feedback tx-danger">Chyba · testovací stav</p>
      <a href="#root">Skutočný navigačný odkaz</a>
    </main>
  </TaxidoSurface>;
}

createRoot(document.getElementById('root')!).render(<Fixture />);
