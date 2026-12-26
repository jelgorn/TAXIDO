import Image from "next/image";
import { useRef } from "react";
import { ArrowLeft, ArrowRight } from "@phosphor-icons/react";
import { cars, estimate, cityTrips, cityRoute, places } from "./demo";
import { useStory } from "./Products";
import { RouteModel } from "./RouteModel";

const reasons = [
  "Na cestu do práce alebo domov z mesta. V tomto porovnaní má Economy najnižšiu cenu.",
  "Auto vyššej triedy na pracovné stretnutie alebo cestu s klientom.",
  "Najvyššia trieda vozidiel na slávnostný večer či privítanie vzácneho hosťa.",
  "Viac priestoru pre rodinu, partiu priateľov aj kufre na cestu na letisko.",
];

const sequence = [
  ["Miesto nástupu", "Pri Eurovei si vyber, kde ťa vodič vyzdvihne. V tejto ukážke je to Pribinova."],
  [
    "Cieľ cesty",
    "Na Nivy pôjdeš cez Landererovu a Košickú. Pred objednaním uvidíš vzdialenosť a odhad ceny.",
  ],
  ["Výber auta", "Porovnaj si cenu každodennej jazdy s vyššou triedou alebo väčším autom."],
  [
    "Príchod vodiča",
    "Po pridelení vodiča si skontroluj údaje o aute. Pred nástupom porovnaj evidenčné číslo.",
  ],
  ["Cesta na Nivy", "Po nástupe sleduj trasu až k cieľu. Dokončenú jazdu nájdeš v histórii."],
];
function RideStory({ order }: { order: () => void }) {
  const { step, change, markers } = useStory(sequence.length, 0, true);
  const trip = { ...cityTrips[0], car: 0 };
  return (
    <section id="cesta" tabIndex={-1} className="ride-story showcase" aria-label="Ako prebieha jazda">
      <div ref={markers} className="story-track" aria-hidden="true">
        {sequence.map(([title], i) => (
          <span key={title} data-index={i} />
        ))}
      </div>
      <div className="story-frame">
        <div className="wrap">
          <div>
            <h2>Ty určuješ, kam.</h2>
            <div className="route-phases" role="group" aria-label="Kroky jazdy">
              {sequence.map(([title], i) => (
                <button key={title} aria-label={title} aria-pressed={i === step} onClick={() => change(i)}>
                  0{i + 1}
                </button>
              ))}
            </div>
            <div className="scene-copy" aria-live="polite">
              <div key={step}>
                <h3>{sequence[step][0]}</h3>
                <p>{sequence[step][1]}</p>
                {step === 2 && (
                  <small>
                    Economy · {estimate(trip).distance} · {estimate(trip).price} v ukážke
                  </small>
                )}
              </div>
            </div>
            <button className="row more" onClick={order}>
              Objednať jazdu <ArrowRight />
            </button>
          </div>
          <RouteModel trip={trip} path={cityRoute(trip)!.path} phase={step} />
        </div>
      </div>
    </section>
  );
}

export function Garage({ order }: { order: () => void }) {
  const { step, change, markers } = useStory(cars.length, 0, true);
  const touch = useRef({ x: 0, y: 0 });
  const car = cars[step];
  const sample = { ...cityTrips[0], car: step };
  const quote = estimate(sample);

  return (
    <div className="garage">
      <RideStory order={order} />
      <section
        id="vozidla"
        className="studio showcase"
        aria-label="Vozidlá TAXIDO"
        data-category={step}
      >
        <div ref={markers} className="story-track" aria-hidden="true">
          {cars.map((c, i) => (
            <span key={c.name} data-index={i} />
          ))}
        </div>
        <div className="story-frame">
          <div className="wrap">
            <div className="line studio-heading">
              <h2>Každá cesta je iná. Vyber si tú svoju.</h2>
              <span>
                {places[sample.from].name} → {places[sample.to].name} · {quote.distance} · {quote.time}
              </span>
            </div>
            <div className="models" role="group" aria-label="Kategória vozidla">
              {cars.map((c, i) => (
                <button key={c.image} aria-pressed={i === step} onClick={() => change(i)}>
                  {c.name}
                  <strong>{estimate({ ...sample, car: i }).price}</strong>
                </button>
              ))}
            </div>
            <div className="showroom">
              <div
                className="pedestal"
                onTouchStart={(e) => {
                  touch.current = { x: e.touches[0].clientX, y: e.touches[0].clientY };
                }}
                onTouchEnd={(e) => {
                  const dx = e.changedTouches[0].clientX - touch.current.x;
                  const dy = e.changedTouches[0].clientY - touch.current.y;
                  if (Math.abs(dx) > 48 && Math.abs(dx) > Math.abs(dy) * 1.5)
                    change(step + (dx < 0 ? 1 : -1));
                }}
              >
                <div className="horizon">
                  {[2, 1, 3, 0].map((image, index) => (
                    <Image
                      key={image}
                      alt=""
                      data-active={index === step}
                      src={"/assets/journey-" + image + ".webp"}
                      fill
                      unoptimized
                    />
                  ))}
                </div>
                <span className="studio-number" aria-hidden="true" key={step}>
                  0{step + 1}
                </span>
                {cars.map((c, i) => (
                  <Image
                    key={c.image}
                    className="model-car"
                    data-state={i === step ? "current" : i < step ? "before" : "after"}
                    src={`/assets/vehicle-${c.image}-v2.webp`}
                    alt={i === step ? c.name : ""}
                    width={600}
                    height={400}
                    unoptimized
                    draggable={false}
                  />
                ))}
                <div className="row">
                  <button
                    className="round"
                    aria-label="Predchádzajúce vozidlo"
                    onClick={() => change(step - 1)}
                  >
                    <ArrowLeft />
                  </button>
                  <button className="round" aria-label="Ďalšie vozidlo" onClick={() => change(step + 1)}>
                    <ArrowRight />
                  </button>
                </div>
              </div>
              <div className="studio-copy">
                <div aria-live="polite" aria-atomic="true">
                  <div key={step}>
                    <h3>{car.name}</h3>
                    <p>{reasons[step]}</p>
                    <span className="row">
                      <strong>{quote.price}</strong>Ukážková cena
                    </span>
                  </div>
                </div>
                <button className="action" onClick={order}>
                  Vyskúšať {car.name} <ArrowRight />
                </button>
                <button className="row more" onClick={order}>
                  Zadať vlastnú trasu <ArrowRight />
                </button>
              </div>
            </div>
          </div>
        </div>
      </section>
    </div>
  );
}
