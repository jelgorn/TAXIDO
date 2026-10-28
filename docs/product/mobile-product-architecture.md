# TAXIDO — mobilná produktová architektúra a migračný plán po I22

**Rozhodnutie:** 27. 10. 2026. **Stav:** cieľová architektúra a následný plán, nie tvrdenie, že nové aplikácie alebo KMP už existujú. Implementácia I22 na `dev`: `8bbe6884db9aa189c5b269f1c0a80444be11d2d8`.

## 1. Produktové hranice (záväzné)

TAXIDO/HUPTO smeruje k **dvom oddeleným používateľským produktom**:
- **Driver** pre vodiča: Android a iOS.
- **Customer** pre cestujúceho: Android a iOS.

Výsledkom budú **štyri samostatné distribuované aplikácie** (2 roly × 2 platformy), nie štyri backendy ani nevyhnutne štyri nezávislé codebase. Samostatné Android application ID/iOS bundle ID, store listing, permission deklarácie, release proces, push device identity a role-focused navigácia sú produktové hranice. Finálne názvy/package ID rozhodnúť pred verejným vydaním.

**Jeden existujúci Spring Boot modulárny monolit /api/v1** vlastní Identity, Customers, Drivers, Vehicles, Fleet, Pricing, Bookings, Dispatch, GPS eligibility, kapacitné rezervácie, stavový automat a audity. React customer web zostáva plnohodnotným webovým klientom a demo kanálom. Interný I16 ADMIN dispečing je diagnostika/fallback; AD03 automatický scheduler je cesta bežnej jazdy.

**Nepridávať CUSTOMER funkcie do existujúcej Driver APK ako budúci spôsob rozdelenia.** DRIVER-only použitie existujúceho `mobile/android` je vedomý migračný stav; jeho generické `eu.taxido.mobile` application ID sa nesmie bez samostatného rozhodnutia a migračného testu potichu premenovať.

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

## 3. Technologický smer: Kotlin + Kotlin Multiplatform

Existujúci **Driver Android Kotlin + Jetpack Compose** (I20/I21/I22) sa **neprepisuje**.

Zvolený cieľ pre maksimalizáciu reuse pri malom tíme:
- **Kotlin Multiplatform (KMP)**: prenositeľné wire DTO, validácie, typované REST rozhrania, spoločná interpretácia chýb, bezpečný read reconciliation a čisté doménovo-neautoritativne client state/recovery pravidlá.
- **Compose Multiplatform UI**: cieľ zdieľania vhodných obrazoviek/komponentov, **podmienený iOS proof-of-concept** a reálnymi UX/performance/accessibility gates. Nesľubovať 100 % spoločné UI bez overenia.
- **Native/adapters:** Android Keystore vs iOS Keychain, biometria, lifecycle, notification permissions, FCM/APNs, foreground services/background GPS, platformová navigácia, mapy, deep links, accessibility, signing a distribúcia.
- React/TypeScript web používa **to isté HTTP API**, nie Kotlin UI, a môže mať nezávislú prezentačnú architektúru.

**Migračná postupnosť:** (1) zachovať hotový driver APK, (2) auditovať a extrahovať iba čisté, testami chránené modely/API kontrakty do prvého malého KMP commonMain, (3) Android regression parity, (4) iOS PoC na Macu s `iosMain` a vybranou Compose obrazovkou, (5) rozširovať reuse podľa výsledku. Windows/Android-only build **nie je dôkaz iOS kompatibility**. Apple build/signing/testovanie si vyžiada Mac a Xcode. Nenetiahnuť Android-only Keystore, GPS ani mutačné retry do `commonMain`.

## 4. Existujúca štruktúra vs cieľová

**Dnes (implementované):**

```text
backend/                 # Java 21 / Spring Boot, PostgreSQL/Flyway V1–V26
web/                     # React CUSTOMER + DRIVER + interný ADMIN
mobile/android/          # jediná Driver Android APK: I20 auth, I21 operations, I22 ride, MD01 push, MD02 shift
docs/product/            # ADR, roadmap a immutable historické evidence
```

