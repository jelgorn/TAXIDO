import { createContext, useCallback, useContext, useState, type ReactNode } from 'react';
import { NavLink, Outlet, useLocation } from 'react-router';
import { useAuth } from '../auth/AuthProvider';
import { readDriver, readVehicle, time } from './api';
import { DriverLocationPanel } from './DriverLocationPanel';
import { readRide } from './fulfillment';
import { useDriverRead } from './useDriverRead';
import { useDriverCommands } from './useDriverCommands';
import './driver.css';

function useDriverState(onDenied: (message: string) => void) {
  const { session, identity } = useAuth(), accountId = identity!.accountId;
  const [revision, setRevision] = useState(0), changed = useCallback(() => setRevision(value => value + 1), []);
  const commands = useDriverCommands(onDenied, changed);
  const profileReader = useCallback((signal: AbortSignal) => { void revision; return readDriver(session, accountId, signal); }, [session, accountId, revision]);
  const activeReader = useCallback((signal: AbortSignal) => { void revision; return readRide(session, signal); }, [session, revision]);
  const profile = useDriverRead(profileReader, onDenied, false, commands.busy), active = useDriverRead(activeReader, onDenied, true, commands.busy);
  const location = useLocation(), foreground = location.pathname === '/vodic' || location.pathname === '/vodic/ponuky';
  const vehicleReader = useCallback((signal: AbortSignal) => { void revision; return readVehicle(session, signal); }, [session, revision]);
  const vehicle = useDriverRead(vehicleReader, onDenied, false, commands.busy || !foreground);
  return { session, accountId, revision, commands, profile, active, vehicle, foreground, onDenied };
}
const Context = createContext<ReturnType<typeof useDriverState> | null>(null);
export function useDriver() { const state = useContext(Context); if (!state) throw new Error('DriverWorkspace is required.'); return state; }
export function DriverWorkspace() {
  const { session } = useAuth(), [denied, setDenied] = useState('');
  const onDenied = useCallback((message: string) => setDenied(message), []);
  return denied ? <div className="container driver-page"><h1 id="page-heading" tabIndex={-1}>Vodičský prístup je pozastavený.</h1><p role="alert">{denied} Citlivý obsah bol odpojený.</p><button className="action" onClick={() => { void session.bootstrap(); }}>Overiť vodičské oprávnenia</button></div> : <DriverSession onDenied={onDenied}><Outlet /></DriverSession>;
}
function DriverSession({ onDenied, children }: { onDenied: (message: string) => void; children: ReactNode }) {
  const state = useDriverState(onDenied), { commands } = state;
  return <Context.Provider value={state}><div className="container driver-page">
    <nav className="driver-navigation" aria-label="Vodičská navigácia"><NavLink to="/vodic" end>Profil a dostupnosť</NavLink><NavLink to="/vodic/ponuky">Ponuky jázd</NavLink><NavLink to="/vodic/aktivna-jazda">Aktívna jazda</NavLink></nav>
    {children}
    <ForegroundLocation />
    <section className="driver-panel" aria-labelledby="driver-command-heading"><h2 id="driver-command-heading">Výsledok príkazu</h2>
      {commands.error && <p role="alert">{commands.error}</p>}
      {commands.pending && <div className="driver-confirm" role="region" aria-label="Nepotvrdený vodičský príkaz"><p role="status">{commands.busy ? 'Overujeme pôvodný príkaz…' : 'Výsledok pôvodného príkazu sa nepodarilo potvrdiť.'}</p>
        <p>Operácia: {commands.pending.kind === 'presence' ? commands.pending.online ? 'ONLINE' : 'OFFLINE' : commands.pending.kind === 'lifecycle' ? commands.pending.operation : commands.pending.kind.toUpperCase()}</p>
        {'offerId' in commands.pending && <p>Offer ID <code>{commands.pending.offerId}</code></p>}{'bookingId' in commands.pending && <p>Booking ID <code>{commands.pending.bookingId}</code></p>}
        <p>Nové rozhodnutia sú do overenia pozastavené. Read 404 nepotvrdzuje dokončenie ani zlyhanie pôvodného príkazu. Retry používa iba pôvodný zámer.</p>
        <div className="driver-actions"><button className="action action-secondary" disabled={commands.busy} onClick={() => { void commands.verify(); }}>Overiť pôvodný príkaz čítaním</button><button className="action" disabled={commands.busy || commands.blocked} onClick={commands.retry}>Zopakovať pôvodný príkaz</button></div>
      </div>}
      {commands.result && <div role="status" className="driver-result"><h3>{commands.result.message}</h3>
        {commands.result.completion && <section aria-label="Potvrdenie dokončenia jazdy"><h4>Serverový completion receipt</h4><dl>{Object.entries({ 'Booking ID': commands.result.completion.bookingId, 'Stav': commands.result.completion.status, 'Driver ID': commands.result.completion.driverId, 'Vehicle ID': commands.result.completion.vehicleId, 'Príchod': time(commands.result.completion.arrivedAt), 'Začiatok': time(commands.result.completion.startedAt), 'Dokončenie': time(commands.result.completion.completedAt) }).map(([key, value]) => <div key={key}><dt>{key}</dt><dd>{value}</dd></div>)}</dl><p>Potvrdenie patrí iba uvedenej jazde. Aktuálna rezervácia sa overuje samostatne.</p></section>}
        {commands.result.acceptance && <dl>{Object.entries(commands.result.acceptance).map(([key, value]) => <div key={key}><dt>{key}</dt><dd>{value}</dd></div>)}</dl>}
        {commands.result.offer && <p>Offer ID <code>{commands.result.offer.offerId}</code> · serverový stav {commands.result.offer.status}</p>}
      </div>}
      {!commands.pending && !commands.result && !commands.error && <p>Zatiaľ nebol odoslaný žiadny príkaz.</p>}
    </section>
  </div></Context.Provider>;
}
function ForegroundLocation() {
  const { profile, commands, vehicle, foreground } = useDriver();
  const driver = profile.value;
  return driver ? <DriverLocationPanel driverId={driver.driverId} eligible={foreground && driver.approvalStatus === 'APPROVED' && driver.online && vehicle.value?.approvalStatus === 'APPROVED' && vehicle.value.active} ready={profile.fresh && vehicle.fresh && !commands.busy} /> : null;
}
