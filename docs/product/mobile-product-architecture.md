> **Aktuálny interný Android demo baseline (DEMO-01, 2026-11-26):** [schválené rozhodnutia a otvorené gates](#demo-01). CARD-only/GoPay Sandbox; realizácia podľa [DEMO-PLAN-01](DEMO-PLAN-01.md). Schválenie produktu nie je implementácia, provider aktivácia alebo GO. Nižšie pôvodné D1/I25 CASH checkpointy zostávajú historickým kontextom a neurčujú nový demo rozsah.

> **CUST-03 / I25:** CASH create a šifrované durable recovery, ACTIVE/detail/assignment/cancel/HISTORY a skutočný Android↔Android AD03 lifecycle.
> Samostatné [A/B/C gates a aktuálne výsledky](../design/cust03-evidence/README.md). **VISUAL_APPROVAL_PENDING**, fyzický TalkBack/OEM OPEN, D2B/D2-LIVE BLOCKED; KMP/iOS ON HOLD.

# TAXIDO — Android-first produktová architektúra a produktový plán

**CUST-AP01:** Customer Android má nové Login/Register/Verify/Password Reset a Profile Onboarding/Detail/Edit nad CUST-01/CUST-02/DS-01. Account/Profile už nepoužívajú LegacyPresentation; celé aktuálne Customer UI používa C2/Lato. [Account](../design/cust-ap01-account-experience.md), [Profile](../design/cust-ap01-profile-experience.md), [security/navigácia](../design/cust-ap01-security-navigation.md), [referencie](../design/cust-ap01-reference-comparison.md), [aktuálne gates](../design/cust-ap01-evidence/README.md). **VISUAL_APPROVAL_PENDING**, fyzická accessibility otvorená, CUST-03/I25 implementované v samostatných A/B/C gates, D2B/D2-LIVE BLOCKED, KMP/iOS ON HOLD.

**Rozhodnutie:** 27. 10. 2026, **zmena priority 28. 10. 2026:** dokončiť obe Android aplikácie a ich produkčne relevantné gates **pred** začatím KMP/iOS. Tento dokument rozlišuje implementované Android moduly vrátane I23 Customer foundation a I24 route/quote a zatiaľ plánované KMP a iOS. Implementácia I22 na `dev`: `8bbe6884db9aa189c5b269f1c0a80444be11d2d8`.

## Aktualizácia 29. 10. 2026 — UI/UX pred ďalšou funkciou

**DS-01-A:** obe APK majú samostatný opt-in `core/ui/design` kontrakt, Lato resources,
C2 light/dark a nové Button/Surface primitives. Existujúce CustomerTheme/TaxidoTheme,
MainActivity, ViewModel/repository a platformoví owners ostali nezmenení.
[Kontrakty](../design/ds01-component-contracts.md) a [evidencia](../design/ds01-evidence/README.md).
CUST-01 teraz nahrádza Customer MainActivity prezentáciu a Home; I25, KMP/iOS ani live gates sa tým nepovažujú za hotové.

CUST-03/I25 nadviazalo na schválený C2/Lato Customer základ: typed BookingRequest v jedinom HTTP transporte, process-wide BookingCommands, samostatný AES-GCM/Keystore pending intent a Activity-owned BookingViewModel/RideViewModel. Jediný shell vlastní bookingId/scope; serverové jazdy sú memory-only, foreground GET polling končí pri odchode, session boundary a terminálnom stave. Customer a Driver APK zostávajú nezávislé. [API/recovery](android-customer-booking.md), [stav a história](android-customer-ride-status.md), [reálny cross-app test](android-cross-app-e2e.md). Vizuálny sign-off a produkčné live/provider/release gates zostávajú oddelené.

## Aktuálna záväzná priorita — najprv kompletný Android produkt

1. **Driver Android**: stabilizovať existujúce I20–I22/MD01/MD02/MN01; live Google Routes/Matrix/Navigation, FCM, fyzické GPS/OEM, UX, bezpečnosť a release pripravenosť sú samostatné neoverené gates.
2. **Customer Android**: vytvoriť **druhú samostatnú Android APK** bez KMP predpokladu: I23 auth/profil → I24 mapa/adresy/trasa/quote → I25 booking/status/cancel/história/recovery → I26 tracking/notification kontrakt iba v schválenom privacy scope; podľa výsledku doplniť customer push a end-to-end UI.
3. **Android cross-app gate**: CUSTOMER Android → automatický AD03 dispatch → DRIVER Android → ARRIVE/START/COMPLETE → CUSTOMER Android história, s fyzickými zariadeniami a živými providermi na schválenom stagingu. Označiť osobitne technický PASS, live PASS a komerčný pilot GO.
4. **Až potom KMP/iOS**: KMP01/IOS01/IOS02 sú **ON HOLD, bez termínu a nie sú závislosťou Androidu**. Neskoršie extrakcie do commonMain musia zachovať hotové Android API, UX a testy. Žiadna teraz plánovaná Android etapa nesmie meniť iOS toolchain.

**Poznámka k „100 %“:** znamená hotové, overené a používateľsky použiteľné dohodnuté funkcie dvoch Android aplikácií, nie automaticky každú funkciu konkurencie. Produkčná pripravenosť vyžaduje živé provider/test/release/compliance dôkazy, ktoré zatiaľ chýbajú. D2B ostáva BLOCKED a beží ako samostatná prevádzková línia.


## 1. Produktové hranice (záväzné)

**Aktuálny cieľ sú dve samostatné Android aplikácie:**
- **Driver Android** pre vodiča (existujúca Kotlin/Compose APK).
- **Customer Android** pre cestujúceho (nová samostatná Kotlin/Compose APK).

**Neskorší, teraz odložený cieľ:** iOS pre oba produkty, teda potenciálne štyri samostatné distribuované aplikácie. Nejde o štyri backendy ani o požiadavku na KMP počas Android vývoja. Samostatné Android application ID/iOS bundle ID, store listing, permission deklarácie, release proces, push device identity a role-focused navigácia sú produktové hranice. Finálne názvy/package ID rozhodnúť pred verejným vydaním.

**Jeden existujúci Spring Boot modulárny monolit /api/v1** vlastní Identity, Customers, Drivers, Vehicles, Fleet, Pricing, Bookings, Dispatch, GPS eligibility, kapacitné rezervácie, stavový automat a audity. React customer web zostáva plnohodnotným webovým klientom a demo kanálom. Interný I16 ADMIN dispečing je diagnostika/fallback; AD03 automatický scheduler je cesta bežnej jazdy.

**Nepridávať CUSTOMER funkcie do existujúcej Driver APK ako budúci spôsob rozdelenia.** DRIVER-only použitie existujúceho `mobile/driver-android` je vedomý migračný stav; jeho generické `eu.taxido.mobile` application ID sa nesmie bez samostatného rozhodnutia a migračného testu potichu premenovať.

## 2. Demo D1 vs produkt a produkčný pilot

Aktualizácia D1 28. 10. 2026: [spoločný runbook a konfiguračná matica](d1-integrated-demo.md),
[aktuálne výsledky](d1-readiness-assessment.md), [live/OEM/pilot checklist](d1-pilot-gates.md).
D1-TECH znamená dve skutočné UI nad Spring/PostgreSQL s priznanými lokálnymi providermi.
D1-LIVE vyžaduje samostatný opt-in, Google/Firebase a fyzické zariadenie; COMMERCIAL PILOT má ďalšie
bezpečnostné, distribučné, právne a prevádzkové schválenia. Historický I22/MN01 technický gate nebol
dôkazom customer browsera v tom istom toku; túto medzeru pokrýva nový D1 cross-client test.

**Demo D1 — prvý ukážkový end-to-end produkt:**
- CUSTOMER **React web**, DRIVER **existujúca Android aplikácia**.
- Register/verify, profil, pickup/stops/dropoff, server quote, CASH booking a história.
- AD01–AD03: autorizovaná čerstvá GPS, cestný ETA, **automatická sekvenčná SYSTEM ponuka**, explicitný DRIVER accept/decline; ARRIVE → START → COMPLETE.
- Jedna kontrolovaná lokalita, primerane obmedzené kategórie/coverage/tarify, syntetické alebo schválené prevádzkové vstupy.
- Bez manuálneho ADMIN offer v hlavnej demonštrácii; I16 iba fallback.
- Reálny Spring/PostgreSQL/Android/Web integračný dôkaz, nie simulovaný stav.

**Cieľová Driver MVP kvalita:** spoľahlivé doručovanie ponúk, bezpečný location lifecycle, **integrovaná navigácia k pickup aj dropoff**, recovery po výpadkoch a prístupnosť. Navigácia nie je odložená ako nepovinný doplnok MVP. Základný technický D1 gate z I22 už funguje na emulátore s izolovanými providermi; fyzický a provider pilot ešte neprešiel.

**Mimo prvého D1 scope:** Customer Android/iOS, Driver iOS, kartové platby, promo, ratings, chat, komplexné fleet UI a vlastný navigačný engine. CASH nie je dôkaz PAID, vystavenia dokladu ani účtovného uzavretia. Komerčný pilot vyžaduje samostatné prevádzkové, právne, tarifné, payment/cash dokumentačné a distribučné rozhodnutia.

Aktualizácia D2 28. 10. 2026: [staging architektúra a deployment](d2-staging-architecture.md),
[konfiguračný/IAM kontrakt](d2-provider-configuration.md), [live brány](d2-live-validation.md)
a [nové lokálne dôkazy](d2-evidence/README.md). D2A pripravuje izolovaný default-off staging;
D2B vyžaduje skutočný Google/Firebase, HTTPS/SMTP a fyzický/OEM dôkaz s explicitným opt-in.
Debug staging používa existujúce `eu.taxido.mobile.debug`; produkčný release input zostáva oddelený.
Nepridáva sa nová mobilná funkcia, KMP modul, provider adaptér ani migration. D1-LIVE a COMMERCIAL PILOT
zostávajú blokované; lokálne buildy ani fake guidance nie sú live provider PASS.

## 3. Technologický smer: Kotlin / Jetpack Compose — Android-first

- **Driver Android:** ponechať aktuálny Kotlin/Jetpack Compose, Android Keystore, FCM, MD02 location FGS a Google Navigation SDK; žiadny plošný refactoring.
- **Customer Android:** vytvoriť nezávislú Kotlin/Jetpack Compose aplikáciu s vlastným package/application ID, release a notification identitou. Zdieľa **serverové REST kontrakty a zdokumentované bezpečnostné pravidlá**, nie povinne build modul s Driver app.
- **Bez KMP v aktuálnom scope:** nepoužívať Kotlin Multiplatform, Compose Multiplatform, iOS targets, Mac/Xcode ani AGP downgrade iba pre KMP. Prípadná duplicita malých DTO medzi dvoma APK je teraz prijateľná, ak sú oba kontrakty testované voči jednému backendu.
- **Budúci KMP/iOS:** samostatné rozhodnutie po dokončení Android aplikácií a live readiness. Ak sa zdieľanie neskôr oplatí, extrahovať čisté testované DTO/API/recovery inkrementálne; native Keystore/Keychain, FCM/APNs, GPS a Navigation SDK zostanú za platformovými adaptérmi. Zatiaľ to nie je implementačná priorita.
- React/TypeScript web zostáva samostatným klientom spoločného REST API a D1-TECH regresným kanálom.

## 4. Existujúca štruktúra vs cieľová

**Dnes (implementované):**

```text
backend/                 # Java 21 / Spring Boot, PostgreSQL/Flyway V1–V26
web/                     # React CUSTOMER + DRIVER + interný ADMIN
mobile/driver-android/   # Driver Android APK: I20 auth, I21 operations, I22 ride, MD01 push, MD02 shift
mobile/customer-android/ # I23 bearer auth/profil + I24 mapa/Places/trasa/server quote
docs/product/            # ADR, roadmap a immutable historické evidence
```

**I23 fyzické usporiadanie** (Customer implementácia až po Driver migration gate):

```text
mobile/
  driver-android/        # EXISTUJÚCA Driver Android po I23 git mv; nezmenené applicationId
  customer-android/      # I23: samostatná Customer Android APK, eu.taxido.customer[.debug]
  # shared/, ios/ a shared-ui/ sa teraz NEVYTVÁRAJÚ; KMP/iOS odložené
```

I23 schvaľuje fyzický presun Driver projektu do `mobile/driver-android` s vlastným regresným gate; [mapovanie ciest](android-app-directory-migration.md). Nevytváraj prázdne KMP/iOS moduly. Driver a Customer potrebujú izolované procesy/účty, každá APK vlastnú app identitu a notification registration. Android aplikácie môžu zatiaľ mať nezávislé Gradle buildy; nevyžaduje sa BFF ani mikroservisy.

## 5. Nasledujúce kroky v bezpečnom poradí

| ID | Priorita | Deliverable / podmienka hotovo | Závislosti |
|---|---|---|---|
| **MD01** | P0 | Implementácia: proof-bound device registration/revocation, FID/FCM HTTP v1, V26 transactional outbox, default-off bounded worker, permissions a tap → `/me` + owner GET bez autoaccept. [Evidencia a presný stav gates](mobile-push-evidence/README.md); live Firebase zostáva NEOVERENÉ bez schválenej konfigurácie | AD03 + I21 |
| **MD02** | P0 | Implementovaná vedome spustená location FGS, jeden session-bound GPS owner, notification/STOP, bounded read lease, expiry a active-ride privacy. [Aktuálne gates a limity](android-background-location-evidence/README.md); fyzický/OEM a Play release zostávajú samostatné | MD01 + AD01/I21 |
| **MN01** | P0 | Implementovaný **Google Navigation SDK 8.0.0** adaptér a Driver UI (PICKUP → VIA → DROPOFF), serverové I22 potvrdenia, foreground-only cleanup a bezpečný NOT_CONFIGURED. [Implementácia](android-driver-navigation.md), [presné gates](android-navigation-evidence/README.md). Live Google staging/key/billing a physical smoke zostávajú NEOVERENÉ. **Pred škálovaním povinné Google vs Mapbox v3 TCO/quality rozhodnutie**, [otvorené Issue #14](https://github.com/jelgorn/TAXIDO/issues/14) | I22/MD02; live PoC až so schválenou konfiguráciou |
| **D1** | P0 | [D1-TECH](d1-integrated-demo.md): Customer browser + Driver emulator + AD03/outbox/I22/MN01 a DB invarianty. [D1-LIVE a PILOT](d1-pilot-gates.md): samostatné Google/Firebase, physical/OEM, distribučné a prevádzkové schválenia | MD01, MD02, MN01; oddelené tri verdikty |
| **I23** | P0 | Implementovaná samostatná Customer APK, registrácia/verifikácia/bearer session/reset/profil; [foundation](android-customer-foundation.md), [aktuálne gates](android-customer-evidence/README.md). Driver presunutý bez zmeny identity | Stabilné existujúce Identity/Customer API |
| **I24** | P0 | Implementovaný auth-first trojkrokový Customer flow, Google Maps20.1.0/Compose9.0.1/Places(New)6.0.2, 0–8 VIA, presný serverový quote s epoch/revision koreláciou. Bez booking a lokálnej ceny. [Architektúra](android-customer-route-builder.md), [aktuálne gates a limity](android-customer-route-evidence/README.md); live Google ostáva samostatný BLOCKED gate | I23 + existujúce Pricing/Quotes API |
| **I25** | P0 | Customer Android: CASH booking, idempotency/recovery, SEARCHING/ASSIGNED/history/cancel a cross-device stav; bez duplicity booking | I24 + existujúce Bookings API |
| **I26** | P1, rozhodnutie o scope | Customer-visible tracking/notification UX a prípadné customer push; až po autorizovanom privacy/read API rozhodnutí, nie priamy prístup k AD01 lokácii | I25 + privacy/retention ADR |
| **A-READY** | P0 pre hotový Android produkt | **Obe Android APK** na jednom staging API, fyzické zariadenia, živé Routes/Matrix, Navigation, Firebase, stabilita, accessibility, bezpečný release, end-to-end customer→driver→customer | I23–I25 + D2B schválené externé gates |
| **KMP01 / IOS01–IOS02** | ON HOLD | Nezačínať, nevytvárať KMP ani iOS targety; rozhodnúť až po dokončení Android produktov | Android A-READY + nové rozhodnutie |

**Paralelná práca:** D2B externé staging/Google/Firebase/OEM gates môže zabezpečovať vlastník prostredia počas implementácie I23–I25. Customer Android neblokovať na KMP/Mac/iOS; živé testy nikdy neoznačovať PASS bez skutočných providerov a fyzického overenia. Roadmap určuje poradie a závislosti, nie garantované dátumy vydania.

## 6. Dôležité hard boundaries

- **Push je signál na refresh**, nie oprávnenie na accept. TTL notification ≤ platnosť offer; výsledný `actionable` vždy overí backend.
- **FCM ≠ garantované okamžité doručenie.** Pri locked-screen/Doze/OEM sa správanie musí fyzicky overiť; fallback nemôže byť neobmedzený background polling.
- **Foreground service ≠ neobmedzené GPS na pozadí.** Oprávnenia, súhlas, deklarácie a system restrictions overiť v čase implementácie.
- **Driver ONLINE ≠ skutočne dosiahnuteľný.** Bez čerstvej polohy a pripraveného delivery kanála orchestration musí degradovať pravdivo; nesľubovať prijatie ponuky.
- **Dve Android aplikácie nezdieľajú credentials ani lokálnu session.** Každá má vlastný bezpečný credential store, package/app ID a vlastníctvo notifikácií; backendový Identity kontrakt zostáva spoločný.
- **Integrovaná navigácia** zobrazuje trasu/odbočky, ale server zostáva vlastníkom ASSIGNED/ARRIVED/IN_PROGRESS/COMPLETED. Vodič stále potvrdzuje kroky.
- **I16** je interný operátorský fallback; hlavný D1 tok musí prejsť bez ADMIN offer.
- Bez povoleného provider účtu, fyzického zariadenia a produkčných TLS/secrets nemožno označiť infra/pilot gates za PASS.

## 7. Rozhodnutia pred ďalšími implementačnými rezmi

1. **MD01:** zvolená aktuálna Android FID/FCM cesta, proof-bound device väzba na živú identity/driver/family a bounded retencia; bez customer dát v notification. [Implementácia a zostávajúci live gate](mobile-push-evidence/README.md). Budúci APNs zostáva samostatné rozhodnutie.
2. **MD02:** [location FGS](android-driver-shift-service.md) bez ACCESS_BACKGROUND_LOCATION, explicitný životný cyklus ONLINE/služba/receipt; [policy audit](android-background-location.md) a [battery/OEM plán](android-driver-availability-operations.md). Play Console, fyzický pilot a dlhé merania sa neposudzujú podľa samotného buildu.
3. **MN01:** Google Navigation SDK je implementované v Driver Android; pred live použitím zostáva Google setup, atribúcia, reálny routing, bezpečnosť a billing smoke. Mapbox alternatíva pred škálovaním v [Issue #14](https://github.com/jelgorn/TAXIDO/issues/14).
4. **I23–I25:** dve samostatné Android APK, bez KMP; customer bearer auth, mapa/trasa/quote, booking/recovery/história.
5. **A-READY a D2B:** dve fyzické Android app, live provideri, dlhé GPS/battery/Doze testy, bezpečná distribúcia, privacy/Play, monitoring a support. KMP/iOS iba novým rozhodnutím potom.

Pozri [existujúcu frontend roadmapu](frontend-mvp-roadmap.md), [I22 Android](android-driver-active-ride.md), [AD03 prevádzku](automatic-dispatch-operations.md) a [I19 dôkaz](full-ride-integration.md).

<a id="demo-01"></a>
## DEMO-01 — Schválený produktový baseline interného Android dema

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT vo výslovne schválenom produktovom rozsahu |
| decision | PRODUCT_BASELINE_APPROVED; čiastočné a otvorené rozhodnutia podľa registra nižšie |
| owner | Vlastník produktu/rozsahu (používateľ); technickú správu zabezpečujú Technical Lead a príslušní Android/Backend maintainers |
| scope | Interné Customer Android ↔ jeden Spring backend ↔ Driver Android demo; implementácia a prevádzkové povolenia sa evidujú oddelene |
| approval_source | Výslovné zadanie používateľa „DEMO-01 — Schválenie rozsahu a produktových rozhodnutí Android dema“, 2026-11-26; prijatie realizačného smeru DEMO-PLAN-01 a jednotlivých DEC-01 až DEC-09 |
| sources | [Akceptovaný realizačný plán](DEMO-PLAN-01.md), [nezmenený pôvodný audit](../audits/DEMO-GAP-AUDIT-01.md), [ADR-004](../architecture/adr-004-card-only-gopay.md), [governance](../GOVERNANCE.md), [stav/gates](../STATUS.md#demo-01), [implementačná matica](../FEATURE_MATRIX.md#android-demo-baseline) |
| checked_at | 2026-11-26 |
| checked_ref | `dev` / `922305777777205a7f04eee7b667a8019c778ad7` + zachovaný WIP + DEMO-01 dokumentačná zmena; bez nového aplikačného/live testu |
| source_identity | Pred touto zmenou: 3 496 neignorovaných tracked/untracked súborov, SHA-256 manifestu `85d1da6a4b182f032db0ba9cab04034f21f5aeb7cf9b401e694f01d436eeb32c`; neidentifikuje súkromnú konfiguráciu ani nasadenie |

Táto sekcia vlastní **zamýšľaný schválený demo rozsah**, nie implementované API. Kód/migrácie určujú dnešnú implementáciu, FEATURE_MATRIX jej rozsah/aktiváciu a STATUS overenie. Pôvodný audit sa neprepisuje: jeho CASH DEMO_NOT_READY ostáva platným výsledkom pôvodného briefu. Nový baseline nevyžaduje CASH a nemení ADR-004 ani existujúce DB obmedzenia. DEMO-PLAN-01 má schválený realizačný smer; technické návrhy detailov, ktoré používateľ výslovne neuzavrel, nie sú automaticky produktovým rozhodnutím.

### Register rozhodnutí DEC-01 až DEC-09

**DEMO-RC-FINAL · stav k 2026-11-28.** Schválené hodnoty sú produktová policy interného dema.
Autorizácia cieľového hosta, live okna, individuálneho quote alebo finančnej operácie a záverečné
GO sú samostatné úkony. Baseline `6488d1fdd2046097b51141ec60cf0936de0d418c` plus lokálny V46
a DEMO-RC-02 WIP na `chore/ci-staging-readiness`. [Staging checklist](d2-live-validation.md#kontrolný-zoznam-pred-interným-staging-demom) · [Overenie](../STATUS.md#demo-rc-final).

| DEC a vlastník | Schválené | Implementované a overené | Otvorené na rozhodnutie | Odporúčanie | Dopad na staging / produkčný pilot |
| --- | --- | --- | --- | --- | --- |
| **DEC-01 · APPROVED** · produkt | CARD-only GoPay Sandbox. Povinný natívny lifecycle s overeným AUTHORIZED pred Bookingom a oddeleným PAID/CAPTURED. DEMO-13-I a DEMO-13-V sú povinné. Výplaty ostávajú mimo rozsahu. | CARD-only, durable lifecycle a lokálny V46 CONTROLLED PASS. | Konkrétny live merchant a finančná autorizácia patria DEC-02/08. | Pri akceptácii viazať úhradu na GoPay S2S dôkaz a sumu v centoch. | **Demo:** DEMO-13-V ostáva otvorené. **Pilot:** vlastné schválenie checkoutu a platobnej prevádzky. |
| **DEC-02 · PARTIALLY_APPROVED** · produkt, financie, Ops | Dva Customer a dva Driver účty. Na intent najviac **1 500 centov**, najviac **5** intentov na účet, **10** spolu a **10 000 centov** kumulatívne. Minimálne dve dokončené jazdy. Schválenie quote a finančných operácií jednotlivo a manuálne. | V46 atómovo vynucuje GoID, cohort, schválené okno, všetky štyri stropy a auditný budget UUID/reference. Uzavretie a vyčerpanie blokujú nový CREATE. | GoID a credentials, konkrétne identity, nemenné okno od/do, UUID a referencia, operátor a zástup, dobeh holdov, HTTPS return/callback a individuálne autorizácie. | Pripraviť jeden nemenný budget a schválený predcapture VOID. Stropy platia naraz. Pri 1 500 centoch sa dá vykonať najviac šesť takých intentov, pokiaľ už rozpočet nemá iné čerpanie. VOID ani REFUND kumulatívny limit neobnoví. | **Demo:** finančné okno stále uzavreté. **Pilot:** vlastný merchant, rozpočet, finančná policy a prevádzková autorizácia. |
| **DEC-03 · APPROVED pre Sandbox v1** · produkt, financie | Existujúcich **10 %** z `grossTotal` vrátane DPH, EUR, HALF_UP na centy a deň Europe/Bratislava. Snapshot pri bookingu, ledger po COMPLETED, bez výplat. Odhad zárobku pred ACCEPT a čiastočný refund sú odložené. | V43 ledger, vlastná história, súhrny, platobný receipt a existujúca schvaľovaná cesta plného refundu s ledger korekciou. V43 pripúšťa izolovaný `staging` so samostatnou Sandbox autorizáciou. | Účinnosť a referencia aktivácie. Konkrétna staging aktivácia a neskoršie rozhodnutia o odhade/čiastočnom refunde. | Zachovať Sandbox v1 evidenciu po dokončení. Pri komerčnom návrhu riešiť odhad, refund oprávnenia, rounding a účtovnú korekciu spoločne. | **Demo:** V43 akceptácia na `staging` závisí od schválenej účinnosti a live dôkazu. **Pilot:** samostatné daňové, výplatné a finančné pravidlá. |
| **DEC-04 · APPROVED** · produkt, bezpečnosť, Ops | Customer SEARCHING→CANCELLED, Driver ASSIGNED/ARRIVED→ABORTED s dôvodom, bez poplatku, s release a bezpečným VOID. Incident IN_PROGRESS sa eskaluje manuálne operátorovi. | V44 terminálne prechody a owner recovery. Neistý CAPTURE ide do reconciliation. Manuálny protokol je prevádzkový. | Menovaný operátor a zástup, schválené stop podmienky a spôsob záznamu následkov. | Bezpečne zastaviť test, kontaktovať schváleného operátora a odovzdať stav jazdy a hold. Ops zdokumentuje ďalší postup. | **Demo:** operator contact a protokol pred jazdou. **Pilot:** kontrakt predčasného ukončenia, zodpovednosť a finančné následky. |
| **DEC-05 · APPROVED** · produkt, Android, Notifications | Customer aj Driver push ako hint pre autorizované čítanie. Trvalý notifikačný inbox je odložený. | V45 outbox, device registrácie, oba Android adaptéry a controlled recovery. | Konkrétne Firebase projekty a signery, send IAM, povolený čas, zariadenia a operátor vypnutia. | Znovu použiť existujúce oddelené neprodukčné Firebase identity a overiť obidve finálne APK vrátane denial a stale/foreign tap. | **Demo:** DEMO-08-V je povinné. **Pilot:** samostatné release identity, monitoring a prípadné rozhodnutie o inboxe. |
| **DEC-06 · PARTIALLY_APPROVED** · produkt, Pricing, Dispatch, Ops | Bratislava, **Economy**, dva Customer a dva Driver účty. Testovacia cena **5,00 EUR minimum**, **1,00 EUR/km vrátane testovacej DPH**. Kapacita najviac **4 Economy, 4 Business, 3 First Class, 7 XX7**, vždy obmedzená skutočnou kapacitou vozidla. Doplniť pickup ETA a vzdialenosť v Driver ponuke pred komerčným pilotom. | Serverový quote/TTL, verzovaná tarifa a coverage, štyri kategórie a evidovaná skutočná kapacita. Driver pred ACCEPT dostáva kategóriu, odpočet a približný route preview. Matrix ETA má serverové použitie. | Konkrétne účty/vozidlá, coverage a trasa, tarifa a účinnosť, testovacia daňová sadzba, rozpočty providerov. Efektívna kapacita vozidla rešpektuje maximá kategórie. Checkout nemá pole počtu osôb. ETA/vzdialenosť pred ACCEPT je pilotná medzera. | Pre demo potvrdiť Economy vozidlo s kapacitou najviac 4 a úzku trasu. Pred pilotom rozhodnúť o počte osôb na objednávke a dodať čerstvé road ETA/vzdialenosť vodič→pickup so stavom nedostupnosti. | **Demo:** schválené testovacie vstupy a lokálne riadený cohort. **Pilot:** overený cenník, coverage, kapacitné pravidlá a predakceptačné metriky. |
| **DEC-07 · PARTIALLY_APPROVED** · produkt, privacy, bezpečnosť | Existujúce FAQ a schválený kontakt na testovacieho operátora. Nový kontaktný systém je mimo rozsahu. Existujúca **5-minútová** retencia surového ride trackingu a terminal cleanup. | Owner projekcie, FAQ, receipt a rating, približné route preview bez kontaktu pred ACCEPT, stale stav a `PT5M` surového ride trackingu. | Konkrétny kontakt a spôsob jeho privátneho odovzdania. PII scope a lehota pre účty, jazdy, logy, backupy a finančnú evidenciu. | Kontakt odovzdať testerom privátne. Schváliť retenciu ostatných tried a postup čistenia po uzavretí holdov a incidentov. Pôvodný návrh 7 dní ostáva otvorený. | **Demo:** FAQ, prevádzkový kontakt a schválený PII postup. **Pilot:** vlastný support, incidenty a schválené retencie po dátových triedach. |
| **DEC-08 · PARTIALLY_APPROVED** · produkt, Payments, Security, Ops | Existujúci PaymentIntent/GoPay a Custom Tabs, durable idempotencia a GET-first recovery, Booking po overenom AUTHORIZED, CAPTURE vlastní server. Jednotlivé Sandbox quote a finančné operácie sa schvaľujú **manuálne**. | V46 budget a natívny admission vynucujú všeobecné limity, V47 na stagingu vynucuje presný quote UUID, účet, sumu a schválený CAPTURE alebo len bezpečný VOID. Return a callback sú hinty, S2S vlastní potvrdenie. | Menovaný operátor, referencia a kontrolovaný záznam povolení, konkrétne quote/operácie, presné HTTPS a callback provenance. | Operátor pred akciou zapíše owner-scoped quote UUID, EUR/centy a TTL. Po expiry alebo zmene trasy vyžiada nové povolenie. Pred COMPLETE potvrdiť CAPTURE a vopred schváliť prípustný VOID. UNKNOWN odovzdať do reconciliation. | **Demo:** operátorská kontrola jednej jazdy naraz a DEMO-13-V ostávajú podmienkou. **Pilot:** samostatný sign-off a formálny audit finančných oprávnení. |
| **DEC-09 · PARTIALLY_APPROVED** · produkt, QA, Ops | Dve APK a oddelené identity, jeden backend. Minimálne **dve nové úplné dokončené jazdy**, fyzický GPS/navigácia/FCM, storno/recovery, história/earning, malé/veľké displeje, IME, vizuálny sign-off a GO/NO-GO. | Existujú controlled párové toky a V46 dôkaz. DEMO-RC-02 necháva AC-11 PARTIAL. | Modely/OS, signery, bezpečný protokol a termín, osoby, P2 výnimky, vizuálne schválenie a finálny GO. | Dva Android telefóny s Google Play službami a rôznym OEM/formátom, jeden API 33+ pre permission test. Pri súbežnom dvojkandidátovom teste potvrdiť ďalšie vhodné zariadenie. | **Demo:** povinné fyzické dôkazy, AC-11 a explicitné schválenie oboch APK pred GO. **Pilot:** širšia device matica, release signing a prevádzková akceptácia. |

#### Uplatnenie rozhodnutí DEC-02, DEC-06 a DEC-09

- **Tarifa a coverage.** Platí schválená hrubá testovacia cena. Existujúci Economy draft pracuje s netto hodnotami a obsahuje návrhovú daňovú sadzbu. Pricing pripraví zodpovedajúcu verziu až po schválení sadzby, režimu mimo coverage a účinnosti. Pri 5 km je schválené očakávanie 5,00 EUR, pri 15 km 15,00 EUR bez ďalších testovacích položiek. Overiť skutočný quote a jeho TTL. Kandidát na potvrdenie je úzka trasa Bratislava hlavná stanica → Nivy, voliteľne cez Hodžovo námestie. Pri nepokrytí alebo prekročení stropu checkout zavrieť. [Tarifný draft](../../backend/config/pilot-tariffs.json) · [Coverage šablóna](../../backend/config/pilot-coverage.template.json).
- **Fyzický protokol.** Najprv TLS, role, permission denial a obnova. Na schválenej trase zariadenia obsluhuje spolujazdec alebo sa testujú počas bezpečného státia. Dve samostatné dokončenia overia GPS/FGS, navigation, push, históriu a earning. Oddelene overiť schválený predcapture VOID, výpadok siete, logout a obnovu procesu. Pri bezpečnostnej, cenovej alebo stavovej nezhode zastaviť nové pokusy a odovzdať operátorovi.
- **Vizuálna akceptácia.** Vlastník schváli obe APK s hashmi a rozsahom obrazoviek. Overiť malé a veľké zobrazenie, 100/200 % písmo, IME Back, landscape, TalkBack a aktívnu jazdu vrátane mapy, CTA, fallbackov a platieb. Zapísať model/OS a konkrétne výnimky. Screenshoty iba na výslovnú žiadosť.

### Produktová policy DEMO-04-E

Vlastník projektu v samostatnom zadaní DEMO-04-E schválil Sandbox policy v1 s 10 % z
`grossTotal` vrátane DPH. Booking vytvorený od schváleného okamihu izolovanej aktivácie uloží
sumu, menu, verziu, sadzbu, základ a zaokrúhľovanie. Jazda po COMPLETED vytvorí jeden
nevyplatiteľný záznam. AUTHORIZED je čakajúci stav, CAPTURED je potvrdený po overenom receipte
a UNKNOWN/REVIEW čakajú na reconciliáciu. CANCELLED, EXPIRED a ABORTED completed earning
nevytvoria. Overená plná refundácia korekciou nuluje evidovanú sumu pri zachovaní pôvodného
záznamu. Čiastočná refundácia zostáva na manuálne posúdenie, kým má Payments iba schválený
plný refund kontrakt. Schválenie policy pokrýva internú evidenciu. Nasadenie, výplaty,
produkčné finančné pravidlá a účinnosť majú samostatné brány.
[Kontrakt](../architecture/backend.md#sandbox-driver-earnings).

### Historické preverenie pred schválením DEMO-04-E

V preverenej verzionovanej autorite **nebol nájdený dôkaz schválenia konkrétnej sadzby/verzie/účinnosti pre nové CARD-only Sandbox demo**. Rozsah kontroly: [EARN-01 referencia](../architecture/backend.md#17-taxido-earn-01-interný-demo-ledger-vodiča), [FEATURE_MATRIX](../FEATURE_MATRIX.md), [EARN-01 evidencia](../STATUS.md#earn01), [historický demo runbook](../demo/README.md), [platobný lifecycle](../architecture/web-payment-intent-lifecycle.md), [ADR-004](../architecture/adr-004-card-only-gopay.md), [DemoCommissionPolicy](../../backend/src/main/java/eu/taxido/backend/earnings/application/DemoCommissionPolicy.java) a [V31](../../backend/src/main/resources/db/migration/V31__driver_demo_earnings_ledger.sql).

- Runbook sadzbu aj policy identitu označuje výslovne syntetickou; historický PASS/uložený ledger nie sú schválenie novej produktovej sadzby.
- `DemoCommissionPolicy` číta verziu/sadzbu z konfigurácie a má výpočet HALF_UP, ale `enabled()` vracia false. Implementovaný algoritmus a V31 invariant nie sú produktové schválenie zaokrúhľovania novej Sandbox evidencie.
- Historické `PAYMENT_CONFIRMED_DEMO` nad `DEMO_SUCCEEDED` sa nesmie vydávať za nový GoPay CAPTURED. Earning nie je autorita platby a nemožno ho znovuzapnúť iba konfiguračným flagom.
- **PENDING zostávajú:** číselná sadzba, verzia, účinnosť, zaokrúhľovanie (vrátane centových hraníc), presný okamih evidencie/definícia oprávnenej dokončenej jazdy a ďalšie nepotvrdené pravidlá opráv/retencie. Časové pásmo Europe/Bratislava je už APPROVED. Koncept rozkladu gross/provízia/earning je APPROVED; finálny číselný kontrakt nie.

Nečítali sa privátne config hodnoty ani nasadená DB. Ak vlastník doloží existujúce schválenie s príslušným scope, referencia sa posúdi a otvorené polia sa uzavrú na jej základe; dovtedy sa nevymýšľajú hodnoty, nulová provízia ani dátum účinnosti.

### Povinný rozsah a odložené schopnosti

Schválený je Customer a Driver Screen Inventory v [DEMO-PLAN-01 §4/5](DEMO-PLAN-01.md#4-chýbajúce-customer-obrazovky-a-funkčné-stavy) s týmito záväznými spresneniami:

1. Customer auth/profile, Home/GPS/recenter, adresy/VIA/road route, kategórie/kapacity/pravdivá dostupnosť a server quote/TTL/vedomé prijatie ceny; CARD hosted checkout a durable recovery, stav/identita/vozidlo/live tracking, safety pomoc, completion/payment/rating a vlastná história.
2. Driver auth/approval/vozidlo, serverová ONLINE presence a jeden GPS/FGS owner, ponuka/accept/decline/expiry, reálna navigácia pickup/VIA/dropoff, ARRIVE/START/COMPLETE, schválený ABORTED/reason, recovery, vlastná história/detail a oddelená nevyplatiteľná earning evidencia.
3. Customer push ASSIGNED/ARRIVED/IN_PROGRESS/COMPLETED/zrušenie a ďalšie kritické existujúce doménové stavy; Driver push novej ponuky/zrušenia/relevantného stavu. Doménové udalosti/kontrakty sa nemajú domýšľať z názvu push správy. Foreground/background/tap sú povinné; vždy fresh owner read.
4. Celý nový natívny GoPay Sandbox lifecycle: quote→durable intent→hosted→overené AUTHORIZED→jeden autoritatívny Booking→Driver COMPLETED→durable CAPTURE→overené provider PAID a lokálne CAPTURED. Booking/intent/receipt nie sú zameniteľné stavy. Minimálne dve nové kompletné jazdy; druhý capture nie je povolený prvým súhlasom.
5. Zrušenie Customer len SEARCHING; Driver ASSIGNED/ARRIVED s dôvodom na ABORTED, bez poplatku a s release/bezpečnou kompenzáciou. IN_PROGRESS bežné jednostranné storno vylúčené. Pri neistom capture zachovať bezpečný status recovery bez konkurenčnej finančnej mutácie.
6. Dve samostatné APK/identity, spoločný backend, izolovaná DB/HTTPS, Bratislava/Economy prvý hlavný scenár, skutočné fyzické GPS/navigácia/FCM a predpísané recovery/UX/E2E. Presný deployment/test protokol zostáva otvorený.

**Odložené:** peňaženka, automatické/reálne výplaty a payout API, pokročilý onboarding/dokumenty, promo/bonusy/heatmapy/loyalty, rezervácie neskôr, rozšírený chat, perzistentný notification inbox, rodinné/firemné účty, prepitné, zmena cieľa počas jazdy a produkčné platby. Existujúce nepodporované UI ostáva pravdivé; odloženie inboxu neznamená implementovaný inbox. KMP/iOS ani nový paralelný map/payment/FGS owner nevznikajú.

### DEMO-01 a pôvodné AC-01

**Verdikt balíka: PARTIAL — PRODUCT_BASELINE_APPROVED / AC-01_OPEN.** Táto dokumentačná úloha zaznamenala skutočne schválené časti. DEMO-01 sa neoznačuje COMPLETE a implementácia ani interná demo prevádzka sa nevyhlasujú za pripravené.

| Pôvodné AC-01 kritérium | Stav | Dôkaz / otvorená podmienka |
|---|---|---|
| (1) Konkrétny schválený baseline a rozsah E2E | SATISFIED pre produktový scope | Výslovné DEC-01/04/05 a základné DEC-03/06/07/08/09; E2E-01 až E2E-14 a PAY scenáre v pláne s ohraničením inboxu/IN_PROGRESS storna. Konkrétny harmonogram a finančné povolenia sa nezamieňajú za scope |
| (2) CASH zakázaný, production checkout/payout OFF | SATISFIED v rozhodnutí a nezmenenom baseline | DEC-01, ADR-004 a zachované zdroje/obmedzenia; touto úlohou sa nič neaktivovalo. Nejde o novú kontrolu neznámeho nasadenia |
| (3) Rate/version/timezone/účtovný okamih a void/abort pravidlá jednoznačné | PARTIAL / NOT_SATISFIED as a whole | Timezone a uvedené cancel/void pravidlá schválené; rate/version/účinnosť/rounding/oprávnenosť a ďalšie účtovné detaily otvorené. Bez nich nemožno celé kritérium označiť splnené |
| (4) Finančný opt-in má ownera, limity a cleanup | PARTIAL / NOT_SATISFIED as a whole | Roly a bezpečnostný rámec sú určené, predcapture oprávnený VOID a zákaz konkurenčných operácií pri neistom capture schválené. Merchant/okno/počty/suma/quote a konkrétny operator/cleanup handover ostávajú DEC-02 PENDING |
| (5) Podpis plánu nevytvorí COMPLETE/GO | SATISFIED | DEMO-01 PARTIAL, implementácia bez nového PASS, externá aktivácia nepovolená, finálny GO/NO-GO otvorený |

Tri kritériá sú splnené vo výslovne uvedenom rozsahu, dve čiastočné. Kritériá sa neuvoľnili a čiastočný DEC sa nepreznačil na uzavretý.

### Závislosti a pripravenosť balíkov na samostatné zadanie

Nasledujúca mapa zachováva pôvodné poradie a stav pri schválení DEMO-01. Aktuálny stav jednotlivých brán vlastní STATUS. [V46 evidencia](../STATUS.md#demo-pay-guard-01).

Schválený produktový smer nie je dnešné zadanie na aplikačné zmeny. „Pripravené“ nižšie znamená možnosť vydať ďalšiu ohraničenú úlohu; nejde o začatie práce, hotový balík alebo odstránenie jeho technických predpokladov.

| Balík | Odblokovaný izolovaný rozsah po samostatnom zadaní | Čo zostáva blokované / závislosť |
|---|---|---|
| DEMO-10 | **READY_FOR_SEPARATE_ISOLATED_TASK:** diagnostika pôvodného hard-crash/restart FAIL na izolovaných fixtures, bez externých providerov | Príčina UNKNOWN, oprava/test PASS sa ešte nevykonali; samostatné zadanie povinné |
| DEMO-11 | Izolovaná reprodukcia/opravný rez Next/Done/focus s existujúcimi assertions | Žiadna dnešná implementácia; výsledky na malom/veľkom displeji sa musia vykonať |
| DEMO-13-I | Native admission/journal/ingress/provenance návrh a controlled implementačný scope nad existujúcim ownerom | Konkrétny admission kontrakt sa musí uzavrieť v tomto balíku; A/B guards sa neobchádzajú. Živé provider/config/financial kroky nie sú odblokované |
| DEMO-02 | Návrh spoločnej izolovanej topológie, offline/static príprava a inventár požadovaných vstupov | Prístupy/účty/DB/tarify/trasy/vozidlá/kvóty a aktivácia DEC-06/02; akýkoľvek stateful či live krok len podľa explicitného následného scope |
| DEMO-03 | Controlled zapojenie existujúcich reader/GPS owners v schválených ownership/consent hraniciach | Reálna integrácia/akceptácia závisí od DEMO-02 a detailného privacy/device protokolu; bez druhého FGS |
| DEMO-04 | Owner-scoped Driver history/detail a nevyplatiteľný Sandbox earning v1. | Aktivácia a live verifikácia závisia od schváleného runtime a provider brány. Stav [DEMO-04-E](../STATUS.md#demo-04-e). |
| DEMO-05 | Existujúce povolené driver/vehicle/payment/rating mappings a návrh dostupnej pomoci | Presný kontakt/PII/help obsah DEC-07 a payment kontrakt DEMO-13-I; žiadny vymyslený support alebo osobné údaje |
| DEMO-06 | Návrh/controlled draft-recenter-geometry opráv podľa existujúcich kontraktov | Živé geography údaje/kapacity/offer metriky/profil vyžadujú doložený zdroj, DEMO-02 a otvorené DEC-06/07 |
| DEMO-07 | Schválený pre-start cancel/ABORTED-with-reason kontrakt a controlled testy | Technická realizácia Booking/Dispatch/payment release a DEMO-13 safety kontrakt; IN_PROGRESS jednostranné storno ostáva mimo rozsahu |
| DEMO-08 | Customer recipient/event kontrakt a Driver integrácia s povinnými schválenými udalosťami, controlled testy | DEMO-02 konfigurácia/aktivácia Firebase, DEMO-07 terminálne udalosti; živé fyzické FCM overenie samostatne. Inbox nie je balík dema |
| DEMO-09 | Controlled zlepšenie transient outage/revalidation bez oslabenia epoch/revocation | Privacy/durable PII detaily DEC-07 a záverečné overenie s DEMO-13/03; neznámy refresh sa slepo neopakuje |
| DEMO-13-V | **BLOCKED** | DEC-02, konkrétne DEC-06, uzavreté DEMO-13-I/DEC-08, aktuálny runtime/preflight/quote a samostatné finančné/prevádzkové schválenie |
| DEMO-12 | Finálny testovací návrh možno pripraviť v samostatnom scope | **Finálne vykonanie/GO BLOCKED:** všetky povinné implementácie a testy, ≥2 nové Sandbox jazdy, fyzické GPS/navigation/FCM, protokol/okno/zariadenia, finančné povolenia a vizuálne schválenie |

Akceptované poradie ostáva A: DEMO-01/10/11 a DEMO-13-I; B: DEMO-02/03/04 s DEMO-13-V podľa gates; C: DEMO-05/06/07/08/09; D: DEMO-12. Otvorené AC-01(3)/(4) neblokujú nezávislú izolovanú diagnostiku DEMO-10 ani focus DEMO-11. Neoprávňujú však na spustenie žiadneho balíka v tejto úlohe.

### Presné hranice externých aktivácií

1. **Dnes nie je povolená žiadna aktivácia:** Google, Firebase/FCM ani GoPay; žiadne finančné operácie, nový tunel, deployment, DB/schema/config zmeny alebo provider preflight. Ani nefinančný externý OAuth/status request sa v tejto dokumentačnej úlohe nevykonáva.
2. **DEMO-02:** pred provider/stateful aktivitou samostatné zadanie s explicitným prostredím, prístupmi/identitami, runtime a DB scope, tarifou/coverage/trasou/vozidlami, billing/kvótami a povolenými operáciami. Schválená koncepcia izolácie nie je súhlas vytvoriť či migrovať konkrétnu DB alebo aktivovať tarifu.
3. **DEMO-13-I:** uzavrieť presnú native admission/ingress/provenance hranicu, zachovať durable identity/journal validácie/GET-first recovery a autoritatívne overenie. Výstupom nie je automatické `card=true` alebo live oprávnenie.
4. **DEMO-13-V:** až po konkrétnom DEC-02 súhlase (merchant, čas, počty/suma, operátor a pôvodné quote/centy), schválených credentials/callback/return TLS a aktuálnom nefinančnom preflighte, ktorý nevytvára nový quote mimo povoleného poradia. Každá finančná operácia a druhá nová jazda musia byť v limite súhlasu. Staré A/B okná/journals/súhlasy sa nerecyklujú.
5. **Kompenzácia/shutdown:** oprávnené predcapture storno používa bezpečný VOID; pri neistom capture žiadny automatický konkurenčný VOID/REFUND/nový CAPTURE. Nový ingress možno uzavrieť len so zachovaním bezpečného recovery existujúcich consentov; konkrétny stop/hold/UNKNOWN/operator handover musí byť schválený pred živým testom. Samostatné refund povolenie sa nepredpokladá.
6. **Fyzické/visual gates:** konkrétne zariadenia, bezpečný protokol a harmonogram DEC-09, relevantné provider a finančné povolenia. Screenshot capture ostáva OFF, vizuálne schválenie oboch APK PENDING až po explicitnom súhlase; schválenie kritérií nie je sign-off obrazoviek.

### Záväzné akceptačné kritériá a GO/NO-GO

- Obidve samostatné APK a rozdielne identity používajú jeden aktuálny autoritatívny backend v schválenom izolovanom HTTPS prostredí; ceny, oprávnenia, stav a platba ostávajú serverové.
- Plný natívny Sandbox authorization→Booking→Driver lifecycle→PAID/CAPTURED a **minimálne dve nové kompletné úspešné jazdy**, s owner history a správne označeným nevyplatiteľným earning. Žiadna produkčná platba, wallet, payout alebo falošné settlement tvrdenie.
- Customer SEARCHING cancel a Driver ASSIGNED/ARRIVED ABORTED s dôvodom, bez poplatku; jeden audit/release a správny bezpečný VOID. Obe APK rovnaký terminál a ďalšia jazda. IN_PROGRESS bežné jednostranné storno sa explicitne odmieta, nie vyhlasuje za chýbajúce schválené kritérium.
- Povinné fyzické GPS/Navigation/FCM, čerstvý tracking/consent/ownership a cleanup; push foreground/background/tap je hint, bez citlivých údajov. Odložený inbox nie je gate tejto fázy.
- Úspešný network/restart/session/pending recovery bez duplicít a cudzích údajov; žiadny slepý finančný replay pri UNKNOWN.
- Povinné Customer/Driver inventory a relevantné AC/E2E z plánu, malé/veľké displeje a klávesnica; zachovaný vizuál a **explicitné schválenie oboch APK**. Konkrétne P2 výnimky nie sú zatiaľ schválené.
- Otvorené DG-12/DG-13 regresie musia mať vysvetlenie a riadne overenie, všetky výsledky sa viažu na skutočný checkout/WIP a artefakty. Controlled provider/emulátor/unit tests nie sú live či physical E2E.
- Finálne GO udeľuje určený vlastník až po splnení povinných kritérií, konkrétnych otvorených rozhodnutí a bezpečnom finančnom uzavretí/handovere. **Teraz: GO neschválené, implementácia/prevádzka NOT_READY/UNVERIFIED podľa jednotlivých gates.** Schválený produktový baseline nie je globálny DEMO_READY alebo DEMO-01 COMPLETE.

### Výstup DEMO-01 a nasledujúci povolený krok

Aktualizovaná je iba dokumentácia: táto existujúca produktová autorita, realizačný plán, index, FEATURE_MATRIX (bez povyšovania implementácie/aktivácie) a STATUS. Aplikačný kód, dizajn, migrácie, konfigurácia, dependencies, historický audit a ADR-004 ostávajú bez zmien; provider/DB/finančné/device/build testy sa nespúšťajú. Žiadny commit/push.

**DEMO-10 je pripravené na samostatnú izolovanú úlohu; NEZAČATÉ.** Ďalší konkrétny technický krok je jeho diagnostika podľa plánu, až po novom zadaní. Táto úloha po dokumentačnej kontrole končí.
