import { useEffect, useRef, useState, useSyncExternalStore } from "react";
const backendEnabled = process.env.NEXT_PUBLIC_BACKEND_ENABLED === "true";
const key = "taxido.privacy-notice.v1";
const lifetime = 180 * 24 * 60 * 60 * 1000;
function acknowledged() {
  try {
    const record = JSON.parse(localStorage.getItem(key) || "null");
    const valid =
      record?.version === 1 &&
      typeof record.savedAt === "number" &&
      record.savedAt <= Date.now() &&
      Date.now() - record.savedAt < lifetime;
    if (record && !valid) localStorage.removeItem(key);
    return valid;
  } catch {
    return false;
  }
}
export function openCookieNotice() {
  window.dispatchEvent(new Event("taxido:privacy"));
}
function subscribeNotice(listener: () => void) {
  window.addEventListener("storage", listener);
  return () => window.removeEventListener("storage", listener);
}
export function CookieNotice({ onDetails }: { onDetails: () => void }) {
  const firstVisit = useSyncExternalStore(
    subscribeNotice,
    () => !acknowledged(),
    () => false,
  );
  const [override, setOverride] = useState<boolean | null>(null);
  const open = override ?? firstVisit;
  const setOpen = (value: boolean) => setOverride(value);
  const [expanded, setExpanded] = useState(false);
  const [status, setStatus] = useState("");
  const opener = useRef<HTMLElement | null>(null);
  const button = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    const show = () => {
      opener.current = document.activeElement as HTMLElement;
      setOpen(true);
      setExpanded(true);
      setTimeout(() => button.current?.focus(), 0);
    };
    const sync = () => {
      setOpen(!acknowledged());
      setExpanded(false);
    };
    window.addEventListener("taxido:privacy", show);
    window.addEventListener("storage", sync);
    return () => {
      window.removeEventListener("taxido:privacy", show);
      window.removeEventListener("storage", sync);
    };
  }, []);
  function dismiss() {
    try {
      localStorage.setItem(
        key,
        JSON.stringify({
          version: 1,
          savedAt: Date.now(),
        }),
      );
      setStatus("Voľba je uložená v tomto prehliadači.");
    } catch {
      setStatus(
        "Úložisko prehliadača nie je dostupné. Pri ďalšej návšteve sa informácia môže zobraziť znova.",
      );
    }
    setOpen(false);
    setExpanded(false);
    opener.current?.focus();
  }
  return (
    <div className="privacy-ui">
      <span className="sr-only" role="status">
        {status}
      </span>
      {open && (
        <section
          className="cookie-notice"
          role="region"
          aria-label="Informácie o cookies"
        >
          <div className="cookie-copy">
            <span className="cookie-symbol" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none">
                <path
                  d="m12 3 8 3v6c0 5-8 9-8 9s-8-4-8-9V6l8-3Z"
                  stroke="currentColor"
                  strokeWidth="1.7"
                />
                <path
                  d="m8 12 3 3 5-6"
                  stroke="currentColor"
                  strokeWidth="1.7"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                />
              </svg>
            </span>
            <div>
              <h2>Vaše súkromie má prednosť.</h2>
              <p>
                {backendEnabled ? "Web používa technické cookies prihlásenia a ochrany požiadaviek, zapamätanie tejto informácie a obnovu výsledku objednávky v prehliadači. Vlastná analytika ani reklama nie sú pripojené." : "Tento náhľad TAXIDO nepoužíva vlastné analytické ani reklamné cookies. Ukladáme iba zapamätanie tejto informácie v prehliadači."}
              </p>
            </div>
          </div>
          {expanded && (
            <div className="cookie-expanded">
              <h3>Iba technické úložisko</h3>
              <p>
                Záznam <code>taxido.privacy-notice.v1</code> v localStorage
                obsahuje verziu a čas potvrdenia. Platí 180 dní, aby sme túto
                informáciu nezobrazovali pri každej návšteve. Nie je to súhlas s
                reklamou ani analytikou.
              </p>
              <p>
                {backendEnabled ? "Podrobnosti opisujú aj session cookies a technickú obnovu CASH objednávky. Zatvorenie bannera nie je súhlas s reklamou ani analytikou." : "Ide o dizajnové preview Next.js. Táto voľba nepredstavuje súhlas s analytikou ani reklamou."}
              </p>
              <button
                className="privacy-link"
                onClick={() => {
                  setOpen(false);
                  onDetails();
                }}
              >
                Prečítať informácie o cookies →
              </button>
            </div>
          )}
          <div className="cookie-actions">
            <button
              ref={button}
              className="privacy-btn secondary"
              aria-expanded={expanded}
              onClick={() => setExpanded(!expanded)}
            >
              {expanded ? "Skryť podrobnosti" : "Podrobnosti o cookies"}
            </button>
            <button className="privacy-btn" onClick={dismiss}>
              Rozumiem, pokračovať <span aria-hidden="true">→</span>
            </button>
          </div>
        </section>
      )}
    </div>
  );
}
export function CookieInformation() {
  return (
    <section className="cookie-information">
      <div className="privacy-summary">
        <span className="pill green">Bez vlastnej analytiky a reklamy</span>
        <h2>Cookies a vaše súkromie</h2>
        <p>
          Tu nájdete prehľad technického úložiska webu TAXIDO.
          Nastavenie informačného bannera môžete kedykoľvek znovu otvoriť.
        </p>
        <button className="btn outline" onClick={openCookieNotice}>
          Otvoriť cookie banner ↗
        </button>
      </div>
      {backendEnabled && <>
        <h2>Prihlásenie a ochrana požiadaviek</h2>
        <p>Spring nastavuje cookies autentifikačnej session a CSRF ochrany. Ich platnosť a nastavenia riadi server. Toto potvrdenie bannera ich nezapína ani nevypína; odhlásenie musí potvrdiť server.</p>
        <h2>Obnova výsledku CASH objednávky</h2>
        <p>sessionStorage obsahuje technický záznam taxido.booking-recovery.v1 pre aktuálnu kartu: identifikátory účtu, zákazníka, ponuky a prípadnej objednávky, pôvodný kľúč požiadavky a jej kontrolný odtlačok. Pomáha overiť neistý výsledok bez vytvorenia druhej objednávky. Záznam neobsahuje heslo, session token, GPS vzorku ani zákaznícky kontakt.</p>
        <p>Po 24 hodinách sa neoverený záznam zmení na blokujúci údaj, ktorý bráni nebezpečnému opakovaniu. Úložisko je viazané na kartu prehliadača; jeho zmazanie môže znemožniť bezpečnú obnovu pôvodného výsledku.</p>
      </>}
      <h2>Čo sa ukladá do prehliadača?</h2>
      <div className="privacy-storage">
        <h3>Zapamätanie informačného bannera</h3>
        <dl>
          <div>
            <dt>Názov</dt>
            <dd>
              <code>taxido.privacy-notice.v1</code>
            </dd>
          </div>
          <div>
            <dt>Technológia</dt>
            <dd>localStorage · v tomto prehliadači</dd>
          </div>
          <div>
            <dt>Účel</dt>
            <dd>Nezobrazovať opakovane potvrdenú informáciu</dd>
          </div>
          <div>
            <dt>Obsah</dt>
            <dd>Verzia informácie a čas potvrdenia</dd>
          </div>
          <div>
            <dt>Platnosť</dt>
            <dd>180 dní; po uplynutí sa banner zobrazí znova</dd>
          </div>
          <div>
            <dt>Príjemcovia</dt>
            <dd>Kód TAXIDO tento záznam neposiela na server</dd>
          </div>
        </dl>
      </div>
      <h2>Analytické a reklamné cookies</h2>
      <p>
        V kóde webu nie sú pripojené vlastné analytické ani reklamné
        nástroje. Preto neponúkame prepínače pre služby, ktoré sa nepoužívajú.
        Ak budú v budúcnosti doplnené, pred ich aktiváciou musí byť zavedený
        samostatný, odvolateľný súhlas.
      </p>
      <h2>Ako zmazať uloženú voľbu?</h2>
      <p>
        Údaje stránky môžete odstrániť v nastaveniach prehliadača. Po zmazaní
        technického záznamu sa informácia pri ďalšom načítaní zobrazí znova.
      </p>
      <h2>Hostiteľská platforma a externé zdroje</h2>
      <p>
        {backendEnabled ? "Písma a ilustrácie sú súčasťou assets webu. Google mapa a vyhľadávanie miest závisia od samostatnej konfigurácie a môžu kontaktovať externého poskytovateľa. Úplný zoznam poskytovateľov, ich pravidlá a skutočné nasadenie musí pred spustením preveriť a schváliť prevádzkovateľ. Tento banner nepredstavuje schválenie právnych dokumentov." : "Dizajnové preview nepredstavuje produkčnú prevádzku. Externé zdroje a pravidlá skutočného nasadenia musí preveriť prevádzkovateľ."}
      </p>
    </section>
  );
}
