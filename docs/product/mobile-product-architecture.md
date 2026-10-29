> **I25-B / CUST-03:** ACTIVE/HISTORY, serverové statusy, assignment a explicitný SEARCHING cancel sú implementované;
> samostatné [A/B dôkazy](../design/cust03-evidence/README.md). I25-C NOT RUN, celé I25 PENDING. VISUAL_APPROVAL_PENDING; D2B/D2-LIVE BLOCKED.

# TAXIDO — Android-first produktová architektúra a produktový plán

**I25-A / CUST-03:** explicitné CASH booking confirmation a oddelený šifrovaný durable create/recovery. Read-only-first, pôvodný key pri potvrdenom replay, reálny Android/Spring/PostgreSQL response-loss/process-death gate. [Nová evidencia](../design/cust03-evidence/README.md). **I25-B/C zatiaľ NOT STARTED; celé I25 nie je PASS. VISUAL_APPROVAL_PENDING**, D2B/D2-LIVE BLOCKED, KMP/iOS ON HOLD.

**CUST-AP01:** Customer Android má nové Login/Register/Verify/Password Reset a Profile Onboarding/Detail/Edit nad CUST-01/CUST-02/DS-01. Account/Profile už nepoužívajú LegacyPresentation; celé aktuálne Customer UI používa C2/Lato. [Account](../design/cust-ap01-account-experience.md), [Profile](../design/cust-ap01-profile-experience.md), [security/navigácia](../design/cust-ap01-security-navigation.md), [referencie](../design/cust-ap01-reference-comparison.md), [aktuálne gates](../design/cust-ap01-evidence/README.md). **VISUAL_APPROVAL_PENDING**, fyzická accessibility otvorená, CUST-03/I25 TODO, D2B/D2-LIVE BLOCKED, KMP/iOS ON HOLD.

**Rozhodnutie:** 27. 10. 2026, **zmena priority 28. 10. 2026:** dokončiť obe Android aplikácie a ich produkčne relevantné gates **pred** začatím KMP/iOS. Tento dokument rozlišuje implementované Android moduly vrátane I23 Customer foundation a I24 route/quote a zatiaľ plánované KMP a iOS. Implementácia I22 na `dev`: `8bbe6884db9aa189c5b269f1c0a80444be11d2d8`.

## Aktualizácia 29. 10. 2026 — UI/UX pred ďalšou funkciou

**DS-01-A:** obe APK majú samostatný opt-in `core/ui/design` kontrakt, Lato resources,
C2 light/dark a nové Button/Surface primitives. Existujúce CustomerTheme/TaxidoTheme,
MainActivity, ViewModel/repository a platformoví owners ostali nezmenení.
[Kontrakty](../design/ds01-component-contracts.md) a [evidencia](../design/ds01-evidence/README.md).
CUST-01 teraz nahrádza Customer MainActivity prezentáciu a Home; I25, KMP/iOS ani live gates sa tým nepovažujú za hotové.

Pred pokračovaním implementácie I25 treba zosúladiť web, Customer Android a Driver Android so schváleným UX smerom (Lato, C2 jemná slivková, map-first mobil, step-by-step web). [Handoff poznámky a status](../design/README.md). **I25 zostáva TODO**, nie PASS. DS-00 audit → DS-01 tokeny → malé WEB/CUST/DRV komponentové rezy; až potom CUST-03/I25 nad existujúcim booking API. Vizuálne podklady HTML/PNG odkazované blueprintom treba doplniť pre verné UI. D2B stále BLOCKED; iOS/KMP ON HOLD.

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
