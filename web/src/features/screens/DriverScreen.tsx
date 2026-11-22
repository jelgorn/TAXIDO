"use client";
import Image from "next/image";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { SculptIcon } from "@/components/design/PolishUI";
export function DriverScreen() {
  const { backendEnabled, register, setRegister, driverSent, setDriverSent } = useExperience();
  return (
    <>
      <section className="driverhero">
        <div>
          <p className="eyebrow">Pre vodičov a flotily</p>
          <h1>
            Jazdite podľa seba.
            <br />
            <span>S TAXIDO.</span>
          </h1>
          <p className="sub">
            Pripravujeme spoluprácu v Bratislave. Pre samostatných vodičov aj
            flotily, s podmienkami, ktoré poznáte ešte pred prvou jazdou.
          </p>
          {backendEnabled ? <a className="btn sectiongap" href="#driver-registration">Informácie o spolupráci →</a> : <button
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
            Mám záujem o spoluprácu →
          </button>}
        </div>
        <Image
          src="/assets/05cba33572d478c9b03c56b5.webp"
          alt="Vodič TAXIDO pri striebornom aute v Bratislave"
          width={1536}
          height={1024}
        />
      </section>
      <section className="driver-benefits">
        <p className="eyebrow">Spolupráca s TAXIDO</p>
        <h2>Za volantom. S jasným plánom.</h2>
        <div className="benefits">
          {[
            [
              "01",
              "Vlastný rytmus",
              "Vyberte si formu spolupráce, ktorá vyhovuje vám alebo vašej flotile.",
            ],
            [
              "02",
              "Jasné podmienky",
              "Odmeňovanie a pravidlá zverejníme pred otvorením registrácie.",
            ],
            [
              "03",
              "Prehľad o jazdách",
              "Pripravujeme nástroje pre objednávky, jazdy a informácie o spolupráci.",
            ],
          ].map(([n, t, p]) => (
            <article key={n}>
              <div className="benefit-top">
                <SculptIcon
                  kind={n === "01" ? "clock" : n === "02" ? "shield" : "route"}
                />
                <b>{n}</b>
              </div>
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
          {backendEnabled ? <>
            <h2>Odosielanie záujmu zatiaľ nie je dostupné.</h2>
            <p className="sub">Žiadosti vodičov a flotíl cez tento web neprijímame. Podmienky, postup a overený kontakt musí doplniť prevádzkovateľ.</p>
            <p className="small">Nevkladajte sem osobné údaje ani doklady. Registrácia zákazníckeho účtu nie je žiadosť o spoluprácu vodiča.</p>
          </> : <><h2>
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
                <span>Typ spolupráce</span>
                <select>
                  <option>Samostatný vodič</option>
                  <option>Flotila</option>
                </select>
              </label>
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
              <button className="btn wide">Dokončiť ukážku →</button>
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
                Pozrite si, ako bude vyzerať prvý krok registrácie vodiča alebo
                flotily.
              </p>
              <button
                className="btn wide sectiongap"
                onClick={() => setRegister(true)}
              >
                Ukážka registrácie →
              </button>
            </>
          )}
          </>}
        </aside>
      </div>
    </>
  );
}
