import { useEffect, useState } from "react";
import Link from "next/link";
import { session } from "@/lib/api/session";
import type { PaymentMethod } from "@/lib/api/payments";
import Image from "next/image";
import { Feedback } from "./Feedback";
import { feedback } from "../../lib/feedback";
import { RouteStops } from "./RouteControls";
import { CardPaymentMethod } from "./CardPaymentMethod";
import { BookingSteps } from "./BookingSteps";
import { GoogleRouteAttribution } from "./GoogleRouteAttribution";
import { OfferValidity } from "./OfferValidity";
import { vehicles, publicVehicles } from "./RidePicker";
import type { PendingRide } from "@/features/route/pending-ride";
import { quoteMessage } from "@/lib/api/quotes";
const euros = new Intl.NumberFormat("sk-SK", { style: "currency", currency: "EUR" });
const euroDifference = new Intl.NumberFormat("sk-SK", { style: "currency", currency: "EUR", signDisplay: "always" });
function GatewayOpening() {
  const [slow, setSlow] = useState(false);
  useEffect(() => {
    const timer = setTimeout(() => setSlow(true), 8_000);
    return () => clearTimeout(timer);
  }, []);
  return <>
      <button disabled aria-busy="true" className="btn wide gateway-opening">
        <span aria-hidden="true" className="flow-spinner" />Otvárame platobnú bránu
      </button>
      {slow && <p role="status">Otvorenie trvá dlhšie. Platbu neopakujte. <Link className="textbtn" href="/pomoc">Pomoc s platbou</Link></p>}
  </>;
}
export function QuoteCheckout({ opening, pickup, dest, state, onCalculate, onAccept, onStep, onBook, checkoutMessage, profileMessage, onProfile }: {
  opening: boolean; pickup: React.ReactNode; dest: React.ReactNode; state: ReturnType<PendingRide["snapshot"]>;
  onCalculate: () => void; onAccept: () => void; onStep: (n: number) => void;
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
  const gross = quote?.breakdown.grossTotal;
  const changed = gross !== undefined && gross !== intent.anonymous.grossTotal;
  const price = gross === undefined ? null : euros.format(gross);
  const cardReady = paymentStatus === "ready";
  return <>
    <div className="checkout-layout quote-checkout">
    <section inert={opening} className="panel checkout-summary">
      <div className="row">
        <h1>Vaša jazda</h1>
        <button disabled={opening} className="textbtn" onClick={() => onStep(1)}>Upraviť trasu</button>
      </div>
      <RouteStops from={pickup} to={dest} note="" />
      {!!intent.request.stops?.length && <p className="small">Zastávky po trase · {intent.request.stops.length}</p>}
      <div className="checkout-vehicle">
        <Image src={vehicle.image} alt="" width={600} height={400} unoptimized />
        <b>{vehicle.name}</b>
        <button disabled={opening} className="textbtn" onClick={() => onStep(2)}>Zmeniť kategóriu</button>
      </div>
      {quote && <div className="checkout-distance">
        {quote.route.distanceMeters !== null && <span><span className="sr-only">Dĺžka trasy </span><b>{new Intl.NumberFormat("sk-SK").format(quote.route.distanceMeters / 1000)} km</b></span>}
        {quote.route.durationSeconds !== null && <span><span className="sr-only">Čas jazdy </span><b>{new Intl.NumberFormat("sk-SK", { maximumFractionDigits: 1 }).format(quote.route.durationSeconds / 60)} min</b></span>}
        <GoogleRouteAttribution provider={quote.route.provider} />
      </div>}
    </section>
    <section className="panel payment-panel">
      <div className="payment-total">
        <div className="row payment-grand">
          <h2>{price ? changed ? "Nová cena s DPH" : "Overená cena s DPH" : intent.anonymous.verified ? "Predchádzajúca cena" : "Odhad jazdy"}</h2>
          <strong id="verified-ride-price">{price ?? euros.format(intent.anonymous.grossTotal)}</strong>
        </div>
        {quote && state.validUntil !== undefined && <OfferValidity key={state.validUntil} validUntil={state.validUntil} label="Ponuka" />}
        {quote && changed && <section className="price-change" aria-label="Porovnanie ceny">
            {state.status === "quoted" && <h3>Cena jazdy sa zmenila.</h3>}
            <dl>
              <div><dt>{intent.anonymous.verified ? "Predchádzajúca cena" : "Predchádzajúci odhad"}</dt><dd>{euros.format(intent.anonymous.grossTotal)}</dd></div>
              <div><dt>Rozdiel</dt><dd>{euroDifference.format(quote.breakdown.grossTotal - intent.anonymous.grossTotal)}</dd></div>
            </dl>
          </section>}
      </div>
      <div role="status" aria-live="polite">
        {changed && <span className="sr-only">Cena jazdy sa zmenila. Nová cena je {price}.</span>}
        {state.status === "loading" && <p>Overujeme aktuálnu cenu…</p>}
        {opening && <span className="sr-only">Otvárame platobnú bránu</span>}
        {!opening && state.status === "expired" && <p>Ponuka vypršala. Overte cenu znova.</p>}
      </div>
      {state.status === "error" && <Feedback tone="error" urgent>{quoteMessage(state.error)}</Feedback>}
      {checkoutMessage && <Feedback tone="warning">{checkoutMessage}</Feedback>}
      <fieldset disabled={opening} className="payment-options">
        <legend>Spôsob platby</legend>
        <label className="payment-choice">
          <input className="sr-only" type="radio" name="payment-method" value="CARD" checked={cardReady} disabled={!cardReady}
            aria-label="Platba kartou" aria-describedby={cardReady ? "checkout-card-description" : "checkout-card-description checkout-method-status"} readOnly />
          <CardPaymentMethod descriptionId="checkout-card-description" />
          <span className="selection-dot" aria-hidden="true">{cardReady ? "✓" : ""}</span>
        </label>
        {paymentStatus === "checking" ? <Feedback id="checkout-method-status">Overujeme dostupnosť platby…</Feedback>
          : !cardReady && <Feedback id="checkout-method-status" message={feedback.paymentUnavailable} />}
        {paymentStatus === "error" && <button type="button" className={state.status === "accepted" ? "btn wide" : "textbtn"}
          onClick={() => { setCapability(null); setAttempt(value => value + 1); }}>Skúsiť znova</button>}
      </fieldset>
      {/* A double-click must not replay a fast failed paid request. */}
      {!opening && !quote && <button className="btn wide" disabled={state.status === "loading"} aria-busy={state.status === "loading"}
        onClick={event => { if (event.detail <= 1) onCalculate(); }}>
        {state.status === "expired" ? "Overiť cenu znova" : "Overiť aktuálnu cenu"}
      </button>}
      {!opening && state.status === "quoted" && <button className="btn wide" onClick={event => { if (event.detail <= 1) onAccept(); }}>Odsúhlasiť aktuálnu cenu{quote ? ` ${euros.format(quote.breakdown.grossTotal)}` : ""}</button>}
      {opening && <GatewayOpening />}
      {!opening && state.status === "accepted" && cardReady && !profileMessage && <button className="btn wide"
        aria-describedby="verified-ride-price" onClick={event => { if (event.detail <= 1) onBook("CARD"); }}>Pokračovať k platbe</button>}
      {!opening && !quote && !cardReady && paymentStatus !== "checking" && <p className="small">Cenu môžete overiť aj počas výpadku platby.</p>}
      {profileMessage && <><Feedback tone="warning">{profileMessage}</Feedback><button className={state.status === "accepted" ? "btn wide" : "textbtn"}
        onClick={onProfile}>Doplniť zákaznícky profil v účte</button></>}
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
              width={600}
              height={400}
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
