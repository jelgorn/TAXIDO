import { useEffect, useState } from "react";
import { session } from "@/lib/api/session";
import type { PaymentMethod } from "@/lib/api/payments";
import Image from "next/image";
import { RouteStops } from "./RouteControls";
import { SculptIcon } from "./PolishUI";
import { BookingSteps } from "./BookingSteps";
import { vehicles, publicVehicles } from "./RidePicker";
import type { PendingRide } from "@/features/route/pending-ride";
import { quoteMessage } from "@/lib/api/quotes";
const euros = new Intl.NumberFormat("sk-SK", { style: "currency", currency: "EUR" });
export function QuoteCheckout({ pickup, dest, state, onCalculate, onAccept, onCancel, onStep, onBook, profileMessage, onProfile }: {
  pickup: string; dest: string; state: ReturnType<PendingRide["snapshot"]>;
  onCalculate: () => void; onAccept: () => void; onCancel: () => void; onStep: (n: number) => void;
  onBook: (method: PaymentMethod) => void; profileMessage: string; onProfile: () => void;
}) {
  const intent = state.intent!, quote = state.quote;
  const binding=intent.accountId+":"+intent.generation;
  const [capability,setCapability]=useState("");
  const [selection,setSelection]=useState<{binding:string;method:PaymentMethod}>({binding:"",method:"CASH"});
  const method=selection.binding===binding && capability===binding ? selection.method : "CASH";
  useEffect(()=>{
    const abort=new AbortController(),generation=session.snapshot().generation;
    void session.get("/api/v1/payments/methods",abort.signal).then(value=>{
      if(!abort.signal.aborted && session.snapshot().generation===generation && value && typeof value==="object" && "demoCard" in value && value.demoCard===true)setCapability(binding);
    }).catch(()=>{});
    return()=>abort.abort();
  },[binding]);
  const vehicle = publicVehicles.find(v => v.category === intent.request.vehicleCategory)!;
  return <>
    <BookingSteps step={3} onStep={onStep} />
    <div className="checkout-layout">
    <section className="panel checkout-summary">
      <p className="eyebrow">Krok 3 z 3</p>
      <div className="row">
        <h2>Vaša jazda</h2>
        <button className="textbtn" onClick={() => onStep(1)}>Upraviť trasu</button>
      </div>
      <RouteStops from={pickup} to={dest} note="" />
      <div className="checkout-vehicle">
        <Image src={vehicle.image} alt={vehicle.name} width={300} height={180} />
        <div>
          <span className="pill">{vehicle.name}</span><h3>{vehicle.desc}</h3>
          <p className="small">Kategória {intent.request.vehicleCategory}. Príchod vodiča nie je overený.</p>
          <button className="textbtn" onClick={() => onStep(2)}>Zmeniť auto →</button>
        </div>
      </div>
      {quote && <div className="checkout-distance">
        <span>Overená cestná trasa <b>{new Intl.NumberFormat("sk-SK").format(quote.route.distanceMeters / 1000)} km</b></span>
        <span>Trvanie trasy <b>{new Intl.NumberFormat("sk-SK", { maximumFractionDigits: 1 }).format(quote.route.durationSeconds / 60)} min</b></span>
      </div>}
      <p className="small">Trvanie trasy nie je ETA príchodu vodiča. Cena ani dostupnosť nezaručujú prijatie alebo rezerváciu.</p>
      <button className="textbtn" onClick={onCancel}>Zrušiť zámer jazdy</button>
    </section>
    <section className="panel payment-panel">
      <p className="eyebrow">Aktuálna serverová ponuka</p>
      <h2>Overenie a odsúhlasenie ceny</h2>
      <p className="sub">Nová ponuka sa prepočíta pre váš CUSTOMER účet. Potvrdenie ceny nevytvára objednávku.</p>
      <div className="payment-total">
        <div className="row"><span>Pôvodný anonymný odhad · iba na porovnanie</span><span>{euros.format(intent.anonymous.grossTotal)}</span></div>
        <p className="small">Pôvodná platnosť do {new Date(intent.anonymous.expiresAt).toLocaleTimeString("sk-SK")}. Tento odhad sa nepoužíva na účtovanie.</p>
        {quote && <>
          <div className="row payment-grand"><b>Aktuálna cena s DPH</b><strong>{euros.format(quote.breakdown.grossTotal)}</strong></div>
          <p className="small">Ponuka platí do {new Date(quote.expiresAt).toLocaleTimeString("sk-SK")}.</p>
          <p className="note">{quote.breakdown.grossTotal !== intent.anonymous.grossTotal ? "Cena sa zmenila. Pred pokračovaním odsúhlaste novú sumu." : "Aj nezmenenú aktuálnu cenu je potrebné explicitne odsúhlasiť."}</p>
        </>}
      </div>
      <div role="status" aria-live="polite">
        {state.status === "loading" && <p>Overujeme aktuálnu cenu…</p>}
        {state.status === "expired" && <p>Platnosť ponuky vypršala. Vyžiadajte nový výpočet tlačidlom.</p>}
        {state.status === "error" && <p>{quoteMessage(state.error)}</p>}
        {state.status === "accepted" && <p>Cenu ste odsúhlasili. Jazda zatiaľ nie je objednaná.</p>}
      </div>
      {/* A double-click must not replay a fast failed paid request. */}
      <button className="btn wide" disabled={state.status === "loading" || !!quote} aria-busy={state.status === "loading"}
        onClick={event => { if (event.detail <= 1) onCalculate(); }}>
        {quote ? "Aktuálna cena je overená" : state.status === "expired" ? "Overiť cenu znova" : "Overiť aktuálnu cenu"}
      </button>
      <button className="btn wide" disabled={state.status !== "quoted"} onClick={onAccept}>Odsúhlasiť aktuálnu cenu{quote ? ` ${euros.format(quote.breakdown.grossTotal)}` : ""}</button>
      <fieldset className="payment-options"><legend>Spôsob platby</legend>
        <label className="payment-option"><input type="radio" name="real-payment" checked={method==="CASH"} onChange={()=>setSelection({binding,method:"CASH"})} />Hotovosť</label>
        {capability===binding && <label className="payment-option"><input type="radio" name="real-payment" checked={method==="CARD"} onChange={()=>setSelection({binding,method:"CARD"})} />Kartou (DEMO) · peniaze sa nestrhávajú</label>}
      </fieldset>
      {state.status === "accepted" && <button className="btn wide" onClick={event => { if (event.detail <= 1) onBook(method); }}>Vytvoriť objednávku · {method === "CARD" ? "CARD (DEMO)" : "CASH"}</button>}
      {profileMessage && <div role="status"><p>{profileMessage}</p><button className="textbtn" onClick={onProfile}>Doplniť zákaznícky profil v účte</button></div>}
      <p className="small checkout-demo">Objednávka vznikne až samostatným potvrdením. Demo karta neprevádza peniaze; neúspešná alebo neistá autorizácia blokuje priradenie vodiča. Dostupnosť vodiča nie je potvrdená.</p>
    </section>
    </div>
  </>;
}
type Props = {
  pickup: string;
  dest: string;
  car: number;
  payment: string;
  setPayment: (s: string) => void;
  pickupNote: string;
  setPickupNote: (s: string) => void;
  logged: boolean;
  onStep: (n: number) => void;
  onConfirm: () => void;
};
export function Checkout({
  pickup,
  dest,
  car,
  payment,
  setPayment,
  pickupNote,
  setPickupNote,
  logged,
  onStep,
  onConfirm,
}: Props) {
  const v = vehicles[car];
  const cash = payment.startsWith("Hotovosť");
  return (
    <>
      <BookingSteps step={3} onStep={onStep} />
      <div className="checkout-layout">
        <section className="panel checkout-summary">
          <p className="eyebrow">Krok 3 z 3</p>
          <div className="row">
            <h2>Vaša jazda</h2>
            <button className="textbtn" onClick={() => onStep(1)}>
              Upraviť trasu
            </button>
          </div>
          <RouteStops from={pickup} to={dest} note={pickupNote} />
          <label className="field">
            <span>Presné miesto nástupu / poznámka pre vodiča</span>
            <input
              value={pickupNote}
              onChange={(e) => setPickupNote(e.target.value)}
              placeholder="Napríklad: pri hlavnom vstupe"
            />
          </label>
          <div className="checkout-vehicle">
            <Image
              src={v.image}
              loading="eager"
              decoding="sync"
              alt={"Tvoje 3D auto – " + v.name}
              width={300}
              height={180}
            />
            <div>
              <span className="pill">{v.name}</span>
              <h3>{v.desc}</h3>
              <p className="small">
                {v.seats === 4 ? "4 osoby" : "6 osôb"} · Príchod približne{" "}
                {v.eta} min
              </p>
              <button className="textbtn" onClick={() => onStep(2)}>
                Zmeniť auto →
              </button>
            </div>
          </div>
          <div className="checkout-distance">
            <span>
              Odhad trasy <b>3,2 km</b>
            </span>
            <span>
              Odhad času <b>12 min</b>
            </span>
          </div>
        </section>
        <section className="panel payment-panel">
          <p className="eyebrow">Všetko pred potvrdením</p>
          <h2>Potvrdenie a platba</h2>
          <p className="sub">Vyberte si spôsob platby a skontrolujte sumu.</p>
          <fieldset className="payment-options">
            <legend>Spôsob platby</legend>
            {[
              {
                name: "Platobná karta",
                value: "Platobná karta · ukážka",
                desc: "Online platba kartou",
                icon: "card" as const,
              },
              {
                name: "Hotovosť",
                value: "Hotovosť · ukážka",
                desc: "Zaplatíte vodičovi po jazde",
                icon: "cash" as const,
              },
            ].map((m) => (
              <label
                className={
                  "payment-option " + (payment === m.value ? "chosen" : "")
                }
                key={m.value}
              >
                <input
                  type="radio"
                  name="payment"
                  value={m.value}
                  checked={payment === m.value}
                  onChange={() => setPayment(m.value)}
                />
                <span className="payment-icon" aria-hidden="true">
                  <SculptIcon kind={m.icon} />
                </span>
                <span>
                  <b>{m.name}</b>
                  <small>{m.desc}</small>
                </span>
              </label>
            ))}
          </fieldset>
          <div className="payment-total">
            <div className="row">
              <span>{v.name}</span>
              <span>{v.price} €</span>
            </div>
            <div className="row">
              <span>Spôsob platby</span>
              <span>{cash ? "Hotovosť" : "Kartou"}</span>
            </div>
            <div className="row payment-grand">
              <b>Celkom</b>
              <strong>{v.price} €</strong>
            </div>
          </div>
          <p className="small">
            {cash
              ? "Platba v hotovosti pri ukončení jazdy."
              : "V tejto ukážke sa karta nezaťažuje a nezadávate platobné údaje."}
          </p>
          <div className="note">
            {logged
              ? "✓ Prihlásenie v ukážke je dokončené."
              : "Pred finálnym potvrdením vás prevedieme prihlásením."}
          </div>
          <button className="btn wide" onClick={onConfirm}>
            {!logged
              ? "Prihlásiť sa a potvrdiť"
              : cash
                ? "Potvrdiť jazdu"
                : "Potvrdiť a zaplatiť"}
            <span>{v.price} € →</span>
          </button>
          <p className="small checkout-demo">
            Ukážka objednávky a platby. Nevzniká skutočná objednávka.
          </p>
        </section>
      </div>
    </>
  );
}
