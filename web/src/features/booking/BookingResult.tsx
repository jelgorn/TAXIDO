"use client";
import { useExperience } from "@/features/experience/ExperienceProvider";
import Link from "next/link";
const euros = new Intl.NumberFormat("sk-SK", { style: "currency", currency: "EUR" });
export function BookingResult() {
  const { bookingState: state, bookingCreation: flow, dispatchRoute, go } = useExperience();
  const busy = state.status === "creating" || state.status === "checking";
  return <section className="panel payment-panel">
    <h2>{state.status === "confirmed" ? "Objednávka overená serverom" : "Overenie výsledku objednávky"}</h2>
    <p role="status" aria-live="polite">{state.message}</p>
    {state.booking && <>
      <Link className="btn" href={"/moje-jazdy/"+state.booking.bookingId}>Zobraziť stav objednávky</Link>
      <dl><dt>Booking ID</dt><dd style={{ overflowWrap: "anywhere" }}>{state.booking.bookingId}</dd>
        <dt>Serverový stav pri poslednom GET</dt><dd>{state.booking.status}</dd><dt>Konečná cena</dt><dd>{euros.format(state.booking.price.grossTotal)}</dd>
        <dt>Platba</dt><dd>CASH · hotovosť</dd></dl>
      {state.booking.status === "SEARCHING" && <p className="note">Stav SEARCHING nepotvrdzuje, že dispatch aktívne hľadá vodiča. Vodič zatiaľ nemusí byť priradený.</p>}
      <p className="small">Podrobnosti o vodičovi, vozidle a čase príchodu sa v tomto kroku neoverujú.</p>
    </>}
    {state.record && <button className="btn wide" disabled={busy} onClick={() => void flow.recover()}>Overiť aktuálny stav cez GET</button>}
    {["recovery","uncertain"].includes(state.status) && <>
      <p className="small">Ak čítanie výsledok nepotvrdí, môžete explicitne zopakovať iba pôvodné CASH potvrdenie s pôvodným kľúčom. Objednávka už mohla vzniknúť, aj keď quote vypršal.</p>
      <button className="btn wide" onClick={event => { if (event.detail <= 1) void flow.replay(); }}>Zopakovať pôvodné potvrdenie CASH</button>
    </>}
    {state.status === "confirmed" && <button className="textbtn" onClick={event => { if (event.detail <= 1 && flow.finish()) { dispatchRoute({ type: "reset" }); go("ride"); } }}>Začať nový samostatný výber jazdy</button>}
  </section>;
}
