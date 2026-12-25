import Image from "next/image";
import { ArrowRight, Clock } from "@phosphor-icons/react";
import { Feedback } from "./Feedback";
import { RouteFields, RouteStops } from "./RouteControls";
import { useEffect, useRef, useState } from "react";
import { BookingSteps } from "./BookingSteps";
import { GoogleRouteAttribution } from "./GoogleRouteAttribution";
import { OfferValidity } from "./OfferValidity";
import { availabilityLabel, rideOptionsMessage, type RideCategory } from "@/lib/api/ride-options";
import { initialEstimate, type EstimateState } from "@/features/route/ride-options";
import { feedback } from "@/lib/feedback";
export const vehicles = [
  {
    name: "Economy",
    desc: "Pohodlná jazda na každý deň",
    seats: 4,
    price: "7,50",
    eta: "3",
    image: "/assets/vehicle-economy-v2.webp",
    tag: "Každodenná voľba",
  },
  {
    name: "Business",
    desc: "Keď chcete cestovať vo vyššej triede",
    seats: 4,
    price: "9,20",
    eta: "5",
    image: "/assets/vehicle-business-v2.webp",
    tag: "Viac komfortu",
  },
  {
    name: "XXL",
    desc: "Spolu aj s väčšou batožinou",
    seats: 6,
    price: "12,00",
    eta: "7",
    image: "/assets/vehicle-xxl-v2.webp",
    tag: "Pre celú partiu",
  },
];
export const publicVehicles = [
  { category: "ECONOMY", name: "Economy", desc: vehicles[0].desc, image: vehicles[0].image, tag: vehicles[0].tag },
  { category: "BUSINESS", name: "Business", desc: vehicles[1].desc, image: vehicles[1].image, tag: vehicles[1].tag },
  { category: "FIRST_CLASS", name: "First Class", desc: "Najvyššia trieda vozidla", image: "/assets/vehicle-first-class-v2.webp", tag: "First Class" },
  { category: "XXL", name: "XXL", desc: vehicles[2].desc, image: vehicles[2].image, tag: vehicles[2].tag },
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
  onCancelAddress?: (field: "pickup" | "dest") => void;
  pickupActions?: React.ReactNode;
  destActions?: React.ReactNode;
  routeHint?: string;
  searchNotice?: string;
  routeInputs?: { pickup: React.ReactNode; dest: React.ReactNode };
  onSwap?: () => void;
  estimate?: EstimateState;
  onRequestPrices?: () => void;
  onSelectCategory?: (category: RideCategory) => void;
  logged?: boolean;
  paymentLocked?: boolean;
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
  pickupActions,
  onCancelAddress,
  destActions,
  routeHint,
  searchNotice,
  routeInputs,
  onSwap,
  estimate = initialEstimate,
  onRequestPrices,
  onSelectCategory,
  logged = false,
  paymentLocked = false,
}: Props) {
  const step = backendEnabled ? 2 : requestedStep;
  const showOffers = backendEnabled && logged && verifiedRoute;
  const showActions = showOffers && (estimate.status === "ready" || estimate.status === "expired");
  const [error, setError] = useState("");
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => { heading.current?.focus({ preventScroll: true }); }, [step]);
  const actionPanel = useRef<HTMLElement>(null);
  useEffect(() => {
    const panel = actionPanel.current;
    if (!showActions || !panel) return;
    const root = document.documentElement;
    const update = () => root.style.setProperty("--booking-action-height", `${panel.offsetHeight}px`);
    const observer = new ResizeObserver(update);
    observer.observe(panel);
    update();
    return () => { observer.disconnect(); root.style.removeProperty("--booking-action-height"); };
  }, [showActions]);
  const v = vehicles[car];
  const result = estimate.status === "ready" ? estimate.result : null;
  const selected = result?.categories.find(option => option.category === estimate.selected && option.grossTotal !== null);
  const choices = backendEnabled ? publicVehicles : vehicles;
  const expired = estimate.status === "expired";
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
    if (backendEnabled && n === 3 && (!selected || paymentLocked)) return;
    if (n === 3) onContinue();
    else onStepChange(n);
  }
  const routeForm = (backendEnabled || step === 1) && <section className="ride-panel panel route-form-panel">
              <h1 ref={heading} tabIndex={-1}>Kam vás odvezieme?</h1>
              <form
                onSubmit={(e) => {
                  e.preventDefault();
                  if (!backendEnabled) changeStep(2);
                  else if (!logged) onStepChange(2);
                }}
              >
                <fieldset disabled={paymentLocked} className="route-form-fields">
                <RouteFields
                  pickupInput={routeInputs?.pickup}
                  destInput={routeInputs?.dest}
                  pickupActions={pickupActions}
                  onCancelAddress={onCancelAddress}
                  destActions={destActions}
                  pickup={pickup}
                  dest={dest}
                  setPickup={setPickup}
                  setDest={setDest}
                  onChange={() => setError("")}
                  onSwap={onSwap}
                  suggestions={!backendEnabled}
                />
                </fieldset>
                {searchNotice && <Feedback tone="error">{searchNotice}</Feedback>}
                {backendEnabled ? <p className="small route-departure">Odchod teraz</p> : <div className="departure-choice">
                  <span className="clock-icon" aria-hidden="true">
                    <Clock size={22} />
                  </span>
                  <div>
                    <b>Odchod teraz</b>
                    <p>Ukážková trasa</p>
                  </div>
                </div>}
                {routeHint && <p id="route-confirmation-hint" className="small route-hint" role="status">{routeHint}</p>}
                {error && (
                  <Feedback tone="error" urgent>{error}</Feedback>
                )}
                {(!backendEnabled || !logged) && <button className="btn wide" type="submit" disabled={backendEnabled && (!verifiedRoute || paymentLocked)}
                  onClick={event => { if (backendEnabled && event.detail > 1) event.preventDefault(); }}
                  aria-describedby={routeHint ? "route-confirmation-hint" : undefined}>
                  {backendEnabled ? "Zobraziť ceny" : "Zobraziť jazdy"} <ArrowRight size={20} weight="bold" aria-hidden="true" />
                </button>}
              </form>
            </section>;
  return (
    <>
      {!backendEnabled && <BookingSteps step={step} onStep={changeStep} canContinue={step === 2} />}
      <div className={backendEnabled ? "booking-flow" : undefined}>
      <div className={"split ride-layout step-" + step + (backendEnabled ? " real-route unified-ride" : "")}>
        {routeForm}
        {backendEnabled && <div className="ride-map" id="route-map">{map}</div>}
        {(showOffers || !backendEnabled && step === 2) && <section className="ride-panel ride-offers">
            <>
              {backendEnabled ? <h2>Vyberte si jazdu</h2> : <div className="ride-choice-heading">
                <div>
                  <h1 ref={heading} tabIndex={-1}>Vyberte si jazdu</h1>
                </div>
                <button className="textbtn" onClick={() => changeStep(1)}>
                  ← Upraviť trasu
                </button>
              </div>}
              {(!backendEnabled || result) && <div className="route-recap">
                {!backendEnabled && <RouteStops from={pickup} to={dest} />}
                <div className="route-recap-meta">
                  {backendEnabled ? result && <>
                    <span>{(result.route.distanceMeters / 1000).toLocaleString("sk-SK", { maximumFractionDigits: 2 })} km · približne {Math.max(1, Math.round(result.route.durationSeconds / 60))} min jazdy</span>
                    <GoogleRouteAttribution provider={result.route.provider} />
                  </> : <><span>Odhad trasy · 3,2 km</span><span>Odhad času · 12 min</span></>}
                </div>
              </div>}
              {backendEnabled && !result && !expired && <div>
                {estimate.status === "error" ? <Feedback tone="error" urgent
                  action={{ label: feedback.route.action!, run: () => onRequestPrices?.() }}>{rideOptionsMessage(estimate.error)}</Feedback>
                : <p role="status">Počítame trasu a ceny…</p>}
              </div>}
              {result?.categories.every(option => option.grossTotal === null) && <p className="small" role="status">Pre túto trasu nie je dostupná cena.</p>}
              {(!backendEnabled || result) && <div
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
                    disabled={backendEnabled && (paymentLocked || !option || option.grossTotal === null)}
                    onFocus={backendEnabled ? event => {
                      const card = event.currentTarget;
                      const panel = actionPanel.current;
                      if (panel && getComputedStyle(panel).position === "sticky" && card.matches(":focus-visible")
                        && card.getBoundingClientRect().bottom > panel.getBoundingClientRect().top) card.scrollIntoView({ block: "center" });
                    } : undefined}
                    onClick={() => backendEnabled ? onSelectCategory?.(category) : setCar(i)}
                  >
                    {!backendEnabled && <span className="selection-dot" aria-hidden="true">{chosen ? "✓" : ""}</span>}

                    <Image
                      src={vehicle.image}
                      unoptimized={backendEnabled}
                      loading="eager"
                      decoding="sync"
                      alt=""
                      width={600}
                      height={400}
                    />
                    <div className="vehicle-top">
                      <span className="vehicle-name">{vehicle.name}</span>
                      {backendEnabled ? <><p className="vehicle-description">{vehicle.desc}</p>
                        {option && <span className="vehicle-availability" id={`ride-availability-${category}`}>{availabilityLabel[option.availability]}</span>}
                      </> : <span className="vehicle-amount">{`${vehicles[i].price} €`}</span>}
                    </div>
                    {backendEnabled ? <div className="vehicle-fare">
                      <span className="selection-dot" aria-hidden="true">{chosen ? "✓" : ""}</span>
                      <span className={"vehicle-amount" + (option?.grossTotal == null ? " price-unavailable" : "")} id={`ride-price-${category}`}>{option?.grossTotal != null ? euros.format(option.grossTotal) : estimate.status === "loading" ? "Načítava sa…" : "Cena nie je dostupná"}</span>
                    </div> : <p className="vehicle-description">{vehicle.desc}</p>}
                    {!backendEnabled && <div className="vehicle-bottom sr-only">
                      <span>{vehicles[i].seats === 4 ? "4 osoby" : "6 osôb"}</span>
                      <span>{`Príchod ${vehicles[i].eta} min`}</span>
                    </div>}
                  </button>
                ); })}
              </div>}
              {!backendEnabled && <><div className="ride-choice-footer">
                <div>
                  <span className="small">Vybraná jazda</span>
                  <b>
                    {`${v.name} · ${v.price} €`}
                  </b>
                </div>
                <button className="btn" onClick={() => changeStep(3)}>
                    Potvrdenie a platba <ArrowRight size={20} weight="bold" aria-hidden="true" />
                </button>
              </div>
              <p className="small">
                Ceny a časy sú ukážkové. Spôsob platby si vyberiete v treťom kroku.
              </p>
              </>}
            </>
        </section>}
        {!backendEnabled && <div className="ride-map" id="route-map">{map}</div>}
        {showActions && <section ref={actionPanel} className="ride-choice-footer booking-selection-actions" aria-label="Pokračovanie objednávky">
          {expired ? <>
            <p role="status">Platnosť odhadu vypršala.</p>
            <button type="button" className="btn" onClick={event => { if (event.detail <= 1) onRequestPrices?.(); }}>Obnoviť cenu</button>
          </> : <>
            <div className="booking-selection-summary" role="status">
              {selected ? <><b>{publicVehicles.find(vehicle => vehicle.category === selected.category)?.name} · {euros.format(selected.grossTotal!)}</b>
                {selected.availability === "NO_NEARBY_DRIVER" && <span className="small">Vodiča začneme hľadať po objednaní.</span>}</>
                : <b>Vyberte jazdu</b>}
            </div>
            {result && <OfferValidity key={estimate.validUntil} validUntil={estimate.validUntil} label="Odhad" />}
            <button className="btn" disabled={!selected || paymentLocked} onClick={event => { if (event.detail <= 1) changeStep(3); }}>
              Pokračovať <ArrowRight size={20} weight="bold" aria-hidden="true" />
            </button>
          </>}
        </section>}
      </div>
      </div>
    </>
  );
}
