"use client";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { CookieInformation } from "@/components/design/CookieNotice";
export function LegalScreen() {
  const { backendEnabled, legalTab, setNotice, setLegalTab } = useExperience();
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
        {backendEnabled ? <CurrentLegal tab={legalTab} /> : <>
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
              Dizajnové preview Next.js používa ukážkové stavy a lokálne zdroje webu.
              Finálne informácie o poskytovateľoch musia vychádzať z auditu skutočného nasadenia.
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
        </>}
      </article>
    </div>
  );
}

function CurrentLegal({ tab }: { tab: string }) {
  return <>
    <span className="pill">Informácie čakajúce na schválenie prevádzkovateľom</span>
    <h2>{tab}</h2>
    <p>Nasledujúci text opisuje aktuálne funkcie webu. Nenahrádza schválené právne dokumenty. Údaje prevádzkovateľa a podmienky verejného poskytovania služby musia byť doplnené a schválené pred produkčným spustením.</p>
    {tab === "Podmienky používania" ? <>
      <h3>Objednávky a platby</h3>
      <p>Registrácia a zákaznícky profil sa ukladajú na server. Po overení trasy a odsúhlasení platnej cenovej ponuky vytvorí samostatné overenie karty cez GoPay skutočnú objednávku až po úspešnej serverovej odpovedi. Neistý výsledok je potrebné overiť.</p>
      <p>Nové jazdy podporujú iba kartu cez GoPay, ak je checkout dostupný. Autorizácia karty ešte nepotvrdzuje inkaso. Účtenky a daňové doklady nie sú dostupné; vrátenie platby rieši podpora.</p>
      <p>Cena ani objednávka nezaručujú prijatie vodičom. Stav, priradenie vozidla a dostupná aktuálna poloha vychádzajú zo servera. Meno, kontakt a čas príchodu vodiča nie sú overené.</p>
      <h3>Otvorené prevádzkové a právne informácie</h3>
      <p>Prevádzkovateľ musí potvrdiť svoju identifikáciu a kontakty, dostupnosť služby, zmluvné vzťahy, cenové a storno pravidlá, reklamácie a riešenie sporov. Online podpora a náborové žiadosti zatiaľ nie sú dostupné.</p>
    </> : tab === "Ochrana osobných údajov" ? <>
      <h3>Údaje používané existujúcimi funkciami</h3>
      <p>Autentifikácia používa email a serverovú session. Zákaznícky profil obsahuje meno, priezvisko, telefónne číslo a preferovaný jazyk. Overená trasa, ponuka a objednávka sa spracúvajú serverom.</p>
      <p>Sledovanie vodiča sa zapína osobitne v detaile vlastnej objednávky. Aktuálna GPS vzorka zostáva iba v pamäti stránky a odstráni sa pri expirácii, odhlásení alebo ukončení sledovania. Nejde o históriu pohybu.</p>
      <p>Verejné formuláre podpory a náboru osobné údaje nezhromažďujú, pretože odosielanie nie je dostupné. Prihlásenie a objednávanie sú skutočné serverové operácie.</p>
      <h3>Čo musí schváliť prevádzkovateľ</h3>
      <p>Identifikáciu a kontakt prevádzkovateľa, účely a právne základy spracúvania, príjemcov a poskytovateľov, serverové lehoty uchovávania, prípadné prenosy a postup uplatnenia práv. Bez týchto údajov nie je tento text schváleným oznámením o súkromí.</p>
    </> : <CookieInformation />}
  </>;
}
