import { useEffect, useState } from "react";
import { session } from "@/lib/api/session";
import type { PaymentMethod } from "@/lib/api/payments";
import Image from "next/image";
import { RouteStops } from "./RouteControls";
import { CardPaymentMethod } from "./CardPaymentMethod";
import { BookingSteps } from "./BookingSteps";
import { GoogleRouteAttribution } from "./GoogleRouteAttribution";
import { vehicles, publicVehicles } from "./RidePicker";
import type { PendingRide } from "@/features/route/pending-ride";
import { quoteMessage } from "@/lib/api/quotes";
const euros = new Intl.NumberFormat("sk-SK", { style: "currency", currency: "EUR" });
export function QuoteCheckout({ pickup, dest, state, onCalculate, onAccept, onCancel, onStep, onBook, checkoutMessage, profileMessage, onProfile }: {
  pickup: string; dest: string; state: ReturnType<PendingRide["snapshot"]>;
  onCalculate: () => void; onAccept: () => void; onCancel: () => void; onStep: (n: number) => void;
  onBook: (method: PaymentMethod) => void; checkoutMessage: string; profileMessage: string; onProfile: () => void;
}) {
  const intent = state.intent!, quote = state.quote;
  const {accountId,generation}=intent;
  const binding=accountId+":"+generation;
  const [capability,setCapability]=useState<{binding:string;status:"ready"|"unavailable"|"error"}|null>(null);
  const [attempt,setAttempt]=useState(0);
  const paymentStatus=capability?.binding===binding?capability.status:"checking";
  useEffect(()=>{
    if(!accountId)return;
    const abort=new AbortController();
    void session.get("/api/v1/payments/methods",abort.signal,false,accountId).then(value=>{
      if(!abort.signal.aborted && session.snapshot().generation===generation && value && typeof value==="object" && "card" in value && value.card===true && "provider" in value && value.provider==="GOPAY")setCapability({binding,status:"ready"});
      else if(!abort.signal.aborted && session.snapshot().generation===generation)setCapability({binding,status:"unavailable"});
    }).catch(()=>{if(!abort.signal.aborted && session.snapshot().generation===generation)setCapability({binding,status:"error"});});
    return()=>abort.abort();
  },[accountId,binding,generation,attempt]);
  const vehicle = publicVehicles.find(v => v.category === intent.request.vehicleCategory)!;
  return <>
    <BookingSteps step={3} onStep={onStep} />
    <div className="checkout-layout">
    <section className="panel checkout-summary">
      <div className="row">
        <h1>Skontrolujte svoju jazdu</h1>
        <button className="textbtn" onClick={() => onStep(1)}>Upraviť trasu</button>
      </div>
      <RouteStops from={pickup} to={dest} note="" />
      <div className="checkout-vehicle">
        <Image src={vehicle.image} alt={vehicle.name} width={300} height={180} />
        <div>
          <span className="pill">{vehicle.name}</span><p className="checkout-vehicle-description">{vehicle.desc}</p>
          <button className="textbtn" onClick={() => onStep(2)}>Zmeniť kategóriu</button>
        </div>
      </div>
      {quote && <div className="checkout-distance">
        <span>Trasa <b>{new Intl.NumberFormat("sk-SK").format(quote.route.distanceMeters / 1000)} km</b></span>
        <span>Dĺžka jazdy <b>{new Intl.NumberFormat("sk-SK", { maximumFractionDigits: 1 }).format(quote.route.durationSeconds / 60)} min</b></span>
        <GoogleRouteAttribution provider={quote.route.provider} />
      </div>}
      <button className="textbtn" onClick={onCancel}>Zrušiť výber</button>
    </section>
    <section className="panel payment-panel">
      <h2>Cena jazdy</h2>
      <div className="payment-total">
        {quote && quote.breakdown.grossTotal !== intent.anonymous.grossTotal && <p className="previous-price">Predchádzajúci odhad <s>{euros.format(intent.anonymous.grossTotal)}</s></p>}
        {quote && <>
          <div className="row payment-grand"><b>Cena s DPH</b><strong>{euros.format(quote.breakdown.grossTotal)}</strong></div>
          <p className="small">Ponuka platí do {new Date(quote.expiresAt).toLocaleTimeString("sk-SK")}.</p>
          {quote.breakdown.grossTotal !== intent.anonymous.grossTotal && <p className="note">Cena sa zmenila. Potvrďte novú sumu.</p>}
        </>}
      </div>
      <div role="status" aria-live="polite">
        {state.status === "loading" && <p>Overujeme aktuálnu cenu…</p>}
        {state.status === "expired" && <p>Ponuka vypršala. Overte cenu znova.</p>}
        {state.status === "error" && <p>{quoteMessage(state.error)}</p>}
        {checkoutMessage && <p>{checkoutMessage}</p>}
      </div>
      {/* A double-click must not replay a fast failed paid request. */}
      {!quote && <button className="btn wide" disabled={state.status === "loading"} aria-busy={state.status === "loading"}
        onClick={event => { if (event.detail <= 1) onCalculate(); }}>
        {state.status === "expired" ? "Overiť cenu znova" : "Overiť aktuálnu cenu"}
      </button>}
      {state.status === "quoted" && <button className="btn wide" onClick={event => { if (event.detail <= 1) onAccept(); }}>Odsúhlasiť aktuálnu cenu{quote ? ` ${euros.format(quote.breakdown.grossTotal)}` : ""}</button>}
      <div className="payment-options"><CardPaymentMethod />
        {paymentStatus === "checking" && <p role="status">Overujeme dostupnosť platby…</p>}
        {["unavailable","error"].includes(paymentStatus) && <p role="status">Platba kartou momentálne nie je dostupná. Objednávku zatiaľ nemožno dokončiť.</p>}
        {paymentStatus === "error" && <button type="button" className="textbtn" onClick={() => { setCapability(null); setAttempt(value=>value+1); }}>Skúsiť znova</button>}
      </div>
      {state.status === "accepted" && paymentStatus === "ready" && <button className="btn wide" onClick={event => { if (event.detail <= 1) onBook("CARD"); }}>Pokračovať k platbe</button>}
      {profileMessage && <div role="status"><p>{profileMessage}</p><button className="textbtn" onClick={onProfile}>Doplniť zákaznícky profil v účte</button></div>}
      <p className="small checkout-demo">Objednávka vznikne po potvrdení autorizácie karty. Vodiča následne vyhľadáme.</p>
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
  pickupNote,
  setPickupNote,
  logged,
  onStep,
}: Props) {
  const v = vehicles[car];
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
          <div className="payment-options"><CardPaymentMethod /></div>
          <div className="payment-total">
            <div className="row">
              <span>{v.name}</span>
              <span>{v.price} €</span>
            </div>
            <div className="row">
              <span>Spôsob platby</span>
              <span>Kartou cez GoPay</span>
            </div>
            <div className="row payment-grand">
              <b>Celkom</b>
              <strong>{v.price} €</strong>
            </div>
          </div>
          <p className="small">
            Platba kartou momentálne nie je dostupná. Objednávku zatiaľ nemožno dokončiť.
          </p>
          <div className="note">
            {logged
              ? "✓ Prihlásenie v ukážke je dokončené."
              : "Pred finálnym potvrdením vás prevedieme prihlásením."}
          </div>
          <p className="small checkout-demo">
          </p>
        </section>
      </div>
    </>
  );
}