**Navrhované logické usporiadanie pri postupnej implementácii** (NEVYTVÁRAŤ prázdne moduly ani nemeniť fyzické cesty v dokumentačnej etape):

```text
mobile/
  android/               # EXISTUJÚCA Driver Android; stabilná cesta do schválenej migrácie
  shared/                # BUDÚCI KMP commonMain + androidMain + iosMain
    core-model/          # wire modely a prísne parser/validácia
    core-api/            # prenositeľné API rozhrania; platformový HTTP/session adaptér
    core-recovery/       # čisté pravidlá read reconciliation, bez plaintext secrets
  customer-android/      # BUDÚCA samostatná Customer Android aplikácia a applicationId
  ios/
    driver/              # BUDÚCI Driver iOS target/bundle ID, po Mac PoC
    customer/            # BUDÚCI Customer iOS target/bundle ID, po Mac PoC
  shared-ui/             # IBA PO iOS PoC: overené Compose Multiplatform UI časti
```

Fyzické Gradle/Xcode layout a umiestnenie `shared-ui` treba potvrdiť pri KMP PoC, nie bezdôvodne preusporiadať hotové I20–I22. Driver a Customer potrebujú izolované procesy/účty a samostatné notification identity. Nie je potrebný ďalší backend-for-frontend ani mikroservisy.

## 5. Nasledujúce kroky v bezpečnom poradí

