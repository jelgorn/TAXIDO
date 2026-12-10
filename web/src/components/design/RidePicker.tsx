import Image from "next/image";
import { RouteFields, RouteStops } from "./RouteControls";
import { useEffect, useRef, useState } from "react";
import { BookingSteps } from "./BookingSteps";
import { GoogleRouteAttribution } from "./GoogleRouteAttribution";
import { availabilityLabel, rideOptionsMessage, type RideCategory } from "@/lib/api/ride-options";
import { initialEstimate, type EstimateState } from "@/features/route/ride-options";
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
export const publicVehicles = [
  { category: "ECONOMY", name: "Comfort", desc: vehicles[0].desc, image: vehicles[0].image, tag: vehicles[0].tag },
  { category: "BUSINESS", name: "Business", desc: vehicles[1].desc, image: vehicles[1].image, tag: vehicles[1].tag },
  { category: "FIRST_CLASS", name: "First Class", desc: "Najvyššia trieda vozidla", image: vehicles[1].image, tag: "First Class" },
  { category: "XX7", name: "XXL", desc: vehicles[2].desc, image: vehicles[2].image, tag: vehicles[2].tag },
] satisfies { category: RideCategory; name: string; desc: string; image: string; tag: string }[];
const euros = new Intl.NumberFormat("sk-SK", { style: "currency", currency: "EUR" });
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
  backendEnabled?: boolean;
  verifiedRoute?: boolean;
  routeTools?: React.ReactNode;
  routeInputs?: { pickup: React.ReactNode; dest: React.ReactNode };
  onSwap?: () => void;
  estimate?: EstimateState;
  onRequestPrices?: () => void;
  onSelectCategory?: (category: RideCategory) => void;
  logged?: boolean;
};
export function RidePicker({
  pickup,
  dest,
  setPickup,
  setDest,
  car,
  setCar,
  step: requestedStep,
  onStepChange,
  onContinue,
  map,
  backendEnabled = false,
  verifiedRoute = false,
  routeTools,
  routeInputs,
  onSwap,
  estimate = initialEstimate,
  onRequestPrices,
  onSelectCategory,
  logged = false,
}: Props) {
  const step = backendEnabled && !verifiedRoute ? 1 : requestedStep;
  const [error, setError] = useState("");
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => { heading.current?.focus({ preventScroll: true }); }, [step]);
  const v = vehicles[car];
  const result = estimate.status === "ready" ? estimate.result : null;
  const selected = result?.categories.find(option => option.category === estimate.selected && option.grossTotal !== null);
  const choices = backendEnabled ? publicVehicles : vehicles;
  function changeStep(n: number) {
    if (n === step) return;
    if (
      n > 1 &&
      (backendEnabled ? !verifiedRoute : !pickup.trim() ||
        !dest.trim() ||
        pickup.trim().toLowerCase() === dest.trim().toLowerCase())
    ) {
      setError(backendEnabled ? "Vyberte dve rozdielne miesta z výsledkov vyhľadávania alebo na mape." : "Zadajte dve rozdielne miesta vyzdvihnutia a cieľa.");
      onStepChange(1);
      return;
    }
    setError("");
    if (backendEnabled && n === 3 && !selected) return;
    if (n === 3) onContinue();
    else onStepChange(n);
  }
  return (
    <>
      <BookingSteps step={step} onStep={changeStep} canContinue={!backendEnabled && step === 2} />
      <div className={"split ride-layout step-" + step + (backendEnabled ? " real-route" : "")}>
        <section className={"ride-panel " + (step === 1 ? "panel" : "")}>
          {step === 1 ? (
            <>
              <p className="eyebrow">Krok 1 z 3</p>
              <h1 ref={heading} tabIndex={-1}>Kam vás odvezieme?</h1>

              <form
                onSubmit={(e) => {
                  e.preventDefault();
                  changeStep(2);
                }}
              >
                <RouteFields
                  pickupInput={routeInputs?.pickup}
                  destInput={routeInputs?.dest}
                  pickup={pickup}
                  dest={dest}
                  setPickup={setPickup}
                  setDest={setDest}
                  onChange={() => setError("")}
                  onSwap={onSwap}
                  suggestions={!backendEnabled}
                />
                {routeTools}
                <div className="departure-choice">
                  <span className="clock-icon" aria-hidden="true">
                    ◷
                  </span>
                  <div>
                    <b>Odchod teraz</b>
                    {!backendEnabled && <p>Bratislava · ukážková trasa</p>}
                  </div>
                </div>
                {error && (
                  <p className="alert" role="alert">
                    {error}
                  </p>
                )}
                <button className="btn wide" type="submit" disabled={backendEnabled && !verifiedRoute}>
                  Zobraziť jazdy <span aria-hidden="true">→</span>
                </button>
              </form>
            </>
          ) : (
            <>
              <div className="ride-choice-heading">
                <div>
                  <p className="eyebrow">Krok 2 z 3</p>
                  <h1 ref={heading} tabIndex={-1}>Vyberte si jazdu</h1>
                  <p className="sub">
                    {backendEnabled ? "Vyberte vozidlo, ktoré vám vyhovuje." : "Vyberte si auto, ktoré vám dnes vyhovuje."}
                  </p>
                </div>
                <button className="textbtn" onClick={() => changeStep(1)}>
                  ← Upraviť trasu
                </button>
              </div>
              <div className="route-recap">
                <RouteStops from={pickup} to={dest} />
                <div className="route-recap-meta">
                  <span>{backendEnabled ? result ? `Trasa · ${(result.route.distanceMeters / 1000).toLocaleString("sk-SK", { maximumFractionDigits: 2 })} km` : "Vzdialenosť nie je overená" : "Odhad trasy · 3,2 km"}</span>
                  <span>{backendEnabled ? result ? `Dĺžka jazdy · ${(result.route.durationSeconds / 60).toLocaleString("sk-SK", { maximumFractionDigits: 1 })} min` : "Čas jazdy nie je overený" : "Odhad času · 12 min"}</span>
                  {backendEnabled && <GoogleRouteAttribution provider={result?.route.provider} />}
                </div>
              </div>
              {backendEnabled && <div>
                <button type="button" className="textbtn price-refresh" disabled={estimate.status === "loading"} onClick={onRequestPrices}>
                  {estimate.status === "loading" ? "Počítame ceny…" : result ? "Obnoviť odhad ceny" : "Vypočítať cenu"}
                </button>
                <p className="small" role={estimate.status === "error" ? "alert" : "status"}>
                  {estimate.status === "error" ? rideOptionsMessage(estimate.error) : estimate.status === "expired" ? "Odhad vypršal. Na nový výpočet kliknite na Vypočítať cenu."
                    : estimate.status === "loading" ? "Počítame cenu jazdy…"
                    : result ? `Odhad platí do ${new Date(result.expiresAt).toLocaleTimeString("sk-SK")}. ${result.categories.every(option => option.grossTotal === null) ? "Pre túto trasu nie je dostupná cena." : ""}`
                    : "Zobrazte jazdy alebo vypočítajte ceny tlačidlom."}
                </p>
              </div>}
              <div
                className="vehicle-options"
                role="group"
                aria-label="Vyberte kategóriu vozidla"
                aria-busy={backendEnabled && estimate.status === "loading"}
              >
                {choices.map((vehicle, i) => {
                  const category = publicVehicles[i]?.category;
                  const option = result?.categories.find(option => option.category === category);
                  const chosen = backendEnabled ? selected?.category === category : car === i;
                  return (
                  <button
                    key={vehicle.name}
                    className={"vehicle-option " + (chosen ? "chosen" : "")}
                    aria-pressed={chosen}
                    aria-label={"Vybrať " + vehicle.name}
                    aria-describedby={backendEnabled ? `ride-price-${category} ride-availability-${category}` : undefined}
                    disabled={backendEnabled && (!option || option.grossTotal === null)}
                    onClick={() => backendEnabled ? onSelectCategory?.(category) : setCar(i)}
                  >
                    <span className="selection-dot" aria-hidden="true">
                      {chosen ? "✓" : ""}
                    </span>

                    <Image
                      src={vehicle.image}
                      loading="eager"
                      decoding="sync"
                      alt=""
                      width={360}
                      height={230}
                    />
                    <div className="vehicle-top">
                      <span className="vehicle-name">{vehicle.name}</span>
                      <span className={"vehicle-amount" + (backendEnabled && option?.grossTotal == null ? " price-unavailable" : "")} id={backendEnabled ? `ride-price-${category}` : undefined}>{backendEnabled ? option?.grossTotal != null ? euros.format(option.grossTotal) : estimate.status === "loading" ? "Načítava sa…" : "Cena nie je dostupná" : `${vehicles[i].price} €`}</span>
                    </div>
                    <p className="vehicle-description">{vehicle.desc}</p>
                    <div className="vehicle-bottom sr-only">
                      <span id={backendEnabled ? `ride-availability-${category}` : undefined}>{backendEnabled ? option ? `Pri výpočte: ${availabilityLabel[option.availability]}` : "Dostupnosť nie je overená" : vehicles[i].seats === 4 ? "4 osoby" : "6 osôb"}</span>
                      <span>{backendEnabled ? "Príchod vodiča nie je overený" : `Príchod ${vehicles[i].eta} min`}</span>
                    </div>
                  </button>
                ); })}
              </div>
              {backendEnabled && selected && <p className="small" role="status">{availabilityLabel[selected.availability]}</p>}
              <div className="ride-choice-footer">
                <div>
                  <span className="small">Vybraná jazda</span>
                  <b>
                    {backendEnabled ? selected ? `${publicVehicles.find(vehicle => vehicle.category === selected.category)?.name} · ${euros.format(selected.grossTotal!)}` : "Vyberte kategóriu s platným odhadom" : `${v.name} · ${v.price} €`}
                  </b>
                </div>
                <button className="btn" disabled={backendEnabled && !selected} onClick={() => changeStep(3)}>
                    {backendEnabled ? logged ? "Pokračovať" : "Pokračovať na prihlásenie" : "Potvrdenie a platba"} <span>3 →</span>
                </button>
              </div>
              <p className="small">
                {backendEnabled ? "Odhad ceny. Objednávku potvrdíte v ďalšom kroku." : "Ceny a časy sú ukážkové. Spôsob platby si vyberiete v treťom kroku."}
              </p>
            </>
          )}
        </section>
        <div className="ride-map" id="route-map">{map}</div>
      </div>
    </>
  );
}
