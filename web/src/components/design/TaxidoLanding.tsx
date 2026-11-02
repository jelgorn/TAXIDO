import Image from "next/image";
import Link from "next/link";
import { BookingSteps } from "./BookingSteps";
import { RouteFields } from "./RouteControls";
import { openCookieNotice } from "./CookieNotice";
import { useRef, useState } from "react";
const overview3d = "/assets/d53c6c37c301a45c9739940f.webp";
const logoImage = "/assets/5fef80d076cbb52be79304e8.png";
const heroImage = "/assets/50edce37bab015fe422e7664.webp";
const driverImage = "/assets/05cba33572d478c9b03c56b5.webp";
const places = ["Hodžovo námestie", "Eurovea"];
const faqs = [
  [
    "Kedy bude TAXIDO dostupné?",
    "TAXIDO pripravujeme pre Bratislavu. Presný termín spustenia a dostupné možnosti objednávania zverejníme pred štartom služby.",
  ],
  [
    "Ako sa dozviem cenu jazdy?",
    "Po zadaní nástupu a cieľa sa vám pred potvrdením zobrazí cena. Kalkulácia na tejto stránke je zatiaľ len ukážková a nie je záväznou cenovou ponukou.",
  ],
  [
    "Ako funguje objednanie jazdy?",
    "Najprv vyberiete trasu a pozriete si cenovú ponuku. Pred konečným potvrdením bude potrebné prihlásenie. V tejto internej ukážke nevzniká skutočná objednávka.",
  ],
  [
    "Ako sa môžem stať vodičom TAXIDO?",
    "V sekcii pre vodičov nájdete prvé informácie o spolupráci. Podmienky, požadované doklady a postup registrácie zverejníme pred spustením.",
  ],
];
const realFaqs = [
  ["Ako si objednám jazdu?", "Overte nástup a cieľ, vyžiadajte odhad a vyberte kategóriu. Po CUSTOMER prihlásení a doplnení profilu overte a odsúhlaste aktuálnu cenu. Objednávka vznikne až samostatným potvrdením CASH na serveri."],
  ["Ako sa dozviem cenu jazdy?", "Odhad a aktuálna ponuka sa načítajú zo servera pre overené súradnice. Samotný názov miesta nestačí. Cena ani vytvorená objednávka nezaručujú prijatie vodičom."],
  ["Ako sledujem objednávku?", "V Aktívnej jazde alebo Mojich jazdách otvoríte skutočný stav objednávky. Po prijatí uvidíte priradené vozidlo. Sledovanie polohy zapnete samostatne a vzorka sa zobrazí iba vtedy, keď je dostupná."],
  ["Ako môžem zaplatiť?", "Podporovaná je hotovosť (CASH). Potvrdenie objednávky nie je potvrdením zaplatenia. Kartové platby a sťahovanie účteniek nie sú dostupné."],
  ["Ako sa môžem stať vodičom TAXIDO?", "Pozrite si informácie pre vodičov a flotily. Online odosielanie záujmu zatiaľ nie je dostupné; podmienky a overený kontakt musí doplniť prevádzkovateľ."],
];
function Brand() {
  return (
    <Link className="brand" href="/" aria-label="TAXIDO – úvod">
      <Image
        className="brand-image"
        src={logoImage}
        alt=""
        width={110}
        height={24}
        decoding="async"
      />
    </Link>
  );
}
function Arrow() {
  return <span aria-hidden="true">↗</span>;
}
function BookingCard({
  onRoute, backendEnabled,
}: {
  onRoute: (pickup: string, destination: string) => void;
  backendEnabled: boolean;
}) {
  const formRef = useRef<HTMLFormElement>(null);
  const [pickup, setPickup] = useState(""),
    [destination, setDestination] = useState(""),
    [message, setMessage] = useState("");
  return (
    <form
      ref={formRef}
      className="booking"
      id="objednat"
      onSubmit={(e) => {
        e.preventDefault();
        if (
          !pickup.trim() ||
          !destination.trim() ||
          pickup.trim().toLowerCase() === destination.trim().toLowerCase()
        ) {
          setMessage("Zadajte dve rozdielne miesta vyzdvihnutia a cieľa.");
          return;
        }
        onRoute(pickup.trim(), destination.trim());
      }}
    >
      <BookingSteps
        compact
        step={1}
        canContinue={false}
        onStep={(n) => {
          if (n === 2) formRef.current?.requestSubmit();
        }}
      />
      <h2>Kam sa dnes vyberiete?</h2>
      <p className="booking-sub">
        Najprv vyberte trasu. Potom auto, ktoré vám vyhovuje.
      </p>
      <RouteFields
        pickup={pickup}
        dest={destination}
        setPickup={setPickup}
        setDest={setDestination}
        onChange={() => setMessage("")}
        suggestions={!backendEnabled}
      />
      <div className="departure">
        <span aria-hidden="true">◷</span> Odchod teraz <span>Bratislava</span>
      </div>
      {message && (
        <p className="route-status error" role="alert">
          {message}
        </p>
      )}
      <button className="btn" type="submit">
        Vybrať jazdu <span aria-hidden="true">→</span>
      </button>
      {!backendEnabled && <button
        className="demo-route"
        type="button"
        onClick={() => {
          setPickup(places[0]);
          setDestination(places[1]);
          setMessage("");
        }}
      >
        Použiť ukážkovú trasu: Hodžovo námestie → Eurovea
      </button>}
      <p className="booking-note">
        {backendEnabled ? "Text je iba zámer trasy. V ďalšom kroku overte polohy vyhľadaním adresy, súradnicami alebo GPS. Samotný text nestačí." : "Interaktívny prototyp. Nevytvára skutočné objednávky."}
      </p>
    </form>
  );
}
export const TaxidoLanding = ({
  onRoute, backendEnabled = false, logged = false,
}: {
  onRoute: (pickup: string, destination: string) => void;
  backendEnabled?: boolean;
  logged?: boolean;
}) => {
  const [menuOpen, setMenuOpen] = useState(false);
  const navClose = () => setMenuOpen(false);
  return (
    <div className="tx" id="uvod">
      <div className="wrap">
        <header
          onKeyDown={(event) => {
            if (event.key === "Escape" && menuOpen) {
              setMenuOpen(false);
              document.querySelector<HTMLButtonElement>(".tx .menu")?.focus();
            }
          }}
        >
          <Brand />
          <nav
            id="tx-navigation"
            aria-label="Hlavná navigácia"
            className={menuOpen ? "open" : ""}
          >
            <a href="#ako-to-funguje" onClick={navClose}>
              Ako to funguje
            </a>
            <a href="#vyhody" onClick={navClose}>
              Prečo TAXIDO
            </a>
            <Link href="/pre-vodicov" onClick={navClose}>
              Pre vodičov
            </Link>
          </nav>
          <div className="header-actions auth-nav">
            {logged ? <Link className="auth-nav-button" href="/ucet">Môj účet</Link> : <>
            <Link className="auth-nav-button" href="/prihlasenie">
              Prihlásenie
            </Link>
            <Link className="auth-nav-button register" href="/registracia">
              Registrácia
            </Link>
            </>}
          </div>
          <button
            className="menu"
            aria-label={menuOpen ? "Zavrieť navigáciu" : "Otvoriť navigáciu"}
            aria-expanded={menuOpen}
            aria-controls="tx-navigation"
            onClick={() => setMenuOpen(!menuOpen)}
          >
            <span className="menu-glyphs" aria-hidden="true">
              <span className="menu-glyph menu-glyph-open">☰</span>
              <span className="menu-glyph menu-glyph-close">×</span>
            </span>
          </button>
        </header>
        <main>
          <section aria-labelledby="hero-title">
            <div className="hero-heading">
              <div>
                <p className="eyebrow">Vaše mesto. Vaša jazda.</p>
                <h1 id="hero-title" tabIndex={-1}>
                  Menej za jazdu.
                  <br />
                  <span>Viac pre seba.</span>
                </h1>
              </div>
              <p className="hero-intro">
                Po Bratislave jednoducho. Zadajte cieľ, pozrite si cenu a
                objednajte jazdu bez zbytočných krokov.
              </p>
            </div>
            <div className="hero-photo">
              <Image
                className="hero-image"
                src={heroImage}
                alt="Sivé mestské auto pri Dunaji s Bratislavským hradom v pozadí"
                width={1881}
                height={836}
                fetchPriority="high"
                decoding="async"
              />
              <BookingCard onRoute={onRoute} backendEnabled={backendEnabled} />
            </div>
            <div className="benefits" id="vyhody">
              {[
                [
                  "€",
                  "Cena pred potvrdením",
                  "Pozrite si cenovú ponuku ešte pred objednaním jazdy.",
                ],
                [
                  "↗",
                  "Jednoduché objednanie",
                  "Od zadania trasy k potvrdeniu v niekoľkých krokoch.",
                ],
                [
                  "⌖",
                  "Prehľad o jazde",
                  "Serverový stav objednávky a informácie o priradenom vozidle na jednom mieste.",
                ],
              ].map(([icon, title, text]) => (
                <article className="benefit" key={title}>
                  <span className="benefit-mark" aria-hidden="true">
                    {icon}
                  </span>
                  <div>
                    <h3>{title}</h3>
                    <p>{text}</p>
                  </div>
                </article>
              ))}
            </div>
          </section>
          <section
            className="how"
            id="ako-to-funguje"
            aria-labelledby="how-title"
          >
            <div className="how-intro">
              <h2 id="how-title">
                Vaša jazda.
                <br />
                Tri jednoduché kroky.
              </h2>
              <p className="section-intro">
                Overte trasu, pozrite si aktuálnu cenu a potvrďte objednávku v hotovosti.
              </p>
            </div>
            <div className="steps">
              {[
                [
                  "01",
                  "Kam sa vyberiete?",
                  "Zadajte miesto vyzdvihnutia a cieľ cesty.",
                ],
                [
                  "02",
                  "Najprv cena. Potom potvrdenie.",
                  "Pozrite si cenovú ponuku. Potom sa prihláste a potvrďte objednávku.",
                ],
                [
                  "03",
                  "Už len nastúpiť.",
                  "Po prijatí objednávky vodičom uvidíte priradené vozidlo a aktuálny stav. Čas príchodu nie je overený.",
                ],
              ].map(([number, title, text]) => (
                <article className="journey-step" key={number}>
                  <div className="step-top">
                    <span className="step-count">{number}</span>
                    <span className="step-connector" aria-hidden="true" />
                  </div>
                  <h3>{title}</h3>
                  <p>{text}</p>
                </article>
              ))}
            </div>
          </section>
          <section
            className="trust overview-section"
            id="preco-taxido"
            aria-labelledby="trust-title"
          >
            <div className="trust-copy">
              <h2 id="trust-title">
                O každej jazde
                <br />
                máte prehľad.
              </h2>
              <p className="section-intro">
                Vlastné objednávky a ich aktuálny serverový stav nájdete v Mojich jazdách.
              </p>
              <div className="trust-list">
                {[
                  "Viete, v akom stave je objednávka.",
                  "Vidíte serverom potvrdené priradenie vozidla.",
                  "Polohu vodiča sledujete iba pri dostupnej aktuálnej vzorke.",
                ].map((text) => (
                  <div key={text}>
                    <span className="check" aria-hidden="true">
                      ✓
                    </span>
                    {text}
                  </div>
                ))}
              </div>
              <p className="overview-note">
                {backendEnabled ? "Prijatie vodičom, aktuálna poloha a dostupnosť služby nie sú zaručené vytvorením objednávky." : "Funkcie pripravujeme pre spustenie TAXIDO."}
              </p>
            </div>
            <div className="overview-visual">
              <Image
                src={overview3d}
                alt="3D mapa s trasou, dvoma bodmi a autom TAXIDO"
                width={1536}
                height={1024}
                loading="lazy"
                decoding="async"
              />
            </div>
          </section>
          <section
            className="driver"
            id="vodici"
            aria-labelledby="driver-title"
          >
            <Image
              className="driver-photo"
              src={driverImage}
              loading="lazy"
              width={1536}
              height={1024}
              decoding="async"
              alt="Usmiaty vodič v slivkovej košeli pri sivom aute v bratislavskej ulici"
            />
            <div className="driver-copy">
              <h2 id="driver-title">Jazdite podľa seba.</h2>
              <p>
                Spolupráca pre vodičov aj flotily. Spoznajte TAXIDO z druhej
                strany volantu.
              </p>
              <Link className="btn btn-light" href="/pre-vodicov">
                Viac pre vodičov <Arrow />
              </Link>
            </div>
          </section>
          <section className="faq" id="otazky" aria-labelledby="faq-title">
            <div>
              <h2 id="faq-title">
                Ešte niečo
                <br />
                pred jazdou?
              </h2>
              <p className="section-intro">Odpovede na to, čo vás zaujíma.</p>
            </div>
            <div>
              {(backendEnabled ? realFaqs : faqs).map(([question, answer]) => (
                <details key={question}>
                  <summary>{question}</summary>
                  <p>{answer}</p>
                </details>
              ))}
            </div>
          </section>
        </main>
      </div>
      <footer>
        <div className="wrap">
          <div className="footer-main">
            <div className="footer-brand">
              <Brand />
              <p>
                Bratislava je v pohybe.
                <br />
                Buďte pri tom s nami.
              </p>
            </div>
            <div className="footer-col">
              <b>S TAXIDO</b>
              <Link href="/moje-jazdy">Moje jazdy</Link>
              <Link href="/aktivna-jazda">Aktívna jazda</Link>
              <Link href="/ucet">Môj účet</Link>
              <a href="#objednat">Objednať jazdu</a>
              <a href="#ako-to-funguje">Ako to funguje</a>
              <a href="#vyhody">Prečo TAXIDO</a>
            </div>
            <div className="footer-col">
              <b>Spolupráca</b>
              <Link href="/pre-vodicov">Jazdiť s TAXIDO</Link>
              <Link href="/pomoc">Pomoc a podpora</Link>
              <Link href="/pomoc">Kontakt</Link>
            </div>
            <div className="footer-col">
              <b>Informácie</b>
              <Link href="/pravne">Podmienky používania</Link>
              <Link href="/pravne/sukromie">Ochrana osobných údajov</Link>
              <Link href="/pravne/cookies">Cookies</Link>
            </div>
          </div>
          <div className="footer-bottom">
            <span>
              © {new Date().getFullYear()} TAXIDO. Všetky práva vyhradené.
            </span>
          </div>
        </div>
        <button
          className="privacy-link privacy-settings-trigger"
          type="button"
          onClick={openCookieNotice}
        >
          Cookie banner
        </button>
      </footer>
    </div>
  );
};
