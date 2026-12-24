"use client";
import { Feedback } from "@/components/design/Feedback";
import { SessionUnavailable } from "@/features/experience/SessionUnavailable";
import Link from "next/link";
import { ArrowClockwise } from "@phosphor-icons/react";
import { useEffect, useState, useSyncExternalStore } from "react";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { CustomerBookingList, emptyList } from "./customer-booking-list";
import { stopLabel } from "../../lib/api/ride-detail-fields";
import type {BookingStatus} from "../../lib/api/bookings";
import { publicVehicles } from "@/components/design/RidePicker";
import { sessionMessages } from "@/lib/api/session";
const cardStatus:Record<BookingStatus,string>={SEARCHING:"Hľadáme vodiča",ASSIGNED:"Vodič priradený",ARRIVED:"Vodič na mieste",IN_PROGRESS:"Prebieha",COMPLETED:"Dokončená",CANCELLED:"Zrušená",EXPIRED:"Vypršala",ABORTED:"Ukončená",WAITING_PAYMENT:"Overujeme platbu"};
export function CustomerBookingScreen({ activeOnly = false }: { activeOnly?: boolean }) {
  const { authSession, go, router }=useExperience();
  const [flow]=useState(()=>new CustomerBookingList());
  const state=useSyncExternalStore(flow.subscribe,flow.snapshot,()=>emptyList);
  useEffect(()=>{
    const visibility=()=>flow.foreground(document.visibilityState==="visible");
    const focus=()=>{if(document.visibilityState==="visible")flow.focus();};
    visibility();const off=flow.connect();
    document.addEventListener("visibilitychange",visibility);window.addEventListener("focus",focus);
    return ()=>{off();document.removeEventListener("visibilitychange",visibility);window.removeEventListener("focus",focus);};
  },[flow]);
  useEffect(()=>{
    if (activeOnly && authSession.status === "authenticated" && authSession.identity?.roles.includes("CUSTOMER") &&
        !state.busy && !state.stale && state.scope === "ACTIVE" && !state.nextCursor && state.items.length === 1)
      router.replace("/moje-jazdy/" + state.items[0].bookingId);
  },[activeOnly,authSession,state,router]);
  if (authSession.status === "unavailable") return <SessionUnavailable />;
  if(authSession.status!=="authenticated" || !authSession.identity?.roles.includes("CUSTOMER"))return <section className="panel"><h2>Prihláste sa a pozrite si svoje jazdy</h2><p role="status">{sessionMessages[authSession.status] || "Prepnite na zákaznícky účet."}</p><button className="btn" onClick={()=>go("auth","login")}>Prihlásiť sa</button></section>;
  return <div className="customer-bookings">
    <div className="booking-toolbar">{!activeOnly && <div className="tabs" role="group" aria-label="Rozsah objednávok">
      {(["ACTIVE","HISTORY"] as const).map(scope=><button key={scope} className={state.scope===scope?"active":""} aria-pressed={state.scope===scope} onClick={()=>flow.select(scope)}>{scope==="ACTIVE"?"Aktuálne jazdy":"História jázd"}</button>)}
    </div>}<button className="textbtn booking-list-refresh" aria-label="Obnoviť zoznam" disabled={state.busy} onClick={()=>flow.refresh()}><ArrowClockwise size={20} aria-hidden="true" /><span>Obnoviť zoznam</span></button></div>
    <section className="panel" aria-label={state.scope==="ACTIVE"?"Aktuálne jazdy":"História jázd"} aria-busy={state.busy}>
      {state.message && <Feedback tone={state.stale ? "warning" : "info"}>{state.message}</Feedback>}
      {state.stale && state.items.length>0 && <p className="note">Zobrazené jazdy nemusia byť aktuálne.</p>}

      {!state.busy && !state.stale && !state.items.length && <div className="ride-empty"><h3>{state.scope==="ACTIVE"?"Momentálne nemáte aktívnu jazdu.":"História objednávok je prázdna."}</h3><Link className="btn" href="/jazda">Objednať jazdu</Link></div>}
      <div className="ride-list">{state.items.map(item=><article className="rideitem" data-active={state.scope==="ACTIVE"} key={item.bookingId}>
        <h2 className="ride-card-route"><span>{stopLabel(item.stops?.[0])}</span><span className="sr-only"> → </span><span>{stopLabel(item.stops?.at(-1))}</span></h2>
        <strong className="ride-price">{new Intl.NumberFormat("sk-SK",{style:"currency",currency:item.currency}).format(item.grossTotal)}</strong>
        <p className="ride-card-meta"><time dateTime={item.createdAt}>{new Date(item.createdAt).toLocaleString("sk-SK")}</time> · {publicVehicles.find(v=>v.category===item.vehicleCategory)?.name}</p>
        <div className="ride-card-footer"><span className="pill">{cardStatus[item.status]}</span><Link className="textbtn" href={"/moje-jazdy/"+item.bookingId} aria-label={"Detail objednávky "+item.bookingId}>Detail <span aria-hidden="true">→</span></Link></div>
      </article>)}</div>
      {state.nextCursor && <button className="btn" disabled={state.busy || state.stale} onClick={()=>flow.more()}>Načítať ďalšie</button>}
    </section>
  </div>;
}
