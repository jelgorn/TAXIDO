"use client";
import { useEffect, useState, useSyncExternalStore } from "react";
import Link from "next/link";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { BookingDetail, emptyDetail, statusLabels, terminal } from "./booking-detail";
import { assigned } from "../../lib/api/assignment";
import { PaymentSummary } from "./PaymentSummary";
import { DriverTrackingMap } from "./DriverTrackingMap";
export function BookingDetailScreen({ id }: { id: string }) {
  const { authSession, backendEnabled, go } = useExperience();
  const [flow] = useState(()=>new BookingDetail(id));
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
  if (authSession.status !== "authenticated" || !authSession.identity?.roles.includes("CUSTOMER")) return <section className="panel"><h2>Objednávka vyžaduje CUSTOMER prihlásenie</h2><p>Po prihlásení znovu otvorte túto URL. Identifikátor objednávky neposkytuje oprávnenie na prístup.</p><button className="btn" onClick={()=>go("auth","login")}>Prihlásiť sa</button></section>;
  const b = state.booking;
  return <section className="panel payment-panel">
    <Link className="textbtn" href="/moje-jazdy">Späť na moje jazdy</Link>
    <h2>Stav objednávky</h2><p role="status" aria-live="polite">{state.message}</p>
    {state.cancelUncertain && <p className="note">Výsledok storna je neistý, kým ho nepotvrdí nový GET. POST sa automaticky neopakuje.</p>}
    {b && <><h3>{statusLabels[b.status]}</h3><p>{state.stale ? "Zastaraný stav — server teraz nie je potvrdený." : "Posledný serverom overený stav."}</p>
      <dl><dt>Booking ID</dt><dd style={{overflowWrap:"anywhere"}}>{b.bookingId}</dd><dt>Serverový stav</dt><dd>{b.status}</dd>
      <dt>Cena</dt><dd>{new Intl.NumberFormat("sk-SK",{style:"currency",currency:b.price.currency}).format(b.price.grossTotal)}</dd>
      <dt>Kategória</dt><dd>{b.price.vehicleCategory}</dd><dt>Úhrada</dt><dd>{b.paymentMethod === "CARD" ? "Karta (DEMO) · bez skutočného prevodu peňazí" : "Hotovosť; tento údaj nepotvrdzuje zaplatenie."}</dd>
      <dt>Vytvorené</dt><dd>{new Date(b.createdAt).toLocaleString("sk-SK")}</dd>
      {(["arrivedAt","startedAt","completedAt","abortedAt"] as const).map(k=>b[k] && <div key={k}><dt>{{arrivedAt:"Príchod",startedAt:"Začiatok",completedAt:"Dokončenie",abortedAt:"Prevádzkové ukončenie"}[k]}</dt><dd>{new Date(b[k]!).toLocaleString("sk-SK")}</dd></div>)}</dl>
      <PaymentSummary bookingId={b.bookingId} paymentMethod={b.paymentMethod} grossTotal={b.price.grossTotal} currency={b.price.currency} />
      <p>Počet serverových bodov trasy: {b.stops.length}. Adresy ani cestná geometria nie sú v tomto detaile overené.</p>
      <ol>{b.stops.map(stop=><li key={stop.position}>{stop.kind === "PICKUP" ? "Vyzdvihnutie" : stop.kind === "DROPOFF" ? "Cieľ" : "Zastávka"}: {stop.latitude}, {stop.longitude}</li>)}</ol>
      {b.status === "SEARCHING" && <p>SEARCHING nepotvrdzuje aktívneho dispatch workera.</p>}
      {state.assignment ? <div className="note"><h3>Vodič bol priradený</h3><p>{state.assignment.vehicle.brand} · {state.assignment.vehicle.model}</p><p>Evidenčné číslo: <strong>{state.assignment.vehicle.registrationNumber}</strong></p><p>Kategória: {state.assignment.vehicle.category}</p></div> : ["ASSIGNED","ARRIVED","IN_PROGRESS"].includes(b.status) && <p>Údaje o priradenom vozidle zatiaľ nie sú dostupné.</p>}
      <p>Meno, kontakt a čas príchodu vodiča nie sú k dispozícii.</p>
      {(state.assignment || state.tracking) && <button className="btn outline" aria-pressed={state.tracking} disabled={state.busy && !state.tracking} onClick={()=>flow.setTracking(!state.tracking)}>{state.tracking?"Vypnúť sledovanie":"Sledovať vodiča"}</button>}
      {state.tracking && <section className="note" aria-label="Sledovanie vodiča"><p role="status">{state.locationMessage}</p>{state.location && state.assignment && <><h3>Posledná overená poloha vodiča</h3><p>Čas vzorky: <time dateTime={state.location.observedAt}>{new Date(state.location.observedAt).toLocaleString("sk-SK")}</time></p><p>Presnosť: {state.location.accuracyMeters} m</p></>}<p>Poloha sa obnovuje periodicky, nejde o nepretržitý pohyb ani odhad príchodu.</p>
        {assigned(b.status) && <DriverTrackingMap key={authSession.generation+":"+b.bookingId} stops={state.assignment && !state.stale ? b.stops : []} location={state.assignment && !state.stale ? state.location : null} />}
      </section>}
    </>}
    {state.loadedAt !== null && <p>Posledné úspešné načítanie: <time dateTime={new Date(state.loadedAt).toISOString()}>{new Date(state.loadedAt).toLocaleString("sk-SK")}</time></p>}
    <button className="btn outline" disabled={state.busy} onClick={()=>void flow.refresh()}>Obnoviť stav</button>
    {b?.status === "SEARCHING" && !state.stale && <button className="textbtn" disabled={state.busy} onClick={()=>flow.confirmCancel()}>Zrušiť objednávku</button>}
    {state.confirming && <div className="note" role="group" aria-label="Potvrdenie storna"><p>Naozaj chcete požiadať o zrušenie objednávky?</p><button className="textbtn" onClick={()=>flow.dismissCancel()}>Ponechať objednávku</button><button className="btn" onClick={e=>{if(e.detail<=1) void flow.cancel();}}>Áno, požiadať o zrušenie</button></div>}
    {b && terminal(b.status) && <p>Automatické obnovovanie je ukončené.</p>}
  </section>;
}
