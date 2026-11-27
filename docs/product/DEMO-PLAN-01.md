# DEMO-PLAN-01 — Konsolidácia rozsahu a realizačný plán Android dema

| Pole | Hodnota |
|---|---|
| type | PLAN |
| status | CURRENT pre akceptovaný realizačný smer; otvorené detaily podľa registra DEC |
| decision | REALIZATION_DIRECTION_APPROVED; DEMO-01 PARTIAL / AC-01_OPEN; nejde o prevádzkový alebo finančný súhlas |
| owner | Technical Lead a Android/Backend maintainers; rozsah, provider aktiváciu a účtovnú policy schvaľujú príslušní vlastníci |
| scope | Interné Android Customer ↔ Spring Backend ↔ Android Driver demo, schválený CARD-only/GoPay Sandbox rozsah |
| sources | [Pôvodný audit](../audits/DEMO-GAP-AUDIT-01.md), [register](../README.md), [governance](../GOVERNANCE.md), [matica](../FEATURE_MATRIX.md), [STATUS](../STATUS.md), [ADR-004](../architecture/adr-004-card-only-gopay.md), [GoPay lifecycle](../architecture/web-payment-intent-lifecycle.md), [Sandbox runbook](../operations/gopay-sandbox.md) |
| checked_at | 2026-11-26, Europe/Bratislava |
| checked_ref | `dev` / `922305777777205a7f04eee7b667a8019c778ad7` + existujúci WIP; PR head/base N/A |
| source_identity | 3 495 tracked/untracked neignorovaných súborov pred plánom; SHA-256 manifestu `264bd5d133da5505c2d8a1c88222e021f35646d6d28e3c1075013fb4ed4e410e` |
| audit_identity | Pôvodný report SHA-256 `95ad4b20c0d6315fa51f3bf8def3ec2e54fded3c3b2d65b14f4113cc0d984863`; zostáva bez zmeny |
| approval | Výslovné zadanie DEMO-01, 2026-11-26; [kanonický produktový baseline a register DEC](mobile-product-architecture.md#demo-01) |
| approval_source_identity | Pred DEMO-01: 3 496 neignorovaných tracked/untracked súborov; SHA-256 manifestu `85d1da6a4b182f032db0ba9cab04034f21f5aeb7cf9b401e694f01d436eeb32c`; pôvodná source_identity vyššie ostáva identitou prípravy plánu |

Plán nemení ADR-004, V36 ani historický verdikt auditu. Zamýšľaný rozsah vlastní [existujúca produktová autorita — DEMO-01](mobile-product-architecture.md#demo-01); tento plán rozpracúva akceptovaný realizačný smer a otvorené technické detaily. Pôvodné DEMO-01 až DEMO-12 sú konkretizované pre nový rozsah; audit sa spätne neprepisuje. **DG-xx označuje nález; DEMO-xx implementačný balík; DEC-xx rozhodnutie.** Nový DEMO-13 je platobný balík, nie premenovanie focus nálezu DG-13.

Pred pôvodnou prípravou plánu: staging prázdny, 77 modified a 22 untracked ciest vrátane pôvodného auditu. Pred DEMO-01: 77 modified a 23 untracked, staging prázdny; existujúca práca v backend/web/mobile/ops/docs sa zachováva. Obe dokumentačné úlohy vykonávajú statickú kontrolu zdrojov/dokumentov, nie nové aplikačné testy, provider preflight, DB kontrolu, finančné operácie alebo device behy.

## 1. Schválený produktový rozsah a otvorené detaily

**Schválený baseline (DEC-01):** zachovať CARD-only a existujúci GoPay v3 lifecycle, používať výhradne GoPay Sandbox. Žiadna nová CASH vetva. Ide o schválenie nových kritérií dema, nie opravu zákazu CASH alebo úspešný payment dôkaz. DEMO-13-I aj DEMO-13-V sú povinné; prevádzkové/finančné hodnoty DEC-02 a ostatné otvorené detaily nie sú týmto uzavreté. GO zostáva neschválené.

Povinný koncový tok schváleného dema:

1. Overené testovacie Customer a schválené Driver/vozidlo používajú dve samostatné APK nad jedným schváleným neprodukčným backendom.
2. Customer vyberie adresy a prípadné VIA; Spring vráti autoritatívny quote, cenu, menu a expiráciu. Customer cenu výslovne prijme.
3. Customer uloží pôvodný intentId/quoteId/idempotency key a otvorí validovanú GoPay Sandbox hosted stránku cez existujúce Custom Tabs. Žiadne kartové údaje sa nespracúvajú v TAXIDO UI.
4. Booking vznikne až po autentifikovanom serverovom overení aktuálneho GoPay `AUTHORIZED`, správneho merchant/order/amount/EUR a pôvodného neexpirovaného quote. Browser return, App Link ani push nemajú túto autoritu.
5. Automatický dispatch → Driver ponuka → ACCEPT → ASSIGNED → ARRIVED → IN_PROGRESS → COMPLETED. Driver vedome ovláda prechody; navigačný SDK callback ich nevyvoláva.
6. Customer sleduje čerstvú polohu priradeného Drivera, Driver má skutočnú turn-by-turn navigáciu k pickupu a cez VIA do cieľa. Strata GPS/siete sa poctivo zobrazí.
7. COMPLETED frontuje jeden durable CAPTURE. Až autentifikované provider `PAID` umožní lokálny receipt `CAPTURED`; dočasný stav sa nesmie zobraziť ako zaplatené.
8. Obe APK načítajú dokončenú jazdu; Driver vidí presne označenú nevyplatiteľnú demo evidenciu zárobku podľa schválenej policy. Druhá jazda nevychádza zo starého intentu alebo bookingId.

### Hranice dema

| Zahrnuté | Podmienka / hranica |
|---|---|
| Android auth/refresh/recovery, profil, booking, história | Existujúce session/Keystore/epoch owners sa zachovajú; účty sú testovacie, manuálny Driver onboarding je prípustný |
| Štyri kategórie v Customer UI | Economy/Business/First Class/XX7 ostávajú; povolený demo subset, skutočné kapacity, tarify a vozidlá musí potvrdiť DEC-06. Nepokrytá kategória sa poctivo označí, nevymyslí sa cena/dostupnosť |
| Routing/dispatch/GPS/Google Navigation | Aktuálne adaptéry a samostatné credentials; žiadna náhrada navigácie čiarou na mape |
| Storno/abort a kompenzácia | DEC-04 APPROVED: Customer SEARCHING→CANCELLED, Driver ASSIGNED/ARRIVED→ABORTED s dôvodom, bez poplatku, release/bezpečný VOID. Bežné jednostranné IN_PROGRESS storno mimo rozsahu; pri neistom capture žiadny konkurenčný VOID/REFUND/nový CAPTURE |
| FCM pre Customer a Driver | DEC-05 APPROVED: reálne foreground/background/tap overenie oboch APK; perzistentný inbox výslovne DEFERRED do ďalšej testovacej fázy |
| Recovery pri sieti, 401, restartoch a duplicitných akciách | Neznámy výsledok sa reconciliuje na pôvodnej identite; žiadne slepé finančné opakovanie |
| Základná bezpečnostná pomoc | Dosiahnuteľná z aktívnej jazdy; kontakt/akcia len podľa schváleného obsahu DEC-07 |

Mimo rozsahu: produkčné platby, reálne vyrovnanie/výplaty, wallet, tipy, promo/bonus/loyalty, scheduling, family/corporate účty, rozšírený chat, pokročilý onboarding/dokumenty a zmena cieľa počas aktívnej jazdy. Žiadny návrat CASH. Automatický refund nie je súčasťou dema; samostatný schválený refund test je voliteľný provider gate, nie automatická cleanup akcia.

### Čo znamená „dokončená platba“

Booking, PaymentIntent, GoPay provider a payment receipt sú odlišné zdroje stavu. `BOOKING_CREATED` v intente nie je `PAID`; `COMPLETED` v Bookingu nie je `CAPTURED`; odpoveď finančného POST `ACCEPTED/FINISHED` nie je settlement. Po dokončení možno UI ukázať „jazda dokončená, platbu overujeme“, až kým owner API nevráti potvrdený receipt. `UNKNOWN/REVIEW` nesmie zmiznúť vytvorením náhradnej platby.

## 2. Schválené rozhodnutia a otvorené detaily

Výslovné zadanie DEMO-01 prijalo realizačný smer. Autoritatívny obsah, vlastníkov a hranice schválenia eviduje [produktový register DEC](mobile-product-architecture.md#demo-01). Nasledujúca tabuľka mapuje jeho skutočné stavy na plán; PARTIALLY_APPROVED neznamená súhlas s otvorenými hodnotami ani provider aktiváciou.

| ID | Stav | Schválená časť / zostávajúca závislosť |
|---|---|---|
| DEC-01 | APPROVED | CARD-only/GoPay Sandbox, plný natívny AUTHORIZED→PAID/CAPTURED; DEMO-13-I/V povinné; bez CASH/produkcie/payout |
| DEC-02 | PENDING | Merchant, okno, operátor, počty a suma, schvaľovanie quote/centov, credentials/callback a konkrétny cleanup/handover pred DEMO-13-V |
| DEC-03 | APPROVED pre Sandbox v1 | 10 % z grossTotal s DPH, EUR, HALF_UP na 2 miesta, zvyšok patrí Driver evidencii. Europe/Bratislava, demo nevyplatiteľné. Prevádzková aktivácia a čiastočný refund ostávajú otvorené. |
| DEC-04 | APPROVED | Customer SEARCHING cancel a Driver ASSIGNED/ARRIVED abort s dôvodom, bez poplatku, release/bezpečný VOID. Bežné jednostranné IN_PROGRESS storno mimo rozsahu; incident/predčasné ukončenie samostatne PENDING |
| DEC-05 | APPROVED | Povinné push oboch APK foreground/background/tap; inbox DEFERRED do ďalšej testovacej fázy; finálne DEMO-08 potrebuje runtime/delivery dôkaz |
| DEC-06 | PARTIALLY_APPROVED | Izolovaný Spring/DB/HTTPS, Bratislava a prvý Economy E2E schválené. Presné identity/tarify/trasy/vozidlá/kvóty/prístupy a aktivácia PENDING v DEMO-02 |
| DEC-07 | PARTIALLY_APPROVED | Reálna potrebná identita, základná pomoc, minimalizácia PII a GPS/session/lifecycle hranice schválené. Presný kontakt/PII/retention/help obsah PENDING bez doloženej autority |
| DEC-08 | PARTIALLY_APPROVED | Existujúci PaymentIntent/GoPay, Custom Tabs, durable/idempotent GET-first smer schválený. Presný native admission/ingress/provenance kontrakt uzavrieť v DEMO-13-I; žiadny bypass journal/guards |
| DEC-09 | PARTIALLY_APPROVED | Dve APK/identity, fyzické GPS/navigation/FCM, ≥2 nové kompletné jazdy, recovery/UX a vizuálny GO gate schválené. Zariadenia/protokol/harmonogram/financie/P2 výnimky PENDING |

DEC-01 nepotvrdzuje DEC-02 alebo provider billing. Schválenie Google projektu nie je schválenie GoPay operácií. Táto dokumentačná úloha neaktivuje poskytovateľov a nespúšťa implementáciu. Presná pripravenosť čiastočných balíkov a podmienky aktivácie sú v produktovej autorite; DEMO-10 je pripravené iba na samostatné izolované zadanie.

## 3. Aktualizovaná matica demo blockerov a DG-01 až DG-13

Typy medzier: **IMPLEMENTATION** = chýbajúci mapping/tok; **DISABLED** = existujúca capability je vypnutá; **CONFIGURATION** = chýba schválené nastavenie/identita; **UNVERIFIED** = existuje cesta, chýba dôkaz; **REGRESSION** = konkrétna neúspešná kontrola s ešte nepreukázanou príčinou; **SCOPE_DECISION** = nevyriešený rozsah. Jeden nález môže mať viac typov. Priority sú navrhované pre nový schválený baseline, nie prepísané priority auditu.

| DG | Pôvodný problém → aktuálna relevantnosť | Typ / navrhovaná priorita | Závislosti a rozhodnutia | Technické riešenie a moduly | Akceptácia / regresie |
|---|---|---|---|---|---|
| DG-01 | Zákaz CASH blokoval pôvodný brief → DEC-01 schválilo nový CARD-only scope; historický audit sa nemení. Bloker je použiteľný a overený natívny Sandbox checkout | DISABLED + UNVERIFIED / P0 platobný gate; scope konflikt nového dema uzavretý | DEC-02/08; DEMO-02 a DEMO-13 | Zachovať BookingService/V36/CARD. Doplniť chýbajúcu native admission integráciu, Custom Tabs/restore a overenie capture v existujúcich Payments, Customer booking a ops hraniciach | AC-01, AC-13; nový CASH stále 409/DB deny; hosted cancel/reject/TTL, lost response, jedna platba/Booking a PAID/CAPTURED dôkaz |
| DG-02 | Customer tracking root OFF a Driver ride gate OFF → nezmenený bloker požadovaného live sledovania | DISABLED + IMPLEMENTATION + UNVERIFIED / P0 | DEC-06/07; DEMO-02 → DEMO-03; recovery záverečne DEMO-09 | Zapnúť schválený reader v MainActivity/RideViewModel, použiť CustomerTrackingCore a existujúci DriverShift/FGS; zachovať consent/epoch/owner | AC-03; freshness/expiry, cudzie bookingId, denied GPS, 401, background/process death a ukončenie sharingu |
| DG-03 | Chýba Driver ride history/detail a nové earnings writes sú vypnuté → stále blokuje dokončenie novej demo jazdy | IMPLEMENTATION + DISABLED / P0 | DEC-03/06/07; DEMO-01, kontrakt DEMO-13-I → DEMO-04 | Driver owner-scoped history cez existujúce Booking/Dispatch application hranice; Earnings rozšíriť iba pre schválenú nevyplatiteľnú Sandbox evidenciu. Nová aditívna migrácia iba ak potrebná; nemiešať V31 DEMO_SUCCEEDED s GoPay CAPTURED | AC-04; completed→jeden záznam, gross/provízia/earning zvlášť, duplicate COMPLETE, paging/day zone, owner isolation a historické nemenné dáta |
| DG-04 | Povinné mapové/navigačné služby a spoločný runtime nenakonfigurované → ostáva operačný P0, nie dôvod písať nový SDK | CONFIGURATION + DISABLED + UNVERIFIED / P0 | DEC-02/06/08/09; DEMO-02, finančné volania až DEMO-13-V | Správny HTTPS/API ingress pre obe APK, reálne Google Maps/Places/Routes/Matrix/Navigation podľa potvrdenej topológie; aktuálny JAR/schema, oddelené secrets | AC-02; žiadne TLS bypass, skutočné address/route/guidance/GPS; init SDK alebo fake viewport nestačí |
| DG-05 | Customer driver/payment/rating projekcia neúplná → identita a payment stav sú kritické pre čitateľný CARD demo tok, rating dopĺňa obrazovku | IMPLEMENTATION / P1; nepravdivé „zaplatené“ je P0 chyba | DEC-07; DEMO-13 read kontrakt → DEMO-05 | BookingJson/RideViewModel/RideScreen namapujú existujúce BookingView driver/vehicle/payment/rating; owner image a rating API. Kontakt Drivera len cez schválený nový kontrakt, ak potrebný | AC-05; authorized≠captured, legacy nulls, fotografia fallback/ownership, duplicate rating a historický snapshot |
| DG-06 | Chýba Home GPS/recenter, cestná geometria, kapacita a draft editácie → stále relevantné, nevyrábať novú kalkuláciu ceny | IMPLEMENTATION + CONFIGURATION / P1 | DEC-06/07; DEMO-02 → DEMO-06 | Použiť existujúci map adapter a quote route. Google VerifiedRoute už má encodedPolyline, Customer QuoteView ju zahadzuje; OSRM adapter ju dnes neposkytuje. Návrat z editácie nesmie pred potvrdením zmazať pôvodný bod/quote | AC-06; lat/lon, VIA order, nullable geometry, Back/cancel draft, cena po zmene quote a veľký font |
| DG-07 | Driver má namiesto adries súradnice, prázdne offer metriky a neúplnú vlastnú identitu → zostáva reálna UX/datová medzera | IMPLEMENTATION / P1 | DEC-06/07; DEMO-06, vlastný profilový read v tomto balíku | RideStop/mapper namapujú existujúce labels. Rozšíriť iba chýbajúce schválené owner projekcie profilu a offer metriky cez Driver/Dispatch/Pricing application služby; nezískať cudzie repositories ani zobraziť synthetic ETA/earning | AC-06; presné vs generalizované offer údaje, absent metrics, stale ETA, profil bez mena/fota a dlhé adresy |
| DG-08 | Driver nemá CANCEL/ABORT a CANCELLED renderer je nedostupný → schválený predštartový abort ešte potrebuje implementáciu a bezpečné VOID/uncertain capture pravidlá | IMPLEMENTATION / P1; nesprávny charge/release je P0 | DEC-04 APPROVED; DEMO-13 → DEMO-07; pred terminálnymi push dokončiť kontrakt | Rozšíriť existujúci Booking/Dispatch prechod ASSIGNED/ARRIVED→ABORTED s dôvodom, lock/audit/reservation/payment lifecycle a Driver commands/recovery. Customer neukáže nepovolené ASSIGNED→CANCELLED | AC-07; accept/cancel/start/complete race, jeden terminal audit/release/VOID, unknown capture a zakázané prechody |
| DG-09 | Customer FCM/inbox chýba, Driver provider OFF → samotné credentials nestačia. Backend device registrácia aj PushSettings sú Driver-only | IMPLEMENTATION + CONFIGURATION + DISABLED + UNVERIFIED / P1, povinný background gate vo finále | DEC-05/07; DEMO-02/07 → DEMO-08 | Rozšíriť existujúci notifications modul, RBAC a schema pre Customer recipient bez DRIVER role; izolované applicationId/session-family a nový Customer adapter. Driver zachová aktuálny tap→fresh GET | AC-08; skutočný Firebase foreground/background/tap, token rotation/revocation, stale event, account switch, permission denial; inbox DEFERRED |
| DG-10 | Customer `/me` outage zvýši epochu a zahodí draft → pre návrat z hosted checkoutu a ride recovery je ešte dôležitejší | IMPLEMENTATION + existujúca policy / P1; duplicate payment musí zostať P0 invariant | DEC-07; DEMO-09, koordinácia DEMO-13 | AuthRepository odlíši prechodnú nedostupnosť od invalidácie; zachovať vlastný pending/draft kontext, skryť alebo zamknúť stale akcie, po fresh /me obnoviť vlastný booking. PII nepersistovať bez rozhodnutia | AC-09; 401/403/revokácia/ambiguous refresh fail-closed, outage bez replay POST, A→B, restart a návrat Custom Tabs |
| DG-11 | Konkrétne textové/fallback nedostatky a otvorený vizuálny gate → ostáva polish bez redizajnu | IMPLEMENTATION + UNVERIFIED / P2 | DEC-09; DEMO-12 po stabilných kontraktoch | Neutrálne Customer labely vo Driver UI, konzistentný First Class asset/fallback, existujúce tokeny, clipping/touch/IME a map attribution | AC-12; malé/veľké displeje, font 200 %, landscape, TalkBack a výslovný vizuálny súhlas |
| DG-12 | Zlyhal multi-JVM hard-crash/restart test, active_offer_id null → príčina stále UNKNOWN; gate má byť uzavretý pred demo aktiváciou | REGRESSION / P1; otvorený stabilizačný gate Etapy A | DEMO-10; žiadny provider súhlas na izolovanú diagnostiku netreba | Zmerať offer expiry/generation/lease a peer startup/readiness. Overiť hypotézu reálneho času, nie automaticky meniť TTL alebo ignorovať null. Najmenšia oprava v preukázanom mieste | AC-10; pôvodný crash invariant, legitímna expiry, fencing a jedna capacity reservation, potom celý verify bez skip/retry |
| DG-13 | Customer Next/Done focus test zlyhal na 320×568 dp, veľký viewport PASS → úzky input problém, nie dôkaz nefunkčného loginu | REGRESSION / P1 | DEMO-11; zachovať aktuálny auth WIP | Určiť presnú iteráciu formulára, traversálny target a IME/relocation súbeh. Opraviť focus wiring v AccountScreen/TaxidoTextField len podľa reprodukcie | AC-11; rovnaký assertion na oboch viewports/fontoch, password toggle, error/supporting text, Next/Done/Back; žiadne dodatočné kliknutie do druhého poľa |

### Nová kritická platobná závislosť PL-PAY-01

`PaymentService.cardAdvertised()` vracia false, ak je prítomný `scenarioAJournal()`; názov getteru pokrýva aj B journal. `PaymentIntentService.requireJournalIdentity()` vyžaduje presnú zhodu intentId/quoteId/key so súborom. Android `BookingCommands.create()` tieto identity generuje sám po capability checku. **A/B operational runner preto nemožno označiť za hotový natívny Android checkout iba zapnutím flags.**

Navrhnuté riešenie v DEMO-13-I má najprv vybrať najmenší schválený admission variant: izolovaný Sandbox runtime s povolenými test účtami/limitmi a auditovaným serverovým/ingress gate, ktorý využije existujúci intent owner a pripustí natívne identity až po presnom súhlase. Najprv sa preverí, či stačí bezpečne nakonfigurovať existujúci všeobecný Sandbox režim bez operator journalu; ak nie, doplní sa úzky admission krok nad tým istým intentom. **Žiadne bezpodmienečné `card=true`, odstránenie journal validácie, klientsky provider bypass ani druhý platobný systém.** Rozhodnutie, či je potrebná malá zmena kódu alebo len schválené isolated deployment nastavenie, musí byť výstupom DEMO-13-I, nie domyslený dnešný fakt.

V schválenom baseline zostávajú P0: konkrétny finančný admission, funkčný a aktuálne overený native Sandbox authorization→capture, spoločné prostredie/navigácia, live ride tracking a nová Driver história/earning evidencia. Scope konflikt DG-01 je pre nové demo uzavretý; platobný implementačný/overovací gate ostáva otvorený. Existujúce bezpečnostné kontroly sa zachovajú.

## 4. Chýbajúce Customer obrazovky a funkčné stavy

Obrazovky s funkčnou kostrou sa doplnia na mieste. Neplánuje sa ich prepis ani redizajn.

| Obrazovka/tok | Existujúce | Potrebné doplnenie / presný stav | Balík |
|---|---|---|---|
| Login/register/OTP/reset | Aktuálne AccountViewModel/AccountScreen, bezpečný store a serverové API | Opraviť malý Next/focus; schválený test účet/verification; zachovať všetok existujúci AUTH-UX WIP | DEMO-11/02 |
| Home | Mapa na požiadanie, vstup cieľa, aktívna karta, navigácia | Location/recenter, čerstvý active stav po návrate, GPS off/denied fallback bez straty adresy | DEMO-06/09 |
| Route/quote/kategórie | Places/map picker, VIA, serverová cena a TTL | Cestná geometry, bezpečný cancel editácie, kapacity, pravdivé unavailable kategórie, nová cena po zmene vyžaduje potvrdenie | DEMO-06 |
| CARD potvrdenie/hosted checkout | Methods API, durable intent, Custom Tabs, Sandbox label | Schválená native admission integrácia, PENDING/UNKNOWN/REJECTED/EXPIRED, zatvorený browser, návrat do popredia a po process death, vyčerpaný polling budget | DEMO-13/09 |
| SEARCHING | Detail polling, cancellation dialog | No-driver/expiry a offline/restart v novom CARD toku; platobný void stav nezamieňať so samotným CANCELLED | DEMO-07/13/09 |
| ASSIGNED/ARRIVED/IN_PROGRESS | Spoločný detail, stav, vozidlo/EČV, stop markery | Reálny driver snapshot/foto/farba/rating, povolený kontakt, live marker/freshness, dostupná safety pomoc a terminal push | DEMO-03/05/08 |
| COMPLETED/payment/rating | Súhrn a serverová objednaná cena | Skutočný receipt AUTHORIZED/CAPTURED/VOIDED/REFUNDED podľa servera, loading/unknown/error, jednorazový rating; žiadna lokálna úhrada | DEMO-05/13 |
| História/detail | Owner list/detail, active/history scope, empty/error/loading | Nemenný driver/vehicle snapshot a payment/rating aj po terminále; po dokončení/refreshe bez starého assignmentu | DEMO-05 |
| Notifikácie/pomoc | Poctivý unavailable panel a FAQ | Customer device/event/tap transport; inbox DEFERRED. Priama pomoc z jazdy podľa DEC-07, bez fiktívneho support doručenia | DEMO-08/05 |

Samostatná platobná Deep Link obrazovka nie je automatická požiadavka. Aktuálny manifest registruje iba HTTPS reset `/nove-heslo`; najmenší variant používa existujúci návrat z Custom Tabs, `ON_RESUME` a owner GET recovery. Ak DEC-08 vyžaduje automatický app return, pridá sa striktne overený odkaz ako navigačný hint a potrebné origin/assetlinks nastavenie; nikdy ako dôkaz zaplatenia.

## 5. Chýbajúce Driver obrazovky a funkčné stavy

| Obrazovka/tok | Existujúce | Potrebné doplnenie / presný stav | Balík |
|---|---|---|---|
| Login/session/profile eligibility | Auth owner, role/approval/vehicle checks | Testovací schválený Driver a vozidlo, fyzické permission/OEM potvrdenie | DEMO-02/12 |
| Home ONLINE/OFFLINE | Serverová presence, jeden DriverShift/FGS owner | Živá mapa/pozícia, presný GPS receipt/degraded stav, po jazde vedomý správny režim dostupnosti | DEMO-02/03 |
| Ponuka | Polling, ACCEPT/DECLINE, monotónny čas, durable commands | Povolené address preview/metriky zo servera, skutočné background upozornenie, expired/unavailable/súbežný accept | DEMO-06/08/10 |
| Pickup/ARRIVED/IN_PROGRESS | Serverové lifecycle commands a potvrdenia, contact read | Čitateľné adresy, povolené storno, reálne SDK guidance/ETA/distance, live sharing; šoférske akcie ostávajú serverové | DEMO-02/03/06/07 |
| Completion | Receipt s časmi a lokálnym kontextom | Autoritatívna cena/payment stav a nevyplatiteľný demo earning; capture pending/unknown bez klamlivého úspechu | DEMO-04/13 |
| História/detail | `HISTORY` renderer vetva bez cieľa/dátového toku | Dosiahnuteľné owner list/detail API a navigation entry; completed/aborted záznam a načítanie po novom procese | DEMO-04 |
| Zárobky | Existujúci EarningsOwner/EarningsScreen, historický DEMO read | Oddeliť staré DEMO od Sandbox evidencie; nový záznam/aktualizácia, schválený serverový denný súhrn, bez sčítania iba aktuálnej stránky | DEMO-04 |
| Zrušenie/abort | `CANCELLED` renderer bez mapper výsledku; CANCEL/ABORT command chýba | Schválené serverové terminálne operácie, jasný výsledok, release/FGS/navigation cleanup a ďalšia jazda | DEMO-07 |
| Môj profil | Email/approval/vozidlo; meno v UI zostáva „—“ | Schválená vlastná osobná projekcia a fotografia/fallback bez vymyslenej identity; self-service dokumenty ostávajú mimo dema | DEMO-06 |
| Upozornenia | Driver Firebase adapter a settings; provider/config OFF | Reálna registrácia/delivery/rotation/revoke; inbox DEFERRED | DEMO-08 |

## 6. Mapa závislostí a implementačné poradie

### Zachované etapy s jedným nevyhnutným doplnením

| Etapa | Odporúčané poradie | Dôvod a hranica |
|---|---|---|
| A — rozhodnutia/stabilizácia | **DEMO-01 → DEMO-10 → DEMO-11**, potom návrh a controlled implementácia **DEMO-13-I** | Pôvodné poradie sa nemení. Diagnostika nevyžaduje GoPay/Google. DEMO-13-I možno vykonávať po stabilizácii kontraktu bez externých providerov |
| B — funkčné jadro | **DEMO-02 → DEMO-03 → DEMO-04**, s integračným vetvením **DEMO-13-V po DEMO-02** | Native checkout/capture potrebuje aktuálny runtime, quote, Driver dispatch a finančný súhlas. Samotná implementácia history/tracking nepotrebuje vykonať finančný POST; používa controlled fixtures |
| C — obrazovky | **DEMO-05 → DEMO-06 → DEMO-07 → DEMO-08 → DEMO-09** | Zachovať používateľom navrhnuté poradie. Existujúce detail/policy kontrakty sa zafixujú v A; terminálna policy/endpoint sa dokončí pred terminálnymi push. Recovery akceptácia musí opätovne pokryť checkout aj tracking |
| D — finálne overenie | **DEMO-12** | Všetky povinné implementačné, device, provider a prevádzkové gates na tej istej finálnej revízii |

Tvrdé závislosti nižšie sú závislosti integračných/akceptačných gates, nie zákaz písať izolované unit testy alebo pripraviť dokumentačný kontrakt skôr. DEMO-10 a DEMO-11 nemajú medzi sebou technickú závislosť; poradie A je stabilizačná priorita. DEMO-13-I/V sú dve odovzdania jedného balíka, nie dva platobné systémy.

```mermaid
flowchart LR
    A["DEMO-01: schválený baseline; otvorené detaily podľa DEC"] --> P["DEMO-13-I: native payment kontrakt a controlled testy"]
    A --> E["DEMO-02: spoločný runtime a provideri"]
    E --> T["DEMO-03: live tracking"]
    A --> H["DEMO-04: history a demo earning"]
    P --> H
    P --> C["DEMO-05: Customer detail a payment projekcia"]
    E --> G["DEMO-06: geography, draft a Driver údaje"]
    A --> X["DEMO-07: cancel a abort"]
    P --> X
    E --> N["DEMO-08: push"]
    X --> N
    A --> R["DEMO-09: session a recovery"]
    E --> V["DEMO-13-V: autorizované Sandbox overenie"]
    P --> V
    D["DEMO-10: crash regresia"] --> V
    K["DEMO-11: focus regresia"] --> V
    T --> F["DEMO-12: finálny gate"]
    H --> F
    C --> F
    G --> F
    N --> F
    R --> F
    V --> F
    X --> F
```

**Kritická externá cesta:** DEC-01/02/06/08 → aktuálny runtime/TLS/tarifa/identity (DEMO-02) + native admission/checkout (DEMO-13-I) → skutočný Sandbox authorization/Driver completion/PAID (DEMO-13-V) → preukázaná nová história a earning (DEMO-04) → finálny dual-APK/device gate (DEMO-12). DEMO-03 live GPS/Navigation je rovnako povinná vetva z DEMO-02. FCM, storno a recovery sú ďalšie povinné vstupy do finále. Bez merania kapacít a potvrdených externých okien sa netvrdí kalendárna dĺžka kritickej cesty.

DEMO-13-V nepotrebuje dokončený nový earning k tomu, aby overil existujúci capture; DEMO-04 nepotrebuje skutočný capture na napísanie bezpečných testov. Preto sa tieto dve aktivity nesmú navzájom zacykliť. Finálne GO však vyžaduje ich spoločný dôkaz.

## 7. Detailný rozsah implementačných balíkov

S/M/L označuje relatívnu komplexnosť, nie termín alebo prísľub človekodní. Nižšie sú budúce práce; nič z nich nebolo touto úlohou implementované.

### DEMO-01 — Potvrdenie CARD-only demo a earning policy

**Priorita/komplexnosť:** P0 / S technicky, rozhodovacia závislosť. **Nálezy:** DG-01/DG-03, PL-PAY-01. **Vstup:** tento plán a ADR-004. **Dotknuté:** produkt, Payments/Earnings/DB owners, Android/ops/QA.

**Rozsah:** zaznamenať schválené časti DEC-01 až DEC-09 a zodpovedné roly, povinné vs odložené obrazovky a oddeliť produktové rozhodnutie, implementačnú pripravenosť a súhlas na živé služby/finančné volania. Schválené kritériá sú v existujúcej produktovej autorite; zostáva uzavrieť otvorené účtovné a finančné/prevádzkové podmienky AC-01. ADR-004 ani audit sa nemenia. Nový earning potrebuje schválený účtovný kontrakt, nie tiché znovuzapnutie historického DEMO.

**AC-01:** (1) existuje konkrétny schválený baseline a rozsah každého E2E; (2) CASH zostáva zakázaný, produkčný checkout/payout OFF; (3) rate/version/timezone/účtovný okamih a void/abort pravidlá sú jednoznačné; (4) finančný opt-in má oddelený owner, limity a cleanup; (5) žiadny stav COMPLETE/GO nevzniká iba podpisom plánu.

**Aktuálne vyhodnotenie DEMO-01:** PARTIAL / PRODUCT_BASELINE_APPROVED / AC-01_OPEN. Kritériá (1), (2), (5) splnené pre rozhodovací scope; (3), (4) čiastočné a ako celok nesplnené. Chýbajú číselné/verziované účtovné pravidlá a konkrétne finančné limity/prevádzkový handover. Pôvodné AC sa nezmäkčujú; podrobnosti vlastní [produktová autorita](mobile-product-architecture.md#demo-01), výsledok [STATUS](../STATUS.md#demo-01). Otvorené údaje neblokujú izolované DEMO-10/11.

**Testy:** review kontraktov/traceability; existujúce CASH deny, capability/default-OFF, late authorization a production isolation testy musia zostať. Implementačné balíky dostanú nové akceptačné testy až po rozhodnutí. **Dokumentácia pri neskoršej realizácii:** príslušná produktová referencia, Earnings policy, matica a STATUS iba podľa skutočne vzniknutého výsledku.

### DEMO-10 — Diagnostika backendovej hard-crash/restart regresie

**Priorita/komplexnosť:** P1, stabilizačný gate A / M. **Nález:** DG-12. **Závislosti:** aktuálny testovací zdroj a izolované PostGIS fixture, bez live credentials. **Moduly:** dispatch orchestration/coordination; test `AutomaticDispatchMultiJvmIntegrationTest`, `Ad03Peer`, `Ad03TestEnvironment` a iba preukázane dotknutý production owner.

**Rozsah:** získať časovú os CREATED/EXPIRES/peer ready/process/generation/lease/worker tick bez citlivých dát. Overiť, či null na L53 vznikol legitímnou expiráciou 15-sekundového offer okna počas reštartu, alebo chybou recovery/claim. Príčina nie je dnes známa. Až podľa výsledku upraviť najmenšie miesto: produkčný recovery alebo fixture koordináciu tak, aby nezávisle dokázala neexpirovanú obnovu aj správnu expiráciu. Nezvýšiť business TTL iba kvôli testu, nevypnúť expiration worker a nevymeniť assertion za tolerovanie null.

**AC-10:** (1) príčina má konkrétnu časovú/SQL/application evidenciu; (2) pôvodný crash invariant prejde pre preukázane neexpirovanú ponuku; (3) samostatný legitímny expiry prechod prejde bez obnovenia neplatnej ponuky; (4) fencing/leases a jedna rezervácia ostanú; (5) celý backend verify na finálnej revízii je úspešný bez skip/retry úprav.

**Regresie:** všetky štyri `AutomaticDispatchMultiJvmIntegrationTest`, hard process death, lease prevzatie, decline→ďalší kandidát, double accept, audit a search expiry. Cielené opakovanie na zistenie príčiny má uchovať všetky výsledky; nie „retry until green“. **Dokumentácia:** STATUS s root cause a checkout identity, nie prepis pôvodného auditného FAIL.

### DEMO-11 — Customer Next/Done a focus na malom displeji

**Priorita/komplexnosť:** P1 / S. **Nález:** DG-13. **Závislosti:** aktuálny AUTH-UX WIP, rovnaký test/IME a obidve veľkosti. **Moduly:** Customer AccountScreen, TaxidoTextField a prípadný úzky focus helper existujúceho formulára.

**Rozsah:** identifikovať konkrétny formulár a input, kde Next neodovzdá focus. Zvážiť explicitný focus target len tam, kde reprodukcia preukáže chybu automatického traversal; nesmerovať focus na toggle/CTA a nezrušiť relocate celého poľa nad IME. Zachovať validáciu, password visibility, výšku a aktuálny dizajn. Nepridať do testu klik na druhé pole, sleep alebo retry iba na zakrytie problému.

**AC-11:** pôvodný `everyAccountFormUsesNextThenDoneWithoutBypassingValidation` prejde na ≈411×923 dp aj 320×568 dp, pri 100/200 % písme; Next má správny target, Done tú istú validáciu ako CTA; label/error/posledné pole sú nad IME, Back zachová krok a toggle nezmení text/selection.

**Regresie:** AccountProfileDeviceTest, KeyboardInsetsDeviceTest, PasswordVisibilityDeviceTest a relevantné JVM validation testy; login/register/verification/change-email/reset/profile. Screenshoty iba pri samostatnej výslovnej požiadavke. **Dokumentácia:** úzky výsledok v STATUS; pôvodný malý FAIL zostáva v audite.

### DEMO-02 — Spoločné prostredie, geografické služby a navigácia

**Priorita/komplexnosť:** P0 / L integračne. **Nález:** DG-04. **Závislosti:** DEC-06, prevádzkový súhlas; otvorenie demo runtime až po stabilizačných gates A. **Moduly:** existujúci Backend/ops, obidve APK build properties/platform adapters, pricing/dispatch a Google Navigation boundary.

**Rozsah:** pripraviť izolovaný aktuálny runtime s V42 WIP identitou zodpovedajúcou JAR/APK; oddelená migration/runtime rola, TLS verify-full a podporovaný ADMIN onboarding. Preferovať novú izolovanú DB namiesto automatickej migrácie zachovanej historickej V40 finančnej DB. Origin musí bezpečne obslúžiť mobilné bearer auth/quote/booking/Driver cesty, callback a return podľa allowlistu; existujúca Next-only staging proxy sama nedokazuje ingress Driver API. Otestovať skutočnú dôveryhodnosť certifikátu z oboch APK bez TLS bypass.

Skonfigurovať oddelené Customer Maps/Places, server Routes/Matrix a Driver Navigation key. Driver Navigation SDK je existujúci mapový owner; nepridať druhý mapový/GPS SDK. Quote a dispatch workers, search/offer expiry, coverage, tariff interval a skutočné vozidlá musia byť explicitne pripravené. OSRM Route/Table ostáva existujúca možnosť na schválenú serverovú trasu/ETA, ale nenahrádza Google mapu, Places ani skutočnú turn-by-turn; dnešný OSRM fare adapter neposkytuje encodedPolyline.

**AC-02:** (1) dve APK nad rovnakým aktuálnym bezpečným backendom a test účtami; (2) aktuálny quote, tarify a dispatch s 15 s ponukou; (3) skutočný address selection a road route; (4) vedomá native guidance pickup→VIA→dropoff s ETA/distance a cleanup; (5) presné artifact/config identity bez secrets; (6) OFF/denied/quota/outage stavy sú zrozumiteľné; (7) žiadny produkčný merchant alebo dátový store.

**Regresie:** Google Routes/Matrix a OSRM contract tests podľa zvoleného providera, bezpečný API ingress/RBAC, NavigationOwner/Google adapter, permission/GPS denial a fyzický guidance smoke. Live testy až po schválení. **Dokumentácia:** upraviť existujúci staging/provider runbook pre skutočnú topológiu a schema verziu, nie založiť paralelný deployment návod.

### DEMO-13 — GoPay Sandbox a natívny Customer checkout

**Priorita/komplexnosť:** P0 / L. **Nálezy:** aktualizovaný DG-01, DG-05/DG-10 platobné hranice a PL-PAY-01. **Moduly:** existujúce PaymentIntentService/PaymentService/GoPayLifecycle/worker/ops, Customer BookingCommands/BookingViewModel/BookingScreen/PaymentIntent parser/pending store; pri return stránke existujúca webová hranica, bez druhého backendu.

**DEMO-13-I — implementácia a controlled dôkaz, Etapa A/B:**

- Zafixovať DEC-08 a najmenší kompatibilný native admission režim. Presná fare/quote consent a auditovaný limit zostanú; capability sa nezapína obídením journalu.
- Zachovať jeden durable Customer intent pred POST, serverovú idempotenciu a GET-first reconciliáciu. Rozlíšiť bezpečné explicitné opakovanie pôvodného requestu od nebezpečného nového CREATE po nejednoznačnom provider výsledku.
- Doplniť iba preukázané UI/recovery medzery: otvorenie/zatvorenie Custom Tabs, chýbajúci browser, návrat z backgroundu, timeout polling budgetu, process death a oddelenie intent stavu od payment receiptu. App return odkaz pridávať iba pri schválenom UX dôvode; pre základný variant stačí explicitný návrat a existujúci resume/GET.
- Preskúmať aktuálny `BookingViewModel.restore`/prepare tak, aby nová jazda nepoužila starý confirmed booking a aby UNKNOWN nesprístupnil náhradný intent. Rozlišovať expirovaný quote, odmietnutú kartu, neprerušenú autorizáciu a serverovo potvrdenú kompenzáciu.
- Nahradiť zastarané CASH predpoklady existujúceho Android cross-app harnessu aktuálnym CARD UI/API. Controlled test musí byť jasne označený; nesmie dostať produkčný režim na manuálne AUTHORIZED alebo bypass finančného guardu.
- Ak chýba zobrazenie receiptu, využiť existujúci owner GET `/api/v1/bookings/{id}/payment` alebo aditívny `BookingView.payment`; finálnu Customer prezentáciu vlastní DEMO-05, nie druhý payment ViewModel.

**DEMO-13-V — oddelene schválené provider overenie, Etapa B a finálne D:** aktuálny runtime DEMO-02, vysporiadané A gates, fresh nefinančný preflight bez vytvárania quote, nový schválený origin/okno/účty a konkrétny quote/centy. Najprv overiť príslušný authorization/cancel/void bezpečnostný tok, potom novú natívnu B jazdu s automatickým Driver dispatch a completion až po `PAID/CAPTURED`. Historické A journals sa nerecyklujú, B wrapper sa nepovažuje za natívny UI test. Každé ďalšie finančné vykonanie musí byť v počte a limite DEC-02; Povinné E2E-01 a E2E-14 vyžadujú aspoň dve nové kompletné úspešné Sandbox jazdy/capture. Konkrétne finančné povolenie oboch je stále PENDING.

**AC-13:** (1) card capability len v schválenom Sandbox admission stave, CASH/production ostávajú deny; (2) jedna nemeniteľná trojica intentId/quoteId/key a jedna provider/Booking väzba; (3) žiadny Booking pred overeným aktuálnym AUTHORIZED a platným quote; (4) hosted return nepovie „zaplatené“; (5) COMPLETE→jeden CAPTURE, aktuálne S2S PAID→CAPTURED na presné centy/EUR; (6) cancel/late quote→povolený VOID→CANCELED/VOIDED bez novej jazdy; (7) nejasný CREATE bez provider ID zostane blokovaný na operátorskú reconciliáciu, žiadny nový finančný POST; (8) unknown capture sa overuje statusom, bez automatického void/refund/re-capture; (9) korektná callback evidencia podľa DEC-08 a hold-safe shutdown, zero unresolved/review/open work pred uzavretím okna.

**Regresie:** PaymentIntentTest/BookingCreateTest, existujúce GoPayFoundationIntegrationTest/GoPayLifecycleIntegrationTest/GoPayPaymentGatewayTest/GoPayNotificationControllerTest, pricing TTL, lost CREATE/capture/restart/fencing/ownership, aktuálny native dual-APK harness. `GoPayBReadinessIT` a `GoPayBProductionRuntimeIT` sú samostatné existujúce entry points; názov alebo bežný `verify` nie je dôkaz ich vykonania. Ich režim/príkaz sa pred použitím bezpečne preverí. Live status/OAuth alebo finančné operácie sa nespúšťajú ako bežný unit test. **Dokumentácia:** aktualizovať existujúci GoPay runbook a Android payment recovery kontrakt podľa skutočného delivery; staré A/B approvals zostávajú vlastnými checkpointmi.

### DEMO-03 — Live GPS Customer ↔ Driver

**Priorita/komplexnosť:** P0 / M. **Nález:** DG-02. **Závislosti:** DEMO-02 a DEC-07; živá validácia potrebuje autorizovanú test jazdu, controlled implementácia nie. **Moduly:** Customer MainActivity/RideViewModel/CustomerTrackingCore/map adapter; DriverWorkspace/DriverShift/DriverLocationService a existujúci ride location API.

**Rozsah:** explicitne zapojiť existujúci Customer reader v povolenom demo variante, zachovať foreground budget/expiry, odstrániť bod po strate oprávnenia alebo terminále. Driver debug/UAT opt-in a consent ponechať; žiadny druhý GPS source, FGS alebo samostatný polling owner. Dispatch a ride sharing sú rozdielne účely jedného pipeline. Release aktivácia nie je incidental cleanup.

**AC-03:** správny marker iba pre vlastný aktívny assigned Booking; údaje ≤ existujúcej server freshness/accuracy policy, starý bod sa nesmie stále tváriť živý; zamietnuté GPS/approximate/no consent majú fallback; 401/owner switch zastavia starý tok; po COMPLETE/ABORT/STOP/logout sa nezdieľa nepotrebná ride poloha; návrat k dispatchu podľa potvrdenej presence/shift policy a ďalšia jazda fungujú.

**Regresie:** CustomerTrackingTest, Driver RideTracking/DriverShift a server RideLocation tests; denied/off/on, stale/future sample, sieť/refresh, background/locked/device restart, identity A→B a žiadny duplicitný upload. **Dokumentácia:** tracking activation, privacy a STATUS pre skutočný emulator/device/provider rozsah.

### DEMO-04 — Driver história, detail a bezpečná demo evidencia zárobku

**Priorita/komplexnosť:** P0 / L. **Nález:** DG-03. **Závislosti:** DEC-03/07 a stabilný serverový Sandbox receipt kontrakt DEMO-13-I; produkčná finančná policy sa nemení. **Moduly:** Bookings/Dispatch application read hranice, Earnings doména/repository/API, DriverRepository/navigation/EarningsOwner/Screen; aditívna Flyway migrácia iba v samostatnom zadaní.

**DEMO-04-H** pokrýva vlastnú históriu a detail, historickú atribúciu, read-only platobný stav a obnovu obrazovky. Stav overenia a autoritatívny kontrakt sú v [STATUS](../STATUS.md#demo-04-h) a [Driver API](booking-fulfillment-details.md#driver-ride-history).

**DEMO-04-E** pokrýva serverový ledger, 10 % províziu Sandbox policy v1 a súhrny. [DEC-03](mobile-product-architecture.md#produktová-policy-demo-04-e) vlastní produktové schválenie a [STATUS](../STATUS.md#demo-04-e) skutočný dôkaz. Pôvodné AC-04 platia v plnom rozsahu.

**Schválená Sandbox policy:** provízia 10 % z pôvodného grossTotal zaokrúhlená HALF_UP na centy, zárobok je zvyšok. Booking fixuje policy v1. Uzavretie jazdy, stav úhrady a demo evidencia majú samostatné receipts. Súhrn v Europe/Bratislava počíta server zo všetkých vlastných záznamov v období.

V31 `PAYMENT_CONFIRMED_DEMO` vyžaduje historický `DEMO_SUCCEEDED`. GoPay Sandbox `CAPTURED` sa preto nesmie zapísať ako falošné `DEMO_SUCCEEDED` alebo dosiahnuť samotným prepnutím `DemoCommissionPolicy.enabled()`. Ak sa použijú existujúce ledger tabuľky, nová migrácia musí rozlíšiť účel/environment a korektný receipt dôkaz pre nové záznamy, pričom staré immutable riadky/constraints zostanú významovo zachované. Žiadna nová wallet, payout, saldo na vyplatenie alebo druhý payment systém. Uncertain payment zostáva uncertain; completed ride history sa nesmie skryť len preto, že capture ešte čaká.

**AC-04:** jedna completed jazda→jeden atribučne správny demo záznam; zobrazené bookingId/fare/metóda/payment a oddelené gross/commission/earning; opakovaný COMPLETE/reconciliation nevytvorí duplicitu; cancelled/aborted nesmie dostať completed earning; history aj pending payment prežijú restart; serverový denný súhrn má správne midnight/DST hranice; všetko označené „demo, nevyplatiteľné“, produkcia a historické DEMO ostávajú oddelené.

**Regresie:** DriverEarningsIntegrationTest a immutable/runtime permission testy, nové označené Sandbox ledger/history prípady, vlastník A/B, duplicate COMPLETE/capture observation, transakčný rollback, paging, zero/empty/error, day/timezone/DST, legacy rows a UI EarningsUiDeviceTest. **Dokumentácia:** existujúca Earnings referencia/schema model a matica až podľa doručenej schopnosti.

### DEMO-05 — Customer driver/payment/rating detail a safety pomoc

**Priorita/komplexnosť:** P1 / M. **Nález:** DG-05 a základná pomoc CUST-09. **Závislosti:** DEC-07 a serverový payment read DEMO-13-I. **Moduly:** existujúce BookingJson/View/RideViewModel/RideScreen, Booking commands/transport allowlist, existujúce server BookingView/image/rating API.

**Rozsah:** mapovať dostupný driver/vehicle/payment/rating vrátane nullable legacy dát; čítať immutable snapshot aj po terminále namiesto spoliehania sa na aktívny assignment read. Fotografia/fallback, meno/farba/EČV a rating ostávajú reálne údaje. Pridať rating submit cez existujúci endpoint, server duplicate guard a read-back po neistote; preskočenie podľa schválenej policy. Doplniť priamy safety/help vstup a iba povolený kontakt bez vymysleného čísla. Nevybudovať nový support/ticket backend.

**AC-05:** na aktuálnej aj historickej vlastnej jazde sú správne identity a receipt; AUTHORIZED/COMPLETED/UNKNOWN sa netvária ako CAPTURED; rating len vlastnej eligible COMPLETED jazdy, po uložení read-only a duplicate bezpečný; cudzie image/rating/contact zakázané; chýbajúca fotografia/adresa má korektný fallback, pomoc je dosiahnuteľná z jazdy.

**Regresie:** RideDetailCompatibilityTest/RideLifecycleTest, backend rating/driver-image/receipt integrity/ownership a relevantné Compose tests; capture pending, historical null, duplicate rating/race, refresh/account switch, font 200 %. **Dokumentácia:** Customer ride detail kontrakt, bez prepisu schváleného vizuálu.

### DEMO-06 — Geografické údaje, draft, kapacity a Driver projekcie

**Priorita/komplexnosť:** P1 / M–L podľa chýbajúcich owner read kontraktov. **Nálezy:** DG-06/DG-07. **Závislosti:** DEMO-02, DEC-06/07. **Moduly:** Customer location/map/route/quote, existujúce Pricing routing/tariff, Driver RideStop/mapper/profile/offers a application porty.

**Rozsah:** Home one-shot location/recenter s permission/GPS fallback; mapovanie overenej quote geometry do existujúcej mapy. Google `RoutingProvider.VerifiedRoute.encodedPolyline` a QuoteController/PriceQuote už prenášajú route; preferovať jeho reuse pred novým endpointom alebo ďalším provider requestom. Nullable geometry pri OSRM musí zostať pravdivá; ak je potrebná OSRM road geometry, rozšíriť existujúci routing adapter v jeho hranici a otestovať, nie potichu použiť Driver-only demo-map endpoint pre Customer.

Editácia adresy bude pracovný návrh, ktorý nahradí bod/quote až po potvrdení; cancel/Back zachovajú pôvodný bod. Skutočná zmena bodu/VIA/kategórie invaliduje quote a vyžiada nový serverový výpočet/consent. Kapacity majú overený zdroj; štyri enum názvy nenahrádzajú capacity kontrakt. Driver používa existujúce stop labels; chýbajúce schválené offer metriky/vlastné profilové údaje sa doplnia cez doménový owner. Customer fare ≠ Driver earning, trip duration ≠ pickup ETA; missing/stale metriky majú explicitný fallback. Offer preview musí zachovať produktovú privacy presnosť.

**AC-06:** road line sedí na quote/stops/VIA; lat/lon a poradie nie sú prehodené; Back/cancel search nestratí potvrdený bod/cenu; reprice vyžaduje potvrdenie; kapacity a Driver meno/adresy sú skutočné a dostupnosť je poctivá; main map insets/attribution/controls fungujú s panelom/IME a dlhými adresami.

**Regresie:** QuoteTest/route draft/Places/map programmatické assertions, nullable/invalid polyline, OSRM/Google contract, mimo coverage, VIA reorder, neúspešný search a cancel editácie, Driver parser/privacy a 200 % font. **Dokumentácia:** príslušná route/quote/Driver projection referencia, nové contract polia jasne označiť až po implementácii.

### DEMO-07 — Storno/abort a terminálna synchronizácia

**Priorita/komplexnosť:** P1 / M; finančná a capacity správnosť je tvrdý gate. **Nález:** DG-08. **Závislosti:** DEC-04 a existujúci PaymentService.lifecycle/GoPayLifecycle kontrakt DEMO-13. **Moduly:** BookingService/StateMachine, Dispatch application/commands/recovery a UI oboch APK; audit/reservation migrácia len ak potrebná a vždy nová.

**Rozsah:** Customer SEARCHING→CANCELLED a Driver ASSIGNED/ARRIVED→ABORTED s dôvodom, bez poplatku; ownership a atomické uvoľnenie rezervácie s auditom. Súčasná state machine pozná ABORTED; aktuálny Driver controller nemá jeho writer. Nový endpoint je technický návrh, musí zachovať serverovú hranicu. Customer ASSIGNED cancel ani bežné jednostranné IN_PROGRESS storno sa nezavádzajú. Incident/predčasné ukončenie prebiehajúcej jazdy vyžaduje samostatné rozhodnutie. Terminálny výsledok zastaví nepotrebné nav/ride tracking, obnoví dovolenú presence a informuje obidva klienty.

**AC-07:** jeden terminálny prechod/audit/release; oneskorený ACCEPT/START/COMPLETE rešpektuje víťazný serverový stav; predcapture povolené storno frontuje najviac jeden VOID a úhrada sa potvrdí až CANCELED/VOIDED; pri neistom capture žiadny automatický konkurenčný void/refund; completed/captured storno nepredstiera refund; druhá jazda je možná bez starej rezervácie.

**Regresie:** všetky lifecycle/receipt/fulfillment/acceptance/lease testy, nové abort prípady podľa schválených povolených aj zakázaných fáz, race a duplicate request, owner A/B, lost response a next ride. **Dokumentácia:** kanonický state transition/cancel/payment kontrakt, nie nové paralelné enumy.

### DEMO-08 — Customer a Driver FCM

**Priorita/komplexnosť:** P1 / L pre nový Customer recipient kontrakt. **Nález:** DG-09. **Závislosti:** DEMO-02, stabilná terminálna policy DEMO-07, DEC-05/07. **Moduly:** existujúce notifications/outbox/device/security/schema, Driver AndroidPush a nový Customer platform adapter v samostatnej APK.

**Rozsah:** Driver potrebuje schválený projekt/config a živé overenie. Customer potrebuje implementáciu, nielen kľúč: DeviceController je `/drivers/me/devices`, DeviceService vyžaduje Driver a PushSettings povoľuje Driver applicationId. Rozšíriť existujúci modul o explicitný Customer owner/recipient contract a potrebnú aditívnu migráciu bez rozšírenia role na DRIVER, miešania sessions alebo druhého outbox systému. Serverové ride eventy vydávať po správnej transakčnej zmene s dedupe, push je hint→owner fresh GET, nie autorita ride/payment.

**AC-08:** live Firebase doručí Driverovi novú ponuku/zrušenie/relevantnú zmenu a Customerovi priradenie/príchod/štart/dokončenie/zrušenie a ďalšie kritické existujúce doménové stavy v popredí aj pozadí; tap/duplicitný či stale event vždy fresh owner GET; log out/revoke/rotation/account switch neotvoria cudziu jazdu; Android 13+ denial a vypnutý channel majú fallback; žiadna PII na lockscreen. Perzistentný inbox je DEFERRED do ďalšej testovacej fázy, UI ho nesmie predstierať.

**Regresie:** MobilePush/Device/notification contract a security testy, outbox atómovosť/dedupe/leases, recipient identity/cross-app boundary, foreground/background/tap, expired offer, token rotation a permissions na fyzických zariadeniach. HTTP provider acceptance/handler injection ostávajú iba controlled dôkaz. **Dokumentácia:** mobile push contract vrátane Customer scope a presnej activation hranice.

### DEMO-09 — Customer offline/recovery bez straty vlastného kontextu

**Priorita/komplexnosť:** P1 / M. **Nález:** DG-10. **Závislosti:** DEC-07, spolupráca s existujúcimi booking/payment/route owners; finálne testovať DEMO-13 a DEMO-03. **Moduly:** Customer AuthRepository, shell, Route/Booking/Ride ViewModels a existujúce šifrované pending stores.

**Rozsah:** oddeliť bounded dočasnú NETWORK/UNAVAILABLE od definitívnej 401/revokácie/protokolového odmietnutia; zachovať iba kontext tej istej identity, kým sa nedá bezpečne revalidovať. Počas neistoty nepripustiť nové serverové mutácie ani odomknúť stale chránené údaje. Nevymyslieť offline auth. Pre draft preferovať pamäťové zachovanie pri resume; požiadavka na durable procesový draft/PII sa potvrdí zvlášť. Aktívna jazda sa obnovuje z autoritatívneho servera, finančný intent z existujúceho secure journalu.

**AC-09:** dvojitý krátky `/me` výpadok nezničí vlastný draft/pending identity len kvôli návratu z browsera; recovery znovu overí účet/booking; 401/403/revokácia a ambiguous single-use refresh ostávajú fail-closed bez slepého replay; iný účet nikdy nedostane starú trasu/jazdu; create/accept/start/complete/financial POST sa automaticky neopakujú.

**Regresie:** existujúce AuthRepositoryTest vrátane dnešného bounded outage testu musí dostať zámerne zmenenú očakávanú policy iba po jej schválení, nie byť vymazaný; súbežné 401, lost refresh/ROTATING, logout pending, offline resume, process death, Custom Tabs return a A→B. **Dokumentácia:** Customer session/recovery referencia a konkrétne výsledky v STATUS.

### DEMO-12 — UI/UX polish a finálny GO/NO-GO gate

**Priorita/komplexnosť:** P2 polish, P0 výstupný readiness gate / M, externé device overenie bez odhadu termínu. **Nález:** DG-11; integruje všetky povinné nálezy. **Závislosti:** všetky príslušné balíky, DEC-09 a presný finančný súhlas pre finálne Sandbox jazdy.

**Rozsah:** zachovať súčasný dizajn oboch aplikácií; opraviť konkrétne neutral wording/fallback/touch/clipping problémy bez redizajnu. Overiť skutočné mapové vrstvy/panely, nie iba prázdny map stub. Spustiť aktuálne automatické regresie, upravené CARD E2E, dve samostatné identity/APK a požadované fyzické scenáre. Zaznamenať checkout vs PR head/base, WIP identity, APK/JAR/config hashes, provider/synthetic hranice a všetky failures/skips.

**AC-12:** celý checklist v §11 je splnený na finálnej revízii; P0 a nevyriešené povinné funkčné regresie nie sú otvorené; dve nové kompletné jazdy/void/recovery majú požadovaný dôkaz; provider/payment/earning stavy sú oddelené; žiadny unresolved finančný backlog po uzavretí; explicitné vizuálne schválenie a GO zodpovedného vlastníka. Skutočný capture počas dema bez serverového PAID/CAPTURED dôkazu nikdy nestačí.

**Regresie:** §8 a §10, JVM/DB/security/concurrency, Compose/layout/a11y a fyzické GPS/FGS/FCM/Navigation; malé/veľké displeje, 100/200 % font, landscape/IME/TalkBack. Screenshot capture je OFF, pokiaľ nie je výslovne schválený. **Dokumentácia:** STATUS a príslušné existujúce evidence owners s novou provenance; plán ani starý audit sa neprepisujú na PASS bez behu.

## 8. Presné akceptačné a testovacie gates

AC-01 až AC-13 vyššie sú akceptačné kritériá balíkov. Označenie AC znamená budúci požadovaný dôkaz, nie existujúci test s vymysleným názvom. Nové testové triedy/URI/schema polia sú až výsledkom samostatnej implementácie.

| Gate | Povinný dôkaz | Čo nestačí |
|---|---|---|
| G-A: scope a stabilita | Schválené rozhodnutia, DG-12 vysvetlený a opravený invariant, DG-13 pôvodný focus test v oboch rozmeroch | Zmena TTL, retry-until-green, kliknutie druhého poľa namiesto Next |
| G-B: serverové invarianty | Relevantné existujúce a nové migration/RBAC/ownership/idempotency/lease/audit/transaction testy, celý finálny Maven verify bez neodsúhlasených failure/error | Starý počet PASS zo STATUS alebo kompilácia |
| G-C: native UI/recovery | Skutočné MainActivity oboch APK, platný backend a vlastné pending identity; restarty/401/next ride bez duplicitných POST | Compose Preview alebo pamäťový stub označený ako integrácia |
| G-PAY: provider | Aktuálny Sandbox hosted authorization, same-order receipt, COMPLETED→CAPTURE a S2S PAID/CAPTURED, povolený VOID a unknown recovery, delivery/provenance v schválenom scope | OAuth, capabilities string, callback query, browser return alebo controlled AUTHORIZED |
| G-GEO: location/navigation | Reálna adresa/route; fyzický GPS sharing a Driver pickup/VIA/dropoff guidance, denied/stale/offline cleanup | Emulated fix alebo route polyline označené ako fyzická navigácia |
| G-PUSH: transport | Aktuálny live Firebase token/project/applicationId a pozorované foreground/background/tap v oboch APK | Outbox row, FCM HTTP 2xx alebo handler injection |
| G-EARN: účet | Jedna nová owner completed jazda, schválená rate/version, presný serverový earning, payment state oddelený, žiadny payout | Cena zákazníka nazvaná earning alebo stará DEMO history |
| G-D: finálne demo | §10/11 na finálnej identity a schválenom fyzickom scope, vizuálny/prevádzkový sign-off | Súčet unit testov alebo percento pôvodného CASH auditu |

Odporúčané budúce lokálne príkazy sú existujúce Maven/Gradle wrapper entry points (`backend/mvnw.cmd -B -ntp verify`, v každej APK `gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug`). Na tomto Windows hoste využiť už overený ASCII cache/junction/external build postup; runner/projekt sa kvôli Unicode nemení. Pred každým device/provider harnessom preveriť jeho scope, flags a capture správanie. Starý CASH CrossAppE2eDeviceTest sa najprv aktualizuje v DEMO-13-I, nie spustí s klamlivým očakávaním dnešnej hotovosti.

Audit z 26. 11. je posledný vykonaný dôkaz: JVM Customer 204/204, Driver 301/301; UI dve veľkosti 59 úspešných vykonaní/1 focus failure; backend 2 014 položiek = 2 012 úspešných/1 failure/0 errors/1 existujúci opt-in benchmark skip. Tieto výsledky neboli v DEMO-PLAN-01 znovu spustené a nie sú úspešným provider/dual-APK E2E. Nové percento overenej pripravenosti sa vypočíta až podľa nových dôkazov nad schváleným CARD baseline; pôvodné CASH percentá sa nepreznačia.

## 9. Externé konfigurácie, credentials a manuálne kroky vlastníka

Nasleduje inventár potrebných položiek, nie ich dnešné hodnoty ani potvrdenie platnosti. Privátne env/DPAPI súbory, credentials, provider status ani nasadená DB sa touto úlohou nečítali. Historická prítomnosť údajov/úspech OAuth nedokazuje dnešný prístup.

| Oblasť / potrebné vstupy | Zodpovednosť a manuálny krok | Balík / gate |
|---|---|---|
| GoPay Sandbox GoID, client-id, client-secret a v3 preauthorization/capture/void schopnosť | Vlastník poskytne oddelený Sandbox secret cez existujúci ACL/DPAPI/secret proces, potvrdí merchant a povolené operácie; hodnoty nie sú v MD/Git/APK/logoch | DEMO-13 / DEC-02 |
| Sandbox runtime properties | Existujúce `TAXIDO_GOPAY_ENABLED`, `ENVIRONMENT`, `WORKER_ENABLED`, `CHECKOUT_ENABLED`, `V3_PREAUTHORIZATION_CONFIRMED`, `VERIFICATION_REFERENCE`; approved quote/journal režim vyrieši DEC-08. `PRODUCTION_APPROVED` ostáva false, produkčné secrets sa nepoužijú | DEMO-13-I/V |
| Čas/limit/quote súhlas | Obnoviť konkrétne okno a test limit; každý quote musí mať skutočné backend centy/EUR a dostatočný zvyšný TTL podľa schváleného postupu. Starý A/B súhlas a stará tarifa nie sú prenosné | DEC-02/06 |
| Verejný HTTPS callback a return URL | `TAXIDO_GOPAY_NOTIFICATION_URL`, `RETURN_URL`, DNS/TLS a bezpečný ingress/connector. Overiť aktuálnu topológiu a prístupnosť bez vytvorenia quote pri preflighte; starý Quick Tunnel je expirovaný dôkaz | DEMO-02/13 |
| Provider callback/delivery evidencia | Pripraviť trusted ingress correlation a požiadať oprávneného operátora o prípustný provider/edge dôkaz; nikdy neautorizovať podľa X-Forwarded-For/UA/časovej korelácie. Aktuálny v3 kontrakt sa preverí z primárnej dokumentácie pred aktiváciou | DEC-08, G-PAY |
| Operátor/reconciliation/hold-safe shutdown | Určiť osobu, private ADMIN owner-read prístup, postup UNKNOWN CREATE bez ID a UNKNOWN capture; ponechať worker/recovery dostupný pri otvorenej práci. Uzavretie nového ingressu nesmie bezhlavo vypnúť schopnosť binding existujúcich consentov | DEMO-13-V |
| Neprodukčný host/DB/TLS | Schváliť izolovanú aktuálnu DB, runtime/migration identity, backup/retention a nový deployment; zachovaná V40 finančná DB/journals sa automaticky nemigrujú. Žiadne RESET/import účtov bez osobitného povolenia | DEMO-02 |
| ADMIN, Customer, Driver a vozidlá | Vlastník bezpečne pripraví test účty a prístupy, overí email, manuálne schváli Drivera/auto/assignment cez podporované API, pridelí online režim a reálnu polohu. Nemení sa signing/applicationId | DEMO-02 |
| SMTP test delivery | Schválený test mailbox/SMTP alebo izolovaný Mailpit, aby verification/reset neboli obchádzané SQL seedmi či cudzími produkčnými účtami | DEMO-02 |
| Tarify/coverage/kategórie | Presné regióny/trasa/vozidlá/kapacity/tarifné intervaly a schválené sadzby/DPH od vlastníka; aplikácia vždy dostane cenu zo servera. V pláne sa nefixuje expirovaná verzia ani fiktívna sadzba | DEC-03/06, DEMO-02/06 |
| Customer Google key | Samostatné Maps/Places API oprávnenia a Android package + podpisové SHA restrictions; lokálne `taxido.debug.google.enabled/key` a API origin. Kľúč sa netlačí do reportu | DEMO-02 |
| Server Google Routes/Matrix | Serverové credentials, API enablement, billing/kvóty a coverage; serverový kľúč nepatrí do APK. Alternatívny private OSRM Route/Table má schválený origin/coverage, nie Google guidance dôkaz | DEMO-02/06 |
| Driver Google Navigation | Existujúce `taxido.debug.navigation.apiKey`, správny package/podpis, SDK/API/project oprávnenia, Terms a billing/kvóta; samostatné route/guidance overenie | DEMO-02/12 |
| Firebase Customer + Driver | Oddelené registrácie nezmenených applicationId v schválenom neprodukčnom projekte; Android Firebase appId/apiKey/projectId/senderId/environment, server ADC/IAM a spravovaný encryption key. Customer backend application/recipient contract sa musí najprv implementovať | DEMO-08 |
| Push/location/dispatch flags | Oprávnený operátor nastaví len odsúhlasené push registration/delivery, automatický dispatch/offers/search expiry a Driver UAT ride tracking; presence/consent/Android grants zostanú vedomé | DEMO-02/03/08 |
| Demo earning vstupy | Sadzba 10 %, verzia 1, HALF_UP, deň Europe/Bratislava a demo/nevyplatiteľný účel sú schválené. Prevádzková aktivácia určí presný okamih a referenciu. Účinnosť platí iba pre nové autorizované objednávky. | DEC-03, DEMO-04 |
| Fyzické zariadenia a vizuálny review | Zvoliť dva kontrolované testovacie účty/APK, zariadenia a vodičský bezpečný testovací režim, povoliť potrebné GPS/notifikácie, určiť fyzický/locked/Doze protokol. Screenshot len osobitne, vizuál explicitne | DEC-09, DEMO-12 |

Konkrétne domény, heslá, PAN, hosted URL tokeny, secret file obsah, webhook raw query a reálne osobné údaje nie sú súčasťou plánu.

## 10. Upravené E2E scenáre pre CARD-only GoPay Sandbox

Všetky scenáre sú **PLANNED / NOT_RUN v tejto úlohe**. „Controlled“ označuje izolovaný provider v teste pri skutočnom Spring/DB a natívnom UI; nie LIVE GoPay. „Live Sandbox“ znamená skutočný schválený testovací provider, nie produkciu alebo reálne vyrovnanie. Negatívne finančné fault injection sa najprv vykoná controlled, aby nevznikali neznáme externé operácie len kvôli testu.

| ID | Nový scenár a očakávaný výsledok | Povinný dôkaz / vrstvy |
|---|---|---|
| E2E-01 | Customer quote/consent → hosted Sandbox → S2S AUTHORIZED → jeden Booking → automatická ponuka → Driver ACCEPT/ARRIVE/START/COMPLETE → PAID/CAPTURED → história oboch + nevyplatiteľný earning | Aktuálne dve APK, rovnaká autoritatívna identita jazdy, skutočný Sandbox a fyzický/geografický scope; jeden intent/provider/payment/reservation a presné centy; EARNING nie je payout |
| E2E-02 | Driver A odmietne; Customer ostane SEARCHING, dispatch môže ponúknuť B; prijatie/dokončenie alebo riadne expiry/void podľa vetvy | Controlled dual-APK regression a schválený live prípad, ak v DEC-02 zahrnutý; žiadna druhá autorizácia kvôli decline |
| E2E-03 | Ponuka vyprší bez assignmentu; ďalšia ponuka alebo Booking EXPIRED, autoritatívny VOID pri vyčerpaní hľadania | 15 s server/monotónny klient, expiry/lease recovery test; nie nový Booking DECLINED/NO_DRIVER enum |
| E2E-04 | Customer zruší SEARCHING; Booking CANCELLED a provider CANCELED/lokálne VOIDED. Po ASSIGNED UI/API odmietnu | Samostatná autorizovaná Sandbox authorization/void vetva + controlled cancel/accept race; capture sa nesmie spustiť |
| E2E-05 | Driver ASSIGNED/ARRIVED abort s dôvodom → ABORTED/release → obidve APK rovnaký terminál → bezpečný VOID, ďalšia dostupnosť, bez poplatku | Povinný schválený scope DEC-04; bežné jednostranné IN_PROGRESS/COMPLETED storno odmietnuť. Pri neistom capture žiadny automatický konkurenčný VOID/REFUND/nový CAPTURE |
| E2E-06 | Bez eligible Drivera → search EXPIRED, jasná správa, kompenzácia hold a nový vedomý quote | Nastavené search/offer workers a finálny payment stav; no-driver nie je neoprávnený capture |
| E2E-07 | Výpadok siete v oboch APK pri aktívnej jazde a pri hosted return; po obnove rovnaký booking/intent, stale akcie zamknuté | Native controlled fault test; live komponent podľa schváleného protokolu. Žiadny POST retry ani falošné SESSION_EXPIRED pre dočasný výpadok |
| E2E-08 | Force-stop/restart Customer pred/po authorization a Driver počas aktívnej jazdy; server read/pending journal obnovia správnu identitu | Controlled process-death test + zvolený fyzický smoke; navigácia sa spustí vedome, nie automatickým business prechodom |
| E2E-09 | Strata GPS/permission/precise grant → degraded stav, expirovaný marker odstránený; obnovenie bez duplicitného ownera/uploadu | Fyzický GPS/FGS test a core assertions. Emulator fix sa osobitne označí |
| E2E-10 | Access expiry/401 počas ride/checkout recovery; bezpečná single-use rotácia, owner kontrola; revokácia fail-closed | Backend/JVM concurrency + native test; owner A→B nesmie vidieť starý receipt/GPS |
| E2E-11 | Opakované potvrdenie, accept/start/complete, duplicitný callback a lost response | Jedna pôvodná trojica intentId/quoteId/key, jedna autorizácia/Booking/rezervácia/capture/earning; unknown outcome sa číta, neopakuje finančný POST |
| E2E-12 | Quote vyprší pred hosted authorization; nová cena vyžaduje nový consent, neskorá authorization sa neviaže na ride a správne voiduje | Controlled presná TTL hranica; samostatný skutočný Sandbox late-authorize/void iba s DEC-02. Pôvodné PT5M sa nezvyšuje kvôli PASS |
| E2E-13 | Skutočné Customer ride a Driver offer push v popredí/pozadí; tap načíta aktuálny vlastný stav; duplicate/stale event bezpečný | Live Firebase pre obe APK; provider HTTP 2xx/injection nestačí. Zamietnuté notifikácie majú foreground read fallback |
| E2E-14 | Druhá nová jazda po dokončení a po storne podľa vetvy; nový quote/intent, korektný earning/history a reštart shiftu | Dve odlišné nové completed Sandbox jazdy vyžadujú schválenie dvoch capture; staré PAID sa nerecykluje, druhý finančný pokus nie je implicitne povolený prvým |
| PAY-01 | Customer zavrie hosted checkout, karta odmietnutá alebo preauthorization nedokončená; žiadny nepodložený Booking/PAID | Natívny controlled rejection/back test; reálny Sandbox variant podľa povoleného testovacieho scenára |
| PAY-02 | Stratená CREATE odpoveď bez známeho provider ID → UNKNOWN/operátor; nevyrobí sa druhá platba | Povinná controlled fault regression; skutočný nejasný provider stav sa nikdy zámerne neopakuje na vynútenie PASS |
| PAY-03 | COMPLETE odpoveď alebo capture odpoveď stratená; serverová reconciliácia nájde pôvodný COMPLETED/PAID/CAPTURED | Controlled restart/leases/status-before-mutation; live dôkaz pri normálnom schválenom B, bez konkurenčného refund/void/re-capture |
| PAY-04 | Falošný/duplicitný/oneskorený callback alebo zmenený order/merchant/amount/currency | Backend/ingress testy odmietnu nepodloženú finančnú väzbu; autentifikovaný S2S status ostáva autorita. Independent sender evidence podľa DEC-08 |
| PAY-05 | Uzavretie okna zastaví nový checkout, existujúci accepted intent sa bezpečne dočíta/bindne/kompenzuje; neostane otvorený hold alebo REVIEW | Controlled closure/shutdown regresie a explicitný live operator handover. Worker sa nevypne cez otvorené operácie |

Nijaký scenár sa dnes nepreznačuje na PASS. Pred prvým live finančným pokusom je potrebný aktuálny neprerušovaný provider/return/ingress preflight a presný súhlas na quote aj operácie. Testovacie karty a prípadnú manuálnu hosted autentifikáciu zabezpečí oprávnený vlastník podľa aktuálnej Sandbox dokumentácie; kartové údaje sa nezapisujú do reportu alebo test logu. Refund PAY test nie je potrebný pre schválené demo a vyžaduje samostatné zadanie/súhlas.

## 11. Finálny demo GO/NO-GO checklist

Produktový baseline je schválený. Otvorené rozhodovacie detaily a všetky implementačné/prevádzkové dôkazy musia byť uzavreté na finálnej revízii; schválenie rozsahu nie je globálny PASS.

- [x] **Produktový rozsah:** výslovný CARD-only Sandbox baseline, predštartové storno/abort, povinné push a odložený inbox podľa DEMO-01.
- [ ] **Otvorené detaily/povolenia:** DEC-02, neuzavreté časti DEC-03/06/07/08/09 vrátane konkrétnych limitov, okna, protokolu a oprávnených operátorov.
- [ ] **Stabilita:** DG-12 má preukázanú príčinu/opravu a úspešný pôvodný crash/expiry/fencing scope; DG-13 prejde bez oslabenia assertions.
- [ ] **Zdroj/provenance:** branch/HEAD/actual checkout/WIP identity a APK/JAR/config/migration identita sú presné; PR head/base sa uvádzajú samostatne. Žiadny starý V40 artefakt sa netvári ako aktuálny V42 runtime.
- [ ] **Serverové overenie:** relevantné celé backend/JVM/build/lint/security/DB/concurrency testy prejdú; každý skip je existujúci opt-in s dôvodom a nevynecháva povinný gate.
- [ ] **Izolácia:** schválená neprodukčná DB/merchant/Google/Firebase/test účty, správne runtime/migration credentials, žiadna produkčná aktivácia alebo PII únik.
- [ ] **Natívny checkout:** capability/admission, presný quote consent, Custom Tabs, deny/expire/back/restart/unknown recovery; žiadny nový CASH bypass ani finančný duplicate.
- [ ] **Skutočný Sandbox payment:** aktuálny AUTHORIZED→jeden Booking→Driver COMPLETED→jeden CAPTURE→overený PAID/CAPTURED; nezávislé receipt/centy/order/merchant/invariant dôkazy.
- [ ] **Storno/kompenzácia:** schválené cancel/abort fázy, správny release/VOID/VOIDED a race pravidlá; nejasný capture nemá automatický refund/void.
- [ ] **Callback/delivery:** správny TLS/public ingress a požadovaný delivery/provenance dôkaz podľa DEC-08. Chýbajúci nezávislý pôvod ostane NOT_VERIFIED; nahradiť ho pollingom sa smie len po explicitnej zmene schváleného gate, nikdy premenovaním na full provider PASS.
- [ ] **GPS/navigation:** jeden GPS/FGS owner, permissions/consent, čerstvý Customer marker a správny degraded/terminal cleanup, skutočná Driver pickup/VIA/dropoff guidance v požadovanom fyzickom scope.
- [ ] **Komunikácia:** live FCM foreground/background/tap oboch APK, stale/cross-account ochrana a denial fallback; perzistentný inbox odložený.
- [ ] **Obrazovky:** povinné Customer/Driver stavy zo §4/5 majú reálne napojenie; snapshoty, platba, rating, adresy/kapacity/ETA sú poctivé a safety/help je dostupná.
- [ ] **História/earning:** nová jazda je v oboch históriách, Driver owner detail a serverový deň/obdobie majú presný nevyplatiteľný demo earning; žiadny payout alebo fake payment.
- [ ] **Recovery:** outage/401/force-stop/background/foreground a ďalšia nová jazda prejdú bez zmeny vlastníka, straty autoritatívnej jazdy alebo duplicitného POST.
- [ ] **UX/device:** malé/veľké zariadenia, 200 % font, IME/Back/landscape/touch/TalkBack a živé mapové panely; explicitný používateľský vizuálny súhlas. Test PASS ho nenahrádza.
- [ ] **E2E:** všetkých 14 aplikovateľných E2E a PAY safety scenáre majú presný výsledok na finálnej revízii; controlled vs live vs physical scope sú oddelené. Žiadny povinný scenár nie je iba UNVERIFIED.
- [ ] **Ukončenie:** nový ingress zavretý, existujúce consenty/recovery bezpečne dokončené, žiadne unresolved/review/pending/open holds bez schváleného handoveru; PAID zostáva zachovaný bez auto-refundu a staré journals/dáta sa nemažú.
- [ ] **GO vlastník:** zodpovedný vlastník výslovne schválil iba interný cohort/okno a prípadné konkrétne P2 výnimky, nie komerčnú prevádzku alebo release.

**GO:** všetky povinné checkboxy a kritické schopnosti sú overené; iba výslovne akceptované P2 môžu viesť ku GO s upozorneniami. **NO-GO:** P0, nevyriešený povinný regresný/bezpečnostný/finančný gate alebo kritické UNVERIFIED. Teraz **NO-GO pre spustenie**; realizačný smer a produktový baseline sú schválené, DEMO-01 je PARTIAL. Pôvodný DEMO_NOT_READY verdikt CASH auditu sa nemení.

## 12. Odporúčanie prvého balíka a odovzdanie

**DEMO-01: PARTIAL, produktový baseline schválený; AC-01(3)/(4) ostávajú otvorené.** Číselná earning policy a finančné/prevádzkové limity sa nedopĺňajú odhadom. Presná pripravenosť častí balíkov a blokery sú v [produktovej autorite](mobile-product-architecture.md#demo-01). Nevytvára sa CASH implementácia a nemení sa ADR-004.

**DEMO-10: READY_FOR_SEPARATE_ISOLATED_TASK, NEZAČATÉ.** Prvé samostatné technické zadanie môže izolovane diagnostikovať crash/expiry problém bez externých providerov a finančných operácií; potom DEMO-11. Otvorené AC-01(3)/(4) neblokujú túto diagnostiku. Ďalej DEMO-13-I a príprava DEMO-02, B/C vetvy podľa §6 a finálne DEMO-12 podľa vlastných gates. Táto úloha končí dokumentáciou.

Tento plán neprideľuje konkrétnym ľuďom nezdokumentované oprávnenia ani nesľubuje termín. Technické rozdelenie vlastníkov, finálny odhad a konkrétny testovací harmonogram sa doplnia po DEC-01/06/09. Balíky nemajú obsahovať samovoľný refaktor, KMP, zmenu APK/signing identity, nový FGS, payment systém alebo plošný redizajn.

### Pôvodná príprava plánu — overenie a dokumentačný dopad

Nasledujúce tri odseky zachovávajú provenance pôvodnej plánovacej úlohy pred DEMO-01; nepopisujú dokumentačné zmeny následného schválenia. Aktuálne DEMO-01 zasahuje iba túto realizačnú referenciu, existujúcu produktovú autoritu, index, FEATURE_MATRIX a STATUS; bez implementácie/aktivácie a nového aplikačného PASS. [Aktuálny stav a kontrola](../STATUS.md#demo-01).

Vykonané: Git preflight, statické čítanie aktuálnych Android/Backend/GoPay/Earnings/notifications/route zdrojov a autoritatívnych dokumentov, kontrola závislostí a odkazov plánu. Nové aplikačné/build/device/provider testy sa nespúšťali; používajú sa výslovne pomenované predchádzajúce dôkazy auditu a historický Sandbox A scope. Žiadny provider, tunel, worker, tarifa, test účet, DB alebo finančný stav sa neaktivoval/neprepisoval.

**Documentation impact:** iba nový `docs/product/DEMO-PLAN-01.md` a navigačný odkaz označený DRAFT/PROPOSED v `docs/README.md`. FEATURE_MATRIX, STATUS, ADR-004 a `DEMO-GAP-AUDIT-01.md` zostávajú bez zmeny. Všetky budúce contract/migration/activation úpravy vyššie sú návrh rozsahu ďalších samostatných úloh.

**Preservation check:** SHA-256 porovnanie potvrdilo zachovanie pôvodných bajtov všetkých 3 495 pôvodných tracked/untracked neignorovaných súborov. V indexe dokumentácie sa pri porovnaní odpočítal iba presný pripojený DRAFT odkaz; celý pôvodný obsah je zachovaný. Jediná nová neignorovaná cesta je tento plán, žiadna pôvodná cesta nebola odstránená. Pôvodný audit má nezmenený SHA-256 z hlavičky; vetva/HEAD ostávajú rovnaké a staging prázdny. Zdrojový kód, dizajn, migrácie, konfigurácia ani dependencies sa týmto plánom nemenia; nič sa nestaguje, necommituje ani nepushuje.

### Konkrétne zdrojové opory rozhodujúcich závislostí

- Payments: [GoPayConfiguration](../../backend/src/main/java/eu/taxido/backend/payments/infrastructure/GoPayConfiguration.java) (checkout/worker/mode/credentials a A/B journal), [PaymentService](../../backend/src/main/java/eu/taxido/backend/payments/application/PaymentService.java) (`cardAdvertised`, `lifecycle`, owner receipt), [PaymentIntentService](../../backend/src/main/java/eu/taxido/backend/payments/application/PaymentIntentService.java) (`create`, `requireJournalIdentity`, `reconcile`), [GoPayLifecycle](../../backend/src/main/java/eu/taxido/backend/payments/application/GoPayLifecycle.java) (`bind`, `eligible`, `financialResult`).
- Customer checkout: [BookingCommands](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingCommands.kt) (`cardAvailable`, `create`, `replay`, `acceptPayment`), [BookingScreen](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingScreen.kt) (Custom Tabs/resume/poll), [BookingViewModel](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingViewModel.kt) (`restore`, `prepare`), [PaymentIntent parser](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/PaymentIntent.kt), [manifest](../../mobile/customer-android/app/src/main/AndroidManifest.xml).
- Tracking/navigation: [Customer MainActivity](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/app/MainActivity.kt) (`RideViewModel` default), [CustomerTrackingCore](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/CustomerTracking.kt), [DriverShift](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/DriverShift.kt), [DriverNavigationOwner](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/navigation/DriverNavigationOwner.kt), [provider boundary](navigation-provider-boundary.md).
- Earnings: [DemoCommissionPolicy](../../backend/src/main/java/eu/taxido/backend/earnings/application/DemoCommissionPolicy.java) (`enabled` vždy false), [EarningsService](../../backend/src/main/java/eu/taxido/backend/earnings/application/EarningsService.java) (`completed`, `confirmed`, owner reads), [V31](../../backend/src/main/resources/db/migration/V31__driver_demo_earnings_ledger.sql) (`check_earning_receipts`, immutable history), [EarningsOwner](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/earnings/EarningsOwner.kt).
- Customer/Driver read/geometry: [server BookingView](../../backend/src/main/java/eu/taxido/backend/bookings/application/BookingView.java), [Customer BookingJson](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/Booking.kt), [RouteViewModel](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/route/RouteViewModel.kt) (`openSearch`, `cancelInput`), [RoutingProvider.VerifiedRoute](../../backend/src/main/java/eu/taxido/backend/pricing/domain/RoutingProvider.java), [QuoteController](../../backend/src/main/java/eu/taxido/backend/pricing/api/QuoteController.java), [OsrmRoutingProvider](../../backend/src/main/java/eu/taxido/backend/pricing/infrastructure/OsrmRoutingProvider.java), [Customer QuoteView](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/quote/QuoteRepository.kt).
- Cancel/push: [BookingStateMachine](../../backend/src/main/java/eu/taxido/backend/bookings/domain/BookingStateMachine.java), [DriverBookingController](../../backend/src/main/java/eu/taxido/backend/dispatch/api/DriverBookingController.java), [DeviceController](../../backend/src/main/java/eu/taxido/backend/notifications/api/DeviceController.java), [DeviceService](../../backend/src/main/java/eu/taxido/backend/notifications/application/DeviceService.java), [PushSettings](../../backend/src/main/java/eu/taxido/backend/notifications/application/PushSettings.java).
- Regresie: [multi-JVM crash test](../../backend/src/test/java/eu/taxido/backend/AutomaticDispatchMultiJvmIntegrationTest.java) (`hardProcessCrashAfterOfferCommitRecoversOriginalActiveOffer`, L44–56), [Ad03Peer](../../backend/src/test/java/eu/taxido/backend/Ad03Peer.java) (readiness), [AutomaticOrchestrationSettings](../../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticOrchestrationSettings.java) (`responseWindow`), [focus test](../../mobile/customer-android/app/src/androidTest/java/eu/taxido/customer/AccountProfileDeviceTest.kt) (`everyAccountFormUsesNextThenDoneWithoutBypassingValidation`, L237–259), [AccountScreen](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/authentication/AccountScreen.kt), [TaxidoTextField](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/ui/design/TaxidoTextField.kt).
- Prevádzkové hranice: [application.yaml](../../backend/src/main/resources/application.yaml), [V36](../../backend/src/main/resources/db/migration/V36__card_only_gopay_durable_foundations.sql), [aktuálny Sandbox runbook](../operations/gopay-sandbox.md) (historické A vs B-PREP a budúci native scope), [Next ingress príklad](../../ops/staging/nginx-next.conf.example). Samotný konfiguračný názov nie je potvrdenie nasadenia alebo platnosti credentialu.
