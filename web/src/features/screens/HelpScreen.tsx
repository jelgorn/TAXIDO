"use client";
import { ArrowRight } from "@phosphor-icons/react";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { SUPPORT_EMAIL, bugReportMail, supportMail } from "@/lib/support";
const faqs = [
  [
    "Ako si objednám jazdu?",
    "Zadajte nástup a cieľ, vyberte kategóriu vozidla a skontrolujte cenu. Pred konečným potvrdením sa prihláste. V tomto prototype sa jazda neobjedná.",
  ],
  [
    "Kde nájdem vodiča?",
    "V detaile aktívnej jazdy nájdete miesto vyzdvihnutia, vozidlo a evidenčné číslo. Mapa v tomto náhľade je schematická.",
  ],
  [
    "Ako zmením alebo zruším jazdu?",
    "Pred potvrdením môžete upraviť trasu. Aktívna jazda obsahuje voľbu zrušenia; skutočné pravidlá a prípadné poplatky doplníme pred spustením.",
  ],
  [
    "Kde nájdem účtenku?",
    "Otvorte Moje jazdy, vyberte dokončenú jazdu a prejdite na účtenku. Prototyp zobrazuje iba ukážku dokladu.",
  ],
  [
    "Zabudol som si niečo vo vozidle.",
    "Vyberte príslušnú jazdu v histórii a zvoľte Pomoc s jazdou. Opíšte predmet a miesto, kde mohol zostať.",
  ],
  [
    "Kedy bude TAXIDO dostupné?",
    "Službu pripravujeme pre Bratislavu. Termín spustenia a overené kontakty zverejníme pred štartom.",
  ],
];

const realFaqs = [
  ["Ako si objednám jazdu?", "Vyberte trasu a kategóriu, prihláste sa a potvrďte cenu. Potom pokračujte k platbe kartou."],
  ["Kde nájdem vodiča?", "V Aktívnej jazde nájdete priradené vozidlo, evidenčné číslo a dostupnú polohu vodiča."],
  ["Ako zmením alebo zruším jazdu?", "Pred objednaním môžete upraviť trasu. Objednávku môžete zrušiť v jej detaile, kým nemá priradeného vodiča. Po zrušení skontrolujte výsledok."],
  ["Kde nájdem účtenku?", "Cenu a stav platby nájdete v detaile jazdy. Účtenky a daňové doklady zatiaľ nie sú dostupné."],
  ["Zabudol som si niečo vo vozidle.", "Nájdite jazdu v histórii a napíšte podpore email s dátumom jazdy a popisom predmetu."],
  ["Je služba dostupná pre moju trasu?", "Dostupnosť a cenu zistíte po výbere nástupu a cieľa. Objednávka je prijatá vodičom až po jej potvrdení."],
];

export function HelpScreen() {
  const { backendEnabled, notice, setNotice, query, setQuery, support, setSupport, go } =
    useExperience();
  const questions = backendEnabled ? realFaqs : faqs;
  return (
    <div className="helpgrid">
      <section>
        <h2>Odpovede pred jazdou aj po nej.</h2>
        <input
          className="search"
          aria-label="Vyhľadať v častých otázkach"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
          placeholder="Hľadať otázku, napríklad účtenka…"
        />
        {questions
          .filter(([q, a]) =>
            (q + " " + a)
              .toLocaleLowerCase("sk")
              .includes(query.toLocaleLowerCase("sk")),
          )
          .map(([q, a]) => (
            <details key={q}>
              <summary>{q}</summary>
              <p>{a}</p>
            </details>
          ))}
        {!questions.some(([q, a]) =>
          (q + " " + a)
            .toLocaleLowerCase("sk")
            .includes(query.toLocaleLowerCase("sk")),
        ) && (
          <div className="empty">
            <h3>Takúto otázku sme nenašli.</h3>
            <p>Skúste iné slovo v častých otázkach.</p>
          </div>
        )}
      </section>
      <aside className="panel">
        {backendEnabled ? <>
          <span className="pill">Podpora</span>
          <h2 className="sectiongap">Napíšte nám email.</h2>
          <p className="sub">Podporu riešime iba emailom. Pri probléme s jazdou uveďte jej dátum a trasu.</p>
          <a className="btn wide sectiongap" href={supportMail("TAXIDO – podpora")}>Napísať podpore <ArrowRight size={20} weight="bold" aria-hidden="true" /></a>
          <a className="btn outline wide sectiongap" href={bugReportMail}>Nahlásiť problém <ArrowRight size={20} weight="bold" aria-hidden="true" /></a>
          <button className="btn wide sectiongap" onClick={() => go("rides")}>Zobraziť vlastné jazdy <ArrowRight size={20} weight="bold" aria-hidden="true" /></button>
        </> : <>
        <span className="pill">Sme tu pre vás</span>
        <h2
          style={{
            marginTop: 20,
          }}
        >
          {support ? "Pomoc s jazdou" : "Potrebujete viac pomoci?"}
        </h2>
        <p className="sub">
          {support
            ? "Vyberte tému a opíšte, čo sa stalo."
            : "Pri konkrétnom probléme vyberte jazdu z histórie. Budeme mať potrebný kontext."}
        </p>
        {support ? (
          <form
            className="supportform"
            onSubmit={(e) => {
              e.preventDefault();
              setNotice(
                "Ukážka požiadavky je pripravená. Správa sa neodoslala.",
              );
            }}
          >
            <label className="field">
              <span>Jazda</span>
              <select>
                <option>Dnes 14:32 · Hodžovo námestie → Eurovea</option>
                <option>Všeobecná otázka</option>
              </select>
            </label>
            <label className="field">
              <span>Téma</span>
              <select>
                <option>Priebeh jazdy</option>
                <option>Platba a účtenka</option>
                <option>Stratený predmet</option>
                <option>Iná otázka</option>
              </select>
            </label>
            <label className="field">
              <span>Vaša správa</span>
              <textarea required placeholder="Ako vám môžeme pomôcť?" />
            </label>
            <button className="btn wide">Pripraviť požiadavku <ArrowRight size={20} weight="bold" aria-hidden="true" /></button>
          </form>
        ) : (
          <>
            <button className="btn wide sectiongap" onClick={() => go("rides")}>
              Vybrať jazdu <ArrowRight size={20} weight="bold" aria-hidden="true" />
            </button>
            <button className="textbtn" onClick={() => setSupport(true)}>
              Mám všeobecnú otázku <ArrowRight size={20} weight="bold" aria-hidden="true" />
            </button>
          </>
        )}
        {notice && (
          <p className="status" role="status">
            {notice}
          </p>
        )}
        </>}
        <div className="line" />
        <h3>Kontakt</h3>
        <p
          className="small"
          style={{
            marginTop: 10,
          }}
        >
          {backendEnabled ? <a href={supportMail("TAXIDO – podpora")}>{SUPPORT_EMAIL}</a>
            : "Oficiálny email, telefón a prevádzkové hodiny podpory doplníme pred spustením TAXIDO."}
        </p>
      </aside>
    </div>
  );
}
