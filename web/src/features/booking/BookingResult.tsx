"use client";
import { useExperience } from "@/features/experience/ExperienceProvider";
import Link from "next/link";
import { statusLabels } from "./booking-detail";
import { PaymentSummary } from "./PaymentSummary";
import { useEffect, useState } from "react";
const euros = new Intl.NumberFormat("sk-SK", { style: "currency", currency: "EUR" });
export function BookingResult() {
  const { bookingState: state, bookingCreation: flow, dispatchRoute, go } = useExperience();
  const busy = state.status === "creating" || state.status === "checking" || state.checking;
  const [opening, setOpening] = useState(false);
  useEffect(() => flow.watchRecovery(), [flow]);
  return <section className="panel payment-panel">
    <h1>{state.status === "confirmed" ? "Objednávka potvrdená" : busy ? "Overujeme platbu…" : "Vaša objednávka"}</h1>
    <p role="status" aria-live="polite">{state.message}</p>
    {state.checking && <p role="status">Overujeme aktuálny stav…</p>}
    {state.readError && <p role="status">{state.readError}</p>}
    {state.booking && <>
      <h2>{statusLabels[state.booking.status]}</h2>
      <Link className="btn" href={"/moje-jazdy/"+state.booking.bookingId}>Zobraziť stav objednávky</Link>
      <p className="ride-price">{euros.format(state.booking.price.grossTotal)}</p>
      <details className="ride-technical"><summary>Údaje objednávky</summary><dl><dt>Číslo objednávky</dt><dd>{state.booking.bookingId}</dd><dt>Stav objednávky</dt><dd>{statusLabels[state.booking.status]}</dd></dl></details>
      {state.booking.status === "SEARCHING" && <p className="note">Objednávka je prijatá. Vodič zatiaľ nie je priradený.</p>}
      <PaymentSummary bookingId={state.booking.bookingId} paymentMethod={state.booking.paymentMethod} grossTotal={state.booking.price.grossTotal} currency={state.booking.price.currency} />
    </>}
    {state.intent?.environment === "SANDBOX" && <p className="note">Sandbox · bez skutočnej úhrady.</p>}
    {state.intent?.mode === "GOPAY" && state.intent.gwUrl && state.status === "verifying" && <a className="btn" href={state.intent.gwUrl} rel="noreferrer" onClick={() => setOpening(true)}>{opening ? "Otvárame platobnú bránu…" : "Pokračovať k platbe"}</a>}
    {state.record && <button className="textbtn" disabled={busy || !!state.record.readAttempt} onClick={() => void flow.recover()}>Skontrolovať stav</button>}
    {(["recovery","uncertain"].includes(state.status) || state.intent?.status === "PENDING_AUTHORIZATION" && !state.intent.gwUrl) && <>
      <p className="small">Zopakujete pôvodný pokus, bez vytvorenia ďalšej objednávky.</p>
      <button className="btn wide" onClick={event => { if (event.detail <= 1) void flow.replay(); }}>Zopakovať pôvodný pokus</button>
    </>}
    {state.status === "verifying" && state.intent?.status === "UNKNOWN" && <button className="btn wide" onClick={() => void flow.reconcile()}>Overiť výsledok autorizácie</button>}
    {["confirmed","rejected","expired"].includes(state.status) && <button className="textbtn" onClick={event => { if (event.detail <= 1 && flow.finish()) { dispatchRoute({ type: "reset" }); go("ride"); } }}>Vybrať novú jazdu</button>}
  </section>;
}
