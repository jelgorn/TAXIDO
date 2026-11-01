import Image from "next/image";
import { RouteStops } from "./RouteControls";
import { SculptIcon } from "./PolishUI";
import { BookingSteps } from "./BookingSteps";
import { vehicles } from "./RidePicker";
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
