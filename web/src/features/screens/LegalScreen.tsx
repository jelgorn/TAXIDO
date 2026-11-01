"use client";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { CookieInformation } from "@/components/design/CookieNotice";
export function LegalScreen() {
  const { legalTab, setNotice, setLegalTab } = useExperience();
  return (
    <div className="legal">
      <aside className="sidemenu">
        {["Podmienky používania", "Ochrana osobných údajov", "Cookies"].map(
          (v) => (
            <button
              key={v}
              className={legalTab === v ? "active" : ""}
              onClick={() => {
                setLegalTab(v);
                setNotice("");
              }}
            >
              {v}
            </button>
          ),
        )}
      </aside>
      <article>
        <span className="pill">Právne informácie</span>
        {legalTab !== "Cookies" && (
          <>
            <h2>{legalTab}</h2>
            <p>
              Tieto stránky opisujú aktuálny prototyp TAXIDO. Úplné dokumenty
              pre poskytovanie služby doplní prevádzkovateľ pred spustením.
            </p>
          </>
        )}
        {legalTab === "Podmienky používania" ? (
          <>
            <h2>1. O tejto ukážke</h2>
            <p>
              TAXIDO pripravuje službu pre Bratislavu. Tento náhľad umožňuje
              preskúmať výber trasy, kategórie vozidiel a priebeh objednávky.
              Nevzniká ním prepravná zmluva ani objednávka.
            </p>
            <h2>2. Ceny a dostupnosť</h2>
            <p>
              Ceny, časy príchodu, údaje o vodičovi a vozidle sú ilustračné.
              Pred spustením budú zverejnené pravidlá cien, platieb, storna a
              reklamácií.
            </p>
            <h2>3. Konečné podmienky služby</h2>
            <p>
              Identifikácia prevádzkovateľa, zmluvné vzťahy, práva a povinnosti
              strán aj postup riešenia sporov musia byť doplnené a overené pred
              otvorením objednávania.
            </p>
          </>
        ) : legalTab === "Ochrana osobných údajov" ? (
          <>
            <h2>1. Údaje v prototype</h2>
            <p>
              Hodnoty vo formulároch sa používajú iba na zobrazenie ukážkových
              stavov v tomto náhľade. Formuláre nevytvárajú používateľský účet a
              neodosielajú objednávky ani požiadavky podpore.
            </p>
            <h2>2. Pred spustením služby</h2>
            <p>
              Prevádzkovateľ doplní svoju identifikáciu a kontakty, účely a
              právne základy spracúvania, príjemcov, lehoty uchovávania a
              informácie o právach dotknutých osôb.
            </p>
            <h2>3. Externé služby náhľadu</h2>
            <p>
              Náhľad beží na platforme MagicPath a načítava dizajnové zdroje
              vrátane písma. Finálne informácie o používaných poskytovateľoch
              musia vychádzať z auditu skutočného nasadenia.
            </p>
          </>
        ) : (
          <CookieInformation />
        )}
        {legalTab !== "Cookies" && (
          <div className="note">
            Texty sú podklad pre dopracovanie právnych dokumentov pripravovanej
            služby.
          </div>
        )}
      </article>
    </div>
  );
}
