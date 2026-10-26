import { useState } from 'react';
import { time } from './api';
import { useDriver } from './DriverWorkspace';
import type { Ride } from './fulfillment';
import type { LifecycleIntent } from './pending';
import { useDriverContact } from './useDriverContact';

const actions = { ASSIGNED: { operation: 'ARRIVE', label: 'Potvrdiť príchod', detail: 'Potvrdzujete, že ste prišli na miesto vyzdvihnutia. Čas príchodu určí server.' },
  ARRIVED: { operation: 'START', label: 'Začať jazdu', detail: 'Potvrdzujete začiatok jazdy so zákazníkom. Čas začiatku určí server.' },
  IN_PROGRESS: { operation: 'COMPLETE', label: 'Dokončiť jazdu', detail: 'Dokončenie uzavrie jazdu a server uvoľní rezervovanú kapacitu. Potvrďte až po skončení jazdy.' } } as const;

export function DriverActivePage() {
  const { active, profile, commands, accountId, session, onDenied } = useDriver();
  const ride = active.value, approved = profile.fresh && profile.value?.approvalStatus === 'APPROVED' && profile.value.driverId === ride?.driverId;
  const valid = active.fresh && !!ride && approved && !commands.busy;
  const completing = commands.pending?.kind === 'lifecycle' && commands.pending.operation === 'COMPLETE' && commands.pending.bookingId === ride?.bookingId;
  const contact = useDriverContact(session, valid && !completing ? ride : null, onDenied);
  const [confirmation, setConfirmation] = useState<{ ride: Ride; operation: LifecycleIntent['operation'] } | null>(null);
  const blocked = !valid || !!commands.pending || commands.blocked || !!contact?.error;
  const action = ride ? actions[ride.status] : null;
  const confirming = confirmation?.ride === ride && confirmation?.operation === action?.operation && !blocked;
  return <><div className="page-intro"><p className="eyebrow">TAXIDO / DRIVER</p><h1 id="page-heading" tabIndex={-1}>Aktívna jazda</h1><p className="lead">Priebeh vašej pridelenej jazdy. Stavy a časy potvrdzuje server.</p></div>
    <section className="driver-panel" aria-labelledby="ride-overview"><h2 id="ride-overview">Prehľad jazdy</h2>
      {active.busy && <p role="status">Overujeme aktívnu jazdu…</p>}{active.error && <p role="alert">{active.error}</p>}
      {active.fresh && !ride && <p role="status">Služba nevrátila žiadnu aktívnu jazdu.{commands.pending?.kind === 'lifecycle' && ' Výsledok pôvodného príkazu zostáva nepotvrdený; prázdny výsledok nepotvrdzuje dokončenie.'}</p>}
      {ride && <><div className="driver-active-status"><p>Stav zo služby: <strong>{ride.status}</strong></p><dl>{Object.entries({ 'Booking ID': ride.bookingId, 'Driver ID': ride.driverId, 'Vehicle ID': ride.vehicleId, 'Serverový čas príchodu': time(ride.arrivedAt), 'Serverový čas začiatku': time(ride.startedAt) }).map(([label, value]) => <div key={label}><dt>{label}</dt><dd>{value}</dd></div>)}</dl></div>
        {!active.fresh && <p role="status">Údaje nie sú aktuálne overené. Nové úkony sú pozastavené do obnovenia.</p>}
        {!approved && <p>Pokračovanie vyžaduje aktuálne overený schválený profil priradeného vodiča.</p>}
        {action && <div className="driver-actions"><button className="action" disabled={blocked || confirming} onClick={() => setConfirmation({ ride, operation: action.operation })}>{action.label}</button></div>}
        {confirming && action && <section className="driver-confirm" role="region" aria-label={`Potvrdenie: ${action.label}`}><h3>{action.label}</h3><p>{action.detail}</p><p>Booking ID <code>{ride.bookingId}</code> · {ride.status}</p><div className="driver-actions"><button className="action" onClick={() => {
          setConfirmation(null);
          void commands.execute({ kind: 'lifecycle', operation: action.operation, accountId, driverId: ride.driverId, vehicleId: ride.vehicleId, bookingId: ride.bookingId, createdAt: new Date().toISOString() });
        }}>Áno, {action.label.toLocaleLowerCase('sk-SK')}</button><button className="action action-secondary" onClick={() => setConfirmation(null)}>Späť</button></div></section>}
      </>}
      <button className="action action-secondary" disabled={active.busy || commands.busy} onClick={() => { active.refresh(); profile.refresh(); }}>Obnoviť aktívnu jazdu</button>
    </section>
    {ride && <div className="driver-columns"><section className="driver-panel" aria-labelledby="ride-stops"><h2 id="ride-stops">Zastávky</h2><p>Presné body poskytnuté serverom. Súradnice nie sú overené poštové adresy.</p><ol className="driver-list">{ride.stops.map(stop => <li key={stop.position}><h3>{stop.kind === 'PICKUP' ? 'Vyzdvihnutie' : stop.kind === 'DROPOFF' ? 'Cieľ jazdy' : `Medzizastávka ${stop.position}`}</h3><p>Zemepisná šírka: {stop.latitude}<br />Zemepisná dĺžka: {stop.longitude}</p></li>)}</ol></section>
      <section className="driver-panel" aria-labelledby="ride-customer"><h2 id="ride-customer">Zákazník</h2>{contact?.value ? <dl><div><dt>Meno</dt><dd>{contact.value.customer.name}</dd></div><div><dt>Telefón</dt><dd><a className="driver-phone" href={`tel:${contact.value.customer.phoneNumber}`}>{contact.value.customer.phoneNumber}</a></dd></div></dl> : <p role="status">Kontakt zákazníka nie je dostupný.{valid && !contact ? ' Overujeme oprávnenie na kontakt…' : ''}</p>}{contact?.error && <p role="alert">{contact.error}</p>}</section></div>}
  </>;
}
