import { useCallback } from 'react';
import { Link } from 'react-router';
import { readVehicle, readVehicles, time } from './api';
import { useDriver } from './DriverWorkspace';
import { useDriverRead } from './useDriverRead';

export function DriverDashboardPage() {
  const { profile, commands, accountId, session, revision, onDenied } = useDriver();
  const read = useCallback((signal: AbortSignal) => { void revision; return readVehicle(session, signal); }, [session, revision]);
  const historyRead = useCallback((signal: AbortSignal) => { void revision; return readVehicles(session, signal); }, [session, revision]);
  const vehicle = useDriverRead(read, onDenied, false, commands.busy), assignments = useDriverRead(historyRead, onDenied, false, commands.busy);
  const blocked = commands.busy || !!commands.pending || commands.blocked || !profile.fresh;
  const driver = profile.value;
  return <><div className="page-intro"><p className="eyebrow">TAXIDO / DRIVER</p><h1 id="page-heading" tabIndex={-1}>Vodičská zóna</h1><p className="lead">Váš profil, dostupnosť a priradené vozidlo. ONLINE samo osebe nepotvrdzuje eligibility ani voľnú kapacitu.</p></div>
    <div className="driver-columns"><section className="driver-panel" aria-labelledby="driver-profile-heading"><h2 id="driver-profile-heading">Profil vodiča</h2>
      {profile.busy && <p role="status">Načítavame profil…</p>}{profile.error && <p role="alert">{profile.error}</p>}
      {profile.fresh && !driver && <p role="status">Vodičský profil ešte nebol vytvorený. Obráťte sa na oprávneného administrátora.</p>}
      {driver && <><dl>{Object.entries({ 'Driver ID': driver.driverId, 'Account ID': driver.accountId, 'Schválenie': driver.approvalStatus, 'Schválený': time(driver.approvedAt), 'Vytvorený': time(driver.createdAt), 'Aktualizovaný': time(driver.updatedAt) }).map(([key, value]) => <div key={key}><dt>{key}</dt><dd>{value}</dd></div>)}</dl>
        <h3>Dostupnosť: {driver.online ? 'ONLINE' : 'OFFLINE'}</h3>{!profile.fresh && <p role="status">Profil nie je aktuálne overený. Zmeny dostupnosti sú pozastavené.</p>}
        <p>Schválenie, dostupnosť, vozidlo a rezervovaná kapacita sú samostatné podmienky. OFFLINE neukončí už prijatú jazdu.</p>
        <div className="driver-actions"><button className="action" disabled={blocked || driver.online || driver.approvalStatus !== 'APPROVED'} onClick={() => { void commands.execute({ kind: 'presence', accountId, driverId: driver.driverId, online: true, createdAt: new Date().toISOString() }); }}>Prejsť ONLINE</button><button className="action action-secondary" disabled={blocked || !driver.online} onClick={() => { void commands.execute({ kind: 'presence', accountId, driverId: driver.driverId, online: false, createdAt: new Date().toISOString() }); }}>Prejsť OFFLINE</button></div>
        {driver.approvalStatus !== 'APPROVED' && <p>ONLINE vyžaduje schválený profil; aktuálne schválenie: {driver.approvalStatus}.</p>}
      </>}
      <button className="action action-secondary" disabled={profile.busy || commands.busy} onClick={profile.refresh}>Obnoviť profil</button>
    </section>
    <section className="driver-panel" aria-labelledby="driver-vehicle-heading"><h2 id="driver-vehicle-heading">Aktuálne vozidlo</h2>
      {vehicle.busy && <p role="status">Načítavame vozidlo…</p>}{vehicle.error && <p role="alert">{vehicle.error}</p>}
      {vehicle.fresh && !vehicle.value && <p role="status">Nemáte aktuálne priradené vozidlo.</p>}
      {vehicle.value && <dl>{Object.entries({ 'Vehicle ID': vehicle.value.vehicleId, EČV: vehicle.value.registrationNumber, 'Značka / model': `${vehicle.value.brand} ${vehicle.value.model}`, 'Kapacita cestujúcich': String(vehicle.value.passengerCapacity), 'Kategória': vehicle.value.category, 'Schválenie vozidla': vehicle.value.approvalStatus, 'Aktivita vozidla': vehicle.value.active ? 'Aktívne' : 'Neaktívne' }).map(([key, value]) => <div key={key}><dt>{key}</dt><dd>{value}</dd></div>)}</dl>}
      <button className="action action-secondary" disabled={vehicle.busy || commands.busy} onClick={() => { vehicle.refresh(); assignments.refresh(); }}>Obnoviť vozidlá</button>
      <h3>Priradenia vozidiel</h3>{assignments.error && <p role="alert">{assignments.error}</p>}{assignments.busy && <p role="status">Načítavame priradenia…</p>}
      {assignments.fresh && assignments.value?.length === 0 && <p>Nemáte evidované priradenia.</p>}
      <ul className="driver-list">{assignments.value?.map(item => <li key={item.assignmentId}><p>{item.vehicle.registrationNumber} · {item.endedAt === null ? 'Aktuálne priradenie' : 'Ukončené priradenie'}</p><p>Assignment ID <code>{item.assignmentId}</code></p><p>Od {time(item.assignedAt)}{item.endedAt && ` do ${time(item.endedAt)}`}</p></li>)}</ul>
    </section></div><ActiveBookingPanel /><Link className="action" to="/vodic/ponuky">Prejsť na ponuky jázd</Link>
  </>;
}
export function ActiveBookingPanel() {
  const { active, commands } = useDriver();
  return <section className="driver-panel" aria-labelledby="driver-active-heading"><h2 id="driver-active-heading">Potvrdená aktívna jazda</h2>
    {active.busy && <p role="status">Overujeme aktívnu jazdu…</p>}{active.error && <p role="alert">{active.error}</p>}
    {active.fresh && !active.value && <p>{commands.pending?.kind === 'accept' ? 'Služba nevrátila aktívnu jazdu. Výsledok pôvodného prijatia zostáva nepotvrdený.' : 'Služba nevrátila žiadnu aktívnu jazdu.'}</p>}
    {active.value && <div className="driver-active-status"><p>Stav zo služby: <strong>{active.value.status}</strong></p><p>Booking ID <code>{active.value.bookingId}</code></p><p>Driver ID <code>{active.value.driverId}</code></p><p>Vehicle ID <code>{active.value.vehicleId}</code></p>{!active.fresh && <p>Údaje sú z predchádzajúceho čítania.</p>}</div>}
    <button className="action action-secondary" disabled={active.busy || commands.busy} onClick={active.refresh}>Overiť aktívnu jazdu</button>
    <p>Ovládanie príchodu, začiatku a dokončenia jazdy bude súčasťou I18.</p><Link className="text-link" to="/vodic/aktivna-jazda">Prejsť do priestoru aktívnej jazdy →</Link>
  </section>;
}
export function DriverActivePage() { return <><div className="page-intro"><p className="eyebrow">TAXIDO / DRIVER</p><h1 id="page-heading" tabIndex={-1}>Aktívna jazda</h1><p className="lead">Potvrdenie aktuálnej rezervácie. Riadenie priebehu jazdy pripravuje I18.</p></div><ActiveBookingPanel /></>; }
