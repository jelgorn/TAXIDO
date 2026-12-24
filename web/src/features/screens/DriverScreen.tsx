"use client";
import Image from "next/image";
import { ArrowRight, Clock, Path, ShieldCheck } from "@phosphor-icons/react";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { DriverRequest } from "./DriverRequest";
export function DriverScreen() {
  const { backendEnabled, register, setRegister, driverSent, setDriverSent } = useExperience();
  return (
    <>
      <section className="driverhero">
        <div>
          <h1>
            Jazdite podľa seba.
            <br />
            <span>S TAXIDO.</span>
          </h1>
          <p className="sub">
            Pripravujeme spoluprácu v Bratislave. Pre samostatných vodičov,
            s podmienkami, ktoré poznáte ešte pred prvou jazdou.
          </p>
          {backendEnabled ? <a className="btn sectiongap" href="#driver-registration">Ako sa stať vodičom <ArrowRight size={20} weight="bold" aria-hidden="true" /></a> : <button
            className="btn sectiongap"
            onClick={() => {
              setRegister(true);
              setTimeout(
                () =>
                  document
                    .getElementById("driver-registration")
                    ?.scrollIntoView({
                      behavior: "smooth",
                    }),
                0,
              );
            }}
          >
            Mám záujem o spoluprácu <ArrowRight size={20} weight="bold" aria-hidden="true" />
          </button>}
        </div>
        <Image
          src="/assets/preview-driver.webp"
          alt="Vodič TAXIDO za volantom v Bratislave"
          width={887}
          height={887}
        />
      </section>
      <section className="driver-benefits">
        <h2>Za volantom. S jasným plánom.</h2>
        <div className="benefits">
          {([
            [
              Clock,
              "Vlastný rytmus",
              "Vyberte si formu spolupráce, ktorá vám vyhovuje.",
            ],
            [
              ShieldCheck,
              "Jasné podmienky",
              "Odmeňovanie a pravidlá zverejníme pred otvorením registrácie.",
            ],
            [
              Path,
              "Prehľad o jazdách",
              "Pripravujeme nástroje pre objednávky, jazdy a informácie o spolupráci.",
            ],
          ] as const).map(([Icon, t, p]) => (
            <article key={t}>
              <Icon size={44} aria-hidden="true" />
              <h3>{t}</h3>
              <p>{p}</p>
            </article>
          ))}
        </div>
      </section>
      <div className="contentgrid sectiongap driver-onboarding">
        <section className="panel">
          <h2>Čo si pripraviť pred registráciou?</h2>
          <p className="sub">
            Presný zoznam podmienok a požadovaných dokladov bude zverejnený pred
            spustením. Pripravujeme overenie týchto oblastí:
          </p>
          <ol className="preparation-list">
            {[
              "Totožnosť a oprávnenie viesť vozidlo",
              "Doklady a stav vozidla",
              "Forma spolupráce a kontaktné údaje",
            ].map((t, i) => (
              <li key={t}>
                <span>0{i + 1}</span>
                <b>{t}</b>
              </li>
            ))}
          </ol>
          <p className="small">
            Ide o návrh registračného toku, nie o konečné právne požiadavky.
          </p>
        </section>
        <aside className="panel" id="driver-registration">
          {backendEnabled ? <DriverRequest /> : <><h2>
            {driverSent
              ? "Ďakujeme za záujem."
              : register
                ? "Začnime kontaktom."
                : "Pridajte sa k nám."}
          </h2>
          {driverSent ? (
            <>
              <p className="status">
                Ukážka registrácie je dokončená. Údaje sa neodoslali.
              </p>
              <button
                className="textbtn"
                onClick={() => {
                  setDriverSent(false);
                  setRegister(true);
                }}
              >
                Späť na formulár
              </button>
            </>
          ) : register ? (
            <form
              onSubmit={(e) => {
                e.preventDefault();
                setDriverSent(true);
              }}
            >
              <label className="field">
                <span>Meno a priezvisko</span>
                <input required placeholder="Vaše meno" />
              </label>
              <label className="field">
                <span>Email</span>
                <input type="email" required placeholder="vas@email.sk" />
              </label>
              <label className="check">
                <input required type="checkbox" />
                Oboznámil/a som sa s informáciami o súkromí.
              </label>
              <button className="btn wide">Dokončiť ukážku <ArrowRight size={20} weight="bold" aria-hidden="true" /></button>
              <p
                className="small"
                style={{
                  marginTop: 12,
                }}
              >
                Registrácia zatiaľ nie je spustená.
              </p>
            </form>
          ) : (
            <>
              <p className="sub">
                Pozrite si, ako bude vyzerať prvý krok registrácie
                vodiča.
              </p>
              <button
                className="btn wide sectiongap"
                onClick={() => setRegister(true)}
              >
                Ukážka registrácie <ArrowRight size={20} weight="bold" aria-hidden="true" />
              </button>
            </>
          )}
          </>}
        </aside>
      </div>
    </>
  );
}
