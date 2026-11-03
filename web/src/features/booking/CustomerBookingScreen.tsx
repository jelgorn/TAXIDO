"use client";
import Link from "next/link";
import { useEffect, useState, useSyncExternalStore } from "react";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { CustomerBookingList, emptyList } from "./customer-booking-list";
import { PaymentSummary } from "./PaymentSummary";
import { statusLabels } from "./booking-detail";
import { sessionMessages } from "@/lib/api/session";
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
  if(authSession.status!=="authenticated" || !authSession.identity?.roles.includes("CUSTOMER"))return <section className="panel"><h2>Moje jazdy vyžadujú CUSTOMER prihlásenie</h2><p role="status">{sessionMessages[authSession.status] || "Tento účet nemá oprávnenie CUSTOMER."}</p><button className="btn" onClick={()=>go("auth","login")}>Prihlásiť sa</button></section>;
  return <div className="customer-bookings">
    {!activeOnly && <div className="tabs" role="group" aria-label="Rozsah objednávok">
      {(["ACTIVE","HISTORY"] as const).map(scope=><button key={scope} className={state.scope===scope?"active":""} aria-pressed={state.scope===scope} onClick={()=>flow.select(scope)}>{scope==="ACTIVE"?"Aktuálne jazdy":"História jázd"}</button>)}
    </div>}
    <section className="panel" aria-busy={state.busy}>
      <h2>{state.scope==="ACTIVE"?"Aktuálne jazdy":"História jázd"}</h2>
      <p role="status" aria-live="polite">{state.message}</p>
      {state.stale && state.items.length>0 && <p className="note">Zastarané výsledky — posledný zoznam teraz nie je potvrdený serverom.</p>}
      {state.loadedAt!==null && <p className="small">Posledné úspešné načítanie: <time dateTime={new Date(state.loadedAt).toISOString()}>{new Date(state.loadedAt).toLocaleString("sk-SK")}</time></p>}
      <button className="btn outline" disabled={state.busy} onClick={()=>flow.refresh()}>Obnoviť zoznam</button>
      {!state.busy && !state.stale && !state.items.length && <p>{state.scope==="ACTIVE"?"Nemáte žiadne aktuálne objednávky.":"História objednávok je prázdna."}</p>}
      {state.items.map(item=><article className="rideitem" key={item.bookingId}>
        <div style={{minWidth:0}}><h3>{statusLabels[item.status]}</h3><p><time dateTime={item.createdAt}>{new Date(item.createdAt).toLocaleString("sk-SK")}</time> · {item.vehicleCategory}</p><p className="small">{item.paymentMethod === "CARD" ? "Karta (DEMO)" : "CASH · hotovosť"}; spôsob úhrady nepotvrdzuje zaplatenie.</p>{!state.stale && <PaymentSummary bookingId={item.bookingId} paymentMethod={item.paymentMethod} grossTotal={item.grossTotal} currency={item.currency} />}</div>
        <strong>{new Intl.NumberFormat("sk-SK",{style:"currency",currency:item.currency}).format(item.grossTotal)}</strong>
        <Link className="btn outline" href={"/moje-jazdy/"+item.bookingId} aria-label={"Detail objednávky "+item.bookingId}>Detail →</Link>
      </article>)}
      {state.nextCursor && <button className="btn" disabled={state.busy || state.stale} onClick={()=>flow.more()}>Načítať ďalšie</button>}
      {!state.stale && state.items.length>0 && !state.nextCursor && <p className="small">Koniec výsledkov tohto načítania. Zmeny medzi stránkami overíte obnovením zoznamu.</p>}
    </section>
  </div>;
}
