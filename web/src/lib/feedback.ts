export type FeedbackTone = "error" | "warning" | "info" | "success";
export type FeedbackPlacement = "field" | "banner" | "toast" | "dialog";
export type FeedbackMessage = {
  text: string;
  tone: FeedbackTone;
  placement: FeedbackPlacement;
  action?: string;
};

const field = (text: string, action?: string): FeedbackMessage => ({ text, tone: "error", placement: "field", action });
const banner = (text: string, action?: string): FeedbackMessage => ({ text, tone: "error", placement: "banner", action });

/** The server says how long to wait; without it the message stays general. */
export function rateLimitedText(retryAfterMs?: number) {
  if (retryAfterMs === undefined) return feedback.rateLimited.text;
  const minutes = Math.max(1, Math.ceil(retryAfterMs / 60_000));
  return `Príliš veľa pokusov. Skúste to znova o ${minutes} ${minutes === 1 ? "minútu" : minutes < 5 ? "minúty" : "minút"}.`;
}

export const feedback = {
  gpsDenied: { ...field("Prístup k polohe ste nepovolili. Zadajte adresu ručne alebo zmeňte povolenie v nastaveniach prehliadača."), tone: "warning" },
  gpsUnavailable: field("Poloha zariadenia nie je dostupná. Skúste znova zistiť polohu alebo zadajte adresu."),
  gpsTimeout: field("Zistenie polohy trvalo príliš dlho. Skúste znova zistiť polohu alebo zadajte adresu."),
  gpsAccuracy: field("Poloha nie je dostatočne presná. Skúste ju zistiť znova alebo zadajte adresu."),
  maps: banner("Mapa momentálne nie je dostupná. Ak máte zvolené body, môžete pokračovať.", "Načítať mapu znova"),
  places: banner("Vyhľadávanie adries nie je dostupné."),
  mapsAndPlaces: banner("Mapa aj vyhľadávanie adries sú momentálne nedostupné. Ak máte zvolené body, môžete pokračovať.", "Skúsiť znova"),
  placeDetails: field("Miesto sa nepodarilo načítať. Vyberte iný výsledok."),
  placeInvalid: field("Miesto sa nepodarilo potvrdiť. Vyberte iný výsledok."),
  placeTimeout: field("Načítanie miesta trvalo príliš dlho. Vyberte výsledok znova."),
  route: banner("Trasu sa momentálne nepodarilo vypočítať.", "Skúsiť znova"),
  paymentUnavailable: banner("Platba kartou momentálne nie je dostupná. Objednávku zatiaľ nemožno dokončiť.", "Skúsiť znova"),
  loginRejected: banner("Prihlásenie sa nepodarilo. Skontrolujte email a heslo. Nový účet treba najprv overiť kódom z emailu."),
  forbidden: banner("Požiadavka nebola povolená. Obnovte stránku a skúste to znova."),
  rateLimited: banner("Príliš veľa pokusov. Chvíľu počkajte a skúste to znova."),
  codeRejected: banner("Kód je nesprávny alebo už neplatí. Skontrolujte ho alebo si vyžiadajte nový."),
  registrationRejected: banner("Overenie už neplatí. Začnite registráciu znova. Ak ste účet už vytvorili, prihláste sa."),
  alreadyRegistered: banner("S touto adresou už máte účet. Prihláste sa, alebo si obnovte heslo."),
  resetRejected: banner("Heslo sa nezmenilo. Odkaz už neplatí alebo je nové heslo rovnaké ako pôvodné. Vyžiadajte si nový odkaz."),
  sessionExpired: banner("Platnosť prihlásenia vypršala. Prihláste sa znova."),
  offline: banner("Nie ste pripojení na internet. Skontrolujte pripojenie a skúste to znova.", "Skúsiť znova"),
  unavailable: banner("Služba momentálne nie je dostupná. Vaše údaje sa nepotvrdili.", "Skúsiť znova"),
  unexpected: banner("Stránku sa nepodarilo zobraziť. Skúste ju načítať znova.", "Skúsiť znova"),
  routeSwapped: "Miesto vyzdvihnutia a cieľ boli vymenené.",
  cancelRide: { text: "Potvrdením odošlete žiadosť o zrušenie jazdy.", tone: "warning", placement: "dialog" },
} satisfies Record<string, FeedbackMessage | string>;