| ID | Priorita | Deliverable / podmienka hotovo | Závislosti |
|---|---|---|---|
| **MD01** | P0 | Implementácia: proof-bound device registration/revocation, FID/FCM HTTP v1, V26 transactional outbox, default-off bounded worker, permissions a tap → `/me` + owner GET bez autoaccept. [Evidencia a presný stav gates](mobile-push-evidence/README.md); live Firebase zostáva NEOVERENÉ bez schválenej konfigurácie | AD03 + I21 |
| **MD02** | P0 | Implementovaná vedome spustená location FGS, jeden session-bound GPS owner, notification/STOP, bounded read lease, expiry a active-ride privacy. [Aktuálne gates a limity](android-background-location-evidence/README.md); fyzický/OEM a Play release zostávajú samostatné | MD01 + AD01/I21 |
| **MN01** | P0 | Implementovaný **Google Navigation SDK 8.0.0** adaptér a Driver UI (PICKUP → VIA → DROPOFF), serverové I22 potvrdenia, foreground-only cleanup a bezpečný NOT_CONFIGURED. [Implementácia](android-driver-navigation.md), [presné gates](android-navigation-evidence/README.md). Live Google staging/key/billing a physical smoke zostávajú NEOVERENÉ. **Pred škálovaním povinné Google vs Mapbox v3 TCO/quality rozhodnutie**, [otvorené Issue #14](https://github.com/jelgorn/TAXIDO/issues/14) | I22/MD02; live PoC až so schválenou konfiguráciou |
| **D1** | P0 | [D1-TECH](d1-integrated-demo.md): Customer browser + Driver emulator + AD03/outbox/I22/MN01 a DB invarianty. [D1-LIVE a PILOT](d1-pilot-gates.md): samostatné Google/Firebase, physical/OEM, distribučné a prevádzkové schválenia | MD01, MD02, MN01; oddelené tri verdikty |
| **KMP01** | P1 | Malý `commonMain` pilot vybraných DTO/API/recovery bez regresie; Android parity; iOS compilation/Compose PoC až na Macu | stabilné I22 a architektúra |
| **I23–I25** | P1 | **Samostatná Customer Android APK**: registrácia/profil → route/quote → booking/história/cancel/recovery; nie DRIVER role switching | KMP01 alebo písomne zdôvodnený interim native reuse |
| **IOS01** | P1 | Mac/Xcode + KMP/Compose Multiplatform iOS PoC; platformové GPS/push/navigačné interfaces; podložené náklady a riziká | Mac dostupný, KMP01 |
| **IOS02** | P1 | Samostatné Customer iOS a Driver iOS aplikácie a ich vlastné device/release gates | IOS01, overená funkčná parita |
| **I26** | P2 | Customer-visible live tracking / zdieľanie polohy: bezpečnostný, privacy, accuracy, authorization a retention kontrakt; AD01 aktuálna driver poloha už existuje, ale **nie customer tracking API** | pilotné potreby a backend ADR |

**Flexibilita:** Vývoj KMP01 môže začať paralelne s prípravou MD01/MD02, ak sa tým neohrozí pilotná spoľahlivosť. Android Customer sa nemusí umelo blokovať na dostupnosť Macu; iOS-support sa však nesmie deklarovať bez iOS PoC. Roadmap určuje poradie a závislosti, nie odhad termínu vydania; harmonogram sa pripraví až po kapacitnom odhade, SDK/provider audite a pilotných testoch.

## 6. Dôležité hard boundaries

- **Push je signál na refresh**, nie oprávnenie na accept. TTL notification ≤ platnosť offer; výsledný `actionable` vždy overí backend.
- **FCM ≠ garantované okamžité doručenie.** Pri locked-screen/Doze/OEM sa správanie musí fyzicky overiť; fallback nemôže byť neobmedzený background polling.
- **Foreground service ≠ neobmedzené GPS na pozadí.** Oprávnenia, súhlas, deklarácie a system restrictions overiť v čase implementácie.
- **Driver ONLINE ≠ skutočne dosiahnuteľný.** Bez čerstvej polohy a pripraveného delivery kanála orchestration musí degradovať pravdivo; nesľubovať prijatie ponuky.
- **KMP recovery nezdieľa credentials.** Každá platforma má vlastný bezpečný credential store a procesné/systémové lifecycle API.
- **Integrovaná navigácia** zobrazuje trasu/odbočky, ale server zostáva vlastníkom ASSIGNED/ARRIVED/IN_PROGRESS/COMPLETED. Vodič stále potvrdzuje kroky.
- **I16** je interný operátorský fallback; hlavný D1 tok musí prejsť bez ADMIN offer.
- Bez povoleného provider účtu, fyzického zariadenia a produkčných TLS/secrets nemožno označiť infra/pilot gates za PASS.

## 7. Rozhodnutia pred ďalšími implementačnými rezmi

1. **MD01:** zvolená aktuálna Android FID/FCM cesta, proof-bound device väzba na živú identity/driver/family a bounded retencia; bez customer dát v notification. [Implementácia a zostávajúci live gate](mobile-push-evidence/README.md). Budúci APNs zostáva samostatné rozhodnutie.
2. **MD02:** [location FGS](android-driver-shift-service.md) bez ACCESS_BACKGROUND_LOCATION, explicitný životný cyklus ONLINE/služba/receipt; [policy audit](android-background-location.md) a [battery/OEM plán](android-driver-availability-operations.md). Play Console, fyzický pilot a dlhé merania sa neposudzujú podľa samotného buildu.
3. **MN01:** právne/technické pravidlá mapového a navigačného SDK, turn-by-turn support na Android/iOS, attribúcia, dostupnosť navigácie pri výpadku siete, rozdiel voči backend Route Matrix ETA.
4. **KMP01:** najmenší bezpečný common module, build layout, závislosti, test parity a neskorší iOS PoC.
5. **Pred store release:** mená/ID aplikácií, signing, privacy policy, povolenia, distribúcia, monitoring a support.

Pozri [existujúcu frontend roadmapu](frontend-mvp-roadmap.md), [I22 Android](android-driver-active-ride.md), [AD03 prevádzku](automatic-dispatch-operations.md) a [I19 dôkaz](full-ride-integration.md).
