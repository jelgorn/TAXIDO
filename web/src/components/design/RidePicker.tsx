import Image from "next/image";
import { RouteFields, RouteStops } from "./RouteControls";
import { useState } from "react";
import { BookingSteps } from "./BookingSteps";
export const vehicles = [
  {
    name: "Comfort",
    desc: "Pohodlná jazda na každý deň",
    seats: 4,
    price: "7,50",
    eta: "3",
    image: "/assets/c01e00ecb6b9f2e76decc53b.webp",
    tag: "Každodenná voľba",
  },
  {
    name: "Business",
    desc: "Keď chcete cestovať vo vyššej triede",
    seats: 4,
    price: "9,20",
    eta: "5",
    image: "/assets/6351901584fcdad8b8dacaa1.webp",
    tag: "Viac komfortu",
  },
  {
    name: "XXL",
    desc: "Spolu aj s väčšou batožinou",
    seats: 6,
    price: "12,00",
    eta: "7",
    image: "/assets/50e68f11fa98c9ece6a58cdc.webp",
    tag: "Pre celú partiu",
  },
];
type Props = {
  pickup: string;
  dest: string;
  setPickup: (v: string) => void;
  setDest: (v: string) => void;
  car: number;
  setCar: (v: number) => void;
  step: number;
  onStepChange: (n: number) => void;
  onContinue: () => void;
  map: React.ReactNode;
};
export function RidePicker({
  pickup,
  dest,
  setPickup,
  setDest,
  car,
  setCar,
  step,
  onStepChange,
  onContinue,
  map,
}: Props) {
  const [error, setError] = useState("");
  const v = vehicles[car];
  function changeStep(n: number) {
    if (
      n > 1 &&
      (!pickup.trim() ||
        !dest.trim() ||
        pickup.trim().toLowerCase() === dest.trim().toLowerCase())
    ) {
      setError("Zadajte dve rozdielne miesta vyzdvihnutia a cieľa.");
      onStepChange(1);
      return;
    }
    setError("");
    if (n === 3) onContinue();
    else onStepChange(n);
  }
  return (
    <>
      <BookingSteps step={step} onStep={changeStep} canContinue={step === 2} />
      <div className={"split ride-layout step-" + step}>
        <section className={"ride-panel " + (step === 1 ? "panel" : "")}>
          {step === 1 ? (
            <>
              <p className="eyebrow">Krok 1 z 3</p>
              <h2>Kam sa dnes vyberiete?</h2>
              <p className="sub">
                Najprv miesto nástupu a cieľ. Auto si vyberiete hneď potom.
              </p>
              <form
                onSubmit={(e) => {
                  e.preventDefault();
                  changeStep(2);
                }}
              >
                <RouteFields
                  pickup={pickup}
                  dest={dest}
                  setPickup={setPickup}
                  setDest={setDest}
                  onChange={() => setError("")}
                />
                <div className="departure-choice">
                  <span className="clock-icon" aria-hidden="true">
                    ◷
                  </span>
                  <div>
                    <b>Odchod teraz</b>
                    <p>Bratislava · ukážková trasa</p>
                  </div>
                </div>
                {error && (
                  <p className="alert" role="alert">
                    {error}
                  </p>
                )}
                <button className="btn wide" type="submit">
                  Vybrať jazdu <span>2 →</span>
                </button>
              </form>
            </>
          ) : (
            <>
              <div className="ride-choice-heading">
                <div>
                  <p className="eyebrow">Krok 2 z 3</p>
                  <h2>Comfort, Business alebo XXL?</h2>
                  <p className="sub">
                    Vyberte si auto, ktoré vám dnes vyhovuje.
                  </p>
                </div>
                <button className="textbtn" onClick={() => changeStep(1)}>
                  ← Upraviť trasu
                </button>
              </div>
              <div className="route-recap">
                <RouteStops from={pickup} to={dest} />
                <div className="route-recap-meta">
                  <span>Odhad trasy · 3,2 km</span>
                  <span>Odhad času · 12 min</span>
                </div>
              </div>
              <div
                className="vehicle-options"
                role="group"
                aria-label="Vyberte kategóriu vozidla"
              >
                {vehicles.map((vehicle, i) => (
                  <button
                    key={vehicle.name}
                    className={"vehicle-option " + (car === i ? "chosen" : "")}
                    aria-pressed={car === i}
                    aria-label={"Vybrať " + vehicle.name}
                    onClick={() => setCar(i)}
                  >
                    <span className="selection-dot" aria-hidden="true">
                      {car === i ? "✓" : ""}
                    </span>
                    <span className="vehicle-tag">{vehicle.tag}</span>
                    <Image
                      src={vehicle.image}
                      loading="eager"
                      decoding="sync"
                      alt={"3D auto " + vehicle.name}
                      width={360}
                      height={230}
                    />
                    <div className="vehicle-top">
                      <span className="vehicle-name">{vehicle.name}</span>
                      <span className="vehicle-amount">{vehicle.price} €</span>
                    </div>
                    <p className="vehicle-description">{vehicle.desc}</p>
                    <div className="vehicle-bottom">
                      <span>{vehicle.seats === 4 ? "4 osoby" : "6 osôb"}</span>
                      <span>Príchod {vehicle.eta} min</span>
                    </div>
                  </button>
                ))}
              </div>
              <div className="ride-choice-footer">
                <div>
                  <span className="small">Vybraná jazda</span>
                  <b>
                    {v.name} · {v.price} €
                  </b>
                </div>
                <button className="btn" onClick={() => changeStep(3)}>
                  Potvrdenie a platba <span>3 →</span>
                </button>
              </div>
              <p className="small">
                Ceny a časy sú ukážkové. Spôsob platby si vyberiete v treťom
                kroku.
              </p>
            </>
          )}
        </section>
        <div className="ride-map">{map}</div>
      </div>
    </>
  );
}
