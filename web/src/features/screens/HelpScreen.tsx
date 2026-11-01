"use client";
import { useExperience } from "@/features/experience/ExperienceProvider";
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

export function HelpScreen() {
  const { notice, setNotice, query, setQuery, support, setSupport, go } =
    useExperience();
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
        {faqs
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
        {!faqs.some(([q, a]) =>
          (q + " " + a)
            .toLocaleLowerCase("sk")
            .includes(query.toLocaleLowerCase("sk")),
        ) && (
          <div className="empty">
            <h3>Takúto otázku sme nenašli.</h3>
            <p>Skúste iné slovo alebo nám opíšte problém.</p>
          </div>
        )}
      </section>
      <aside className="panel">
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
            <button className="btn wide">Pripraviť požiadavku →</button>
          </form>
        ) : (
          <>
            <button className="btn wide sectiongap" onClick={() => go("rides")}>
              Vybrať jazdu →
            </button>
            <button className="textbtn" onClick={() => setSupport(true)}>
              Mám všeobecnú otázku →
            </button>
          </>
        )}
        {notice && (
          <p className="status" role="status">
            {notice}
          </p>
        )}
        <div className="line" />
        <h3>Kontakt</h3>
        <p
          className="small"
          style={{
            marginTop: 10,
          }}
        >
          Oficiálny email, telefón a prevádzkové hodiny podpory doplníme pred
          spustením TAXIDO.
        </p>
      </aside>
    </div>
  );
}
