"use client";
import { Feedback, FeedbackDialog } from "@/components/design/Feedback";
import { feedback } from "@/lib/feedback";
import { SessionUnavailable } from "@/features/experience/SessionUnavailable";
import { useEffect, useState, useSyncExternalStore } from "react";
import Link from "next/link";
import { ArrowRight } from "@phosphor-icons/react";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { BookingDetail, emptyDetail, statusLabels, terminal } from "./booking-detail";
import { vehicles } from "@/components/design/RidePicker";
import { assigned } from "../../lib/api/assignment";
import { DriverSearch } from "./DriverSearch";
import { PaymentSummary } from "./PaymentSummary";
import { stopLabel } from "../../lib/api/ride-detail-fields";
import { DriverTrackingMap } from "./DriverTrackingMap";
import {RideParticipants} from "./RideParticipants";
import {RideRating} from "./StarRating";
import {RideRecovery} from "./RideRecovery";
export function BookingDetailScreen({ id }: { id: string }) {
  const { authSession, backendEnabled, go, bookingCreation, bookingState } = useExperience();
  const confirmedHere = bookingState.booking?.bookingId === id;
  useEffect(() => {
    if (confirmedHere) bookingCreation.finish();
  }, [bookingCreation,confirmedHere]);
  const [flow] = useState(()=>new BookingDetail(id));
  const [paymentRead,setPaymentRead] = useState(0);
  const state = useSyncExternalStore(flow.subscribe,flow.snapshot,()=>emptyDetail);
  useEffect(()=>{
    if (!backendEnabled) return;
    const off = flow.connect();
    const visibility = () => flow.foreground(document.visibilityState === "visible");
    const focus = () => { if (document.visibilityState === "visible") flow.focus(); };
    document.addEventListener("visibilitychange",visibility); window.addEventListener("focus",focus); visibility();
    return ()=>{ off(); document.removeEventListener("visibilitychange",visibility); window.removeEventListener("focus",focus); };
  },[flow,backendEnabled]);
  if (!backendEnabled) return <section className="panel">Skutočný detail objednávky je dostupný iba v backend režime.</section>;
  if (authSession.status === "unavailable") return <SessionUnavailable />;
  if (["loading","refreshing"].includes(authSession.status) || (!state.booking && state.busy))
    return <section className="ride-skeleton" role="status">
      <span className="sr-only">Načítavame vašu jazdu.</span><i /><i /><i />
    </section>;
  if (authSession.status !== "authenticated" || !authSession.identity?.roles.includes("CUSTOMER")) return <section className="panel"><h2>Prihláste sa na zobrazenie jazdy</h2><p>Táto jazda je dostupná iba účtu, ktorý ju objednal.</p><button className="btn" onClick={()=>go("auth","login")}>Prihlásiť sa</button></section>;
  const b = state.booking;
  const point = flow.location();
  const next = b && ({
    SEARCHING: "",
    ASSIGNED: "Vodič má vašu objednávku. Sledujte stav jeho príchodu.",
    ARRIVED: "Vodič je na mieste nástupu.",
    IN_PROGRESS: "Vaša jazda práve prebieha.",
    COMPLETED: "Dorazili ste do cieľa. Ďakujeme za jazdu s TAXIDO.",
    CANCELLED: "Táto objednávka bola zrušená.",
    EXPIRED: "Jazda sa neuskutočnila. Môžete si objednať ďalšiu jazdu.",
    ABORTED: "Jazda bola predčasne ukončená.",
    WAITING_PAYMENT: ""
  })[b.status];
  const profile = b && !state.stale && b.driver && b.vehicle && (b.status === "COMPLETED" || b.status === "ABORTED" || state.assignment?.driverId === b.driver.driverId && state.assignment.vehicle.vehicleId === b.vehicle.vehicleId);
  const unstarted = b && ["CANCELLED","EXPIRED"].includes(b.status);
  const waitingForPayment = b?.status === "WAITING_PAYMENT";
  const confirmation = state.confirming && <FeedbackDialog className="ride-cancel-confirmation" label="Potvrdenie storna"
    descriptionId="ride-cancel-description" onCancel={() => flow.dismissCancel()}>
    <h2>Zrušiť objednávku?</h2>
    <p id="ride-cancel-description">{feedback.cancelRide.text}</p>
    <div className="ride-cancel-actions">
      <button className="textbtn" onClick={() => flow.dismissCancel()}>Ponechať objednávku</button>
      <button className="btn" disabled={state.busy || !flow.actionable}
        onClick={event => { if (event.detail <= 1) void flow.cancel(); }}>Áno, požiadať o zrušenie</button>
    </div>
  </FeedbackDialog>;
  if (b?.status === "SEARCHING" && !b.recovery?.replacementPending) return <DriverSearch
    key={authSession.generation+":"+b.bookingId} booking={b} state={state} flow={flow}>
    {confirmation}
  </DriverSearch>;
  return <section className="panel payment-panel ride-detail" aria-busy={state.busy}>
    <Link className="textbtn" href="/moje-jazdy">Späť na moje jazdy</Link>
    <h1>{!b ? "Stav objednávky" : b.recovery?.replacementPending ? "Vodič nie je k dispozícii" : statusLabels[b.status]}</h1>
    {b && <time dateTime={b.createdAt}>{new Date(b.createdAt).toLocaleString("sk-SK")}</time>}
    {state.message && <Feedback>{state.message}</Feedback>}
    {state.cancelUncertain && <Feedback tone="warning">Zrušenie zatiaľ nie je potvrdené. Obnovte stav jazdy.</Feedback>}
    {b && <>
      {b.status !== "COMPLETED" && next && <p className="ride-state-description">{next}</p>}
      {state.stale && <Feedback tone="warning">Zobrazený stav nemusí byť aktuálny.</Feedback>}
      <RideRecovery booking={b} state={state} flow={flow} />
      <div className="ride-detail-grid"><section aria-label="Informácie o trase"><h2>Vaša trasa</h2>
        <ol className="ride-stop-list">{b.stops.map(stop=><li key={stop.position}><strong>{stop.kind === "PICKUP" ? unstarted ? "Plánovaný nástup" : "Nástup" : stop.kind === "DROPOFF" ? unstarted || b.status === "ABORTED" ? "Plánovaný cieľ" : "Cieľ" : "Zastávka"}</strong><span>{stopLabel(stop)}</span>{stop.name && stop.formattedAddress && <small>{stop.formattedAddress}</small>}</li>)}</ol>

      </section><section aria-label="Platba za jazdu"><h2>Cena a platba</h2><p className="ride-detail-price"><strong>{new Intl.NumberFormat("sk-SK",{style:"currency",currency:b.price.currency}).format(b.price.grossTotal)}</strong></p>
        <PaymentSummary bookingId={b.bookingId} bookingStatus={b.status} refresh={paymentRead} grossTotal={b.price.grossTotal} currency={b.price.currency} />
        <p className="ride-category"><span>Kategória</span><strong>{vehicles.find(v=>v.category===b.price.vehicleCategory)?.name}</strong></p>
      </section></div>
      {assigned(b.status) && (!state.assignment || state.stale) && <p>Údaje o priradenom vozidle zatiaľ nie sú dostupné.</p>}
      {!state.stale && !b.vehicle && state.assignment && <RideParticipants vehicle={state.assignment.vehicle} />}
      {profile && b.driver && b.vehicle && <RideParticipants key={authSession.generation+":"+b.bookingId} driver={b.driver} vehicle={b.vehicle} />}
      {b.status === "COMPLETED" && b.driver && b.vehicle && <RideRating key={authSession.generation+":"+b.bookingId} rating={b.rating} status={state.ratingState} busy={state.busy} stale={state.stale} onSubmit={stars=>flow.rate(stars)} />}
      {flow.canTrack && (state.assignment && !state.stale || state.tracking) && <button className="btn outline" aria-pressed={state.tracking} disabled={state.busy && !state.tracking} onClick={()=>flow.setTracking(!state.tracking)}>{state.tracking?"Vypnúť sledovanie":"Sledovať vodiča"}</button>}
      {b.status === "COMPLETED" && b.stops.every(stop => stop.latitude !== null) &&
        <DriverTrackingMap key={authSession.generation+":"+b.bookingId+":completed"} stops={b.stops} location={null} history geometry={b.routeGeometry} />}
      {state.tracking && <section className="note" aria-label="Sledovanie vodiča"><p role="status">{state.locationMessage}</p>{point && state.assignment && !state.busy && !state.stale && <><h3>Poloha vodiča</h3><details><summary>Podrobnosti polohy</summary><p>Čas vzorky: <time dateTime={point.observedAt}>{new Date(point.observedAt).toLocaleString("sk-SK")}</time></p><p>Presnosť: {point.accuracyMeters} m</p></details></>}
        {assigned(b.status) && <DriverTrackingMap key={authSession.generation+":"+b.bookingId} stops={state.assignment && !state.stale ? b.stops : []} location={state.assignment && !state.stale && !state.busy ? point : null} />}
      </section>}
      <Link className="textbtn ride-detail-help" href="/pomoc">Pomoc s touto jazdou <ArrowRight size={20} weight="bold" aria-hidden="true" /></Link>
      <details className="ride-technical"><summary>Údaje objednávky</summary>
      <section className="ride-timeline"><h2>Priebeh jazdy</h2><ol>{(["createdAt","arrivedAt","startedAt","completedAt","abortedAt"] as const).map(k=>b[k] && <li key={k}><strong>{{createdAt:"Objednávka vytvorená",arrivedAt:"Vodič dorazil",startedAt:"Začiatok jazdy",completedAt:"Jazda dokončená",abortedAt:"Jazda ukončená"}[k]}</strong><time dateTime={b[k]}>{new Date(b[k]!).toLocaleString("sk-SK")}</time></li>)}</ol></section>
      <dl><dt>Číslo objednávky</dt><dd>{b.bookingId}</dd><dt>Stav objednávky</dt><dd>{statusLabels[b.status]}</dd></dl><ol>{b.stops.map(stop=><li key={stop.position}>{stop.kind === "PICKUP" ? "Vyzdvihnutie" : stop.kind === "DROPOFF" ? "Cieľ" : "Zastávka"}: {stopLabel(stop)}</li>)}</ol>
      {b.stops.some(stop=>stop.formattedAddress && stop.verification === "UNVERIFIED") && <p>Adresy z výberu zákazníka nie sú serverom overené.</p>}
      {state.loadedAt !== null && <p className="small">Aktualizované <time dateTime={new Date(state.loadedAt).toISOString()}>{new Date(state.loadedAt).toLocaleString("sk-SK")}</time></p>}
      </details>
    </>}
    <div className="ride-detail-actions"><button className={waitingForPayment ? "btn" : "btn outline"} disabled={state.busy} onClick={()=>{ setPaymentRead(v=>v+1); void flow.refresh(); }}>Obnoviť stav</button>
    {b && terminal(b.status) && !waitingForPayment && <Link className="btn" href="/jazda">Objednať ďalšiu jazdu</Link>}</div>
    {confirmation}
  </section>;
}
