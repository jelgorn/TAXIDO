# Matica schopností TAXIDO

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| checked_ref_web_ux_payment_03_final | 2026-12-16 · `60762a0241516de28c579eb96ce648c832ee3963` + rozpracovaný `codex/web-color-01`. [Overenie](STATUS.md#web-ux-payment-03-final). |
| checked_ref_web_ux_payment_03 | 2026-12-16 · `60762a0241516de28c579eb96ce648c832ee3963` + rozpracovaný `codex/web-color-01`. [Overenie](STATUS.md#web-ux-payment-03). |
| checked_ref_rt_03_54 | 2026-12-12 · kandidát nad `2fdb335212abdda831e337eb3cfa73668d2edbb8`. [Rozsah a overenie](STATUS.md#rt-03-54--driver-sse-liveness-a-finančná-obnova). |
| checked_ref_pay_08 | 2026-12-12 · V64, lokálny kandidát nad `d3440cc2be9b9c98894f7e6201918e34321e55bf`. [Overenie](STATUS.md#pay-08). |
| checked_ref_data_fix_02 | 2026-11-30 · V51 a lokálny kandidát nad `d747184ce01dbf35b4a7db4b5823a66fe4b48a62`. [Overenie](STATUS.md#data-fix-02). |
| checked_ref_data_fix_01 | 2026-11-30 · `main` / `d3ec612bcc00305b51e62d684402b230009d3567` + DATA-FIX-01 WIP; iba nižšie uvedené opravené kontrakty. [Overenie](STATUS.md#data-fix-01). |
| checked_ref_finops_02 | 2026-11-29. V50 v lokálnom WIP nad `592a959f6cac416d76dc12ad5856d209da7f3485`. [Rozsah a overenie](STATUS.md#finops-02). |
| checked_ref_finops_01c | 2026-11-28. Pracovný strom a lokálne overenie V49. [STATUS](STATUS.md#finops-01c). |
| checked_ref_finops_01b | Pracovný strom nad `beb4fbef1a6d87f859ef8afe7308de9948cab963`. [Overenie](STATUS.md#finops-01b). |
| status | CURRENT |
| owner | Vlastníci komponentov; koordinuje maintainer repozitára |
| scope | Implementačný rozsah, aktivácia a navigácia cez backend, DB a tri klienty |
| sources | [Register autority](README.md), [evidence register](STATUS.md#overenie), [backend zdroje](../backend/src/main/java/eu/taxido/backend), [migrácie](../backend/src/main/resources/db/migration), [web](../web/src), [Customer](../mobile/customer-android), [Driver](../mobile/driver-android) |
| checked_at | 2026-11-26; DEMO-01 iba produktový baseline, bez nového implementačného/live PASS |
| checked_ref_demo01 | `dev` / `922305777777205a7f04eee7b667a8019c778ad7` + zachovaný WIP + dokumentácia; statický scope a source identity v STATUS#demo-01; nasledujúce referencie zachovávajú predchádzajúci scope |
| checked_ref_demo08 | 2026-11-27 · `dev` / `922305777777205a7f04eee7b667a8019c778ad7` + zachovaný WIP a V45. [Rozsah overenia](STATUS.md#demo-08-i). |
| checked_ref_demo09 | 2026-11-27 · `dev` / `922305777777205a7f04eee7b667a8019c778ad7` + zachovaný WIP a Customer recovery. [Rozsah overenia](STATUS.md#demo-09). |
| checked_ref_demo_pay_guard_01 | 2026-11-28 · `dev` / `6488d1fdd2046097b51141ec60cf0936de0d418c` + V46 working-tree changes. [Overenie](STATUS.md#demo-pay-guard-01). |
| checked_ref_demo_rc01 | 2026-11-28 · `dev` / `922305777777205a7f04eee7b667a8019c778ad7` + lokálny V45 WIP. [AC matica a nové overenia](STATUS.md#demo-rc-01). |
| checked_scope | CUST-UX-03: floating Customer navigácia a gestá; evidencia v STATUS#cust-ux-03. Predchádzajúci scope: AUTH-UX-01: Identity V42, Customer verification/recovery a web fallback; konfigurácia a overenie v STATUS#auth-ux-01. Predchádzajúci scope: MOBILE-UX-POLISH-01: natívny Customer/Driver cleanup a empty stavy; Driver earnings podľa MagicPath/research, UI PASS v uvedenom rozsahu, celkovo PARTIAL, visual PENDING; evidencia v STATUS#mobile-ux-polish-01. Predchádzajúci scope: CUST-UI-02: iba natívny Customer redesign, navigácia a scoped tracking renderer; UI PASS, integrácia PARTIAL, visual PENDING v STATUS#cust-ui-02. Predchádzajúci scope: MOBILE-BRAND-01: natívny branding oboch APK, PASS vývojovej etapy podľa schválenia používateľa 2026-11-24; vizuálny súhlas samostatne PENDING, výsledky v STATUS#mobile-brand-01. Predchádzajúci scope: CLEANUP-15: aktuálna klasifikácia P3/P4/Full-App/P5; bez aktivácie a bez nových aplikačných testov. Predchádzajúce rozsahy: GOPAY-05B-PREP: neaktívna Sandbox príprava. FULL-APP-E2E-01 pridáva iba izolovaný controlled-CARD Web/APK proof; DRV-DEVICE-01/02 fyzický network-provider/recovery PARTIAL, 5 + 5 min locked network PASS a ONLINE GPS status. Nie aktiváciu GoPay alebo globálny klientský PASS. DRV-DEVICE-03: GNSS PASS na S9; finálny 10 min GNSS/locked/unplugged a kontrolovaná 401 recovery PASS; coverage návrh neaktivovaný, fyzický E2E NOT_RUN, celkový PARTIAL. DRV-DEVICE-04: používateľom zvolený simulovaný Web/APK/OSRM CARD E2E PASS, fyzický E2E NOT_RUN. WEB-MAP-REVIEW-01: nový live Google Demo browser/route výber a vizuálny review; produktový kód bez zmien, UX NEEDS CHANGES. WEB-UX01: Customer layout/map/quote/history refaktor implementovaný; scoped testy PASS, vizuálny súhlas PENDING. RIDE-DETAIL-01 (2026-11-19): iba nová sekcia/kontrakt; evidencia a source identity v STATUS#ride-detail-01. RIDE-DETAIL-02 (2026-11-19): hardening a nové dôkazy/návrhy, vlastné source identity v STATUS#ride-detail-02. RIDE-DETAIL-03 (2026-11-19): web-only MagicPath UI parita, vlastná evidencia v STATUS#ride-detail-03. RIDE-DETAIL FINALIZATION: výslovný vizuálny súhlas pre Moje jazdy/detail v dev; pás odstránený z capture harnessu; commit BLOCKED, evidencia v STATUS#ride-detail-finalization. |
| checked_ref | 922305777777205a7f04eee7b667a8019c778ad7 + AUTH-UX-01 WIP; aktuálna source identity a overenia v STATUS#auth-ux-01. Predchádzajúca referencia: 22cc02157703266eda28432f5e1bdf12f8443cc2 + lokálny CUST-UI-02/IME/Moje jazdy/MOBILE-UX-POLISH-01 WIP; aktuálna source identity a overenia v STATUS#mobile-ux-polish-01. Staršie sekcie zachovávajú pôvodnú provenance. |

Stabilné ID označuje schopnosť, nie číslo implementačnej úlohy. Riadok opisuje len uvedený scope;
`IMPLEMENTED` znamená implementovanú cestu v tomto rozsahu, nie kompletný produkt alebo release PASS.
Rozlišujeme päť komponentov: **BE** backend, **DB** PostgreSQL/Flyway, **WEB** Next.js,
**CA** Customer Android a **DA** Driver Android. Neuvedený klient nie je pokrytý daným riadkom.

Implementácia: `PLANNED / PARTIAL / IMPLEMENTED / UNSUPPORTED / UNKNOWN`.
Aktivácia: `OFF / OPT_IN / ON / NOT_APPLICABLE / UNKNOWN`.
Aktivácia opisuje versionované defaults alebo explicitný klientský opt-in, nie súkromné/nasadené env hodnoty;
`ON` znamená bežnú dostupnú cestu pri splnených auth/config predpokladoch, nie živé nasadenie.
`PARTIAL` pomenúva chýbajúcu časť, `UNSUPPORTED` chýbajúcu podporu v uvedenom produkte/kontrakte,
`UNKNOWN` nedostatok dôkazov. Samotná obrazovka, endpoint alebo prítomný test nestačí na vyhlásenie hotovosti.

Odkazy **S, CI-BE, CI-WEB, H-05C, N** sú presne definované v [STATUS](STATUS.md#overenie),
vrátane SHA a rozsahu. S je statická kontrola pri checked_ref. N znamená nevykonané v DOC-02;
nemá testovanú revíziu. CI-BE označuje historický zlyhaný celkový beh s neskoršou opravou v STATUS, nie aktuálny stav CI ani per-feature PASS. Historický H-05C má
priznané obmedzenie provenance a nenahrádza nové overenie HEAD. Počty testov sa nekopírujú do matice.

Aktuálna lokálna konsolidácia P1–P5 a Full-App je commitnutá na `8a6a3cd8bcb59d34c8daef37125be57b137a530a`;
zostáva P6 dokumentačný WIP. [STATUS — CLEANUP-15](STATUS.md#cleanup-15) oddeľuje source identity a predchádzajúce
overenia Customer/Driver/Full-App/P5. Nižšie datované evidence značky zostávajú historické, nie nový CI alebo live PASS.
CARD-only platí aj pre Customer Android: durable V2 PaymentIntent a GET-first recovery sú implementované;
V1 CASH ostáva iba kompatibilitou starého pending záznamu/receiptov. Driver natívna prezentácia a owners sú commitnuté v P4.

## DATA-FIX-01

| Kontrakt | Implementácia | Aktivácia | Overenie |
| --- | --- | --- | --- |
| API-01 | Web parser prijíma historický pár vodič/vozidlo aj pri ABORTED; zachované validácie a zákaz ratingu. | Existujúce owned reads; bez nového endpointu. | [STATUS](STATUS.md#data-fix-01) |
| RIDE-01 | END_ASSIGNMENT audit používa uložený endedAt bez prepisu histórie. | Existujúce ADMIN operácie. | [Review](STATUS.md#data-fix-01-review) |
| RIDE-02 | Zmeny mena a fotografie používajú spoločný aplikačný Clock a monotónny updated_at. Onboarding s menom vracia uložený updatedAt. | Existujúce ADMIN operácie. | [Finálne review DFR-01 a DFR-02](STATUS.md#data-fix-01-final-review) |
| PAY-03 | PaymentView vracia pôvodný čas overenej autorizácie intentu; interný binding čas a constraints zostávajú zachované. | Bez aktivácie providera; [sémantika](architecture/web-payment-intent-lifecycle.md#authorization-timestamps-data-fix-01). | [STATUS](STATUS.md#data-fix-01) |

## FINOPS-01B

| Schopnosť | Integrovaný baseline FINOPS-01 | Aktivácia | Overenie |
|---|---|---|---|
| Serverový Google usage budget | V48. Routes HTTP pokusy a Matrix elementy s atómovým UTC dňom a mesiacom, owned rezerva, Matrix claim a V25. | OFF pre živé Google. | [Úplné lokálne overenie FINOPS-01D](STATUS.md#finops-01d). Integrované cez PR #21 na `main` a overené v [CI 46202107115](https://github.com/jelgorn/TAXIDO/actions/runs/46202107115). |
| Account quote admission, agregovaná observability, prevádzkový postup | FINOPS-01C, V49 account scope, Micrometer, [FINOPS-DEC-01](product/google-routes-pricing.md#finops-dec-01--free-tier-only). | Syntetické loopback testy. | [Úplné lokálne overenie FINOPS-01D](STATUS.md#finops-01d). [FINOPS-02](STATUS.md#finops-02) a CLOUD-01 zostávajú otvorené pre aktiváciu. |

[Overenie a pripravenosť](STATUS.md#finops-01d)

[FINOPS-PROD-REVIEW](product/d1-pilot-gates.md#finops-prod-review) je otvorená povinná brána pred komerčným spustením.

## FINOPS-02

Lokálny DEV má trvalý opt-in pre živý Maps JavaScript a Places v zákazníckom webe.
Aktivácia závisí od povoleného originu a limitov browser kľúča. Routes a Matrix majú vlastné
aktivačné brány. [Lokálny postup](demo/README.md#4-web-a-android) · [Overenie](STATUS.md#local-google-fix-01).
Úvod a objednávka zdieľajú výber trasy. Web žiada odhad až pre CUSTOMER. Places slúži ako náhľad. Priamy výber do objednávky vyžaduje tarifný rozsah, ktorý sa vypočíta bez klasifikácie Places súradníc. Zákazník môže vybrať samostatný bod na mape alebo GPS. [WEB-ROUTE-UX-01](STATUS.md#web-route-ux-01) · [Lokálny postup](demo/README.md#lokálne-taxido-demo-s-google-api-a-gopay-sandbox)

WEB-ROUTE-UX-02 zjednocuje webové adresné polia, kontextové akcie, prácu s GPS oprávneniami a mapový dialóg. Výber vozidla a checkout zobrazia atribučný detail, ak trasa nesie Place ID. [Architektúra](architecture/web.md#web-route-ux-02) · [Overenie](STATUS.md#web-route-ux-02).

WEB-ROUTE-UX-03 zavádza spoločné hlásenia zákazníckeho webu, jednu kontextovú akciu adresy, obnovu mapového náhľadu a samostatnú spätnú väzbu pre výpočet ceny a dostupnosť karty. Aktivácia živého Google ostáva pod existujúcimi bránami. [Architektúra](architecture/web.md#web-route-ux-03) · [Overenie](STATUS.md#web-route-ux-03).

WEB-ROUTE-UX-03-FINAL upravuje prezentáciu natívnych výsledkov adresy, pomoc pri zamietnutí GPS, umiestnenie hlásení a dostupnosť poslednej kategórie na mobile. [Overenie a brány](STATUS.md#web-route-ux-03-final).

BOOKING-EXPERIENCE-01 spája webový výber bodov a vozidla. Pri potvrdenej trase GPS alebo samostatných mapových bodov sa pre prihláseného zákazníka automaticky zobrazí cestná trasa a výber štyroch kategórií. Priamy Places booking zostáva otvorený v #69. [Kontrakt a hranice](architecture/web.md#booking-experience-01) · [Overenie](STATUS.md#booking-experience-01).

LOCAL-DEV-SIMPLIFICATION-02 povoľuje spoločný beh Routes a Matrix na lokálnom loopback backende bez databázových Google rozpočtových rezervácií a account admission. Platba používa GoPay Sandbox po konfigurácii existujúcich callback URL. Places výber slúži ako náhľad vzhľadom na tarifnú priestorovú klasifikáciu. Syntetický režim má samostatný launcher a opt-in 200+200 load. [Lokálny postup](demo/README.md#lokálne-taxido-demo-s-google-api-a-gopay-sandbox) · [Overenie](STATUS.md#local-dev-simplification-02)

| Oblasť | Implementácia FINOPS-02 | Aktivácia | Overenie |
| --- | --- | --- | --- |
| Google Routes a Matrix | Kandidát V50. UTC deň, pacifický mesiac, pripnutý DB scope a kontrola obdobia po commite. | STAGING a PROD OFF. | Úplné lokálne overenie PASS, hosted CI a merge schválenie otvorené. [STATUS](STATUS.md#finops-02-final) |
| Google dispatch | Kontrola aktuálnej spôsobilosti bookingu, lease a deadline po commite, OFF pred scanom a claimom. V25 úspech po commite s izoláciou chýb metrík. | Loopback iba v izolovaných testoch. | Nezávislé review opráv a úplný lokálny verify PASS. [STATUS](STATUS.md#finops-02-final) |

## GOOGLE-ROUTING-01

**ARCHITECTURE-SIMPLIFICATION-02.** Lokálny Google Routes výpočet používa jednu sadu štyroch
celoštátnych taríf. Web a Customer Android umožňujú voliteľné potvrdenie upraveného bodu na mape.
Výber z Places s ID sa pri overení trasy spája s cestným bodom. Ručný výber a GPS posielajú
potvrdené súradnice. PostGIS a Matrix používajú prevádzkový bod z bookingu a pokračujú
s najviac piatimi kandidátmi. Živé priame Places použitie
vyžaduje lokálny opt-in, vypnuté zóny a nakonfigurované Routes a Matrix rozpočty.
[Architektúra](architecture/adr-006-google-routing.md#celoštátny-vývojový-režim) ·
[Overenie a brány](STATUS.md#booking-location-consistency-01).

| Schopnosť | Implementácia | Aktivácia | Overenie |
| --- | --- | --- | --- |
| Google Compute Routes a Compute Route Matrix | Spoločný DEMO preset, samostatné V50 limity, V63 quote → booking v izolovanom HTTP režime. PostGIS filtruje a existujúci SYSTEM dispatch zoradí platné Matrix ETA. Web a Customer Android zobrazujú atribúciu Routes. | Default OFF. Kandidát hosted staging je pre prechodný odhad a Matrix. Release preflight aktiváciu blokuje. Profil local vie vytvoriť cenovú ponuku bez trvalého uloženia Google výsledku. Priame Places → booking a produkčné oprávnenia ostávajú v #69. | [GOOGLE-ROUTING-02](STATUS.md#google-routing-02) · [Runbook](demo/README.md#google-routing-02) |
| #83-A offline CARD kompozícia | Test-only preset spája Routes a Matrix HTTP adaptéry, V2, SYSTEM dispatch, GoPay HTTP adaptér, worker, tracking grant, SSE, platbu a sandbox earnings. | Izolované Spring `local,test`. Hosted, live provideri a fyzické zariadenia majú vlastné podmienky. | [Konfigurácia](product/full-ride-integration.md#offline-ride-83a) · [Výsledky](STATUS.md#offline-ride-83a) |
| Syntetický CARD tok #127 | Google adaptéry a GoPay HTTP fixture v testoch, PostGIS pred Matrix. | Testovací classpath. Živý OWNED blokovaný #69. | [ADR-006](architecture/adr-006-google-routing.md) · [Overenie](STATUS.md#routing-cleanup-01) |

<a id="android-demo-baseline"></a>
## Android demo — schválený scope, implementácia a aktivácia oddelené

DEMO-RC-01 mapuje aktuálny V45 WIP na pôvodné akceptačné kritériá. Natívny CARD, tracking, Driver
história a Sandbox earnings, predštartový abort, push aj offline recovery majú controlled implementáciu.
Staging aktivácia vyžaduje samostatné brány DEMO-02-LIVE, DEMO-08-V a DEMO-13-V. Finálne rozhodnutie
a fyzické a vizuálne dôkazy patria do DEMO-12. [Aktuálna matica](STATUS.md#demo-rc-01).

[DEMO-01 v existujúcej produktovej autorite](product/mobile-product-architecture.md#demo-01) schvaľuje CARD-only GoPay Sandbox, predštartové cancel/abort, povinné push oboch APK a základné koncepty/akceptáciu nového Android dema. [DEMO-PLAN-01](product/DEMO-PLAN-01.md) má akceptovaný realizačný smer. Konkrétne otvorené DEC a pôvodné AC-01 eviduje [STATUS](STATUS.md#demo-01): DEMO-01 PARTIAL / AC-01_OPEN, prevádzka/GO neschválené.

Pri schválení DEMO-01 ostali implementácia a aktivácia na úrovni vtedajších dôkazov. Existujúci PaymentIntent/GoPay lifecycle ešte nepreukázal hotový natívny admission/checkout/capture E2E. Nové earning zápisy boli vypnuté a numeric policy otvorená. Customer push recipient a aplikácia potrebovali implementáciu, Driver provider konfiguráciu a obidve APK skutočné foreground/background/tap overenie. Aktuálny stav push eviduje [PUSH-01](#schopnosti). Perzistentný inbox je produktovo DEFERRED do ďalšej testovacej fázy. Live tracking, runtime/provider konfigurácia, fyzické GPS/navigation/FCM a vizuálne brány majú samostatnú evidenciu v STATUS a pôvodnom audite.

Kontrola DEMO-01: `dev` / `922305777777205a7f04eee7b667a8019c778ad7` + zachovaný WIP + dokumentácia, iba statický scope. Bez aktivácie Google/Firebase/GoPay, finančných operácií alebo nového aplikačného PASS. Existujúce riadky nižšie a historické evidence značky sa tým nemenia; aktuálne zdrojové identity a gates sú v STATUS#demo-01.

## Schopnosti

Hosted DEMO #94 používa jeden manifest pre backend V64, Web a oba Android debug buildy z full CI.
Prvý podporovaný build profil má providerov, delivery, SSE, tracking a FCM vypnuté. Google a
GoPay Sandbox majú samostatné aktivačné brány. [Manifest a kompatibilita](operations/sandbox-candidate.md#hosted-demo-94) · [Overenie](STATUS.md#hosted-demo-94)

| ID / funkčný rozsah | Komponenty / zodpovedná rola | Implementácia | Aktivácia | Overenie a provider/device gate | Kanonická navigácia / obmedzenie |
|---|---|---|---|---|---|
| CUST-UI-02: natívny Customer UI a hlavná navigácia | CA; Customer/Design maintainers | IMPLEMENTED v bezpečnom UI scope; celková integrácia PARTIAL | ON pre existujúce klientské cesty; tracking OFF, provider gates zachované | [Scoped UI PASS / integrácia PARTIAL / visual PENDING](STATUS.md#cust-ui-02) | [Customer architektúra](architecture/customer-android.md#cust-ui-02): 3 hlavné sekcie, server quote/CARD GoPay, 10 fáz jazdy; inbox a bohatší ride DTO chýbajú, žiadne fiktívne dáta alebo provider aktivácia. |
| CUST-INT-05..07: produkčný Customer checkout, aktívna jazda a dokončenie | CA, DA (odstránený druhý poloha-dialóg) | IMPLEMENTED lokálne (synthetic GoPay/Google) | Provider gates OFF; živý GoPay sandbox a Google kľúče neoverené | [CUSTOMER-INTEGRATION-06B + 07B](STATUS.md#customer-integration-06b--07b) | [Customer architektúra](architecture/customer-android.md#int-06b): jeden panel aktívnej jazdy nad mapou, zúčtovanie čaká na server; vizuálny súhlas PENDING. |
| BOOKING-LOCATION-EXPERIENCE-02: výber nástupu/cieľa na mape | CA | IMPLEMENTED lokálne | Places booking gate a GoPay OFF | Syntetické regresie + živá mapa/Places výber; cena z Places bodov a vizuálne schválenie PENDING | [STATUS](STATUS.md#booking-location-experience-02-2026-12-22) |
| FINAL-UI-POLISH-01: markery, výber vozidla, priamy checkout, Places bez textu pri mape | CA/DA | IMPLEMENTED lokálne | Places booking gate (hosted BLOCKED) a GoPay OFF | Syntetické E2E + lokálne živé ocenenie z dvoch Places bodov; vizuálne schválenie PENDING | [STATUS](STATUS.md#places-eea-compliance--final-ui-polish-01-2026-12-22) |
| MOBILE-EXPERIENCE-QUALITY-01: motion, spodný panel, refresh a stavy | CA/DA | IMPLEMENTED lokálne | Bez nového flagu a backendovej zmeny; provider gates nezmenené | Syntetické regresie a párové E2E; živé dlaždice, fyzické zariadenie a vizuálne schválenie PENDING | [STATUS](STATUS.md#mobile-experience-quality-01-2026-12-22) · [Pravidlá](architecture/mobile-experience-quality.md) |
| MOBILE-EXPERIENCE-QUALITY-02: Phosphor ikony, spodný panel, stavy, objednávka, zárobky, formuláre, splash a launcher | CA/DA | IMPLEMENTED lokálne | Bez nového flagu, závislosti na serveri a zmeny kontraktu; provider gates nezmenené | Syntetické JVM, UI a E2E testy; fyzické zariadenie, TalkBack a vizuálne schválenie PENDING | [STATUS](STATUS.md#mobile-experience-quality-02-2026-12-22) · [Pravidlá](architecture/mobile-experience-quality.md) |
| MOBILE-BRAND-01: natívne launcher ikony a splash | CA, DA; Android maintainers | IMPLEMENTED | ON vo versionovanej konfigurácii | [PASS vývojovej etapy; predprodukčné a visual gates samostatne](STATUS.md#mobile-brand-01) | Samostatné originály, adaptive/round/monochrome, čierny AndroidX SplashScreen; bez zmeny auth alebo APK identít. [Konfigurácia](architecture/customer-android.md#natívny-branding-a-štart-mobile-brand-01). |
| WEB-COLOR-01 · neutrálna paleta TAXIDO so žltým akcentom | WEB · Design System a Web maintainers | Lokálny kandidát [webovej palety](branding/web-color.md) | Svetlá je východisková. Tmavá je dostupná pod existujúcou triedou `.dark`. Google podklad vyžaduje externú aktiváciu. | [Overenie](STATUS.md#web-color-01) | Zákaznícke komponenty a mapové overlay. Samostatné úlohy pre Customer Android a Driver Android. |
| DRIVER-EXPERIENCE-01 · identita WEB-COLOR-01 v existujúcich komponentoch | DA · Driver Android maintainer | Lokálny kandidát. Sémantická svetlá a tmavá paleta, schválené wordmarky. | Téma podľa nastavenia systému. | [Overenie](STATUS.md#driver-experience-01) | [Identita a farebné roly](branding/web-color.md) |
| DRIVER-EXPERIENCE-02 · domovská mapa a dostupnosť | DA · Driver Android maintainer | Lokálny kandidát. Kompaktný panel, náprava pripravenosti, automatické ponuky a potvrdený denný sandbox súčet, ak je dostupný. | Existujúce serverové a platformové podmienky dostupnosti. | [Overenie](STATUS.md#driver-experience-02) | [Domovská mapa a dostupnosť vodiča](product/android-driver-operations.md#driver-experience-02) |
| DRIVER-EXPERIENCE-03 · spoľahlivosť ponuky a GPS | DA · Driver Android maintainer | Lokálny kandidát. Ohraničená obnova polohy, vyradenie uzavretej ponuky a read-only obnova oboch rozhodnutí. | Existujúca aktivácia GPS a Driver SSE. Lehota a prijatie podľa servera. | [Overenie](STATUS.md#driver-experience-03) | [Ponuky a obnova](product/android-driver-offers.md#driver-experience-03) |
| DRIVER-EXPERIENCE-04 · rozhodnutie o ponuke | DA · Driver Android a Backend maintainers | Lokálny kandidát. Jedno stlačenie a jeden business POST pre ACCEPT a DECLINE. Serverový DECLINE pripustí nečerstvú GPS pri platnej otvorenej ponuke. Voliteľný približný súhrn jazdy. Zárobok, údaje k nástupu a názvy oblastí NEEDS_PRODUCT_DECISION. | Existujúca aktivácia ponúk. Bez nového provider volania alebo platobnej aktivácie. | [Overenie](STATUS.md#driver-offer-architecture-01) | [Kontrakt ponuky](product/android-driver-offers.md#driver-experience-04) |
| DRIVER-GPS-READINESS-01 · GPS pred ponukou | DA · Driver Android a Backend maintainers | Lokálny kandidát. Potvrdená poloha platí do expirácie aj pri krátkom výpadku; zastaraná GPS neruší otvorenú ponuku. Experiment rezervy čerstvosti 0/2/5 s. | Rezerva vypnutá (`-1`); default čaká na schválenie. | [Overenie](STATUS.md#driver-gps-readiness-01) | [Lifecycle](product/android-driver-operations.md#driver-gps-readiness-01) |
| DRIVER-STATE-RECOVERY-01 · obnova stavu vodiča | DA · Driver Android maintainers | Implementované s otvoreným defektom: opakovanie COMPLETE po stratenej odpovedi sa môže potichu stratiť. ARRIVE bez preflightu, receipt prežije dočasný výpadok, obnova po návrate siete. Párové série so syntetickými providermi: 1 úspešná, 3 neúspešné. Nie je produkčne pripravené; fyzické zariadenia, živí provideri a vizuálne schválenie otvorené. | Platí v bežnom debug builde; bez nového feature flagu. | [Overenie](STATUS.md#driver-state-recovery-01) | [Obnova](product/android-driver-operations.md#driver-state-recovery-01) |
| DRIVER-EXPERIENCE-05 · navigácia v pracovnej obrazovke jazdy | DA · Driver Android maintainer | Lokálny kandidát. Jeden navigačný owner, samostatný natívny viewport a TAXIDO panel v PICKUP a ACTIVE. | Existujúca Google konfigurácia a vedomý štart s autorizovaným preflight. | [Overenie](STATUS.md#driver-experience-05) | [Navigačný kontrakt](product/android-driver-navigation.md#driver-experience-05) |
| DRIVER-EXPERIENCE-06 · nástup až dokončenie jazdy | DA · Driver Android maintainer | Lokálny kandidát. Chránené akcie bez druhého potvrdenia, rozlíšená geofence výnimka, jednoduchý výsledok a prednosť novej ponuky. Prvý START a COMPLETE po uložení zámeru odosielajú priamo POST. | Existujúce lifecycle, recovery a platobné kontrakty. | [Redesign](STATUS.md#driver-experience-06) · [Priame príkazy](STATUS.md#driver-command-simplification-01) | [Kontrakt aktívnej jazdy](product/android-driver-active-ride.md#driver-experience-06) |
| DRIVER-EXPERIENCE-07 · menu a vedľajšie sekcie Driver Android | DA · Driver Android maintainer | Lokálny kandidát. Bočné menu nahradil spodný panel so štyrmi sekciami (MOBILE-EXPERIENCE-QUALITY-01); existujúce ovládanie účtu z jedného miesta. | Existujúce session, owner API a podmienky aktívnej jazdy. | [Overenie](STATUS.md#driver-experience-07) | [Menu vodiča](../mobile/driver-android/README.md#menu-vodiča) |
| DRIVER-EXPERIENCE-08 · chyby a obnova Driver Android | DA · Driver Android maintainer | Lokálny kandidát. Stavové hlášky pri konkrétnej akcii, označené posledné overené údaje a slovenská prezentácia príkazov. | Existujúce transporty, owner API, aktivácia a pravidlá potvrdenia príkazov. | [Overenie](STATUS.md#driver-experience-08) | [Chyby a obnova](product/android-driver-operations.md#driver-experience-08) |
| AUTH-01: password auth, session/refresh/logout a autorizácia | BE, DB, WEB, CA, DA; Backend a vlastníci klientov | IMPLEMENTED | ON | [CLIENT-FIX-02](STATUS.md#client-fix-02) lokálne Web recovery, [DEMO-09](STATUS.md#demo-09) Customer recovery a [DRV-REAL-01](STATUS.md#drv-real-01) cielený DA auth/Keystore/emulátor | [T1](#t1). Web používa cookie/CSRF, spoločnú obnovu chráneného GET, koordináciu rotácie cez Web Locks, obnovu po návrate siete alebo manuálnom podnete a pamäťové drafty viazané na epochu identity. APK používajú bearer. Customer pri dočasnej chybe `/me` zachová vlastný kontext v pamäti a skryje workspace do overenia. Driver zachováva reláciu pri dočasnej chybe čítania. |
| CLIENT-FIX-08: session a transport hranica Android | CA, DA; Android maintainers | Kandidát odoberá oprávnenie zmenou epochy a potvrdzuje výmenu alebo logout až za trvalou hranicou úložiska. Jediný vlastník rotácie získava povolenie na publikáciu `READY` pod tým istým monitorom ako zmena epochy. Transport zachováva atómové epoch admission. | Existujúce REST toky. SSE čaká na #53–#55. | [Overenie a gates](STATUS.md#client-fix-08) | [Trvalé prechody](product/android-authentication.md#trvalé-prechody-relácie-v-oboch-apk) |
| CUST-UX-03: Floating Glass Pill Navigation | CA; Customer presentation | IMPLEMENTED; pôvodné routes Domov/Moje jazdy/Účet | Translucent fallback vrátane API 29; live mapa samostatný gate | [CUST-UX-03](STATUS.md#cust-ux-03) | Jeden spring indikátor; drag kapsuly a swipe obsahu; stav kamery v pamäti, IME/insets, visual approval PENDING. |
| AUTH-UX-01: Customer verification a password recovery | CA, BE, DB, WEB; vlastníci Identity/Customer | IMPLEMENTED; V42, natívne OTP a HTTPS reset | SMTP opt-in; public HTTPS origin a reálne signing associations REQUIRED | [AUTH-UX-01](STATUS.md#auth-ux-01) | [Kontrakt](product/android-customer-authentication.md). Driver/web legacy login zachovaný; App Links ownership/live domain, browser a visual approval sú oddelené gates. |
| AUTH-02: serverová/webová Google OIDC integrácia | BE, DB, WEB; Backend/Web | IMPLEMENTED | OPT_IN | S; live provider N | [Google authentication](product/google-authentication.md), [Google controller](../backend/src/main/java/eu/taxido/backend/identity/api/GoogleAuthenticationController.java), [runtime default](../backend/src/main/resources/application.yaml). Nepotvrdzuje Android Google login ani živý callback. |
| PROFILE-01: vlastný Customer profil | BE, DB, WEB, CA; Backend/Web/Customer | IMPLEMENTED | ON | S; CI-WEB unit/build; live/device N | [T2](#t2). Scope je existujúci GET/create/patch; Driver osobné doklady/onboarding nie sú tento kontrakt. |
| PRICING-STATIC-01: verzované sady taríf a Sandbox CARD provízia V2 | BE, DB · Pricing, Earnings | IMPLEMENTED v kandidátovi V60 | Existujúce readiness a oddelené schválenia taríf, Sandbox providera a výslovnej verzie provízie. | [Stav kandidáta](STATUS.md#pricing-static-01) | Štyri kategórie, atómové publikovanie, PostgreSQL policy, historické V1 10 % a voliteľné V2 5 %. [Architektúra](architecture/pilot-pricing.md). |
| QUOTE-01: trasa a autorizovaný server quote | BE, DB, WEB, CA; Backend/pricing a klienti | IMPLEMENTED | OPT_IN | [WEB-SEC-01](STATUS.md#web-sec-01): HTTPS browser/Spring/PostGIS/OSRM quote PASS v izolácii; CA a live Google/GPS samostatne | [T2](#t2). Vyžaduje routing/coverage/tarifu; klient nepočíta cenu. |
| PRC-01 / DATA-FIX-02: verzionovaný snapshot ceny a booking creation receipt | BE, DB; Pricing a Bookings | IMPLEMENTED v lokálnom kandidátovi · V51 | Po aplikovaní V51 s kompatibilným runtime. Prvý staging upgrade má samostatnú bránu obnovy. | [Finálne review · GO na PR a hosted CI](STATUS.md#data-fix-02-final-review) · [Lokálny PASS](STATUS.md#data-fix-02-final) | Zmrazená cena, legacy/replay kompatibilita a existujúce HTTP kontrakty. [Architektúra](architecture/backend.md#persistent-snapshots) · [Inventár](architecture/data-model.md#persistent-json) |
| D04-FIX-02 · história jázd a súkromie podľa roly | BE, DB, WEB, CA, DA · Pricing/Bookings | V2, história zákazníka s oprávnenými údajmi a potvrdením platby. Terminálny detail vodiča vracia obchodné fakty a povolený odhad vzdialenosti a trvania. | Lokálny predprodukčný kandidát. Google live OFF. | [Stav overenia](STATUS.md#d04-fix-02) | [Dátový kontrakt](architecture/data-model.md#história-jázd-a-súkromie-d04-fix-02) |
| DATA-FIX-03A / WP01: bezpečná retencia neúspešných legacy DEMO intentov | BE, DB · Payments | Lokálny kandidát V52 · finálne review GO na integračný PR | **OFF**. ADMIN batch podlieha existujúcej schválenej DB politike. | [Nezávislé finálne review](STATUS.md#data-fix-03a-final-review) | Sedem dní od expirácie pre preukázateľne bezpečný legacy pokus. V52 overuje celú históriu, vyžaduje `READ COMMITTED` a dokončuje sandbox admission iba v schválenom okne. [Kontrakt](architecture/web-payment-intent-lifecycle.md#legacy-intent-retention-v52). |
| QUOTE-02: anonymné ride-options odhady | BE, DB čítanie, WEB; Backend/Web | IMPLEMENTED | OFF; iba izolovaný test ON | [WEB-SEC-01](STATUS.md#web-sec-01): lokálny HTTPS/OSRM browser PASS; produkčný proxy/quota gate neuzavretý | [Public pricing referencia](architecture/anonymous-pricing-and-availability.md), [service](../backend/src/main/java/eu/taxido/backend/pricing/application/PublicRideOptionsService.java), [default flag](../backend/src/main/resources/application.yaml). Odhad nie je autorizovaný quote ani booking. |
| BOOKING-01: owner detail/list/cancel, history a durable recovery | BE, DB, WEB, CA; Backend a Customer klienti | IMPLEMENTED | ON v uvedenom owner scope | [VERIFY-FINAL](STATUS.md#gopay-03-verify-final); [FULL-APP-E2E-01](STATUS.md#full-app-e2e-01) nový controlled-CARD Web/APK Booking/history PASS; live/physical N | [T3](#t3). Nový Booking vzniká iba cez overený GoPay intent (PAYMENT-02, OFF mimo izolovaného testu). CASH zostáva zakázaný; historické owner reads zachované. |
| CLIENT-FIX-04: Customer obnova po storne #45 | CA; Customer Android | Lokálny kandidát. Jeden explicitný cancel POST a následný GET pre aktuálny výber aj po navigácii. | Existujúci autorizovaný cancel. SSE a tracking podľa existujúcich predvolených OFF flagov. | [#45](STATUS.md#client-fix-04) | [Customer ride kontrakt](product/android-customer-ride-status.md#obnova-po-storne-client-fix-04). Terminálny detail ukončí tracking a ďalej prijíma účtové invalidácie platby. |
| DRIVER-01: profil/priradenie, presence, offers a ARRIVE/START/COMPLETE/recovery | BE, DB, DA; Backend/Driver | IMPLEMENTED v existujúcom Compose klientovi | OPT_IN; serverové dispatch flags | [DRV-REAL-01](STATUS.md#drv-real-01), [FULL-APP-E2E-01](STATUS.md#full-app-e2e-01): spoločný Web/APK/PostGIS/OSRM tok PASS; [#50](STATUS.md#client-fix-09): fyzická obnova NOT_RUN | [T4](#t4). Jeden session/GPS/príkazový owner. Neistý ACCEPT má GET obnovu bez GPS. ARRIVE/START sa overí aj po terminále pôvodnej jazdy. COMPLETE používa pôvodný receipt. |
| DRIVER-ARRIVAL-GEOFENCE-01: príchod s geografickou kontrolou a manuálnou výnimkou | BE, DB, DA; Backend/Driver | IMPLEMENTED | Existujúci dispatch a V69. Živé brány ostávajú otvorené. | [Stav overenia](STATUS.md#driver-arrival-geofence-01) | Backend kontroluje uložený nástup a aktuálnu dispatch GPS. Driver potvrdzuje obidva režimy tou istou lištou. [ADR-006](architecture/adr-006-google-routing.md#driver-arrival-geofence-01). |
| CLIENT-FIX-05: Active Ride zobrazenie, kontakt a markery | DA · Driver | IMPLEMENTED | Existujúci Driver Active Ride | [CLIENT-FIX-05](STATUS.md#client-fix-05) | Posledný overený snapshot pre zobrazenie, samostatný kontakt a stabilné markery. Príkazy naďalej vyžadujú readiness a serverovú autoritu. [Kontrakt](product/android-driver-operations.md#zobrazenie-jazdy-a-kontakt-46). |
| RT-00: Driver readiness a koordinované REST čítania | BE, DA, Ops · Backend, Driver a Ops | IMPLEMENTED vrátane presného readiness GET v mobilnej HTTPS šablóne | Existujúci DRIVER REST scope. Hostová aktivácia a overenie sú otvorené. | [RT-00](STATUS.md#rt-00), [DEMO-INGRESS](STATUS.md#demo-ingress) | [Kontrakt](product/android-driver-operations.md#driver-readiness-rt-00). Jeden konzistentný owner snapshot, jeden session owner pre readiness a offers. GPS lease 15 s, história na vyžiadanie, OFFLINE bez offers pollingu. |
| API-02: Evolúcia REST odpovedí a realtime kontraktu | BE, WEB, CA, DA | Validované REST projekcie, ochrana historických wire tvarov, kontraktové fixtures pre budúce realtime | Existujúce REST toky. SSE OFF. | [API-02-R01](STATUS.md#api-02-r01) | [Kompatibilita a rollout](architecture/backend.md#api-02--kompatibilita-rest-a-realtime). |
| RT-01: transakčný realtime základ | BE, DB | Kandidát V53–V54, owner invalidácie vrátane ratingu a odvodenej platnosti ponúk, account-role cursor, MVCC snapshot/replay a REST kontrakt obnovy otvorenej ponuky pre #54 | Zber OFF. SSE, retencia a staging ACL majú samostatné gate. | [RT-01](STATUS.md#rt-01) | [ADR, katalóg a RT-02 handover](architecture/adr-005-transactional-realtime.md). |
| RT-02: backend SSE a obnova | BE, DB, Ops | Stream podľa roly a session, recovery z V53/V54, V55 commit signal a receipt, snapshot, reconciliation a voliteľný latest tracking. Neaktívne HTTPS šablóny pre Android bearer a web Customer cookie. | Zber a SSE OFF. Aktivácia čaká na review, retenciu a overenie na stagingu vrátane ingressu. | [RT-02](STATUS.md#rt-02), [RT-INGRESS](STATUS.md#rt-ingress) | [HTTP kontrakt](architecture/adr-005-transactional-realtime.md#rt-02-http-kontrakt-a-handover), [ingress](architecture/adr-005-transactional-realtime.md#staging-ingress-pre-rt-ingress). |
| RT-02A: aktívny snapshot v2 | BE, DB | Samostatná aktívna projekcia, invalidácia histórie, MVCC dôkaz a V56 | Kandidát. Zber a SSE OFF. | [RT-02A](STATUS.md#rt-02a) | [Klientsky kontrakt](architecture/adr-005-transactional-realtime.md#rt-02a--aktívny-snapshot-pre-54-a-55). |
| RT-04 Customer SSE | CA, Web | DRAFT #109, čaká na RT-04-R02. Po resync obnoví account stream a overí nový grant aj pre tú istú jazdu. Android dokončí ohraničenú obnovu detailu aj pri zdravom SSE. | SSE aj chránený tracking majú samostatné predvolené OFF flags. DEMO a produkcia NO-GO. | [RT-04-FIX-01](STATUS.md#rt-04-fix-01) | [#55](https://github.com/jelgorn/TAXIDO/issues/55), [#109](https://github.com/jelgorn/TAXIDO/pull/109), [ADR-005](architecture/adr-005-transactional-realtime.md#rest-a-sse-pre-pr-109). |
| RT-03 · Driver Android realtime | DA, BE | Session-scoped active-v2 snapshot, SSE, proof, offer receipt a bounded REST fallback. Integrované #106 a #107. Kandidát #54 pridáva 9 s watchdog, časové limity projekcie, kratšiu prípravu potvrdenia ponuky a obnovu finančného panelu. | Debug opt-in, predvolene OFF. Fyzické HTTPS a kapacitné overenie otvorené. DEMO/produkcia NO-GO. | [RT-03 #54](STATUS.md#rt-03-54--driver-sse-liveness-a-finančná-obnova) | [Driver konfigurácia](../mobile/driver-android/README.md#driver-realtime-a-lokálny-kontrakt-rt-03) |
| RT-05 · Kontinuita Driver smeny #56 | DA · Driver | Kandidát pred nezávislým review. Rovnaká identita po rotácii obnoví existujúcu ONLINE službu, SSE/REST a readiness. Aktívna jazda používa nový grant pri zapnutom trackingu. | Používa existujúce readiness, SSE a tracking flags. Fyzické DEMO overenie otvorené. | [#56](STATUS.md#rt-05--kontinuita-driver-smeny-56) | [Driver lifecycle a časovanie](product/android-driver-shift-service.md#rt-05--kontinuita-online-smeny) |
| RT-05 · Adaptívny dispatch GPS | DA, BE | Sampling a single-flight upload s najnovšou platnou vzorkou v existujúcom GPS ownerovi. Kadencia státia vyprší aj bez GPS callbacku. Ride PUT používa pôvodnú kadenciu. | Predvolene OFF. Debug opt-in. Aktivácia čaká na fyzické a kapacitné overenie. | [RT-05-FIX-02](STATUS.md#rt-05-fix-02) | [Policy a rollback](product/android-driver-shift-service.md#rt-05--adaptívny-dispatch-gps) |
| FULL-APP-E2E-01: spoločný Web CARD → Driver APK → Customer history runner | WEB, DA, BE, DB; Web/Driver/Backend maintainers | IMPLEMENTED iba ako integračný test | Explicitný test-only opt-in; nová disposable DB | [FULL-APP-E2E-01](STATUS.md#full-app-e2e-01); [DRV-DEVICE-04 simulácia](STATUS.md#drv-device-04-sim) vrátane schváleného route/tariff vstupu | Existujúci UI/API a worker bez produkčného bypassu; kontrolovaný AUTHORIZED, capture iba queued. Nie živý GoPay, CASH alebo fyzický E2E. |
| DISPATCH-01: automatické sekvenčné SYSTEM ponuky a kapacita | BE, DB, DA; Backend/dispatch | IMPLEMENTED | OFF | [POSTGIS-ONLY](STATUS.md#postgis-only); [GOPAY-05A](STATUS.md#gopay05a) reálny lokálny OSRM ETA + kontrolovaný capture PASS; živý GoPay capture N | [T4](#t4). Nová automatická ponuka má 15 sekúnd podľa PostgreSQL a kontrolu GPS pri prijatí. Historické CASH sa iba čítajú; nový booking vyžaduje trvalo overený CARD. ETA GOOGLE/OSRM/DISABLED; OSRM Table má vlastný privátny dispatch origin a zachováva budget, deadline, breaker a durable rezervácie. |
| TXD-002 – izolácia dispatchu a expirácií od GoPay a SMTP | BE; Backend | IMPLEMENTED | Topológia platí pri štarte aplikácie. GoPay a SMTP podliehajú existujúcim opt-in bránam. | [Lokálne overenie](STATUS.md#txd-002) | [Scheduler a limity](architecture/backend.md#11-background-workers-recovery-a-tok-i). GoPay spracúva durable operácie sekvenčne. |
| GEO-01: povinné PostGIS/GiST vyhľadávanie a model zón | BE, DB | IMPLEMENTED | Povinný engine. Zóny OFF | [POSTGIS-ONLY](STATUS.md#postgis-only) | V34/V35, samostatné CUSTOMER/DRIVER polygóny. Bratislava DRAFT. [Architektúra](architecture/adr-003-postgis-automatic-dispatch.md) |
| PAYMENT-01: historické CASH/DEMO receipts a owner read | BE, DB, WEB, CA; Backend/payments, klienti | IMPLEMENTED | READ_ONLY | [VERIFY-FINAL](STATUS.md#gopay-03-verify-final); pôvodné dôkazy zostávajú historické | [T5](#t5). Exact committed replay zachovaný; nové CASH a syntetické writes zakázané. |
| PAYMENT-02: durable GoPay v3 card-only lifecycle | BE, DB, WEB, CA; Backend/payments, klienti | IMPLEMENTED; lokálne gates v [VERIFY-FINAL](STATUS.md#gopay-03-verify-final) | OFF | [GOPAY-04C-CLOSE](STATUS.md#gopay04c-close) finančný AUTH_CANCEL_VOID_VERIFIED; plný E2E PARTIAL. Pôvodný runner exit 1, oprava pokrytá regresiou. Provenance NOT_VERIFIED. Checkout/tunel OFF; B NOT_RUN a [predpoklady](operations/gopay-sandbox.md#gopay05-scenario-b-assessment). | [T5](#t5). V36–V40, durable recovery, S2S bind, capture/void/refund. A-only aj nový [B-only runner](../ops/staging/Run-GoPay05BScenarioB.ps1) a ochrany zastavenia sú kontrolovane overené; B používa samostatný journal a PAID/CAPTURED guard. B live runtime/preflight NOT_RUN. Nový tarifný interval, pokrytie B, Driver/HTTPS runtime a finančný súhlas chýbajú. |
| TXD-005/006: GoPay recovery a auditované preverenie | BE, DB; Payments | IMPLEMENTED v `main` od PR #134, V64 | Provider podľa existujúcich opt-in brán | [Overenie](STATUS.md#txd-005006) | Retry len pri NOT_SENT, lokálne ukončenie preukázateľne neodoslaného CREATE, ohraničený STATUS, REVIEW a ADMIN korelácia stratenej CREATE odpovede. [Runbook](operations/gopay-sandbox.md#txd-005006-operator-recovery). |
| WEB-UX-PAYMENT-01: checkout a prehľad platby | WEB; Customer web | IMPLEMENTED v lokálnom kandidátovi | Pre cenu z Google metrík platí `quote_storage_unapproved` (#69) | [Overenie](STATUS.md#web-ux-payment-01) | Kompaktná ponuka, výslovný cenový súhlas, výber dostupnej karty GoPay a obnovenie podľa existujúceho stavu objednávky a platobného zámeru. |
| WEB-UX-PAYMENT-03-FINAL · checkout a aktívne hľadanie | WEB; Customer web | IMPLEMENTED v lokálnom kandidátovi | Živá Google OWNED ponuka blokovaná #69 | [Overenie](STATUS.md#web-ux-payment-03-final) | Zámok úprav, kompaktná platba a mapa, samostatné hlásenie pri EXPIRED. [Následná úloha](branding/web-ui-consistency.md#web-ux-active-ride-01). |
| WEB-UX-PAYMENT-03 · priebeh platby a hľadanie vodiča | WEB; Customer web | IMPLEMENTED v lokálnom kandidátovi | Mapu podmieňuje konfigurácia Google. Živý checkout blokuje #69. | [Overenie](STATUS.md#web-ux-payment-03) | CTA, overenie a samostatný panel hľadania. [Podmienky zobrazenia](architecture/web-payment-intent-lifecycle.md#web-ux-payment-03). |
| WEB-UX-PAYMENT-02: automatické overenie a prechod do jazdy | WEB; Customer web | IMPLEMENTED v lokálnom kandidátovi | Pre cenu z Google metrík platí `quote_storage_unapproved` (#69) | [Overenie](STATUS.md#web-ux-payment-02) | Prechod do owner detailu po overení objednávky. Návrat do checkoutu až po serverovom `checkoutResolved` pri zamietnutí alebo expirácii. [Tok a mapovanie](architecture/web-payment-intent-lifecycle.md#web-ux-payment-02). |
| PAY-08: Monotónny settlement a idempotentný STATUS | BE, DB; Payments a Earnings | IMPLEMENTED v lokálnom kandidátovi V64 | Existujúce provider opt-in brány | [Overenie](STATUS.md#pay-08) | Potvrdený finančný fakt prežije oneskorený alebo neúplný výsledok. Finančná udalosť odkazuje na pôvodnú mutáciu, replay nemení receipt revíziu. [Lifecycle](architecture/web-payment-intent-lifecycle.md#pay-08-confirmed-settlement-and-status-replay). |
| DEMO-PAY-GUARD-01: trvalý rozpočet natívneho GoPay Sandbox CREATE | BE, DB · Payments a DB maintainers | IMPLEMENTED · V46 | OFF · konkrétne hodnoty a autorizácia DEC-02 PENDING | [Overenie](STATUS.md#demo-pay-guard-01) | PostgreSQL viaže nemenné schválenie na Sandbox merchant a cohort. Rezervácia centov a počtov je v transakcii intentu a durable CREATE. Pri uzavretí pokračuje existujúca reconciliácia. [Runbook](operations/gopay-sandbox.md#demo-13-i-native-admission). |
| TAXIDO-EARN-01: nemenný historický Driver DEMO ledger a owner read API | BE, DB; Backend/payments | IMPLEMENTED | OFF | [EARN-01](STATUS.md#earn01) historicky; [GOPAY-01](STATUS.md#gopay01) | [V31](../backend/src/main/resources/db/migration/V31__driver_demo_earnings_ledger.sql). Nové syntetické accrual/confirmation vypnuté, historické čítanie zachované; GoPay capture nezakladá nový earning; komerčná policy a payouts neschválené. |
| DEMO-04-H: Driver Android história jázd a detail | DA, BE; Driver/Backend maintainers | IMPLEMENTED | Read-only pre schváleného vlastníka jazdy | [H1–H8](STATUS.md#demo-04-h) | [API](product/booking-fulfillment-details.md#driver-ride-history) a [Driver](../mobile/driver-android/README.md#história-jázd). Rezervácia a potvrdený assignment určujú atribúciu. Cena a read-only platobný stav sú oddelené od účtovnej evidencie. |
| DEMO-04-E: nevyplatiteľné Sandbox zárobky | DA, BE, DB · Earnings/Payments maintainers | IMPLEMENTED | Default OFF. Izolovaný staging má samostatnú merchant a earnings autorizáciu. | [DEMO-04-E](STATUS.md#demo-04-e) · [Staging hranica](product/d2-staging-architecture.md#aktuálny-android-baseline-v47) | 10 % v1, owner detail a serverový denný aj all-time súhrn. V43 immutable a overené GoPay receipts. Staging REFUND je blokovaný. |
| STAGING-COMPAT-01: schválenie Sandbox quote a efektívna kapacita | BE, DB, Ops | IMPLEMENTED · V47 | Provider-OFF. DEC-02/03/08 a live dobeh čakajú na samostatný súhlas. | [STAGING-COMPAT-01](STATUS.md#staging-compat-01) | Jednorazové quote/účet/EUR centy + povolený CAPTURE a bezpečný VOID. Vozidlo poskytuje najviac 4/4/3/7 miest podľa kategórie aj svojej fyzickej kapacity. Checkout nemá pole počtu osôb. |
| DEMO-05: Customer detail, identita, receipt a rating | CA, BE · Customer/Booking/Payments | IMPLEMENTED pre vzhľad a údaje vlastnej jazdy. Schválenie kontaktu a incidentovej pomoci podľa DEC-07 PENDING. | Existujúci owner kontrakt. Vzor ingressu neaktivovaný. | [DEMO-05](STATUS.md#demo-05) | [Kontrakt](product/android-customer-ride-status.md#aktuálny-kontrakt-demo-05-v43). Snapshot vodiča a vozidla, autorizovaný obrázok, read-only receipt, potvrdenie 1–5 hviezdičiek, existujúce FAQ. |
| DEMO-06: route draft, mapa a Driver projekcie | CA, DA, BE · Pricing/Dispatch/Driver | IMPLEMENTED v owner a mockovanom provider rozsahu. Maximá kategórií a prevádzkové povolenia DEC-06/07 PENDING. | Existujúce provider gates. Vzor ingressu pripravený na samostatnú aktiváciu. | [DEMO-06](STATUS.md#demo-06) | [Customer quote](product/android-customer-quotes.md#demo-06-na-v43), [Driver aktívna jazda](product/android-driver-active-ride.md#projekcie-demo-06) a [profil](product/android-driver-operations.md#vlastný-profil-demo-06). |
| DEMO-07: storno a predštartové Driver ukončenie | CA, DA, BE, DB · Bookings/Dispatch/Payments | IMPLEMENTED pre DEC-04. V44 viaže ABORT k prijatej rezervácii a nemennému release. | Owner API. GoPay rollout a live gates samostatne. | [DEMO-07](STATUS.md#demo-07) | [Prechody](migration/booking-state-machine.md#storno-a-ukončenie-podľa-dec-04), [Driver recovery](product/android-driver-active-ride.md#predštartové-storno-demo-07) a [Customer detail](product/android-customer-ride-status.md#storno-a-terminálny-stav-demo-07). |
| TAXIDO-EARN-02: Driver Android čítanie DEMO zárobkov | DA; Driver/Backend maintainer | IMPLEMENTED | Server podľa EARN-01 | [EARN-02](STATUS.md#earn02); [UI polish](STATUS.md#mobile-ux-polish-01) | [Driver README](../mobile/driver-android/README.md#zárobky). Owner bearer API, explicitná obnova a stránkovanie; UI celé obdobie/rozpis/história. Denné/týždenné súhrny a výplaty nepribudli. |
| TAXIDO-DEMO-01: pôvodný Web → Driver APK → DEMO ledger | WEB, DA, BE, DB; vlastníci klientov/Backend | UNSUPPORTED pre nové CASH/DEMO; historický checkpoint bol implementovaný | OFF pre nové CASH/DEMO | [DEMO-01](STATUS.md#demo01) je pôvodná evidencia, nie dnešný CARD gate | [Historické spustenie](demo/README.md#demo-01-customer-web-a-driver-apk-v-jednom-prostredí). Aktuálny [Full-App](STATUS.md#cleanup-15) používa kontrolovaný GoPay AUTHORIZED, nie DEMO earnings/settlement. |
| TAXIDO-LOCAL-DEMO-DB-01: perzistentné lokálne demo pre manuálne testovanie | WEB, DA, BE, DB; maintainer repozitára | IMPLEMENTED | OPT_IN, lokálny Compose | [Overenie perzistencie](STATUS.md#local-demo-db-01) | [START, STOP, Inspect a RESET](demo/README.md#perzistentné-lokálne-demo). Historické PostgreSQL 17.11/V31 overenie na samostatnom named volume; dnešná V41 kompatibilita tohto perzistentného prostredia NOT_VERIFIED;, autorizované provisioning API a výslovné potvrdenie RESET. |
| TAXIDO-GOOGLE-01: adresný výber, Google road geometry a Driver HOME mapa | WEB, BE, DA; Web/Backend/Driver maintainers | IMPLEMENTED; pôvodné live overenie Web Maps/Places/Routes je historické, Android ride workflow overený bez navigácie | OFF. Aktuálny lokálny opt-in je samostatný pod [GOOGLE-ROUTING-01](#google-routing-01). | [GOOGLE-01](STATUS.md#google01), [LIVE WEB](STATUS.md#google01-live-web), [WEB-MAP-REVIEW-01](STATUS.md#web-map-review-01): pôvodný review; [WEB-UX01](STATUS.md#web-ux01): Customer refaktor; [WEB-UX02](STATUS.md#web-ux02): polish, payment UX a read-only route režim implementované; HTTPS/OSRM overené, live Demo Places 429 PARTIAL, vizuálny súhlas PENDING; [historický Web → APK CASH](STATUS.md#google-demo02); Android Navigation/device/visual gates oddelené | [Web](product/google-maps-integration.md), [Routes](product/google-routes-pricing.md), [Navigation SDK](product/google-navigation-integration.md), [historický postup](demo/README.md#voliteľný-google-režim-taxido-google-01). Serverová cena a existujúci lifecycle. Map click/drag/swap, použitie stredu, A/B piny a rozšírený potvrdený mapový výber implementované; centrovaný pin UI nie. Review používa syntetické sadzby/GPS vstup a nemení produkčnú aktiváciu; živé aktívne tracking overenie oddelené. |
| DATA-FIX-03I | Backend, DB, Web, Customer a Driver Android | IMPLEMENTED na main s V63: potvrdené miesta, samostatný výsledok routingu, V2 finančné fakty a replay bez trasy. | Lokálny quote ukladá potvrdené body a cenu. Živé produkčné použitie a priame Places → booking sleduje [#69](https://github.com/jelgorn/TAXIDO/issues/69) čaká na podmienky pre konkrétne polia a [#7](https://github.com/jelgorn/TAXIDO/issues/7) na schválenú aktiváciu a hostové overenie. | [Dátový tok](architecture/data-model.md#data-fix-03i--miesta-výsledok-routingu-a-finančný-dôkaz), [Overenie](STATUS.md#data-fix-03i). |
| PLACES-OPT-01 | Web, Customer Android | Adresný výber bez ručného zadávania súradníc. Web Basic UI Kit a kompaktný detail. Customer Android programmatic Places s debounce 400 ms. | Google OFF predvolene. Výber z Places je náhľad do rozhodnutia #69. | [Web](product/google-maps-integration.md), [Android](product/android-customer-places.md), [#122](https://github.com/jelgorn/TAXIDO/issues/122). |
| TAXIDO-GPS-SIM-01/02: hostiteľské GPX/KML prehrávanie a ride tracking | Developer tooling; Driver maintainer | IMPLEMENTED | Manuálny dvojklik, iba overené lokálne demo a TAXIDO_API_37; ride tracking vyžaduje explicitný UAT build a osobitný consent | [GPS smoke](STATUS.md#gps-sim01), [integrácia](STATUS.md#gps-sim02); emulované GPS, nie fyzické zariadenie | [Ovládanie](demo/README.md#gps-simulátor-na-dvojklik-taxido-gps-sim-01), [aktívna jazda](demo/README.md#gps-sim-02-sledovanie-počas-aktívnej-jazdy). Existujúci location pipeline, bez zmeny produkčného GPS/Navigation; GPX mimo Git, OSM atribúcia. |
| TRACK-01: autorizovaná ride location API a web zobrazenie | BE, DB, WEB; Backend/Web | IMPLEMENTED | OPT_IN | S; H-05C syntetický Driver HTTP upload; live Maps/fyzický GPS N | [T6](#t6). Scope sú read/write a web text/map; foreground opt-in, ownership/expiry; mapa navyše potrebuje Google konfiguráciu. |
| TRACK-02: Customer Android tracking tok | BE, DB, CA; Customer/Backend | IMPLEMENTED pre debug/UAT | Explicitný build opt-in, default a release OFF | [DEMO-03](STATUS.md#demo-03). Live a fyzický scope samostatne. | [Core kontrakt](product/i26-customer-tracking-core.md). Jeden detail read loop, owner GET a scoped marker s vlastným stale/expiry stavom. |
| TRACK-03: Driver upload polohy aktívnej jazdy v debug/UAT | BE, DB, DA; Driver/Backend | PARTIAL | OPT_IN | S; [historický integračný gate](product/i26-live-integration-gate.md); P4 emulátorový scope v [STATUS](STATUS.md#cleanup-15); fyzický/release gate samostatne | [T6](#t6), [build flags](../mobile/driver-android/app/build.gradle.kts). P4 core a debug/UAT zapojenie sú commitnuté; emulátorový scope v STATUS#cleanup-15, release OFF. Nezamieňať s AD01 dispatch location. |
| DRIVER-MAP-DEMO-01: Google mapový náhľad v Driver | DA, Web, BE | IMPLEMENTED | Debug opt-in, dôveryhodný lokálny HTTPS a Maps Demo Key | [STATUS](STATUS.md#driver-map-demo-01) | [ADR-002](architecture/adr-002-driver-demo-map.md), [lokálne spustenie](demo/README.md#driver-map-demo-01) |
| LOCATION-01: Driver dispatch GPS a user-started shift FGS | BE, DB, DA; Driver/Backend | IMPLEMENTED; unified setup a shift lifecycle; ONLINE zobrazuje nepotvrdený GPS stav | Explicitný ONLINE, presná poloha; customer sharing voliteľné, ride feature gate zachovaný | [UX overenie](STATUS.md#drv-location-ux01); [DRV-DEVICE-03 PARTIAL](STATUS.md#drv-device-03): fyzický GNSS PASS; opravená session/401 kontinuita, 299 JVM a 10 min locked/unplugged/controlled 401 recovery PASS vrátane Android log/power/FGS/SQL; deep Doze a fyzický lifecycle/E2E neoverené | [AD01](product/driver-location-foundation.md), [MD02 service](product/android-driver-shift-service.md), [ADR-001](architecture/adr-001-driver-shift-location.md), [location owner](../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location), [V24](../backend/src/main/resources/db/migration/V24__driver_current_location.sql). Jeden owner/FGS; acknowledgement nie je aktívny GPS ticket ani OS grant. |
| NAV-01: integrovaná Driver Google Navigation hranica | DA; Driver maintainer | IMPLEMENTED | OPT_IN | S; [historická fake/SDK evidencia](product/android-navigation-evidence/README.md); aktuálny live/device N | [Navigation owner](../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/navigation/DriverNavigationOwner.kt), [provider boundary](product/navigation-provider-boundary.md). Scope je natívny adaptér/owner; SDK init nie je route/guidance PASS a nemení serverové ride prechody. |
| PUSH-01: Customer a Driver device registration, outbox a push | BE, DB, CA, DA · Notifications/Identity/Bookings/Dispatch/Payments | IMPLEMENTED pre DEMO-08-I. Customer jazda a potvrdená platba, Driver ponuka a tichá korekcia. Inbox DEFERRED. | OFF · DEMO-08-V čaká na schválenie konfigurácie a fyzické doručenie | [DEMO-08-I](STATUS.md#demo-08-i) a [historická MD01 evidencia](product/mobile-push-evidence/README.md) | [Push kontrakt a matica udalostí](product/mobile-push-delivery.md), [device API](../backend/src/main/java/eu/taxido/backend/notifications/api/DeviceController.java), [V45](../backend/src/main/resources/db/migration/V45__customer_and_driver_push_events.sql). |
| DELIVERY-01: produkčné support/recruitment podania | WEB a budúci server kontrakt; produkt/Web | UNSUPPORTED | NOT_APPLICABLE | S; vykonané doručenie N | [Web completeness hranice](architecture/web-production-completeness.md). Prototyp formulára nie je doručená správa. |
| PLATFORM-01: KMP/iOS | Budúci mobilný scope; produktový vlastník | PLANNED | NOT_APPLICABLE | S; testovaná implementácia neexistuje | [Produktové rozhodnutie](product/mobile-product-architecture.md). ON HOLD; nevytvára závislosť dnešných dvoch Android projektov. |

[GOPAY-05B-PREP](STATUS.md#gopay05b-prep) dopĺňa samostatný closed-ingress checker,
chránený nespustiteľný B runtime návrh a privátny GPS helper. API-only onboarding/dispatch/recovery
prešli v izolovanej PostgreSQL s kontrolovaným providerom; produkčný JAR bez test providerov
prešiel samostatným CLOSED smoke testom. Aktivácia OFF, persistentný Driver neexistuje,
B coverage/tarifa/pozícia/runtime/tunel aj finančný súhlas čakajú. Skutočný capture a callback
provenance sa tým nepreukazujú. [Presný plán a hranice](operations/gopay-sandbox.md#gopay05b-prep).

DEMO-13-I pridáva podmienené Sandbox admission pre natívny checkout a owner recovery vrátane
rozlíšenia expirácie od potvrdeného uvoľnenia autorizácie. Implementácia je dostupná cez existujúce
Payments hranice. Predvolená aktivácia je **OFF**. Live gate a konkrétne schválenie zostávajú otvorené.
[Evidencia a gates](STATUS.md#demo-13-i).

## Navigácia podstatných tokov

Nasledujúce odkazy vedú na existujúce súbory alebo úzke adresáre; schémy sa sem nekopírujú.
Odkazy na Driver core sú commitnuté P4 zdroje; rozsah lokálnych overení a neuzavreté gates vlastní STATUS.

<a id="t1"></a>
### T1: Autentifikácia

[Web session adaptér](../web/src/lib/api/session.ts), [Customer AuthRepository](../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/auth/AuthRepository.kt)
a [Driver AuthRepository](../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/auth/AuthRepository.kt)
→ [web controller](../backend/src/main/java/eu/taxido/backend/identity/api/WebIdentityController.java) / [bearer controller](../backend/src/main/java/eu/taxido/backend/identity/api/IdentityController.java)
→ [IdentityService](../backend/src/main/java/eu/taxido/backend/identity/application/IdentityService.java) a [RefreshSessionService](../backend/src/main/java/eu/taxido/backend/identity/application/RefreshSessionService.java)
→ [identity repositories](../backend/src/main/java/eu/taxido/backend/identity/repository) a [migrácie identity](../backend/src/main/resources/db/migration)
→ [web HTTP test](../backend/src/test/java/eu/taxido/backend/WebAuthenticationIntegrationTest.java), [mobile HTTP test](../backend/src/test/java/eu/taxido/backend/AndroidAuthenticationHttpIntegrationTest.java), [web session test](../web/tests/session.test.ts).
Roly/ownership dopĺňa [security](../backend/src/main/java/eu/taxido/backend/configuration/SecurityConfiguration.java) a príslušná doménová služba.

<a id="t2"></a>
### T2: Profil, trasa a quote

[Web API adaptéry](../web/src/lib/api), [Customer ProfileRepository](../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/profile/ProfileRepository.kt)
a [Customer QuoteRepository](../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/quote/QuoteRepository.kt)
→ [CustomerController](../backend/src/main/java/eu/taxido/backend/customers/api/CustomerController.java) / [QuoteController](../backend/src/main/java/eu/taxido/backend/pricing/api/QuoteController.java)
→ [CustomerService](../backend/src/main/java/eu/taxido/backend/customers/application/CustomerService.java) / [QuoteService](../backend/src/main/java/eu/taxido/backend/pricing/application/QuoteService.java)
→ [CustomerRepository](../backend/src/main/java/eu/taxido/backend/customers/repository/CustomerRepository.java), [PricingRepository](../backend/src/main/java/eu/taxido/backend/pricing/repository/PricingRepository.java), [V5](../backend/src/main/resources/db/migration/V5__create_customers.sql), [V9](../backend/src/main/resources/db/migration/V9__create_pricing.sql)
→ [Customer integration test](../backend/src/test/java/eu/taxido/backend/CustomerIntegrationTest.java), [routing/quote integration test](../backend/src/test/java/eu/taxido/backend/RoutingQuoteIntegrationTest.java), [Customer QuoteTest](../mobile/customer-android/app/src/test/java/eu/taxido/customer/QuoteTest.kt).
Public estimate má oddelený [controller](../backend/src/main/java/eu/taxido/backend/pricing/api/PublicRideOptionsController.java) a [test](../backend/src/test/java/eu/taxido/backend/PublicRideOptionsServiceTest.java).

<a id="t3"></a>
### T3: Booking a recovery

[Web create/recovery](../web/src/features/booking), [Customer BookingCommands](../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingCommands.kt)
a [RideViewModel](../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideViewModel.kt)
→ [BookingController](../backend/src/main/java/eu/taxido/backend/bookings/api/BookingController.java)
→ [BookingService](../backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java)
→ [BookingRepository](../backend/src/main/java/eu/taxido/backend/bookings/repository/BookingRepository.java), [V10](../backend/src/main/resources/db/migration/V10__create_bookings.sql) a [následné invarianty](../backend/src/main/resources/db/migration)
→ [creation integration](../backend/src/test/java/eu/taxido/backend/BookingCreationIntegrationTest.java), [list integration](../backend/src/test/java/eu/taxido/backend/BookingListIntegrationTest.java), [web create test](../web/tests/booking-create.test.ts), [Customer create test](../mobile/customer-android/app/src/test/java/eu/taxido/customer/BookingCreateTest.kt).
Android durable pending store je [samostatný Keystore adaptér](../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/security/AndroidBookingStore.kt); serverový zoznam nie je jeho kópiou.
Nový CARD Booking vytvára trusted payment worker až po platnom GoPay AUTHORIZED, cez existujúcu
BookingService a nezmenený quote TTL; priame CASH create nie je aktívna schopnosť BOOKING-01.
Historické CASH/DEMO receipts ostávajú read-only. Pre A možno ponechať Driver dispatch/Matrix OFF,
urobiť server quote cez schválené reálne OSRM a nový SEARCHING Booking zrušiť vlastným Customer tokom.

[CLIENT-FIX-02/03 DBR-01](STATUS.md#client-fix-combined-dbr-01) v lokálnom web kandidátovi zachová otvorené potvrdenie
pri nezmenenom SEARCHING a overené priradenie pri rovnakom detaile. Obnova platby plánuje
ohraničené GET s pevným 15-minútovým oknom a serverovým Retry-After uloženým cez reload.
Otvorený marker neuloženej odpovede pozastaví obnovu aj po reloade.
Chyba manuálnej kontroly zachová terminálny výsledok. Nový recovery záznam vzniká po CSRF
a platnosť quote sa znovu skontroluje po zápise. Potenciálne zdieľaný pokus si zachová kľúč.

<a id="t4"></a>
### T4: Automatický dispatch a Driver lifecycle

[Customer booking](#t3) → [Booking discovery/eligibility](../backend/src/main/java/eu/taxido/backend/bookings/repository/BookingRepository.java)
→ [AutomaticDispatchOrchestrator](../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchOrchestrator.java)
→ [AutomaticDispatchRepository](../backend/src/main/java/eu/taxido/backend/dispatch/repository/AutomaticDispatchRepository.java), [V25](../backend/src/main/resources/db/migration/V25__automatic_dispatch_coordination.sql) a [V32](../backend/src/main/resources/db/migration/V32__automatic_offer_response_window.sql).
Ponuku číta [DriverRepository](../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverRepository.kt);
[Driver offer API](../backend/src/main/java/eu/taxido/backend/dispatch/api/DriverOfferController.java) a [Driver booking API](../backend/src/main/java/eu/taxido/backend/dispatch/api/DriverBookingController.java)
→ [DispatchService](../backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java) a [BookingService](../backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java)
→ [DispatchRepository](../backend/src/main/java/eu/taxido/backend/dispatch/repository/DispatchRepository.java), [V13 capacity](../backend/src/main/resources/db/migration/V13__atomic_dispatch_acceptance.sql) a ďalšie lifecycle migrácie
→ [multi-JVM test](../backend/src/test/java/eu/taxido/backend/AutomaticDispatchMultiJvmIntegrationTest.java), [Driver HTTP lifecycle test](../backend/src/test/java/eu/taxido/backend/CustomerDispatchDriverHttpLifecycleIntegrationTest.java), [Driver command test](../mobile/driver-android/app/src/test/java/eu/taxido/mobile/ActiveRideCommandsTest.kt).
Ponuky vznikajú výlučne automaticky. Admin zásahy do dispatchu sú samostatná budúca úloha.

<a id="t5"></a>
### T5: Card-only GoPay v3, aktivácia vypnutá

[Web intent](../web/src/lib/api/payment-intents.ts) / [Customer Android transport](../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/network/PaymentIntentRequest.kt)
→ [PaymentIntentService](../backend/src/main/java/eu/taxido/backend/payments/application/PaymentIntentService.java)
→ [durable lifecycle](../backend/src/main/java/eu/taxido/backend/payments/application/GoPayLifecycle.java)
→ [GoPay v3 gateway](../backend/src/main/java/eu/taxido/backend/payments/infrastructure/GoPayPaymentGateway.java).
V36–V40 rozširujú pôvodný intent o provider identity, operácie/leases/fencing, pozorovania,
audit a notification dedupe; V40 sprísňuje search_path privilegovaného audit triggera. Nový CASH odmieta aplikácia aj DB; staré CASH/DEMO dáta sú read-only.
Worker vytvorí Booking iba po aktuálnom S2S AUTHORIZED a nezmenenom quote TTL. COMPLETED
frontuje capture, CANCELLED/EXPIRED/ABORTED void. Refund je explicitne schválený ADMIN full refund.
PAID/REFUNDED/CANCELED status je autorita; operation reply ani návrat klienta nie sú settlement.

[Lifecyle a API](architecture/web-payment-intent-lifecycle.md), [ADR-004](architecture/adr-004-card-only-gopay.md),
[Sandbox runner/runbook](operations/gopay-sandbox.md), [aktuálne overenia](STATUS.md#gopay-03-verify-final).
Schválený dočasný Cloudflare callback-only tunel má historický
[ingress PASS](STATUS.md#gopay-tunnel); expiroval a VERIFY-FINAL overil jeho zastavenie a zachovanie DB.
Checkout, worker a routing sú v tejto fáze OFF podľa
výslovného rozhodnutia vlastníka; GoPay notification delivery ani platby A–E tým nie sú overené.
Transport, worker aj checkout majú default false, CASH capability false. Sandbox merchant v3/preauthorization/capture/void
potvrdil vlastník 14. 11.; historický TLS/OAuth/GoID preflight a schválený Sandbox A AUTH_CANCEL_VOID majú vlastný scope v STATUS; nový B/capture a nezávislá sender provenance callbacku zostávajú NOT_VERIFIED; produkčný checkout sa v tejto úlohe nedá zapnúť. Nové syntetické earnings/payouts
sú vypnuté. Fyzické zariadenie, reálny Sandbox, produkcia a vizuálny súhlas majú samostatné gates.

<a id="t6"></a>
### T6: Poloha aktívnej jazdy

[Driver RideTracking](../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/RideTracking.kt)
→ [RideLocationController](../backend/src/main/java/eu/taxido/backend/dispatch/api/RideLocationController.java)
→ [RideLocationService](../backend/src/main/java/eu/taxido/backend/dispatch/application/RideLocationService.java)
→ [RideLocationRepository](../backend/src/main/java/eu/taxido/backend/dispatch/repository/RideLocationRepository.java), [V27](../backend/src/main/resources/db/migration/V27__ride_current_location.sql)
→ [web reader](../web/src/lib/api/driver-location.ts) / neaktivovaný [Customer core](../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/CustomerTracking.kt)
→ [server integration test](../backend/src/test/java/eu/taxido/backend/RideLocationIntegrationTest.java), [web test](../web/tests/driver-location.test.ts), [Customer test](../mobile/customer-android/app/src/test/java/eu/taxido/customer/CustomerTrackingTest.kt), [Driver tracking test](../mobile/driver-android/app/src/test/java/eu/taxido/mobile/RideTrackingTest.kt).
[API/privacy](product/i26-backend-contract.md) určuje význam read/write hraníc; klientsky opt-in nesmie obísť serverovú autorizáciu a expiry.

**RT-02B** pridáva V57–V58, serverový lease a generáciu tracking oprávnenia, spoločnú REST/SSE admission a Driver lifecycle s automatickým booking-specific grantom počas informovane spustenej ONLINE služby. FIX-04 pokrýva `ASSIGNED`, `ARRIVED` a `IN_PROGRESS`, s viditeľnou FGS notifikáciou a systémovým ovládaním polohy. Bežné produktové akcie na zastavenie zákazníckeho trackingu a Stop GPS počas jazdy sú v automatickom režime odstránené. FIX-03 povoľuje zmenu dostupnosti až bez aktívnej rezervácie. Obsadený vodič nedostáva nové ponuky. Prijatie ponuky v automatickom režime vyžaduje čerstvú potvrdenú polohu.
Tracking grant, SSE a zber sú predvolene OFF. Customer Android a Web integráciu vlastní #109. Schválený právny základ spracovania GPS pre dispatch a zákaznícke zdieľanie je otvorený produkčný aktivačný blokér.
FIX-06 zachová existujúcu oprávnenú FGS pri expirácii grantu. Pred náhradným grantom znovu overí readiness a odvolá známy ticket. Po najviac jednom náhradnom grante bez použiteľnej vzorky čaká na GPS bez grantu. Backend typizuje preukázanú expiráciu v existujúcej HTTP 409 odpovedi. [Kontrakt a prechody](architecture/adr-005-transactional-realtime.md#obnova-grantu-rt-02b-fix-06) · [Overenie](STATUS.md#rt-02b-fix-06).

FIX-07 vráti späť chránený GPS INSERT alebo UPDATE, ak grant vyprší počas zápisu. Driver zachová rozpočet piatich započítateľných zlyhaní PUT a deadline `Retry-After` pri výmene grantu pre tú istú jazdu. [Kontrakt](architecture/adr-005-transactional-realtime.md#konzistencia-gps-put-rt-02b-fix-07) · [Overenie](STATUS.md#rt-02b-fix-07).

## Údržba

Vlastník mení riadok spolu so zmenou schopnosti, kontraktu, aktivačnej hranice alebo relevantného dôkazu.
Nová revízia bez nového behu nezíska automaticky starý PASS. Nový výsledok sa registruje v STATUS
a sem sa pridá odkaz; schémy, výsledkové počty a changelog sa neduplikujú.
Rozšírenie scope potrebuje vlastné dôkazy, nie iba premenovanie PARTIAL na IMPLEMENTED.

<a id="ride-detail-01"></a>
## RIDE-DETAIL-01 — zákaznícke dáta jazdy

| Oblasť | Implementácia | Aktivácia / hranice |
|---|---|---|
| Perzistentné adresné opisy | Pricing labels → Booking stops → history/detail | UNVERIFIED klientsky opis; bez nového serverového reverse provider-a a bez falošného legacy backfillu |
| Vodič/fotografia/farba vozidla | Admin zdroj, bezpečné DB PNG, booking-scoped read | Fotografia voliteľná; owner-only; privacy retenčná lehota NEEDS_REVIEW |
| Historický snapshot | Automaticky pri existujúcej rezervácii konkrétneho auta | Nové rezervácie po V41; žiadny nový dispatch/lifecycle/reassignment |
| Hodnotenie | Jedna hodnota 1–5 vlastnej COMPLETED jazdy, DB ochrany a agregát | Bez textových recenzií; historická jazda bez snapshotu sa nehodnotí |
| Web história/detail | Perzistentná trasa, reálny profil/auto/platba a rating CTA | Existujúca identita/session/tracking; vizuál APPROVED pre aktuálny dev (FINALIZATION) |
| Customer Android | Aditívny backend kontrakt zachováva pôvodné polia | UI nezmenené, nové polia zatiaľ nemapuje; fyzický device gate NOT_RUN |

Kontrakt vlastní [backend](architecture/backend.md#ride-detail-01), schému V41;
overenia a samostatné live/device/visual gates vlastní [STATUS](STATUS.md#ride-detail-01).


<a id="ride-detail-02"></a>
## RIDE-DETAIL-02 — verification a hardening

Implementácia RIDE-DETAIL-01 a jej architektonickí owners zostávajú zachovaní. Opravené driver-profile
error mapping, cold-font mobilné zalamovanie kroku a 44 px odkazy detailu. Nové regresie pokrývajú
súbežné ratingy/acceptance, runtime immutable ACL a cudzie photo/rating prístupy.
Úplný backend verify 2000/0/0/1 a browser kontrakty 175/175 majú finálne source identity v
[STATUS](STATUS.md#ride-detail-02); nie sú globálnym release alebo vizuálnym schválením.

Address completeness: Places opis sa perzistuje ako UNVERIFIED; map/GPS/manual/legacy/mobile bez
labels ostávajú nullable. Serverový reverse provider je iba [návrh](architecture/backend.md#ride-detail-02),
OFF/NOT_IMPLEMENTED. [Retenčný návrh](architecture/data-model.md#ride-detail-02-retention) je
DRAFT/NEEDS_REVIEW a nič nemaže. Incident 394/390 ostáva NOT_REPRODUCED / príčina UNKNOWN;
preukázaný 322/320 cold-font problém je opravený. Vizuálny súhlas pre aktuálny zákaznícky web uzatvára FINALIZATION; Customer Android adaptácia
zostáva PENDING. UI ani Keystore/session owners Androidu sa nemenili.


<a id="ride-detail-03"></a>
## RIDE-DETAIL-03 — Customer MagicPath parita výhradne na webe

| Oblasť | Implementované | Hranica |
|---|---|---|
| Vodič + vozidlo | Jeden kompaktný snapshot blok, autorizovaná fotografia/fallback, EČV a skutočné brand/model/color | Kategória sa nezamieňa so značkou; bez demo hodnôt prototypu |
| Web rating | Päť nezalamovaných hviezdičiek, klávesnica/44 px ciele, výber + potvrdenie, serverová reconciliácia, explicitný retry a uložený read-only stav | Existujúce API a serverový agregát; completed/owner/duplicate pravidlá bez zmeny |
| Moje jazdy / detail | Kompaktné karty/taby, price/route hierarchia, desktop grid a sekundárne údaje v disclosure | Šesť overovaných šírok; vizuál APPROVED pre aktuálny dev (FINALIZATION) |
| Customer Android MagicPath | Použitý iba ako dodaná UI/UX referencia | Android UI ani backend prepojenie touto úlohou neimplementované; Android zdroje nezmenené |

Presné zdroje dát a zachované owners: [web architektúra](architecture/web.md#ride-detail-03).
Konkrétne testy/revízie: [STATUS](STATUS.md#ride-detail-03). Schéma, booking lifecycle, pricing,
retencia a aktivácia live providerov zostávajú bez zmien.

## RIDE-DETAIL FINALIZATION — vývojové vizuálne schválenie

Moje jazdy a Detail jazdy sú **APPROVED pre aktuálnu vývojovú verziu** výslovným súhlasom
používateľa 2026-11-19. Toto uzatvára ich predchádzajúci vizuálny PENDING, nie release celého produktu.
Ďalší redizajn ani drobné UX úpravy sa nerobili. Žltý fixture pás odstránený zo screenshotových
harnessov; syntetický pôvod zostáva v test metadata/reporte. Demo platobné upozornenie zachované.
Kompletná implementácia zostáva v dirty `dev`; commit BLOCKED pre staršie zmiešané dispatch/GoPay
závislosti. Presné finálne testy, source identity, inventár a otvorené gates vlastní
[STATUS](STATUS.md#ride-detail-finalization).
