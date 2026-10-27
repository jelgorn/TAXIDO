import { useAuth } from '../auth/AuthProvider';
import { useDriver } from './DriverWorkspace';
import { useDriverLocation, type GpsStatus } from './useDriverLocation';

const labels: Record<GpsStatus, string> = { off: 'Zdieľanie GPS je vypnuté.', waiting: 'Čakáme na aktuálnu GPS polohu.', available: 'GPS poloha je dostupná a prijatá serverom.', stale: 'GPS poloha je zastaraná alebo je zdieľanie pozastavené.', inaccurate: 'GPS poloha nie je dostatočne presná.', denied: 'GPS je bez povolenia. Prístup môžete zmeniť v nastavení prehliadača.', unavailable: 'GPS nie je dostupná.', error: 'Odoslanie GPS polohy sa nepotvrdilo.' };
export function DriverLocationPanel({ driverId, eligible, ready }: { driverId: string; eligible: boolean; ready: boolean }) {
  const { generation } = useAuth(), { session, accountId, onDenied } = useDriver();
  const gps = useDriverLocation(session, { accountId, driverId, generation, eligible, ready }, onDenied);
  const supported = window.isSecureContext && !!navigator.geolocation;
  return <section className="driver-panel" aria-labelledby="driver-gps-heading"><h2 id="driver-gps-heading">GPS pre automatické párovanie</h2>
    <p>Zdieľanie zapnite vedome. Pokračuje medzi dostupnosťou vodiča a ponukami jázd v otvorenej viditeľnej karte. Pri skrytí karty, odchode z vodičského priestoru alebo odhlásení sa sledovanie zastaví.</p>
    <p role="status" aria-live="polite">{labels[gps.status]}</p>
    {!supported && <p>GPS vyžaduje podporovaný prehliadač a zabezpečený kontext HTTPS alebo localhost.</p>}
    {gps.status !== 'available' && <p>Samotné ONLINE neznamená pripravenosť na automatické párovanie. Potrebná je čerstvá poloha a splnenie serverových podmienok.</p>}
    <p>Backend rozhoduje o čerstvosti, presnosti, vozidle a kapacite. Automatické oslovenie závisí od zapnutej serverovej prevádzky; prijatie ponuky vždy potvrdzujete sami.</p>
    <div className="driver-actions">{gps.enabled ? <button className="action action-secondary" onClick={gps.stop}>Zastaviť zdieľanie GPS</button> : <button className="action" disabled={!supported || !eligible || !ready} onClick={gps.start}>Súhlasím a zapnúť zdieľanie GPS</button>}</div>
    <p className="field-hint">Ukladá sa iba posledný bod, bez GPS histórie v prehliadači. Po zastavení môže posledný prijatý bod zostať čerstvý do serverovej expirácie; pre okamžité ukončenie dostupnosti prejdite OFFLINE. GPS nezruší už prijatú jazdu.</p>
  </section>;
}
