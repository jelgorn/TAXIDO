import { useCallback, useState } from 'react';
import { readOffer, readOffers, time, type OfferView } from './api';
import { useDriver } from './DriverWorkspace';
import { useDriverRead } from './useDriverRead';
import { ActiveBookingPanel } from './DriverDashboardPage';

export function DriverOffersPage() {
  const [page, setPage] = useState(0), [selected, setSelected] = useState('');
  const { session, revision, commands, onDenied } = useDriver();
  const read = useCallback((signal: AbortSignal) => { void revision; return readOffers(session, page, signal); }, [session, page, revision]);
  const list = useDriverRead(read, onDenied, true, commands.busy);
  return <><div className="page-intro"><p className="eyebrow">TAXIDO / DRIVER</p><h1 id="page-heading" tabIndex={-1}>Ponuky jázd</h1><p className="lead">Vlastné ponuky zo služby. Dostupnosť pri čítaní nemusí zostať platná pri rozhodnutí.</p></div>
    <div className="driver-columns"><section className="driver-panel" aria-labelledby="driver-offers-heading"><h2 id="driver-offers-heading">Vaše ponuky</h2>
      <p>Obnova v popredí približne každých 10 sekúnd. Čas expirácie nenahrádza serverové overenie.</p>
      <button className="action action-secondary" disabled={list.busy || commands.busy} onClick={() => { if (page !== 0) setPage(0); else list.refresh(); }}>Obnoviť ponuky od začiatku</button>
      {list.busy && <p role="status">Načítavame ponuky…</p>}{list.error && <p role="alert">{list.error} Predchádzajúci zoznam nie je aktuálny.</p>}
      {list.fresh && list.value?.items.length === 0 && <p role="status">Na tejto stránke nemáte žiadne ponuky.</p>}
      <ul className="driver-list">{list.value?.items.map(offer => <li key={offer.offerId}><p><strong>{offer.effectiveStatus}</strong> · {offer.actionable ? 'Akčná pri čítaní' : 'Neakčná pri čítaní'}</p><p>Offer ID <code>{offer.offerId}</code></p><p>{offer.vehicleCategory} · expirácia {time(offer.expiresAt)}</p><button className="action action-secondary" aria-pressed={selected === offer.offerId} aria-label={`Otvoriť ponuku ${offer.offerId}`} disabled={!list.fresh || commands.busy} onClick={() => setSelected(offer.offerId)}>Otvoriť ponuku</button></li>)}</ul>
      <div className="driver-actions"><button className="action action-secondary" disabled={page === 0 || list.busy || commands.busy} onClick={() => { setPage(value => value - 1); setSelected(''); }}>Predchádzajúce ponuky</button><span>Stránka {page + 1}</span><button className="action action-secondary" disabled={!list.fresh || !list.value?.hasNext || page >= 10000 || commands.busy} onClick={() => { setPage(value => value + 1); setSelected(''); }}>Ďalšie ponuky</button></div>
    </section>{selected ? <DriverOfferDetail key={selected} offerId={selected} /> : <section className="driver-panel"><h2>Detail ponuky</h2><p>Otvorte konkrétnu ponuku. Výber sám neodošle rozhodnutie.</p></section>}</div><ActiveBookingPanel />
  </>;
}
function DriverOfferDetail({ offerId }: { offerId: string }) {
  const { session, revision, commands, profile, accountId, onDenied } = useDriver();
  const [confirmation, setConfirmation] = useState<{ kind: 'accept' | 'decline'; offer: OfferView } | null>(null);
  const read = useCallback((signal: AbortSignal) => { void revision; return readOffer(session, offerId, signal); }, [session, offerId, revision]);
  const detail = useDriverRead(read, onDenied, true, commands.busy), offer = detail.value;
  const actionable = detail.fresh && offer?.actionable && offer.status === 'OFFERED' && offer.effectiveStatus === 'OFFERED' && profile.fresh && profile.value && !commands.pending && !commands.busy && !commands.blocked;
  return <section className="driver-panel" aria-labelledby="driver-offer-heading"><h2 id="driver-offer-heading">Detail ponuky</h2>
    {detail.busy && <p role="status">Overujeme detail ponuky…</p>}{detail.error && <p role="alert">{detail.error}</p>}
    <button className="action action-secondary" disabled={detail.busy || commands.busy} onClick={() => { setConfirmation(null); detail.refresh(); }}>Obnoviť detail ponuky</button>
    {offer && <><dl>{Object.entries({ 'Offer ID': offer.offerId, 'Booking ID': offer.bookingId, 'Vehicle ID': offer.vehicleId, 'Uložený stav': offer.status, 'Aktuálny efektívny stav': offer.effectiveStatus, Actionable: String(offer.actionable), 'Kategória': offer.vehicleCategory, 'Vytvorená': time(offer.createdAt), 'Expirácia': time(offer.expiresAt), 'Odpoveď': time(offer.respondedAt), 'Dôvod rozhodnutia': offer.reasonCode ?? 'Server neurčil', 'Nedostupnosť': offer.unavailabilityReason ?? 'Server neurčil' }).map(([key, value]) => <div key={key}><dt>{key}</dt><dd>{value}</dd></div>)}</dl>
      {!detail.fresh && <p role="status">Detail nie je aktuálne overený. Nové rozhodnutia sú pozastavené.</p>}
      <h3>Približná oblasť trasy</h3><p>APPROXIMATE_0_01_DEGREE — iba zaokrúhlené oblasti, nie presný pickup ani navigačné súradnice.</p><ol>{offer.routePreview.map(point => <li key={point.position}>{point.kind}: približne {point.latitude.toFixed(2)}, {point.longitude.toFixed(2)}</li>)}</ol>
      {actionable && <>{confirmation?.offer === offer ? <div className="driver-confirm" role="region" aria-label="Potvrdenie rozhodnutia"><h3>{confirmation.kind === 'accept' ? 'Potvrďte prijatie ponuky' : 'Potvrďte odmietnutie ponuky'}</h3><p>Offer ID <code>{offer.offerId}</code></p><p>Booking ID <code>{offer.bookingId}</code></p><p>Výsledok a kapacitu potvrdí server.</p><div className="driver-actions"><button className="action" onClick={() => {
        const kind = confirmation.kind; setConfirmation(null);
        void commands.execute({ kind, accountId, driverId: profile.value!.driverId, offerId: offer.offerId, bookingId: offer.bookingId, vehicleId: offer.vehicleId, createdAt: new Date().toISOString() });
      }}>{confirmation.kind === 'accept' ? 'Potvrdiť prijatie' : 'Potvrdiť odmietnutie'}</button><button className="action action-secondary" onClick={() => setConfirmation(null)}>Späť bez rozhodnutia</button></div></div> : <div className="driver-actions"><button className="action" onClick={() => setConfirmation({ kind: 'accept', offer })}>Prijať ponuku</button><button className="action action-secondary" onClick={() => setConfirmation({ kind: 'decline', offer })}>Odmietnuť ponuku</button></div>}</>}
      {!offer.actionable && <p>Server označil ponuku ako neakčnú. Nové rozhodnutie nie je dostupné.</p>}
    </>}
  </section>;
}
