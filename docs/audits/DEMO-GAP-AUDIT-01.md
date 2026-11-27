# DEMO-GAP-AUDIT-01 — Customer a Driver Android

| Pole | Hodnota |
|---|---|
| type | EVIDENCE |
| status | CURRENT |
| owner | Android/Backend maintainers; produktový vlastník pre konflikt rozsahu |
| scope | Analytický audit aktuálneho WIP pre interné Android ↔ Android demo; bez implementácie, aktivácie providerov a release schválenia |
| sources | [Register autority](../README.md), [governance](../GOVERNANCE.md), [STATUS](../STATUS.md), [matica](../FEATURE_MATRIX.md), zdroje a testy uvedené nižšie |
| checked_at | 2026-11-26, Europe/Bratislava |
| checked_ref | dev / 922305777777205a7f04eee7b667a8019c778ad7 + zachovaný WIP; PR head/base N/A |
| source_identity | SHA-256 manifestu 3 494 tracked/untracked neignorovaných súborov: `0d40ff487d0e271c119ce6666fe21a0fc410fd7cbb15cb3eae2479833a02407d` |

Tento dokument je výsledok konkrétnej kontroly, nie nová autorita produktových rozhodnutí. CURRENT označuje aktuálny audit uvedeného snapshotu, nie trvalú pripravenosť budúcich revízií. Stav sa neposudzuje len podľa HEAD: zahrnuté sú aj existujúce necommitnuté AUTH-UX a Android zmeny. Ignorované lokálne credentials nepatria do manifestu ani reportu. Ich kontrola nižšie uvádza iba prítomnosť nastavení, bez hodnôt.

## A. Executive summary

**Verdikt pre zadanie: DEMO_NOT_READY.** Novú hotovostnú jazdu nemožno vytvoriť: aplikácia podporuje nový CARD intent, server vracia `CASH_NOT_SUPPORTED` a V36 odmieta nový CASH insert. Je to zámer implementácie podľa prijatého ADR-004, ale priamy konflikt s požadovaným hotovostným demom. Audit toto rozhodnutie nemení a neodporúča obchádzanie DB pravidiel.

Ďalšie kritické medzery sú nezapojený Customer tracking, vypnutý Driver ride tracking v štandardnom debug/release variante, neaktívna navigácia/mapové a adresné služby v kontrolovanej lokálnej konfigurácii a chýbajúce uzavretie novej jazdy do Driver histórie a zárobkov. Zostavenie APK a izolované regresie nepreukazujú spoločnú živú jazdu.

| Oblasť | Výsledok a hranica dôkazu |
|---|---|
| Customer | PARTIAL: natívny auth/profil, route/quote, CARD intent/recovery, serverové čítanie aktívnej jazdy a histórie existujú. CASH chýba; tracking je v composition roote OFF; driver/payment/rating projekcia je neúplná. |
| Driver | PARTIAL: auth, vozidlo, serverový ONLINE, ponuky, ACCEPT/DECLINE a ARRIVE/START/COMPLETE majú transport, durable recovery a UI. História jázd nemá dostupný cieľ ani dátový tok; výsledná cena a zárobok nie sú súčasťou completion projekcie. |
| Backend integrácia | Existuje spoločný autoritatívny Spring backend; oddelené CUSTOMER/DRIVER oprávnenia a ownership. Žiadny dôkaz dvoch aktuálnych APK nad jednou demo jazdou. Nie je to náhradný/mock backend. |
| Navigácia | Skutočný Google Navigation adaptér aj owner existujú. Kontrolovaný debug build nemá Navigation key; `NOT_CONFIGURED`, bez live route/guidance dôkazu. Mapa a polyline samy nie sú turn-by-turn navigácia. |
| GPS | Driver dispatch GPS/FGS a ride tracking core existujú; Customer má jednorazový location picker a tracking reader. Aktívne zdieľanie medzi aktuálnymi APK nie je zapojené/aktivované. Fyzické GNSS/OEM overenie tohto auditu neprebehlo. |
| FCM | Driver transport, registrácia, outbox a bezpečný notification tap existujú; lokálne Firebase nastavenia chýbajú. Customer nemá FCM service, registráciu ani notification deep link. Polling zostáva foreground alternatíva. |
| Hotovosť | MISSING ako nový povolený tok, P0 vzhľadom na zadanie. Historické CASH read/replay nie sú možnosť novej jazdy. |
| GoPay Sandbox | PARTIAL/UNVERIFIED, voliteľný pre zadané CASH demo. Historický Sandbox A ani controlled CARD fixture nepreukazujú dnešný Android lifecycle/capture. Audit nevykonal finančné operácie. |
| Bezpečnosť | Staticky zachované bearer/refresh hranice, Keystore, epochy, serverové prechody a idempotencia. Nebol vykonaný úplný penetračný test, live log audit ani audit nasadených secrets. |

### Rozdiel oproti D1/D2 a rozpory dokumentácie

- [D1](../product/d1-integrated-demo.md) (L3) a [jeho assessment](../product/d1-readiness-assessment.md) (L25) opisujú historický **React/Vite Customer web + Driver APK**, V1–V26, CASH, syntetické emulator GPS, loopback Routes/Matrix/FCM a fake navigation adaptér v test APK. D1-TECH historický PASS nebol Android Customer PASS ani live Firebase/Google guidance PASS. Súčasné V36+ už nový CASH zakazujú. Dnešná reprodukcia pôvodného CASH rozsahu je DEMO_NOT_READY; kontrolovaný CARD variant potrebuje vlastný nový beh a nesplní zadanú hotovosť.
- [D2](../product/d2-staging-architecture.md) (L5) rozlišuje staging prípravu D2A a blokované D2-LIVE. Už úvod pripúšťa historické Vite/static predpoklady; kroky s V1–V26 nie sú runbookom dnešnej V42 databázy. Aktuálny D2 deployment, HTTPS, obe APK a live provideri sú **DEMO_UNVERIFIED**, nie automatický FAIL softvéru.
- [ADR-004](../architecture/adr-004-card-only-gopay.md) (L16), FEATURE_MATRIX T3/T5 a kód sa v CARD-only hranici zhodujú. Rozpor je medzi týmto schváleným rozhodnutím a novým demo briefom. Produktový vlastník musí potvrdiť nový rozsah; audit ho potichu nepredefinuje.
- STATUS obsahuje historické Web/APK controlled CARD a fyzické GPS dôkazy s vlastnými SHA. Tie sa neprenášajú na aktuálny WIP. Customer RIDE-DETAIL polia sú podľa matice zatiaľ nemapované; kód to potvrdzuje. Aktuálny index/meta Customer dokumentácie obsahuje novšie WIP checkpointy než niektoré vnútorné baseline odseky; výsledky sa preto viažu na manifest tohto auditu.
- Driver `HISTORY` a `CANCELLED` sú UI enum/renderer vetvy, ale nie produkčne dosiahnuteľné destinácie aktuálneho workspace mappera. Existencia obrazovky v teste neznamená dostupný produktový flow.

<a id="evidence-register"></a>
### Register konkrétnych zdrojov

Každý odkaz označuje preskúmaný súbor a symbol/riadok v aktuálnom WIP; nie dôkaz live behu. Testová vrstva je doplnená vo F. Pri absencii toku bola skontrolovaná aj navigácia/mapper a transport, nie iba model.

| Evidence ID | Súbor, symbol a riadok |
|---|---|
| C-AUTH | [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/authentication/AccountViewModel.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/authentication/AccountViewModel.kt) · `class AccountViewModel`, L24; [mobile/customer-android/app/src/main/java/eu/taxido/customer/core/auth/AuthRepository.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/auth/AuthRepository.kt) · `class AuthRepository`, L33; [mobile/customer-android/app/src/main/java/eu/taxido/customer/core/security/AndroidSessionStore.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/security/AndroidSessionStore.kt) · `class AndroidSecretKeyProvider`, L13 |
| C-HOME | [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/home/HomeScreen.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/home/HomeScreen.kt) · `fun HomeScreen`, L22; [mobile/customer-android/app/src/main/java/eu/taxido/customer/app/CustomerNavigation.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/app/CustomerNavigation.kt) · `enum class CustomerDestination`, L10; [mobile/customer-android/app/src/main/java/eu/taxido/customer/app/CustomerAppShell.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/app/CustomerAppShell.kt) · `fun CustomerAppShell`, L32 |
| C-ROUTE | [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/route/RouteViewModel.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/route/RouteViewModel.kt) · `class RouteViewModel`, L25; [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/places/GooglePlacesProvider.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/places/GooglePlacesProvider.kt) · `class GooglePlacesProvider`, L21; [mobile/customer-android/app/src/main/java/eu/taxido/customer/core/maps/CustomerMapAdapter.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/maps/CustomerMapAdapter.kt) · `class GoogleCustomerMapAdapter`, L41 |
| C-QUOTE | [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/quote/QuoteRepository.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/quote/QuoteRepository.kt) · `class QuoteRepository`, L75; [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/route/RouteComponents.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/route/RouteComponents.kt) · `fun VehicleCategorySelector`, L93; [backend/src/main/java/eu/taxido/backend/pricing/application/QuoteService.java](../../backend/src/main/java/eu/taxido/backend/pricing/application/QuoteService.java) · `class QuoteService`, L22 |
| C-BOOK | [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingCommands.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingCommands.kt) · `class BookingCommands`, L20; [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingViewModel.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingViewModel.kt) · `class BookingViewModel`, L19; [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingScreen.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingScreen.kt) · `fun BookingScreen`, L24 |
| C-RIDE | [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideViewModel.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideViewModel.kt) · `class RideViewModel`, L23; [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideScreen.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideScreen.kt) · `fun BookingStatusPanel`, L150; [backend/src/main/java/eu/taxido/backend/bookings/domain/BookingStateMachine.java](../../backend/src/main/java/eu/taxido/backend/bookings/domain/BookingStateMachine.java) · `boolean permits`, L6 |
| C-DETAIL | [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/Booking.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/Booking.kt) · `object BookingJson`, L58; [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideScreen.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideScreen.kt) · `fun AssignedDriverCard`, L177; [backend/src/main/java/eu/taxido/backend/bookings/application/BookingView.java](../../backend/src/main/java/eu/taxido/backend/bookings/application/BookingView.java) · `record BookingView`, L9 |
| C-TRACK | [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/CustomerTracking.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/CustomerTracking.kt) · `class CustomerTrackingCore`, L49; [mobile/customer-android/app/src/main/java/eu/taxido/customer/app/MainActivity.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/app/MainActivity.kt) · `RideViewModel(auth`, L71; [backend/src/main/java/eu/taxido/backend/dispatch/api/RideLocationController.java](../../backend/src/main/java/eu/taxido/backend/dispatch/api/RideLocationController.java) · `class RideLocationController`, L13 |
| C-HIST | [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideHistoryScreen.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideHistoryScreen.kt) · `fun RideListScreen`, L146; [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideScreen.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideScreen.kt) · `fun ActiveBookingScreen`, L66; [backend/src/main/java/eu/taxido/backend/bookings/repository/BookingRepository.java](../../backend/src/main/java/eu/taxido/backend/bookings/repository/BookingRepository.java) · `case HISTORY`, L62 |
| C-ACCOUNT | [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/profile/AccountOverview.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/profile/AccountOverview.kt) · `fun CustomerAccountPage`, L31; [mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/profile/ProfileViewModel.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/profile/ProfileViewModel.kt) · `class ProfileViewModel`, L22; [mobile/customer-android/app/src/main/AndroidManifest.xml](../../mobile/customer-android/app/src/main/AndroidManifest.xml) · `<manifest`, L2 |
| D-AUTH | [mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/auth/AuthRepository.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/auth/AuthRepository.kt) · `class AuthRepository`, L38; [mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/login/LoginScreen.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/login/LoginScreen.kt) · `fun LoginScreen`, L21; [mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/security/AndroidSessionStore.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/security/AndroidSessionStore.kt) · `class AndroidSecretKeyProvider`, L15 |
| D-HOME | [mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverWorkspace.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverWorkspace.kt) · `fun DriverWorkspace`, L51; [mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverNavigation.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverNavigation.kt) · `enum class DriverDestination`, L11; [mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverDrawer.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverDrawer.kt) · `fun DriverDrawer`, L19 |
| D-OFFER | [mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/offers/OfferModels.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/offers/OfferModels.kt) · `data class OfferView`, L10; [mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/offers/DriverCommands.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/offers/DriverCommands.kt) · `class DriverCommands`, L23; [backend/src/main/java/eu/taxido/backend/dispatch/api/DriverOfferController.java](../../backend/src/main/java/eu/taxido/backend/dispatch/api/DriverOfferController.java) · `class DriverOfferController`, L13 |
| D-RIDE | [mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverViewModel.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverViewModel.kt) · `class DriverViewModel`, L36; [mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/ride/RideUiRules.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/ride/RideUiRules.kt) · `fun DriverState.canPrepareRide`, L21; [backend/src/main/java/eu/taxido/backend/dispatch/api/DriverBookingController.java](../../backend/src/main/java/eu/taxido/backend/dispatch/api/DriverBookingController.java) · `class DriverBookingController`, L14 |
| D-NAV | [mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/navigation/DriverNavigationOwner.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/navigation/DriverNavigationOwner.kt) · `class DriverNavigationOwner`, L7; [mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/navigation/google/GoogleDriverNavigationEngine.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/navigation/google/GoogleDriverNavigationEngine.kt) · `class GoogleDriverNavigationEngine`, L12; [mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/DriverShift.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/DriverShift.kt) · `class DriverShift`, L18 |
| D-COMPLETE | [mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/ride/ActiveRideModels.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/ride/ActiveRideModels.kt) · `data class CompletionView`, L20; [mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverScreen.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverScreen.kt) · `DriverPage.COMPLETED ->`, L40; [backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java](../../backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java) · `CompletionView completeRide`, L201 |
| D-CANCEL | [mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/offers/PendingCommand.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/offers/PendingCommand.kt) · `enum class DriverOperation`, L14; [mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverUiMapper.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverUiMapper.kt) · `val phase`, L28; [backend/src/main/java/eu/taxido/backend/bookings/domain/BookingStateMachine.java](../../backend/src/main/java/eu/taxido/backend/bookings/domain/BookingStateMachine.java) · `ABORTED`, L11 |
| D-EARN | [mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/earnings/EarningsScreen.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/earnings/EarningsScreen.kt) · `fun EarningsScreen`, L59; [mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/earnings/EarningsOwner.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/earnings/EarningsOwner.kt) · `class EarningsOwner`, L23; [backend/src/main/java/eu/taxido/backend/earnings/application/DemoCommissionPolicy.java](../../backend/src/main/java/eu/taxido/backend/earnings/application/DemoCommissionPolicy.java) · `boolean enabled`, L12 |
| D-ACCOUNT | [mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/account/DriverAccountScreen.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/account/DriverAccountScreen.kt) · `fun DriverAccountScreen`, L20; [mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/settings/DriverSettingsScreen.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/settings/DriverSettingsScreen.kt) · `fun DriverSettingsScreen`, L17; [mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/push/AndroidPush.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/push/AndroidPush.kt) · `class AndroidPush`, L40 |
| B-SEC | [backend/src/main/java/eu/taxido/backend/configuration/SecurityConfiguration.java](../../backend/src/main/java/eu/taxido/backend/configuration/SecurityConfiguration.java) · `class SecurityConfiguration`, L25; [backend/src/main/java/eu/taxido/backend/identity/application/RefreshSessionService.java](../../backend/src/main/java/eu/taxido/backend/identity/application/RefreshSessionService.java) · `class RefreshSessionService`, L19; [backend/src/main/resources/db/migration/V20__runtime_least_privilege.sql](../../backend/src/main/resources/db/migration/V20__runtime_least_privilege.sql) · `DDL`, L1 |
| B-FLOW | [backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java](../../backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java) · `class BookingService`, L29; [backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java](../../backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java) · `class DispatchService`, L24; [backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchOrchestrator.java](../../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchOrchestrator.java) · `class AutomaticDispatchOrchestrator`, L11 |
| B-CONFIG | [backend/src/main/resources/application.yaml](../../backend/src/main/resources/application.yaml) · `  dispatch:`, L114; [mobile/customer-android/app/build.gradle.kts](../../mobile/customer-android/app/build.gradle.kts) · `fun googleKey`, L16; [mobile/driver-android/app/build.gradle.kts](../../mobile/driver-android/app/build.gradle.kts) · `RIDE_TRACKING_ENABLED`, L40 |
| UI-BASE | [mobile/customer-android/app/src/main/java/eu/taxido/customer/core/ui/design/TaxidoTextField.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/ui/design/TaxidoTextField.kt) · `fun TaxidoTextField`, L24; [mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/ui/DriverComponents.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/ui/DriverComponents.kt) · `fun DriverTextField`, L117 |

### Metóda a klasifikácia

Inventáre B/C klasifikujú každú odrážku CUST-01 až CUST-13 a DRV-01 až DRV-10 samostatne. Odrážky názvov štyroch kategórií z briefu zostávajú samostatnými kontrolami; ide o počty auditných požiadaviek, nie vážené percento celého produktu. Doplňujúce obrazovky a nepovinné rozšírenia sú oddelené a nevstupujú do povinného menovateľa. Spoločné požiadavky majú vlastný register v D/E a vlastný súčet.

`UNVERIFIED` znamená, že implementácia bola nájdená, ale jej podstatná funkčnosť nebola overená v potrebnom rozsahu. `PARTIAL` označuje konkrétnu známu medzeru, nie iba absenciu testu. `MISSING` označuje chýbajúci tok; `BACKEND_ONLY` existujúci backend bez mobilnej prezentácie. `BROKEN` sa používa iba pri preukázanej chybe existujúceho podporovaného toku; zámerne odmietnutý CASH nie je označený ako náhodná regresia. P0 môže byť aj explicitne vypnutá povinná schopnosť v skúmanom demo variante.

Úroveň verifikácie je nezávislá od statusu. `STATIC_ANALYSIS` opisuje zdroj; BUILD/UNIT/INTEGRATION/EMULATOR výsledky platia iba pre konkrétne vrstvy a scenáre vo F. Stub/fake UI test overuje prezentáciu, nie backend integráciu. Žiadny súčasný LIVE_E2E_VERIFIED ani DEVICE_VERIFIED výsledok sa nevyhlasuje. Vizuálny súhlas zostáva PENDING.

## B. Customer Screen Inventory

### CUST-01 — Autentifikácia

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| CUST-01.01 | Splash screen | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P2 | [C-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-01.02 | Welcome screen alebo ekvivalentný vstup | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P2 | [C-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-01.03 | Prihlásenie | áno | implementovaná | Auth API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-01.04 | Registráciu, ak je súčasťou demo scenára | mimo povinného rozsahu | — | — | STATIC_ANALYSIS | NOT_REQUIRED | P3 | [C-AUTH](#evidence-register) · Existuje register UI/API; demo môže použiť už overené test účty. |
| CUST-01.05 | Overenie e-mailu, ak je vyžadované | áno | implementovaná | Auth API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-01.06 | Validáciu formulárov | áno | implementovaná | N/A (UI/platforma) | UNIT_TEST_VERIFIED + EMULATOR_VERIFIED | COMPLETE | P3 | [C-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-01.07 | Nesprávne prihlasovacie údaje | áno | implementovaná | Auth API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-01.08 | Loading počas autentifikácie | áno | implementovaná | N/A (UI/platforma) | UNIT_TEST_VERIFIED + EMULATOR_VERIFIED | COMPLETE | P2 | [C-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-01.09 | Bezpečné uloženie tokenov | áno | implementovaná | Auth API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-01.10 | Obnovenie autentifikovanej relácie | áno | implementovaná | Auth API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-01.11 | Odhlásenie | áno | implementovaná | Auth API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-01.12 | Povolenia GPS | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-01.13 | Povolenia notifikácií | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [C-AUTH](#evidence-register) · Customer nemá POST_NOTIFICATIONS/service/registráciu; DG-09. |
| CUST-01.14 | Správanie pri zamietnutí povolení | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-01.15 | Správanie klávesnice a focus stavov | áno | implementovaná | N/A (UI/platforma) | EMULATOR_VERIFIED | BROKEN | P1 | [C-AUTH](#evidence-register) · Malý viewport: Next→password focus test zlyhal, DG-13; veľký viewport prešiel. Príčina UNKNOWN. |

### CUST-02 — Domovská obrazovka

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| CUST-02.01 | Hlavnú mapu | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [C-HOME](#evidence-register) · Maps adaptér; aktuálny Google config OFF, live mapa neoverená; DG-04. |
| CUST-02.02 | Aktuálnu polohu zákazníka | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [C-HOME](#evidence-register) · Home nemá location layer; one-shot je iba v editore; DG-06. |
| CUST-02.03 | Vycentrovanie mapy | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [C-HOME](#evidence-register) · Home neobsahuje recenter na Customer fix; DG-06. |
| CUST-02.04 | Vyhľadávacie pole cieľovej adresy | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-HOME](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-02.05 | Prístup k histórii jázd | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-HOME](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-02.06 | Prístup k profilu | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-HOME](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-02.07 | Prístup k notifikáciám | placeholder | bez dátového toku | nie | STATIC_ANALYSIS | UI_ONLY | P1 | [C-HOME](#evidence-register) · Unavailable notifications panel; DG-09. |
| CUST-02.08 | Základnú navigáciu aplikácie | áno | implementovaná | N/A (UI/platforma) | UNIT_TEST_VERIFIED + EMULATOR_VERIFIED | COMPLETE | P3 | [C-HOME](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-02.09 | Nedostupnú alebo vypnutú GPS | čiastočné | čiastočná / gate | booking/profile read; map SDK | STATIC_ANALYSIS | PARTIAL | P1 | [C-HOME](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-02.10 | Zobrazenie existujúcej aktívnej objednávky | čiastočné | čiastočná / gate | booking/profile read; map SDK | STATIC_ANALYSIS | PARTIAL | P1 | [C-HOME](#evidence-register) · GET aktívneho zoznamu pri vstupe; najnovšia karta, nie kontinuálny Home polling. |
| CUST-02.11 | Správne rozloženie mapy a spodného panelu | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [C-HOME](#evidence-register) · Statické insets/scroll fallback; živá mapa neoverená. |
| CUST-02.12 | Správanie mapy pri zmene veľkosti spodného panelu | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [C-HOME](#evidence-register) · Viewport odvodený od peek; expanded provider mapa neoverená. |

### CUST-03 — Vyhľadávanie a plánovanie trasy

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| CUST-03.01 | Vyhľadávanie cieľovej adresy | čiastočné | čiastočná / gate | Places + Quotes API | STATIC_ANALYSIS | PARTIAL | P1 | [C-ROUTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-03.02 | Vyhľadávanie miesta vyzdvihnutia | čiastočné | čiastočná / gate | Places + Quotes API | STATIC_ANALYSIS | PARTIAL | P1 | [C-ROUTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-03.03 | Automatické návrhy adries | čiastočné | čiastočná / gate | Places + Quotes API | STATIC_ANALYSIS | PARTIAL | P1 | [C-ROUTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-03.04 | Výber miesta pomocou mapy | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [C-ROUTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-03.05 | Manuálnu úpravu miesta vyzdvihnutia | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [C-ROUTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-03.06 | Potvrdenie miesta vyzdvihnutia | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [C-ROUTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-03.07 | Zobrazenie trasy na mape | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [C-ROUTE](#evidence-register) · Kreslia sa markery; QuoteView nemá cestnú geometriu; DG-06. |
| CUST-03.08 | Vzdialenosť | áno | implementovaná | Places + Quotes API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-ROUTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-03.09 | Odhadované trvanie | áno | implementovaná | Places + Quotes API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-ROUTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-03.10 | Načítavanie trasy | áno | implementovaná | Places + Quotes API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-ROUTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-03.11 | Neúspešné vyhľadávanie adresy | áno | implementovaná | Places + Quotes API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-ROUTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-03.12 | Nedostupnú routing službu | áno | implementovaná | Places + Quotes API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-ROUTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-03.13 | Adresu mimo oblasti pokrytia | áno | implementovaná | Places + Quotes API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-ROUTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-03.14 | Zachovanie rozpracovanej objednávky pri návrate späť | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [C-ROUTE](#evidence-register) · ViewModel prežije Back; openSearch vymaže editovaný bod/quote a zrušenie ho neobnoví. Process death draft resetuje; DG-06/DG-10. |
| CUST-03.15 | Medzizastávky, ak ich súčasné UI umožňuje objednať | áno | implementovaná | Places + Quotes API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-ROUTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### CUST-04 — Výber vozidla a cenová ponuka

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| CUST-04.01 | Economy | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-QUOTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-04.02 | Business | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-QUOTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-04.03 | First Class | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-QUOTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-04.04 | XX7 | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-QUOTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-04.05 | Zobrazenie kategórií | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-QUOTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-04.06 | Ilustrácie vozidiel | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P2 | [C-QUOTE](#evidence-register) · Tri ilustrácie; First Class používa generic car fallback; DG-11. |
| CUST-04.07 | Kapacitu vozidiel | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [C-QUOTE](#evidence-register) · Selector neuvádza kapacitu; nemožno ju odhadovať z kategórie. |
| CUST-04.08 | Ceny získavané z backendu | áno | implementovaná | Quotes API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-QUOTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-04.09 | Odhad dostupnosti a príchodu, ak ho backend poskytuje | mimo povinného rozsahu | — | — | STATIC_ANALYSIS | NOT_REQUIRED | P3 | [C-QUOTE](#evidence-register) · Quote kontrakt nemá dostupnosť auta ani pickup ETA. |
| CUST-04.10 | Výber kategórie | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-QUOTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-04.11 | Nedostupné kategórie | čiastočné | čiastočná / gate | Quotes API | STATIC_ANALYSIS | PARTIAL | P1 | [C-QUOTE](#evidence-register) · Tariff unavailable až po výpočte; všetky kategórie sa dajú vybrať. |
| CUST-04.12 | Loading cenovej ponuky | áno | implementovaná | Quotes API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-QUOTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-04.13 | Chybu získania ceny | áno | implementovaná | Quotes API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-QUOTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-04.14 | Platnosť cenovej ponuky | áno | implementovaná | Quotes API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-QUOTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-04.15 | Vypršanie cenovej ponuky | áno | implementovaná | Quotes API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-QUOTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-04.16 | Aktualizáciu ceny | áno | implementovaná | Quotes API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-QUOTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-04.17 | Potvrdenie zmenenej ceny zákazníkom | áno | implementovaná | Quotes API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-QUOTE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### CUST-05 — Platba a vytvorenie objednávky

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| CUST-05.01 | Výber platobnej metódy | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P0 | [C-BOOK](#evidence-register) · Nový flow je iba GoPay CARD; žiadny CASH selector; DG-01. |
| CUST-05.02 | Hotovostný scenár | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P0 | [C-BOOK](#evidence-register) · Nový CASH odmietne application aj V36; historické čítanie nie je nový tok; DG-01. |
| CUST-05.03 | Finálne potvrdenie objednávky | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P0 | [C-BOOK](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-05.04 | Spracovanie objednávky | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P0 | [C-BOOK](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-05.05 | Ochranu pred duplicitným odoslaním | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-BOOK](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-05.06 | Ochranu pred vytvorením viacerých súbežných aktívnych jázd, ak to vyžadujú doménové pravidlá | mimo povinného rozsahu | — | — | STATIC_ANALYSIS | NOT_REQUIRED | P3 | [C-BOOK](#evidence-register) · Globálny one-active-per-customer invariant sa nenašiel; server umožňuje viac záznamov s odlišným quote. Nie je doložená opačná schválená policy; NEEDS_REVIEW, nie vymyslená chyba. |
| CUST-05.07 | Chybu vytvorenia objednávky | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-BOOK](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-05.08 | Správne spracovanie timeoutu | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-BOOK](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-05.09 | Bezpečný retry po nejednoznačnom výsledku | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-BOOK](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-05.10 | Získanie Booking ID | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P0 | [C-BOOK](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-05.11 | Prechod do stavu vyhľadávania vodiča | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P0 | [C-BOOK](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### CUST-06 — Vyhľadávanie vodiča

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| CUST-06.01 | Stav SEARCHING | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-06.02 | Používateľské rozhranie vyhľadávania | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-06.03 | Aktualizáciu stavu zo servera | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-06.04 | Možnosť zrušenia objednávky | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-06.05 | Potvrdenie zrušenia | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-06.06 | Timeout vyhľadávania | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-06.07 | Stav, keď sa vodič nenájde | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-06.08 | Správanie po odmietnutí ponuky vodičom | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-06.09 | Správanie pri výpadku internetu | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-06.10 | Obnovenie vyhľadávania po reštarte aplikácie | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### CUST-07 — Priradený vodič

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| CUST-07.01 | Stav ASSIGNED | áno | implementovaná | booking/assignment/location read | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-DETAIL](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-07.02 | Meno vodiča | nie | mobilný mapping chýba | existuje | STATIC_ANALYSIS | BACKEND_ONLY | P1 | [C-DETAIL](#evidence-register) · Server detail.driver.displayName existuje, Android ho nemapuje; DG-05. |
| CUST-07.03 | Fotografiu vodiča alebo korektný fallback | nie | mobilný mapping chýba | existuje | STATIC_ANALYSIS | BACKEND_ONLY | P1 | [C-DETAIL](#evidence-register) · Server image/reference existuje; Android nemá driver avatar identitu; generic car nie je fotografia vodiča; DG-05. |
| CUST-07.04 | Hodnotenie vodiča, ak je dostupné | nie | mobilný mapping chýba | existuje | STATIC_ANALYSIS | BACKEND_ONLY | P1 | [C-DETAIL](#evidence-register) · Server ratingAverage/ratingCount existuje; Android ho ignoruje; DG-05. |
| CUST-07.05 | Model vozidla | áno | implementovaná | booking/assignment/location read | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-DETAIL](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-07.06 | Farbu vozidla | nie | mobilný mapping chýba | existuje | STATIC_ANALYSIS | BACKEND_ONLY | P1 | [C-DETAIL](#evidence-register) · Server vehicle.color v aditívnom detaile; Android ho ignoruje; DG-05. |
| CUST-07.07 | ŠPZ vozidla | áno | implementovaná | booking/assignment/location read | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-DETAIL](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-07.08 | Aktuálnu polohu vodiča | čiastočné | čiastočná / gate | booking/assignment/location read | STATIC_ANALYSIS | PARTIAL | P0 | [C-DETAIL](#evidence-register) · Reader existuje, composition root false; DG-02. |
| CUST-07.09 | Trasu vodiča k zákazníkovi, ak je poskytovaná | mimo povinného rozsahu | — | — | STATIC_ANALYSIS | NOT_REQUIRED | P3 | [C-DETAIL](#evidence-register) · Zákaznícky serverový kontrakt neposkytuje trasu vodiča k pickupu. |
| CUST-07.10 | Odhadovaný čas príchodu | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [C-DETAIL](#evidence-register) · Assignment nemá ETA, UI nič nevymýšľa; minimálna požiadavka chýba. |
| CUST-07.11 | Kontaktovanie vodiča | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [C-DETAIL](#evidence-register) · Žiadny bezpečný driver phone/chat kontrakt ani akcia v Customer UI; DG-05. |
| CUST-07.12 | Zrušenie jazdy podľa pravidiel backendu | áno | implementovaná | booking/assignment/location read | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-DETAIL](#evidence-register) · Po ASSIGNED backend cancel nepovoľuje; UI správne ponúka cancel len SEARCHING. |
| CUST-07.13 | Aktualizáciu údajov v reálnom čase | čiastočné | čiastočná / gate | booking/assignment/location read | STATIC_ANALYSIS | PARTIAL | P1 | [C-DETAIL](#evidence-register) · Foreground polling detailu, bez push; GPS path OFF. |
| CUST-07.14 | Rozlíšenie aktuálnej a zastaranej GPS polohy | čiastočné | čiastočná / gate | booking/assignment/location read | STATIC_ANALYSIS | PARTIAL | P1 | [C-DETAIL](#evidence-register) · Expiry/freshness core existuje a má JVM testy; runtime reader OFF. |

### CUST-08 — Vodič dorazil

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| CUST-08.01 | Stav ARRIVED | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-08.02 | Zmenu používateľského rozhrania | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-08.03 | Upozornenie na príchod vodiča | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [C-RIDE](#evidence-register) · Status text/live region pri foreground read; bez background push. |
| CUST-08.04 | Zobrazenie miesta vyzdvihnutia | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-08.05 | Identifikáciu vozidla | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-08.06 | Kontaktovanie vodiča | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [C-RIDE](#evidence-register) · Kontakt chýba rovnako ako v ASSIGNED. |
| CUST-08.07 | Informácie o čakaní, ak ich poskytuje backend | mimo povinného rozsahu | — | — | STATIC_ANALYSIS | NOT_REQUIRED | P3 | [C-RIDE](#evidence-register) · Backend neposkytuje customer wait-time pravidlá/metriky. |
| CUST-08.08 | Správny prechod do prebiehajúcej jazdy | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### CUST-09 — Prebiehajúca jazda

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| CUST-09.01 | Stav IN_PROGRESS | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-TRACK](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-09.02 | Aktuálnu polohu vozidla | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P0 | [C-TRACK](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-09.03 | Trasu do cieľa | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [C-TRACK](#evidence-register) · Confirmed stop markery, bez cestnej geometrie. |
| CUST-09.04 | Cieľovú adresu | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-TRACK](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-09.05 | Odhadovaný čas príchodu | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [C-TRACK](#evidence-register) · Customer aktívny detail nemá ETA kontrakt ani výpočet. |
| CUST-09.06 | Detail aktívnej jazdy | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-TRACK](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-09.07 | Základný prístup k bezpečnostnej pomoci | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [C-TRACK](#evidence-register) · FAQ je v Účte; detail nemá priamy safety/help vstup. |
| CUST-09.08 | Správanie pri výpadku spojenia | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [C-TRACK](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-09.09 | Správanie pri nedostupnej polohe vodiča | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [C-TRACK](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-09.10 | Obnovenie jazdy po reštarte aplikácie | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [C-TRACK](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-09.11 | Obnovenie jazdy po návrate z pozadia | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [C-TRACK](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-09.12 | Korektné spracovanie medzizastávok, ak sú podporované pri objednávaní | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [C-TRACK](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### CUST-10 — Dokončenie jazdy

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| CUST-10.01 | Stav COMPLETED | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-DETAIL](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-10.02 | Výslednú cenu | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [C-DETAIL](#evidence-register) · Serverová cena snapshotu zobrazená; nová CASH finálna cena sa tým neoverila. |
| CUST-10.03 | Zobrazenie platobnej metódy | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-DETAIL](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-10.04 | Stav platby | nie | mobilný mapping chýba | existuje | STATIC_ANALYSIS | BACKEND_ONLY | P1 | [C-DETAIL](#evidence-register) · Backend payment objekt existuje; klient ukazuje len metódu a upozornenie, nie status; DG-05. |
| CUST-10.05 | Súhrn jazdy | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [C-DETAIL](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-10.06 | Hodnotenie vodiča | nie | mobilný mapping chýba | existuje | STATIC_ANALYSIS | BACKEND_ONLY | P1 | [C-DETAIL](#evidence-register) · POST rating backend existuje; Android submit UI/transport chýba; DG-05. |
| CUST-10.07 | Možnosť preskočiť hodnotenie, ak to produkt umožňuje | mimo povinného rozsahu | — | — | STATIC_ANALYSIS | NOT_REQUIRED | P3 | [C-DETAIL](#evidence-register) · Android rating flow neexistuje; skip podľa produktovej policy nebol doložený. |
| CUST-10.08 | Ochranu pred duplicitným hodnotením | nie | mobilný mapping chýba | existuje | STATIC_ANALYSIS | BACKEND_ONLY | P1 | [C-DETAIL](#evidence-register) · DB/API duplicate rating ochrana; mobilný rating tok chýba. |
| CUST-10.09 | Návrat na domovskú obrazovku | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-DETAIL](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-10.10 | Aktualizáciu histórie jázd | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [C-DETAIL](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### CUST-11 — Zrušené a neúspešné jazdy

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| CUST-11.01 | Zrušenie zákazníkom | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-11.02 | Zrušenie vodičom | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [C-RIDE](#evidence-register) · Žiadny Driver cancel command; ABORTED enum nie je dostupná akcia. |
| CUST-11.03 | Nenájdenie vodiča | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-11.04 | Neúspešnú objednávku | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-11.05 | Informovanie zákazníka o výsledku | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-11.06 | Odstránenie neplatného aktívneho stavu | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-11.07 | Možnosť vytvoriť novú objednávku | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [C-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### CUST-12 — História jázd

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| CUST-12.01 | Zoznam predchádzajúcich jázd | áno | implementovaná | Booking list/detail API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-HIST](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-12.02 | Dokončené jazdy | áno | implementovaná | Booking list/detail API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-HIST](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-12.03 | Zrušené jazdy | áno | implementovaná | Booking list/detail API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-HIST](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-12.04 | Detail historickej jazdy | čiastočné | čiastočná / gate | Booking list/detail API | STATIC_ANALYSIS | PARTIAL | P1 | [C-HIST](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-12.05 | Dátum | áno | implementovaná | Booking list/detail API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-HIST](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-12.06 | Trasu | čiastočné | čiastočná / gate | Booking list/detail API | STATIC_ANALYSIS | PARTIAL | P1 | [C-HIST](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-12.07 | Kategóriu vozidla | áno | implementovaná | Booking list/detail API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-HIST](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-12.08 | Vodiča | nie | mobilný mapping chýba | existuje | STATIC_ANALYSIS | BACKEND_ONLY | P1 | [C-HIST](#evidence-register) · Backend immutable driver snapshot; Android historic assignment nenačíta; DG-05. |
| CUST-12.09 | Cenu | áno | implementovaná | Booking list/detail API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-HIST](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-12.10 | Stav jazdy | áno | implementovaná | Booking list/detail API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-HIST](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-12.11 | Loading state | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-HIST](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-12.12 | Empty state | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-HIST](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-12.13 | Error state | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-HIST](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### CUST-13 — Profil a notifikácie

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| CUST-13.01 | Profil zákazníka | áno | implementovaná | Customer profile API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-ACCOUNT](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-13.02 | Základné osobné údaje | áno | implementovaná | Customer profile API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-ACCOUNT](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-13.03 | Základné nastavenia | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-ACCOUNT](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| CUST-13.04 | Zoznam notifikácií | placeholder | bez dátového toku | nie | STATIC_ANALYSIS | UI_ONLY | P1 | [C-ACCOUNT](#evidence-register) · Len unavailable placeholder, žiadny serverový inbox. |
| CUST-13.05 | Empty state notifikácií | placeholder | bez dátového toku | nie | STATIC_ANALYSIS | UI_ONLY | P1 | [C-ACCOUNT](#evidence-register) · Unavailable panel nie je overená prázdna serverová schránka. |
| CUST-13.06 | Push notifikácie o stave jazdy | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [C-ACCOUNT](#evidence-register) · Customer FCM runtime chýba; DG-09. |
| CUST-13.07 | Navigáciu po kliknutí na notifikáciu | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [C-ACCOUNT](#evidence-register) · Auth reset App Link existuje; nie je notification deep link. |
| CUST-13.08 | Odhlásenie | áno | implementovaná | Customer profile API | STATIC_ANALYSIS | UNVERIFIED | P1 | [C-ACCOUNT](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### Ďalšie obrazovky a dostupnosť

Register/OTP/resend a oprava pending emailu; reset request, HTTPS reset confirm/success; profil onboarding/edit; pending payment recovery; Settings/Privacy a FAQ Support. Všetky sú dosiahnuteľné cez AccountPage/CustomerDestination alebo striktne overený reset App Link. Registrácia nie je nutná pre vopred pripravené účty. Notifications je iba UI_ONLY unavailable panel.

Nezávislé screen-level zhrnutie: auth/profile a základný shell implementované; home GPS/recenter a road route chýbajú; vozidlá/cena čiastočné; checkout iba CARD; SEARCHING/ASSIGNED/ARRIVED/IN_PROGRESS/terminal používajú spoločný detail, nie samostatné plne integrované mapové obrazovky; história existuje s obmedzenými driver/payment/rating údajmi.


## C. Driver Screen Inventory

### DRV-01 — Autentifikácia

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| DRV-01.01 | Splash screen | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-01.02 | Prihlásenie vodiča | áno | implementovaná | Auth API | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-01.03 | Validáciu formulárov | áno | implementovaná | N/A (UI/platforma) | UNIT_TEST_VERIFIED + EMULATOR_VERIFIED | COMPLETE | P3 | [D-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-01.04 | Nesprávne prihlasovacie údaje | áno | implementovaná | Auth API | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-01.05 | Obnovenie relácie | áno | implementovaná | Auth API | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-01.06 | Bezpečné uloženie tokenov | áno | implementovaná | Auth API | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-01.07 | Odhlásenie | áno | implementovaná | Auth API | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-01.08 | Povolenia GPS | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-01.09 | Povolenia notifikácií | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-01.10 | Potrebné povolenia pre sledovanie polohy | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-01.11 | Správanie pri zamietnutí povolení | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-01.12 | Kontrolu oprávnenia vodiča prijímať jazdy | áno | implementovaná | Auth API | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-01.13 | Kontrolu priradeného vozidla | áno | implementovaná | Auth API | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-01.14 | Správanie klávesnice a focus stavov | áno | implementovaná | N/A (UI/platforma) | UNIT_TEST_VERIFIED + EMULATOR_VERIFIED | COMPLETE | P3 | [D-AUTH](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### DRV-02 — Hlavná obrazovka vodiča

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| DRV-02.01 | Hlavnú mapu | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [D-HOME](#evidence-register) · Google viewport iba s key alebo debug demo map opt-in; aktuálne bez key. |
| DRV-02.02 | Aktuálnu polohu vodiča | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [D-HOME](#evidence-register) · Dispatch GPS owner existuje; mapa aktuálne nie je nakonfigurovaná. |
| DRV-02.03 | Offline stav | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-HOME](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-02.04 | Online stav | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-HOME](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-02.05 | Prechod online/offline | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-HOME](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-02.06 | Indikátor dostupnosti | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-HOME](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-02.07 | Vyhľadávanie objednávok | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-HOME](#evidence-register) · Polling a AD03 backend; lokálny spoločný demo runtime neoverený. |
| DRV-02.08 | Bočné navigačné menu alebo jeho funkčný ekvivalent | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-HOME](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-02.09 | Prístup k zárobkom | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-HOME](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-02.10 | Prístup k histórii | placeholder | bez dátového toku | nie | STATIC_ANALYSIS | UI_ONLY | P1 | [D-HOME](#evidence-register) · HISTORY renderer existuje, destination/menu/data tok nie; DG-03. |
| DRV-02.11 | Prístup k profilu | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-HOME](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-02.12 | Prístup k notifikáciám | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [D-HOME](#evidence-register) · Nastavenia permissions/channel existujú, nie inbox. |
| DRV-02.13 | Vypnutú GPS | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-HOME](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-02.14 | Nedostupný internet | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-HOME](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-02.15 | Synchronizáciu dostupnosti vodiča s backendom | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-HOME](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### DRV-03 — Prichádzajúca objednávka

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| DRV-03.01 | Prijatie ponuky zo servera | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-OFFER](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-03.02 | Zobrazenie ponuky | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-OFFER](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-03.03 | Notifikáciu o novej ponuke | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-OFFER](#evidence-register) · Driver AndroidPush existuje, Firebase config chýba; DG-09. |
| DRV-03.04 | Zvukové alebo vizuálne upozornenie | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [D-OFFER](#evidence-register) · Foreground auto-open/newOffer vizuálne; background channel až po FCM aktivácii. |
| DRV-03.05 | Miesto vyzdvihnutia | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-OFFER](#evidence-register) · Offer route preview súradnice, nepredstierať presnú adresu podľa privacy. |
| DRV-03.06 | Cieľovú adresu podľa pravidiel produktu | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-OFFER](#evidence-register) · Preview podľa produktu; Android label súradnice; DG-07. |
| DRV-03.07 | Vzdialenosť k zákazníkovi | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [D-OFFER](#evidence-register) · OfferView API ani UI neposkytujú pickup distance. |
| DRV-03.08 | Odhadovaný čas jazdy | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [D-OFFER](#evidence-register) · OfferView API ani UI neposkytujú trip duration. |
| DRV-03.09 | Odhadovaný zárobok, ak ho backend poskytuje | mimo povinného rozsahu | — | — | STATIC_ANALYSIS | NOT_REQUIRED | P3 | [D-OFFER](#evidence-register) · Backend ponuky neposkytuje driver earning; podmienka sa neuplatní. |
| DRV-03.10 | Časový limit ponuky | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-OFFER](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-03.11 | Prijatie ponuky | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-OFFER](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-03.12 | Odmietnutie ponuky | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-OFFER](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-03.13 | Vypršanie ponuky | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-OFFER](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-03.14 | Ponuku, ktorú už nie je možné prijať | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-OFFER](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-03.15 | Správanie pri súbežnom prijatí objednávky | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-OFFER](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-03.16 | Ochranu pred duplicitnou akciou | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-OFFER](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-03.17 | Správanie pri doručení ponuky na pozadí | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-OFFER](#evidence-register) · Implementovaný tap/foreground signal; skutočné Firebase doručenie neoverené a config chýba. |

### DRV-04 — Navigácia k zákazníkovi

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| DRV-04.01 | Stav ASSIGNED | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-04.02 | Informácie o zákazníkovi | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-04.03 | Adresu vyzdvihnutia | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-RIDE](#evidence-register) · Server aditívne stop labels; RideStop/mapper čítajú iba súradnice; DG-07. |
| DRV-04.04 | Trasu k zákazníkovi | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P0 | [D-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-04.05 | Navigačné pokyny | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P0 | [D-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-04.06 | ETA | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [D-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-04.07 | Zostávajúcu vzdialenosť | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [D-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-04.08 | Kontaktovanie zákazníka | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-04.09 | Možnosť zrušenia podľa pravidiel backendu | mimo povinného rozsahu | — | — | STATIC_ANALYSIS | NOT_REQUIRED | P3 | [D-RIDE](#evidence-register) · Dnešný backend Driver cancel nepovoľuje; nejde o chýbajúce tlačidlo v povolenej operácii. |
| DRV-04.10 | Odosielanie aktuálnej polohy vodiča | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P0 | [D-RIDE](#evidence-register) · Ride sharing vyžaduje debug gate a consent; aktuálny default OFF. |
| DRV-04.11 | Potvrdenie príchodu | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-04.12 | Prechod do stavu ARRIVED | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### DRV-05 — Príchod a čakanie

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| DRV-05.01 | Stav ARRIVED | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-05.02 | Potvrdenie príchodu | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-05.03 | Informovanie zákazníka | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-RIDE](#evidence-register) · Customer status cez GET; bez Customer push. |
| DRV-05.04 | Meno zákazníka | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-05.05 | Kontaktovanie zákazníka | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-05.06 | Časovač čakania, ak je súčasťou existujúcich pravidiel | mimo povinného rozsahu | — | — | STATIC_ANALYSIS | NOT_REQUIRED | P3 | [D-RIDE](#evidence-register) · Existujúci kontrakt neobsahuje waiting timer policy. |
| DRV-05.07 | Tlačidlo na začatie jazdy | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-05.08 | Ochranu pred náhodným začatím | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-05.09 | Ochranu pred začatím jazdy v neplatnom stave | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-05.10 | Zrušenie jazdy | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [D-RIDE](#evidence-register) · Žiadny cancel/abort command alebo endpoint; DG-08. |
| DRV-05.11 | Prechod do stavu IN_PROGRESS | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-RIDE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### DRV-06 — Prebiehajúca jazda

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| DRV-06.01 | Stav IN_PROGRESS | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-NAV](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-06.02 | Cieľovú adresu | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-NAV](#evidence-register) · Súradnice cieľa, nie zrozumiteľná adresa; DG-07. |
| DRV-06.03 | Navigáciu do cieľa | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P0 | [D-NAV](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-06.04 | ETA | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [D-NAV](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-06.05 | Zostávajúcu vzdialenosť | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [D-NAV](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-06.06 | Aktualizáciu polohy vodiča | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P0 | [D-NAV](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-06.07 | Správne fungovanie GPS | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [D-NAV](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-06.08 | Správanie pri strate GPS | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [D-NAV](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-06.09 | Správanie pri výpadku internetu | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-NAV](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-06.10 | Správanie pri návrate aplikácie z pozadia | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-NAV](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-06.11 | Obnovenie navigácie po reštarte | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [D-NAV](#evidence-register) · Rehydratuje server active ride; guidance potrebuje nový vedomý štart, neobnovuje sa automaticky. |
| DRV-06.12 | Ochranu pred neplatnými zmenami stavu | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-NAV](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-06.13 | Medzizastávky, ak ich Customer umožňuje objednať | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-NAV](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### DRV-07 — Ukončenie jazdy

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| DRV-07.01 | Príchod do cieľa | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [D-COMPLETE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-07.02 | Ovládací prvok ukončenia jazdy | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-COMPLETE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-07.03 | Ochranu pred náhodným ukončením | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-COMPLETE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-07.04 | Potvrdenie hotovostného scenára | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P0 | [D-COMPLETE](#evidence-register) · Nová CASH jazda zakázaná; Driver nemá collect-cash potvrdenie; DG-01. |
| DRV-07.05 | Správne spracovanie výslednej ceny | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P0 | [D-COMPLETE](#evidence-register) · CompletionView nemá price/payment; DG-03. |
| DRV-07.06 | Súhrn jazdy | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-COMPLETE](#evidence-register) · Receipt má časy a route kontext v pamäti, bez ceny/earning; DG-03. |
| DRV-07.07 | Zobrazenie zárobku | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P0 | [D-COMPLETE](#evidence-register) · Completion nemá earning; historická Earnings obrazovka nie je nový earning. |
| DRV-07.08 | Hodnotenie zákazníka, ak je podporované | mimo povinného rozsahu | — | — | STATIC_ANALYSIS | NOT_REQUIRED | P3 | [D-COMPLETE](#evidence-register) · Driver rating zákazníka nie je podporovaný; nie je povinný. |
| DRV-07.09 | Ochranu pred duplicitným ukončením | áno | implementovaná | server read/commands | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-COMPLETE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-07.10 | Aktualizáciu histórie | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P0 | [D-COMPLETE](#evidence-register) · Chýba prístupná ride history; DG-03. |
| DRV-07.11 | Aktualizáciu zárobkov | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P0 | [D-COMPLETE](#evidence-register) · DemoCommissionPolicy.enabled() je vždy false; žiadny nový ledger zápis. |
| DRV-07.12 | Návrat do správneho režimu dostupnosti vodiča | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-COMPLETE](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### DRV-08 — Zrušené jazdy

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| DRV-08.01 | Zrušenie vodičom | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [D-CANCEL](#evidence-register) · DriverOperation nemá CANCEL/ABORT; DG-08. |
| DRV-08.02 | Zrušenie zákazníkom | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-CANCEL](#evidence-register) · Customer môže rušiť len SEARCHING; prijatá jazda týmto tokom nezanikne. |
| DRV-08.03 | Potvrdenie zrušenia | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [D-CANCEL](#evidence-register) · Nie je čo serverovo potvrdiť; cancel dialog decision nie je cancel ride. |
| DRV-08.04 | Informovanie vodiča | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-CANCEL](#evidence-register) · CANCELLED renderer mapper nevyberie; ponuky sa revalidujú, nie úplný terminal ride tok. |
| DRV-08.05 | Odstránenie zrušenej jazdy z aktívneho rozhrania | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-CANCEL](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-08.06 | Ukončenie nepotrebného sledovania a navigácie | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-CANCEL](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-08.07 | Návrat do správneho online/offline režimu | čiastočné | čiastočná / gate | server read/commands | STATIC_ANALYSIS | PARTIAL | P1 | [D-CANCEL](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### DRV-09 — Zárobky a história

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| DRV-09.01 | Základný prehľad zárobkov | čiastočné | čiastočná / gate | Earnings API (história) | STATIC_ANALYSIS | PARTIAL | P1 | [D-EARN](#evidence-register) · Owner API nad historickým ledgerom; nová demo jazda ho neaktualizuje. |
| DRV-09.02 | Dnešný zárobok | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [D-EARN](#evidence-register) · API/UI iba celé obdobie; dnešný súhrn neexistuje. |
| DRV-09.03 | Počet dokončených jázd | čiastočné | čiastočná / gate | Earnings API (história) | STATIC_ANALYSIS | PARTIAL | P1 | [D-EARN](#evidence-register) · Počet historických earning records, nie všetkých dnešných nových completed jázd. |
| DRV-09.04 | Históriu jázd | placeholder | bez dátového toku | nie | STATIC_ANALYSIS | UI_ONLY | P0 | [D-EARN](#evidence-register) · HISTORY placeholder je nedostupný; earnings list nie je ride history/detail. |
| DRV-09.05 | Detail dokončenej jazdy | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P0 | [D-EARN](#evidence-register) · Žiadny history detail read/destination; DG-03. |
| DRV-09.06 | Aktualizáciu zárobku po dokončení jazdy | čiastočné | čiastočná / gate | Earnings API (história) | STATIC_ANALYSIS | PARTIAL | P0 | [D-EARN](#evidence-register) · Nové earning zápisy vypnuté; DG-03. |
| DRV-09.07 | Rozlíšenie ceny zákazníka a skutočného zárobku vodiča | áno | implementovaná | Earnings API (história) | UNIT_TEST_VERIFIED + EMULATOR_VERIFIED | COMPLETE | P3 | [D-EARN](#evidence-register) · UI odlišuje gross, commission, driverEarning; syntetické UI testy, nie nový finančný settlement. |
| DRV-09.08 | Loading state | áno | implementovaná | N/A (UI/platforma) | UNIT_TEST_VERIFIED + EMULATOR_VERIFIED | COMPLETE | P3 | [D-EARN](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-09.09 | Empty state | áno | implementovaná | N/A (UI/platforma) | UNIT_TEST_VERIFIED + EMULATOR_VERIFIED | COMPLETE | P3 | [D-EARN](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-09.10 | Error state | áno | implementovaná | N/A (UI/platforma) | UNIT_TEST_VERIFIED + EMULATOR_VERIFIED | COMPLETE | P3 | [D-EARN](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-09.11 | Reálne údaje z backendu | čiastočné | čiastočná / gate | Earnings API (história) | STATIC_ANALYSIS | PARTIAL | P1 | [D-EARN](#evidence-register) · GET API existujú a čítajú real DB; historický dataset, nie nová jazda. |

### DRV-10 — Profil a nastavenia

| ID | Obrazovka alebo požiadavka | UI | Logika | Backend | Overenie | Status | Priorita | Evidence |
|---|---|---|---|---|---|---|---|---|
| DRV-10.01 | Profil vodiča | čiastočné | čiastočná / gate | Driver/vehicle read API | STATIC_ANALYSIS | PARTIAL | P1 | [D-ACCOUNT](#evidence-register) · Read-only approval/email/auto; meno ostáva default —; DG-07. |
| DRV-10.02 | Osobné údaje | čiastočné | čiastočná / gate | Driver/vehicle read API | STATIC_ANALYSIS | PARTIAL | P1 | [D-ACCOUNT](#evidence-register) · DriverView nemá osobné meno/telefón; spravuje admin, klient iba email/approval. |
| DRV-10.03 | Profilovú fotografiu alebo fallback | čiastočné | čiastočná / gate | N/A (UI/platforma) | STATIC_ANALYSIS | PARTIAL | P1 | [D-ACCOUNT](#evidence-register) · Avatar inicializovaný z —, žiadna vlastná fotografia/person identity. |
| DRV-10.04 | Informácie o priradenom vozidle | áno | implementovaná | Driver/vehicle read API | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-ACCOUNT](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-10.05 | Základné nastavenia | áno | implementovaná | N/A (UI/platforma) | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-ACCOUNT](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |
| DRV-10.06 | Zoznam notifikácií | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [D-ACCOUNT](#evidence-register) · Driver má offer channel, nie perzistentný inbox. |
| DRV-10.07 | Empty state notifikácií | nie | nie | chýba v tomto toku | STATIC_ANALYSIS | MISSING | P1 | [D-ACCOUNT](#evidence-register) · Žiadny inbox ani empty read state; nepomýliť s channel settings. |
| DRV-10.08 | Navigáciu z notifikácií | čiastočné | čiastočná / gate | Driver offer API + FCM | STATIC_ANALYSIS | PARTIAL | P1 | [D-ACCOUNT](#evidence-register) · Implementovaný offer push tap s fresh GET; Firebase delivery OFF, inbox navigácia neexistuje. |
| DRV-10.09 | Odhlásenie | áno | implementovaná | Driver/vehicle read API | STATIC_ANALYSIS | UNVERIFIED | P1 | [D-ACCOUNT](#evidence-register) · Implementačná cesta existuje; výsledok celého požadovaného toku nebol preukázaný. |

### Ďalšie obrazovky a dostupnosť

Registračná pomoc bez zberu údajov, session/revalidation panely, permission/consent setup, settings kanála a GPS, offer list, durable command recovery a samostatný navigation dialog sú dostupné. DRIVER HISTORY a CANCELLED sú renderer-only vetvy bez produkčného vstupu/mapper výsledku; nepočítajú sa ako dostupná funkcionalita. Žiadna mobilná samoobslužná zmena vozidla/onboarding nie je podmienkou dema.

Nezávislé screen-level zhrnutie: login/workspace a lifecycle sú implementované s overovacou hranicou; map/guidance/ride sharing gated; completion neobsahuje cenu/earning; história jázd, jej detail, dnešné zárobky a inbox chýbajú. Earnings obrazovka číta iba historický ledger, profil má neúplnú osobnú identitu.


## D. Synchronizačná matica

Autorita: [BookingStatus](../../backend/src/main/java/eu/taxido/backend/bookings/domain/BookingStatus.java) (L4), [BookingStateMachine.permits](../../backend/src/main/java/eu/taxido/backend/bookings/domain/BookingStateMachine.java) (L6), BookingService a DispatchService. Booking a offer sú odlišné entity: ponuky majú `OFFERED`, `ACCEPTED`, `DECLINED`, `EXPIRED`, `REVOKED`; odmietnutá ponuka nemení automaticky Booking na terminálny stav.

| Backend state / prechod | Customer UI | Driver UI | API endpoint | Trigger | Synchronization | Verification | Status |
|---|---|---|---|---|---|---|---|
| Bez Bookingu → SEARCHING | Potvrdenie → GoPay → detail | Neskôr ponuka | POST `/api/v1/payment-intents`; worker; GET `/api/v1/bookings/{id}` | Overená CARD autorizácia + platný quote; priame nové CASH zakázané | Server vytvorí a vráti jedno bookingId; pending intent sa reconciliuje | STATIC_ANALYSIS; integračné vrstvy F | PARTIAL |
| SEARCHING + OFFERED | Hľadáme vodiča | Ponuka, countdown | GET `/api/v1/drivers/me/offers`; GET `.../offers/{offerId}` | Automatický dispatch scheduler | Foreground polling; Driver FCM iba hint na čerstvý GET | STATIC_ANALYSIS; F | UNVERIFIED |
| SEARCHING → ASSIGNED | Prijatá jazda, vozidlo | Pickup | POST `.../offers/{offerId}/accept` | Vedomé potvrdenie vodiča, atomická capacity reservation | Rovnaké bookingId; customer GET detail + `/assignment`; driver GET `/active-booking` | STATIC_ANALYSIS; F | UNVERIFIED |
| SEARCHING + DECLINED offer | Hľadanie pokračuje do deadline | Ponuka skončí | POST `.../offers/{offerId}/decline` | Vodič odmietne | Dispatch môže ponúknuť inému kandidátovi; žiadny vymyslený Booking DECLINED enum | STATIC_ANALYSIS; F | UNVERIFIED |
| SEARCHING + EXPIRED/REVOKED offer | Hľadanie alebo neskôr EXPIRED | Neakčná ponuka/zoznam | GET offers; interný worker | Offer TTL alebo invalidácia | Monotónny countdown + server revalidácia; žiadne lokálne ASSIGNED | STATIC_ANALYSIS; F | UNVERIFIED |
| SEARCHING → CANCELLED | Potvrdené zrušenie | Ponuka prestane byť prijateľná | POST `/api/v1/bookings/{id}/cancel` | Customer; len SEARCHING, opakovaný CANCELLED read je idempotentný | Po nejasnom POST read reconciliation; offer revocation/eligibility na serveri | STATIC_ANALYSIS; F | UNVERIFIED |
| SEARCHING → EXPIRED | Hľadanie sa skončilo | Ponuka neakčná | Interná expiration služba; GET detail | Search deadline, ak sú worker/gates zapnuté | Customer detail polling; nie samostatný NO_DRIVER enum | STATIC_ANALYSIS; F | UNVERIFIED |
| ASSIGNED → ARRIVED | Vodič dorazil; ten istý detail | Čakanie | POST `/api/v1/drivers/me/bookings/{id}/arrive` | Vedomé ARRIVE | Driver GET + Customer detail polling, bez Customer push | STATIC_ANALYSIS; F | PARTIAL |
| ARRIVED → IN_PROGRESS | Jazda prebieha | Aktívna jazda | POST `.../bookings/{id}/start` | Vedomé START po potvrdení | Server vlastní stav a timestamp; SDK callback nemá business právomoc | STATIC_ANALYSIS; F | UNVERIFIED |
| ASSIGNED/ARRIVED/IN_PROGRESS + GPS | Renderer/fallback; reader vypnutý | Jediný shift/FGS owner, opt-in | PUT `.../bookings/{id}/location`; GET `/api/v1/bookings/{id}/driver-location` | Čerstvý GPS sample a platná session/reservation | Expiry/freshness, owner read; dispatch `/drivers/me/location` je iná účelová hranica | STATIC_ANALYSIS; UNIT vrstvy F | PARTIAL |
| IN_PROGRESS → COMPLETED | Súhrn a cena snapshotu; bez payment/rating mappingu | Completion receipt | POST `.../bookings/{id}/complete` | Vedomé COMPLETE; rezervácia sa uvoľní | Customer polling/história; Driver completion pamäť; nový earning zápis vypnutý | STATIC_ANALYSIS; F | PARTIAL |
| ASSIGNED/ARRIVED/IN_PROGRESS → ABORTED | Parser/label existuje | Žiadny cancel/abort command | V aktuálnych controlleroch sa nenašiel mobilný ani admin writer pre tento prechod | Iba povolenie v state machine/DB, nie preukázaná dostupná operácia | Nemožno odvodzovať runtime tok z enumu; čítanie historického ABORTED je samostatné | STATIC_ANALYSIS | PARTIAL |
| WAITING_PAYMENT | Label existuje | Žiadna aktívna jazda | Nový checkout používa PaymentIntent, nie nový WAITING_PAYMENT Booking | Historická/rezervovaná hodnota enumu | Žiadny povolený výstup z tohto stavu v `permits` | STATIC_ANALYSIS | NOT_REQUIRED |
| Terminálny stav → ďalšia jazda | Nový quote, nový intent; reset spotrebovaného quote | Read server presence; shift sa môže vrátiť k dispatchu | Nové quote/intent; offers/presence reads | Ďalší vedomý zákaznícky zámer | Žiadna lokálna recyklácia starého bookingId; bez nového spoločného E2E dôkazu | STATIC_ANALYSIS; F | UNVERIFIED |

`ASSIGNED → CANCELLED` ani `IN_PROGRESS → CANCELLED` nie sú povolené. Absencia tlačidla Customer cancel po prijatí je v súlade s dnešným backendom. Počas backgroundu sa UI polling pozastaví; doručenie eventu nie je všeobecný realtime stream. Customer detail bežne číta v intervale približne 5 s s backoff do 30 s, Driver polling má vlastnú policy. Home aktívny zoznam sa jednorazovo načíta pri zobrazení; kontinuálne detail polling netreba zamieňať za polling každého zoznamu.

### Štrnásť doménových situácií zo zadania

| ID | Situácia | Status | Synchronizácia / dôkaz |
|---|---|---|---|
| SYNC-01 | Customer vytvorí objednávku | PARTIAL | DG-01: nový CASH sa zamietne; CARD intent existuje. |
| SYNC-02 | Driver dostane ponuku | UNVERIFIED | Rovnaké serverové bookingId a autorizované endpointy vyššie; žiadny nový dual-APK E2E beh. Čiastkové vrstvy vo F. |
| SYNC-03 | Driver prijme ponuku | UNVERIFIED | Rovnaké serverové bookingId a autorizované endpointy vyššie; žiadny nový dual-APK E2E beh. Čiastkové vrstvy vo F. |
| SYNC-04 | Customer dostane priradenie vodiča | UNVERIFIED | Rovnaké serverové bookingId a autorizované endpointy vyššie; žiadny nový dual-APK E2E beh. Čiastkové vrstvy vo F. |
| SYNC-05 | Customer sleduje vodičovu polohu | PARTIAL | DG-02: Customer reader OFF, Driver opt-in gate. |
| SYNC-06 | Driver dorazí na pickup | UNVERIFIED | Rovnaké serverové bookingId a autorizované endpointy vyššie; žiadny nový dual-APK E2E beh. Čiastkové vrstvy vo F. |
| SYNC-07 | Customer dostane príchod | PARTIAL | GET/polling status existuje; Customer background push chýba. |
| SYNC-08 | Driver začne jazdu | UNVERIFIED | Rovnaké serverové bookingId a autorizované endpointy vyššie; žiadny nový dual-APK E2E beh. Čiastkové vrstvy vo F. |
| SYNC-09 | Obe APK zobrazujú IN_PROGRESS | UNVERIFIED | Rovnaké serverové bookingId a autorizované endpointy vyššie; žiadny nový dual-APK E2E beh. Čiastkové vrstvy vo F. |
| SYNC-10 | Driver dokončí jazdu | UNVERIFIED | Rovnaké serverové bookingId a autorizované endpointy vyššie; žiadny nový dual-APK E2E beh. Čiastkové vrstvy vo F. |
| SYNC-11 | Customer výsledná cena/súhrn | PARTIAL | Cena snapshotu/súhrn existujú; payment/rating/driver mapping neúplný. |
| SYNC-12 | Driver zárobok/história | PARTIAL | DG-03: nové earning writes OFF a ride history nedostupná. |
| SYNC-13 | Customer objedná ďalšiu jazdu | PARTIAL | Reset quote existuje; nová CASH objednávka nemožná. |
| SYNC-14 | Driver prijme ďalšiu objednávku | UNVERIFIED | Rovnaké serverové bookingId a autorizované endpointy vyššie; žiadny nový dual-APK E2E beh. Čiastkové vrstvy vo F. |

## E. Technické nálezy

### DG-01 — P0 BLOCKER — CASH demo je v konflikte s CARD-only politikou

**Aplikácie:** Customer, Backend/DB. **Očakávanie:** nová interná hotovostná objednávka bez reálneho vyrovnania. **Aktuálne:** `BookingCommands.cardAvailable` vyžaduje `cash=false`; UI ponúka GoPay, BookingService odmietne nový CASH a V36 odmietne insert aj na DB vrstve. So zhasnutým checkoutom sa nedá vytvoriť ani nová CARD jazda. Toto je produktový konflikt, nie zistený výpadok GoPay.

**Dopad:** E2E-01 a nová jazda E2E-14 sa nemôžu vykonať podľa briefu. **Evidence:** [BookingService.create](../../backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java) (L56), [V36 guard_card_only_booking](../../backend/src/main/resources/db/migration/V36__card_only_gopay_durable_foundations.sql) (L9), [BookingCommands](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingCommands.kt) (L46), [RideConfirmation](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingScreen.kt) (L92), ADR-004.

**Riešenie:** najprv explicitne vyriešiť politiku dema. Ak zostane CASH požiadavka, samostatná schválená zmena musí pokryť API, novú migráciu, klienta a izolované testovacie účtovanie; nikdy neprepísať V36 ani nepoužiť starý CASH fixture ako obídenie. **Akceptácia:** oba klienty dokončia novú CASH jazdu, žiadny PSP request ani skutočné vyrovnanie. **Regresie:** cash deny/allow hranica podľa schváleného rozsahu, idempotencia, quote TTL, ownership, paralelné požiadavky a ďalšia jazda.

### DG-02 — P0 BLOCKER — aktívny tracking sa medzi aktuálnymi APK nespustí

**Aplikácie:** obe APK. **Očakávanie:** Customer vidí aktuálnu a zastaranú polohu reálne priradeného vodiča. **Aktuálne:** MainActivity tvorí `RideViewModel(auth, bookings)` bez opt-in; jeho `trackingEnabled=false`. Driver debug vyžaduje osobitné `taxido.uat.rideTracking=true`, release má false. Pri absencii kľúčov sa navyše nemá kde zobraziť mapa. Core parser/owner/endpointy existujú.

**Evidence:** [MainActivity](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/app/MainActivity.kt) (L71), [RideViewModel](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideViewModel.kt) (L25), [CustomerTrackingCore.show](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/CustomerTracking.kt) (L73), [Driver build gates](../../mobile/driver-android/app/build.gradle.kts) (L40), [DriverWorkspace](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverWorkspace.kt) (L99).

**Riešenie:** zapojiť existujúci reader a pripraviť vedomý demo opt-in bez nového GPS/FGS ownera. **Akceptácia:** autorizovaný živý bod v ASSIGNED/ARRIVED/IN_PROGRESS, expiry marker zmizne, logout/terminálny stav zastavia čítanie/zdieľanie; bez nevyžiadaného uploadu. **Regresie:** stale, 401/refresh, session switch, process death, permission denial, GPS off, background/foreground a druhá jazda.

### DG-03 — P0 BLOCKER — nová jazda neuzatvorí Driver históriu a zárobok

**Aplikácie:** Driver, Backend. **Očakávanie:** dokončená demo jazda sa objaví v histórii aj zárobkoch toho istého vodiča. **Aktuálne:** `DemoCommissionPolicy.enabled()` bezpodmienečne vracia false; EarningsService preto nový záznam nezapíše. Earnings screen číta iba historický DEMO ledger. Driver nemá history repository/destináciu; renderer HISTORY je nedostupný placeholder. `CompletionView` nemá cenu, metódu platby ani zárobok. Nie je to nedostatok automatických výplat, ktoré demo nepotrebuje.

**Evidence:** [DemoCommissionPolicy.enabled](../../backend/src/main/java/eu/taxido/backend/earnings/application/DemoCommissionPolicy.java) (L26), [EarningsService](../../backend/src/main/java/eu/taxido/backend/earnings/application/EarningsService.java) (L31), [EarningsScreen](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/earnings/EarningsScreen.kt) (L81), [DriverDestination](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverNavigation.kt) (L12), [DriverAccountScreen](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/account/DriverAccountScreen.kt) (L42), [CompletionView](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/ride/ActiveRideModels.kt) (L20).

**Riešenie:** schváliť spôsob interného demo zárobku oddeleného od payoutu a sprístupniť autorizované Driver history/detail čítanie; neprezentovať cenu zákazníka ako zárobok. **Akceptácia:** dokončenie jednej novej jazdy pridá presne jeden záznam, history detail má bookingId/cenu/stav a súhrn odlišuje gross/commission/earning; ďalšia jazda pridá druhý. **Regresie:** duplicitný COMPLETE, rollback/immutable ledger, cudzie accountId, paging, nulový súhrn a žiadna reálna výplata.

### DG-04 — P0 BLOCKER pre aktuálne demo prostredie — povinné mapové/navigačné služby nie sú nakonfigurované

**Aplikácie:** obe APK a spoločné prostredie. **Očakávanie:** reálne adresy, mapa a Driver turn-by-turn na spoločnom bezpečnom backende. **Aktuálne:** sanitizovaná kontrola oboch `local.properties` našla len loopback/emulator debug origin, bez Google/Navigation kľúčov a bez Firebase registračných hodnôt; Customer Google flag false. Driver `hasMap` tak nevytvorí Google viewport, Navigation owner je NOT_CONFIGURED; Customer nemá Maps/Places. Versionované serverové routovanie/dispatch/checkout sú default OFF; to samo nedokazuje konfiguráciu ľubovoľného nasadenia. Schválený spoločný runtime nebol identifikovaný. Hlavný flow nemožno nahradiť test fake navigáciou.

**Evidence:** [Customer build](../../mobile/customer-android/app/build.gradle.kts) (L16), [GooglePlacesProvider](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/places/GooglePlacesProvider.kt), [DriverWorkspace.hasMap](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverWorkspace.kt) (L318), [DriverNavigationOwner.start](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/navigation/DriverNavigationOwner.kt) (L31), [application.yaml](../../backend/src/main/resources/application.yaml) (L114). Hodnoty privátnej konfigurácie sa nezverejňujú.

**Riešenie:** pripraviť explicitne schválený neprodukčný origin, provider projekt a restricted credentials; aktiváciu a platené/live volania vykonať až v príslušnej implementačnej/overovacej úlohe. **Akceptácia:** obe APK overia ten istý backend; reálna adresa/quote/dispatch, natívne guidance pickup→VIA→dropoff a platné GPS. **Regresie:** provider outage/kvóta, nesprávny kľúč, pokrytie, permission denial, lifecycle cleanup; zaznamenať presnú APK a konfiguráciu bez secrets. Stav iných nepreskúmaných deploymentov je UNKNOWN.

### DG-05 — P1 IMPORTANT — Customer ignoruje dostupné driver/payment/rating dáta

**Očakávanie:** identita vodiča, auto, platba, história a hodnotenie z backendu. **Aktuálne:** `BookingView` parser nemapuje backendové `driver`, `vehicle`, `payment`, `rating`. `BookingAssignment` obsahuje iba ID vodiča a auto bez farby; `AssignedDriverCard` kreslí model/EČV/kategóriu. Nie je meno/fotografia/rating ani kontakt. Receipt výslovne upozorňuje, že metóda neznamená úhradu, ale stav úhrady nezobrazí. Rating API má ownership/duplicate ochranu, klient nemá submit. Po terminálnom detaile ViewModel vymaže assignment a znova ho nečíta; historická karta vodiča/auta tak nemá zdroj.

**Evidence:** [Customer Booking model/parser](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/Booking.kt) (L27), [RideScreen](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideScreen.kt) (L99), [AssignedDriverCard](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideScreen.kt) (L177), [RideViewModel.load](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideViewModel.kt) (L110), [server BookingView](../../backend/src/main/java/eu/taxido/backend/bookings/application/BookingView.java) (L15), [rating endpoint](../../backend/src/main/java/eu/taxido/backend/bookings/api/BookingController.java) (L39).

**Dopad:** neúplné rozpoznanie vodiča a dokončenie Customer flow; cena je snapshot objednávky, nie dôkaz zaplatenia. **Riešenie:** najmenší mapping existujúceho kontraktu a bezpečná UI prezentácia nullable legacy dát. Kontakt vodiča potrebuje overený schválený kontrakt; telefón sa nesmie domyslieť z driverId. **Akceptácia:** skutočná assignment identita, fotografia/fallback a payment status, read-only rating po uložení, historický snapshot; žiadne demo meno. **Regresie:** legacy nulls, cudzia fotografia/rating, duplicitný rating a súbežný terminálny read.

### DG-06 — P1 IMPORTANT — Customer plánovanie nemá cestnú geometriu a Home GPS

**Aktuálne:** quote parser zachováva vzdialenosť, čas a backend cenu, ale žiadnu geometriu; mapový adaptér kreslí iba markery. Home mapa nemá location layer ani recenter akciu; „Použiť moju polohu“ otvorí route editor a nastaví jednorazový bod. Kategórie nemajú zobrazenú kapacitu; First Class používa generický glyph, ostatné vlastné ilustrácie. Nedostupná tarifa sa zistí až pri quote, nie podľa dostupnosti auta. Availability/ETA nie sú súčasťou quote kontraktu a netreba ich vymýšľať.

**Evidence:** [QuoteView/QuoteJson](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/quote/QuoteRepository.kt) (L14), [RouteMap](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/maps/CustomerMapAdapter.kt) (L60), [Home map](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/maps/CustomerHomeMapViewport.kt) (L26), [MainActivity.locate](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/app/MainActivity.kt) (L129), [VehicleCategorySelector](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/route/RouteComponents.kt) (L93).

**Očakávanie/dopad:** cestná trasa a zrozumiteľný pickup; dnešné markery nepreukazujú cestnú trasu. **Riešenie:** použiť schválený routing geometry kontrakt a existujúci mapový owner; doplniť Home polohu/recenter a overenú kapacitu bez hardcoded odhadov cien. `RouteViewModel.openSearch` navyše už pri otvorení vymaže vybraný bod/quote a `cancelInput` ho neobnoví; zrušenie editácie má zachovať pôvodný potvrdený bod. **Akceptácia:** mapa rešpektuje potvrdené body/VIA, segmenty sedia na serverový route; zamietnuté GPS zachová adresný vstup. **Regresie:** osy lat/lon, reordering VIA, map resize, IME/200 % font, outside coverage a failed route.

### DG-07 — P1 IMPORTANT — Driver údaje jazdy a profilu sú obmedzené na súradnice/ID

**Aktuálne:** `DriverUiMapper.stop` formátuje latitude/longitude; `RideStop` nečíta aditívne name/formattedAddress. OfferView nemá zákaznícku cenu, driver earning, pickup distance ani trip duration; UI metric sloty preto zostávajú prázdne. Driver profil read nemá osobné meno a mapper nedopĺňa `DriverUiState.name`, default je „—“. Avatar nie je fotografia identifikovaného vodiča. Navigačný dialog má vlastnú SDK ETA; hlavná karta ju týmto mappingom nedostáva.

**Evidence:** [DriverUiMapper](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverUiMapper.kt) (L45), [DriverUiState](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverUiState.kt) (L8), [ActiveRideModels](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/ride/ActiveRideModels.kt) (L10), [OfferView](../../backend/src/main/java/eu/taxido/backend/dispatch/application/OfferView.java), [DriverView](../../backend/src/main/java/eu/taxido/backend/drivers/application/DriverView.java).

**Očakávanie/dopad:** rozpoznateľná adresa a overený vlastný profil; samotné súradnice znižujú použiteľnosť počas jazdy. **Riešenie:** namapovať existujúce adresné polia, pre chýbajúce metriky/profil určiť minimálny serverový kontrakt. Zachovať produktové privacy pravidlá presnosti offer preview. **Akceptácia:** overené labels alebo poctivý fallback; žiadne vymyslené meno, ETA alebo zárobok. **Regresie:** nullable legacy adresa, veľké písmo, dlhé adresy, ownership a profil bez optional fotografie.

### DG-08 — P1 IMPORTANT — zrušenie vodičom a terminálna Driver obrazovka nemajú tok

**Aktuálne:** DriverOperation nemá CANCEL/ABORT; DriverBookingController ponúka iba arrive/start/complete. Customer cancel je len SEARCHING, takže zákazník nemôže zrušiť už priradenú jazdu. State machine povoľuje ABORTED, ale v aktuálnych Java application/controller zdrojoch sa nenašiel jeho writer. `DriverPage.CANCELLED` má renderer, ale mapper ho nevracia. To nie je dôkaz zlyhania serverového cancel endpointu; chýba podporovaný kontrakt a wiring.

**Evidence:** [DriverOperation](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/offers/PendingCommand.kt) (L14), [DriverBookingController](../../backend/src/main/java/eu/taxido/backend/dispatch/api/DriverBookingController.java) (L17), [BookingStateMachine](../../backend/src/main/java/eu/taxido/backend/bookings/domain/BookingStateMachine.java) (L7), [DriverUiMapper](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverUiMapper.kt) (L28), [renderer](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverScreen.kt) (L130).

**Riešenie:** potvrdiť minimálnu cancel/abort policy a implementovať autorizovaný serverový prechod s UI až v ďalšej úlohe. **Akceptácia:** obe APK zobrazia ten istý terminálny výsledok, rezervácia/FGS/navigácia sa upracú a druhá jazda je možná. **Regresie:** cancel vs accept/start/complete race, duplicitný cancel, cudzie bookingId a audit/rezervácie. Tlačidlo „zrušiť potvrdenie“ dnes iba zatvára dialog, neruší jazdu.

### DG-09 — P1 IMPORTANT — Customer push/inbox chýba, Driver FCM nie je aktivované

**Aktuálne:** Customer notifications je poctivý unavailable panel s odkazom na Moje jazdy a systémové nastavenia; manifest nemá POST_NOTIFICATIONS ani messaging service a build nemá Firebase. Driver má offer channel, permission flow, outbox a tap revalidáciu; bez Firebase fields je NOT_CONFIGURED. Driver nastavenia upozornení nie sú zoznam notifikácií. Background Customer nemá upozornenie na ARRIVED, background Driver bez FCM nemá zaručené upozornenie na ponuku.

**Evidence:** [CustomerAccountPage](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/profile/AccountOverview.kt) (L42), [Customer manifest](../../mobile/customer-android/app/src/main/AndroidManifest.xml) (L3), [Driver AndroidPush](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/push/AndroidPush.kt) (L55), [Driver notification settings](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/settings/DriverSettingsScreen.kt) (L44).

**Riešenie:** najprv rozlíšiť potrebný notification transport od voliteľného perzistentného inboxu; použiť minimálny schválený Customer event kontrakt a Driver provider aktiváciu. **Akceptácia:** foreground/background/tap overia serverový booking/offer a vlastníka; zamietnuté povolenie má fallback; žiadna PII na lockscreen. **Regresie:** expirovaná ponuka, starý account/epoch, duplicate push, logout a Android 13+ permission. Pre prísne foreground demo ide o P1, nie automatický P0 všetkých jázd.

### DG-10 — P1 IMPORTANT — Customer offline návrat zahodí aktuálny pamäťový kontext

**Konkrétny prípad:** aplikácia sa vráti do popredia počas výpadku internetu; oba povolené `/me` GET zlyhajú NETWORK. `revalidate` volá `expire`, zvýši epochu a skryje identitu. RouteViewModel pri zmene epochy resetuje draft; shell začína znova na HOME. Existujúci booking zostáva na serveri a pending intent je durable; nejde o stratu serverovej jazdy ani únik oprávnení. Dočasný výpadok sa však používateľovi prezentuje ako expirovaná relácia a rozpracovaná trasa sa stratí.

**Evidence:** [AuthRepository.revalidate](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/auth/AuthRepository.kt) (L190), [expire](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/auth/AuthRepository.kt) (L62), [RouteViewModel session collector](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/route/RouteViewModel.kt) (L46), [existujúci test foregroundMeStillFailsClosedAfterBoundedOutageAndDoesNotRetryOtherErrors](../../mobile/customer-android/app/src/test/java/eu/taxido/customer/AuthRepositoryTest.kt) (L94). Test súčasné správanie výslovne potvrdzuje; nie je to náhodne padajúci test.

**Riešenie:** oddeliť dočasnú nedostupnosť od definitívnej invalidácie podľa overených session pravidiel; neprehrávať mutácie ani neautorizovať stale UI. **Akceptácia:** nedostupnosť nezničí vlastný draft/pending identitu, akcie čakajú na nové serverové overenie; 401/revokácia/owner switch zostávajú fail-closed. **Regresie:** bounded outage, 401 počas aktívnej jazdy, expirovaný refresh, process death a účet A→B.

### DG-11 — P2 POLISH — zostávajú vizuálne a prístupnostné neoverené oblasti

**Aktuálne:** Customer má spoločné light/dark tokeny, Driver konzistentnú dark tému; insets, scroll, focus/IME a minimálne touch targets majú existujúce programmatické testy. First Class má generic car fallback, Driver používa fixný text „Zákazníčka“ aj pre všeobecný kontakt a niektoré main navigation sloty bez údajov. Toto sú konkrétne nedokonalosti; žiadne nové tvrdenie o clippingu mapy alebo dvojitom rámiku bez runtime dôkazu.

**Evidence:** VehicleCategorySelector vyššie; [DriverScreen customer label](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverScreen.kt) (L149), [TaxidoTextField](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/ui/design/TaxidoTextField.kt), [DriverComponents](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/ui/DriverComponents.kt). **Dopad:** P2, neblokuje serverový happy path. **Riešenie/akceptácia:** neutrálne texty a konzistentný overený asset; po zapojení živých máp schválenie malého/veľkého displeja a fontu 200 %. **Regresie:** layout bounds, touch targets, IME, dlhé adresy, portrait/landscape a TalkBack; vizuál vyžaduje výslovné schválenie používateľa.

### DG-12 — P1 IMPORTANT — backendový crash/restart regresný gate zlyhal

**Aplikácia:** Backend/dispatch. **Očakávanie testu:** po tvrdom páde druhého JVM a reštarte zostane ten istý aktívny offer. **Pozorovanie:** `AutomaticDispatchMultiJvmIntegrationTest.hardProcessCrashAfterOfferCommitRecoversOriginalActiveOffer` zlyhal na L53: `active_offer_id` bol null namiesto pôvodného offerId. Celý test bežal 52,35 s a používa reálny čas/expiry workers. To je reprodukovaný neúspech tohto behu, nie potvrdená strata rezervácie zákazníckej jazdy.

**Evidence:** [test L53](../../backend/src/test/java/eu/taxido/backend/AutomaticDispatchMultiJvmIntegrationTest.java) (L53), [Ad03Peer readiness/restart](../../backend/src/test/java/eu/taxido/backend/Ad03Peer.java) (L18), [real-clock test environment](../../backend/src/test/java/eu/taxido/backend/Ad03TestEnvironment.java) (L8), čerstvý Surefire výsledok vo F. **Príčina:** UNKNOWN; offer TTL/čas reštartu sú hypotéza, nie preukázaná príčina. Pád testu sa nevylúčil, assertions sa neoslabili a test sa neopakoval len kvôli zelenému výsledku.

**Dopad:** nemožno vyhlásiť úplný backend verify PASS alebo crash recovery za potvrdené. **Riešenie:** preskúmať časovú postupnosť offer expiry, peer boot a koordinácie; opraviť test deterministicky alebo produkčný recovery iba podľa dôkazu. **Akceptácia:** pôvodný crash invariant aj legitímne expiry scenáre prejdú bez skip/retry a bez predĺženia business TTL iba kvôli testu. **Regresie:** multi-JVM crash, fencing, expiration, decline→ďalší kandidát a žiadna dvojitá rezervácia.

### DG-13 — P1 IMPORTANT — Customer Next/focus regresia na malom viewporte

**Aplikácia:** Customer auth. **Očakávanie:** Next na prvom poli presunie focus do nasledujúceho poľa, Done vykoná rovnakú validáciu ako CTA. **Pozorovanie:** pôvodný `AccountProfileDeviceTest.everyAccountFormUsesNextThenDoneWithoutBypassingValidation` prešiel na 1080×2424/420 dpi, ale na 960×1704/480 dpi (320×568 dp) zlyhal na L251: ďalšie pole s `ImeAction=Done` malo `Focused=false`. Ostatných 19 Customer kontrol a 10 Driver kontrol v tom istom malom viewporte prešlo.

**Evidence:** [AccountProfileDeviceTest](../../mobile/customer-android/app/src/androidTest/java/eu/taxido/customer/AccountProfileDeviceTest.kt) (L237), [AccountScreen Next/Done](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/authentication/AccountScreen.kt) (L55), [TaxidoTextField relocation](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/ui/design/TaxidoTextField.kt) (L39), čerstvá instrumentation evidencia vo F. **Status:** BROKEN pre túto konkrétnu overovanú keyboard požiadavku; nie tvrdenie, že nemožno prihlásiť používateľa cez CTA. Test nespresňuje, v ktorej iterácii formulára zlyhal; príčina/trvalosť mimo tohto behu ostávajú UNKNOWN.

**Dopad:** zhoršené klávesnicové ovládanie malého displeja; neblokuje celý happy path. **Riešenie:** overiť focus target/traversal a interakciu s IME/relocation na tejto veľkosti; nemení sa test iba na manuálne klikanie druhého poľa. **Akceptácia:** rovnaká pôvodná sada aj assertions prejdú na oboch veľkostiach a pri 200 % písme, bez preskočenia. **Regresie:** login/register/change-email/reset-confirm Next/Done, password toggle, scroll/focus, error supporting text a Back.

### Spoločný technický register

| ID | Oblasť / kontrola | Overenie | Status | Evidence / hranica |
|---|---|---|---|---|
| TECH-01 | Architektúra: Oddelenie UI, aplikačnej logiky a dátovej vrstvy | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-02 | Architektúra: ViewModel a správa UI state | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-03 | Architektúra: Jednoznačný zdroj pravdy pre stav objednávky | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-04 | Architektúra: Repository vrstvu | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-05 | Architektúra: API klientov | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-06 | Architektúra: Dependency injection | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-07 | Architektúra: Navigation Compose | STATIC_ANALYSIS | NOT_REQUIRED | [D-HOME](#evidence-register) · Obe APK používajú vlastné enum/shell routovanie. Knižnica nie je demo požiadavka ani sama blocker. |
| TECH-08 | Architektúra: Správnu prácu s lifecycle | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-09 | Architektúra: Coroutines a Flow | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-10 | Architektúra: Zrušenie nepotrebných background operácií | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-11 | Architektúra: Duplicitnú implementáciu | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-12 | Architektúra: Zvyšky starej aplikácie a MagicPath exportov | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-13 | Architektúra: Nepoužívané obrazovky | STATIC_ANALYSIS | PARTIAL | [D-CANCEL](#evidence-register) · Konkrétne HISTORY/CANCELLED vetvy Driver UI; DG-03/DG-08. |
| TECH-14 | Architektúra: Obrazovky, ktoré existujú, ale nie sú dostupné cez navigáciu | STATIC_ANALYSIS | PARTIAL | [D-CANCEL](#evidence-register) · Konkrétne HISTORY/CANCELLED vetvy Driver UI; DG-03/DG-08. |
| TECH-15 | Architektúra: Mock dáta a placeholder implementácie v runtime | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-16 | UI/UX: Vizuálnu konzistentnosť | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Statická kontrola tokenov/komponentov; živé mapy a celkový vizuál bez schválenia. Relevantné bounds/IME/font testy vo F. |
| TECH-17 | UI/UX: Typografiu | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Statická kontrola tokenov/komponentov; živé mapy a celkový vizuál bez schválenia. Relevantné bounds/IME/font testy vo F. |
| TECH-18 | UI/UX: Farby | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Statická kontrola tokenov/komponentov; živé mapy a celkový vizuál bez schválenia. Relevantné bounds/IME/font testy vo F. |
| TECH-19 | UI/UX: Ikony | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Statická kontrola tokenov/komponentov; živé mapy a celkový vizuál bez schválenia. Relevantné bounds/IME/font testy vo F. |
| TECH-20 | UI/UX: Spacing | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Statická kontrola tokenov/komponentov; živé mapy a celkový vizuál bez schválenia. Relevantné bounds/IME/font testy vo F. |
| TECH-21 | UI/UX: Zarovnanie | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Statická kontrola tokenov/komponentov; živé mapy a celkový vizuál bez schválenia. Relevantné bounds/IME/font testy vo F. |
| TECH-22 | UI/UX: CTA tlačidlá | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Statická kontrola tokenov/komponentov; živé mapy a celkový vizuál bez schválenia. Relevantné bounds/IME/font testy vo F. |
| TECH-23 | UI/UX: Bottom Sheets | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Statická kontrola tokenov/komponentov; živé mapy a celkový vizuál bez schválenia. Relevantné bounds/IME/font testy vo F. |
| TECH-24 | UI/UX: Top Bars | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Statická kontrola tokenov/komponentov; živé mapy a celkový vizuál bez schválenia. Relevantné bounds/IME/font testy vo F. |
| TECH-25 | UI/UX: Bočné menu | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Statická kontrola tokenov/komponentov; živé mapy a celkový vizuál bez schválenia. Relevantné bounds/IME/font testy vo F. |
| TECH-26 | UI/UX: Spodnú navigáciu | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Statická kontrola tokenov/komponentov; živé mapy a celkový vizuál bez schválenia. Relevantné bounds/IME/font testy vo F. |
| TECH-27 | UI/UX: Safe areas a system insets | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Statická kontrola tokenov/komponentov; živé mapy a celkový vizuál bez schválenia. Relevantné bounds/IME/font testy vo F. |
| TECH-28 | UI/UX: Správanie pri zobrazenej klávesnici | UNIT_TEST_VERIFIED + EMULATOR_VERIFIED | PARTIAL | [UI-BASE](#evidence-register) · Základné IME/bounds testy PASS, ale Customer Next/focus na 320×568 dp FAIL; DG-13. |
| TECH-29 | UI/UX: Focus indikátory textových polí | UNIT_TEST_VERIFIED + EMULATOR_VERIFIED | COMPLETE | [UI-BASE](#evidence-register) · Existujúce programmatické input/IME/focus testy prešli; platí iba pre testované formuláre, nie každý provider dialog. |
| TECH-30 | UI/UX: Nežiaduce dvojité rámiky | UNIT_TEST_VERIFIED + EMULATOR_VERIFIED | COMPLETE | [UI-BASE](#evidence-register) · Existujúce programmatické input/IME/focus testy prešli; platí iba pre testované formuláre, nie každý provider dialog. |
| TECH-31 | UI/UX: Scrollovanie formulárov | UNIT_TEST_VERIFIED + EMULATOR_VERIFIED | COMPLETE | [UI-BASE](#evidence-register) · Existujúce programmatické input/IME/focus testy prešli; platí iba pre testované formuláre, nie každý provider dialog. |
| TECH-32 | UI/UX: Prekrytie obsahu klávesnicou | UNIT_TEST_VERIFIED + EMULATOR_VERIFIED | COMPLETE | [UI-BASE](#evidence-register) · Existujúce programmatické input/IME/focus testy prešli; platí iba pre testované formuláre, nie každý provider dialog. |
| TECH-33 | UI/UX: Prekrytie mapy ovládacími prvkami | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Statická kontrola tokenov/komponentov; živé mapy a celkový vizuál bez schválenia. Relevantné bounds/IME/font testy vo F. |
| TECH-34 | UI/UX: Menšie a väčšie Android zariadenia | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Statická kontrola tokenov/komponentov; živé mapy a celkový vizuál bez schválenia. Relevantné bounds/IME/font testy vo F. |
| TECH-35 | UI/UX: Použiteľnosť pri zväčšenom systémovom písme | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Statická kontrola tokenov/komponentov; živé mapy a celkový vizuál bez schválenia. Relevantné bounds/IME/font testy vo F. |
| TECH-36 | UI/UX: Čitateľnosť rozhrania | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Statická kontrola tokenov/komponentov; živé mapy a celkový vizuál bez schválenia. Relevantné bounds/IME/font testy vo F. |
| TECH-37 | UI/UX: Dostupnosť kritických ovládacích prvkov | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Statická kontrola tokenov/komponentov; živé mapy a celkový vizuál bez schválenia. Relevantné bounds/IME/font testy vo F. |
| TECH-38 | UI/UX: Bezpečné ovládanie Driver aplikácie počas jazdy | STATIC_ANALYSIS | UNVERIFIED | [UI-BASE](#evidence-register) · Potvrdenia a veľké CTA existujú; reálnu jazdu a rozptyľovanie vodiča audit neskúšal. |
| TECH-39 | Systémové stavy: Loading | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-40 | Systémové stavy: Skeleton | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-41 | Systémové stavy: Empty state | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-42 | Systémové stavy: Error state | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-43 | Systémové stavy: Retry | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-44 | Systémové stavy: Offline | STATIC_ANALYSIS | PARTIAL | [C-AUTH](#evidence-register) · Durable pending/server recovery existuje; draft/nav nie sú durable, offline Customer revalidácia resetuje epochu; DG-10. |
| TECH-45 | Systémové stavy: GPS disabled | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-46 | Systémové stavy: Permission denied | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-47 | Systémové stavy: Session expired | STATIC_ANALYSIS | PARTIAL | [C-AUTH](#evidence-register) · Durable pending/server recovery existuje; draft/nav nie sú durable, offline Customer revalidácia resetuje epochu; DG-10. |
| TECH-48 | Systémové stavy: Backend unavailable | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-49 | Systémové stavy: Stale data | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-50 | Systémové stavy: Duplicate submit | STATIC_ANALYSIS | UNVERIFIED | [B-FLOW](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-51 | Systémové stavy: Process death | STATIC_ANALYSIS | PARTIAL | [C-AUTH](#evidence-register) · Durable pending/server recovery existuje; draft/nav nie sú durable, offline Customer revalidácia resetuje epochu; DG-10. |
| TECH-52 | Systémové stavy: App restart | STATIC_ANALYSIS | PARTIAL | [C-AUTH](#evidence-register) · Durable pending/server recovery existuje; draft/nav nie sú durable, offline Customer revalidácia resetuje epochu; DG-10. |
| TECH-53 | Systémové stavy: Background/foreground transition | STATIC_ANALYSIS | PARTIAL | [C-AUTH](#evidence-register) · Durable pending/server recovery existuje; draft/nav nie sú durable, offline Customer revalidácia resetuje epochu; DG-10. |
| TECH-54 | Backend a bezpečnosť: Autentifikáciu | STATIC_ANALYSIS | UNVERIFIED | [B-SEC](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-55 | Backend a bezpečnosť: Refresh token flow | STATIC_ANALYSIS | UNVERIFIED | [B-SEC](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-56 | Backend a bezpečnosť: Autorizáciu CUSTOMER/DRIVER | STATIC_ANALYSIS | UNVERIFIED | [B-SEC](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-57 | Backend a bezpečnosť: Ochranu údajov iných používateľov | STATIC_ANALYSIS | UNVERIFIED | [B-SEC](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-58 | Backend a bezpečnosť: Serverovú validáciu zmien stavov | STATIC_ANALYSIS | UNVERIFIED | [B-SEC](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-59 | Backend a bezpečnosť: Správne HTTP kontrakty | STATIC_ANALYSIS | UNVERIFIED | [B-SEC](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-60 | Backend a bezpečnosť: Spracovanie HTTP chýb | STATIC_ANALYSIS | UNVERIFIED | [B-SEC](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-61 | Backend a bezpečnosť: Timeouty a retry mechanizmy | STATIC_ANALYSIS | UNVERIFIED | [B-SEC](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-62 | Backend a bezpečnosť: Idempotenciu kritických operácií | STATIC_ANALYSIS | UNVERIFIED | [B-SEC](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-63 | Backend a bezpečnosť: Synchronizáciu stavu medzi zariadeniami | STATIC_ANALYSIS | PARTIAL | [B-CONFIG](#evidence-register) · DG-02/DG-04/DG-09; gated alebo chýbajúca mobilná integrácia. |
| TECH-64 | Backend a bezpečnosť: FCM push notifikácie | STATIC_ANALYSIS | PARTIAL | [B-CONFIG](#evidence-register) · DG-02/DG-04/DG-09; gated alebo chýbajúca mobilná integrácia. |
| TECH-65 | Backend a bezpečnosť: GPS tracking | STATIC_ANALYSIS | PARTIAL | [B-CONFIG](#evidence-register) · DG-02/DG-04/DG-09; gated alebo chýbajúca mobilná integrácia. |
| TECH-66 | Backend a bezpečnosť: Reálnu routing a navigačnú službu | STATIC_ANALYSIS | PARTIAL | [B-CONFIG](#evidence-register) · DG-02/DG-04/DG-09; gated alebo chýbajúca mobilná integrácia. |
| TECH-67 | Backend a bezpečnosť: Bezpečné ukladanie citlivých údajov | STATIC_ANALYSIS | UNVERIFIED | [B-SEC](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-68 | Backend a bezpečnosť: Absenciu citlivých údajov v logoch | STATIC_ANALYSIS | UNVERIFIED | [B-SEC](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |
| TECH-69 | Backend a bezpečnosť: Oddelenie demo a produkčnej konfigurácie | STATIC_ANALYSIS | UNVERIFIED | [B-SEC](#evidence-register) · Implementačná cesta overená staticky; aplikovateľný runtime/invariant scope vo F. |

### Architektúra, duplicitný a nedostupný kód

Obe APK sú samostatné jedinomodulové Gradle aplikácie s odlišnými applicationId, Keystore aliasmi a stores. Používajú Compose → ViewModel/StateFlow → repository/commands → AuthRepository → jediný OkHttp adaptér → Spring. Constructor injection je ručná, nie chýbajúca DI. Navigácia je vlastný enum/shell, nie Navigation Compose knižnica; samotná táto voľba nie je demo chyba. Session epoch a serverové IDs bránia prenosu výsledkov medzi účtami. Mutex a durable pending record chránia kritické POST; mutácie sa automaticky neprehrávajú ako GET.

Customer shell ViewModel zachová rekonfiguráciu, process death otvorí HOME a číta server/pending store; draft nie je durable. Driver workspace má vlastný epoch-scoped ViewModelStore a jeden DriverShift/FGS owner; navigácia má samostatný lifecycle owner, žiadny SDK callback nevymýšľa ARRIVE/START/COMPLETE. Close navigácie owner zastaví, po reštarte je potrebné nové serverové overenie a vedomý štart. Rušenie korutín a generation checks je implementované; skutočný locked/OEM/Doze priebeh zostáva mimo dnešného dôkazu.

V `app/src/main` sa pri cielenom hľadaní nenašli Compose Preview, Mock triedy ani TODO/NotImplemented nahrádzajúce hlavný business flow. Test fake provideri sú v test sources; Driver demo map je explicitne debug-only vetva. MagicPath zmienka v RideHistoryScreen je komentár o natívnom symbole, nie React runtime export. Duplicitné auth/security podobnosti medzi APK rešpektujú samostatné session hranice; audit nenavrhuje KMP/shared modul. Nepreukazuje sa úplná absencia všetkého mŕtveho kódu celého repozitára. Konkrétne nedostupné vetvy sú Driver HISTORY/CANCELLED; Customer legacy CASH send slúži obnoveniu starého pending intentu, nie novej povolenej hotovosti.

### Funkcie mimo dema

| Funkcia | Nájdený rozsah | Demo klasifikácia / dopad |
|---|---|---|
| Driver onboarding/dokumenty | Serverové/admin/fleet pravidlá; mobil iba registračná pomoc a read-only profil | NOT_REQUIRED; manuálne schválenie musí byť pripravené |
| Peňaženka, automatické výplaty, pokročilé financie | Historický DEMO earnings read nie je wallet/payout; denné/týždenné grafy chýbajú | NOT_REQUIRED; nezamieňať s povinným základným novým earning záznamom DG-03 |
| Heatmapa, promo, bonusy, loyalty | V hlavnom kontrolovanom APK toku sa nenašla funkčná integrácia | NOT_REQUIRED; bez dôkazu blokovania hlavného flow |
| Rezervácia neskôr | Booking je okamžitý quote/intent tok; scheduling UI flow nenájdený | NOT_REQUIRED |
| Rozšírený chat, family/business účty, prepitné | V kontrolovaných runtime destináciách nenájdené | NOT_REQUIRED |
| Pokročilé bezpečnostné funkcie a ticketing | Customer FAQ/pomoc existujú; aktívna jazda nemá priamu safety pomoc | Pokročilé NOT_REQUIRED; základná dostupná pomoc je povinná medzera CUST-09 |
| Reálne kartové platby | Podmienený GoPay adaptér; produkcia neaktivovaná týmto auditom | NOT_REQUIRED a zakázané testovacím scope |
| GoPay Sandbox | Implementovaný intent/Custom Tabs; dnešný live Android end-to-end neoverený | Voliteľné NOT_REQUIRED pre CASH demo; aktuálne jediný podporovaný nový platobný smer |
| Zmena cieľa počas jazdy | Neimplementovaná v kontrolovaných mobilných commands | NOT_REQUIRED; VIA zadané pred objednaním sú povinné a kontrolujú sa |

Nič z uvedeného sa neodstraňovalo. Posudzovala sa hlavná runtime navigácia a API hranice; nejde o úplný samostatný audit všetkých týchto domén.

## F. Výsledky testovania

Prostredie: Windows/PowerShell, Temurin JDK 21.0.10, Maven wrapper 3.9.12, Spring Boot 4.1.2; Docker Linux engine 29.9.2 a existujúce Testcontainers fixtures s PostgreSQL/PostGIS. Gradle 9.6.1, AGP 9.4.1, Kotlin 2.4.21, Android SDK/target 37, minSdk 26. APK JVM target je 17, build JDK 21. Neprodukčné/syntetické providery existujúcich testov; žiadny platený Google, Firebase delivery, GoPay checkout/capture ani produkčný účet.

Testovaný checkout je HEAD + WIP z hlavičky. Gradle použil existujúci junction `C:/Android/Temp/taxido-ime-repo` na ten istý checkout, ASCII cache `C:/Android/Gradle/user-home` a nové externé output adresáre; nešlo o iný worktree alebo inú revíziu. Dočasný init script presmeroval iba `layout.buildDirectory`, bez úpravy repozitárových build súborov, runnerov alebo assertions. Scoped `JAVA_TOOL_OPTIONS` doplnil `-Djdk.net.unixdomain.tmpdir=C:/Android`; existujúce options sa zachovali.

| Kontrola | Príkaz / scope | Úspešné | Failures | Errors | Skipped | Výsledok |
|---|---|---:|---:|---:|---:|---|
| Prvé Android JVM pokusy | V každom APK projekte `./gradlew.bat :app:testDebugUnitTest :app:assembleDebug --console=plain --offline` | 0 vykonaných testov | 0 test assertions | 2 infra behy | 0 | FAIL pri štarte GradleWorkerMain v Unicode cache/ceste; nejde o tvrdenie o aplikácii |
| Customer JVM | Príkaz G nižšie; všetkých 21 aktuálnych JVM tried | 204 | 0 | 0 | 0 | UNIT_TEST_VERIFIED |
| Driver JVM | Príkaz G; všetkých 33 aktuálnych JVM tried vrátane navigation/tracking sources | 301 | 0 | 0 | 0 | UNIT_TEST_VERIFIED |
| Customer build/lint | `:app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug` v G | N/A | 0 | 0 lint errors | 0 | BUILD_VERIFIED; 3 lint warnings (`UnusedResources`, `UseKtx`) |
| Driver build/lint | Rovnaké tasks v G | N/A | 0 | 0 lint errors | 0 | BUILD_VERIFIED; 9 lint warnings (`ModifierParameter`, `SetJavaScriptEnabled`, `UnusedResources`, `UseCompatLoadingForDrawables`, `UseKtx`) |
| Customer UI veľký | Príkaz UI nižšie, 1080×2424/420 dpi ≈ 411×923 dp, API 37 | 20 | 0 | 0 | 0 | EMULATOR_VERIFIED, syntetická prezentácia |
| Driver UI veľký | Príkaz UI, rovnaký emulator/viewport | 10 | 0 | 0 | 0 | EMULATOR_VERIFIED, syntetická prezentácia |
| Customer UI malý | Tá istá nezmenená sada, 960×1704/480 dpi = 320×568 dp | 19 | 1 | 0 | 0 | FAIL: Next→ďalšie pole nebolo focused; DG-13 |
| Driver UI malý | Tá istá nezmenená sada, 320×568 dp | 10 | 0 | 0 | 0 | EMULATOR_VERIFIED |
| Backend celý verify | `./mvnw.cmd -B -ntp verify`, 93 čerstvých Surefire XML tried, 26:06 min | 2012 | 1 | 0 | 1 | FAIL / exit 1; integračné vrstvy vykonané, globálny PASS sa nevyhlasuje |

Celkom Android JVM: **505/505**; UI vykonania cez dva viewporty: **59 úspešných + 1 failure**, 0 errors/skips. Ide o 30 rôznych testov spustených v dvoch rozmeroch, nie 60 nezávislých business scenárov. Malý viewport je odlišná požadovaná testovacia podmienka, nie opakovanie neúspechu na získanie PASS. Existujúce testy interne pokrývajú 100/200 % písmo, light/dark tam, kde ich APK podporuje, IME, validáciu, touch targets a loading/empty/error. Nebol menený systémový font mimo týchto syntetických hostov.

Príkaz G (v príslušnom APK projekte cez overený junction):

```powershell
$env:GRADLE_USER_HOME='C:/Android/Gradle/user-home'
$env:JAVA_TOOL_OPTIONS=($env:JAVA_TOOL_OPTIONS+' -Djdk.net.unixdomain.tmpdir=C:/Android').Trim()
./gradlew.bat --no-daemon --max-workers=1 --offline --init-script C:/Android/Temp/demo-gap-audit-customer.init.gradle :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug --console=plain
# Driver: identický príkaz, iba --init-script demo-gap-audit-driver.init.gradle
```

Každý dočasný init script obsahoval jediný `allprojects` callback presmerujúci root/app output do `C:/Android/Temp/demo-gap-audit-<customer|driver>-build`. Čerstvé JUnit XML sa čítali odtiaľ, nie zo starých reportov v Unicode projektovej ceste. Build tasks sa vykonali v novom output adresári, nebol to iba prečítaný historický UP-TO-DATE výsledok.

UI (na auditom spustenom read-only emulátore `TAXIDO_API_37`, port 5566, bez screenshot/recording flags):

```powershell
adb -s emulator-5566 install -r C:/Android/Temp/demo-gap-audit-customer-build/app/outputs/apk/debug/app-debug.apk
adb -s emulator-5566 install -r C:/Android/Temp/demo-gap-audit-customer-build/app/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5566 shell am instrument -w -r -e class 'eu.taxido.customer.AccountProfileDeviceTest,eu.taxido.customer.FloatingNavigationDeviceTest,eu.taxido.customer.KeyboardInsetsDeviceTest,eu.taxido.customer.PasswordVisibilityDeviceTest' eu.taxido.customer.debug.test/androidx.test.runner.AndroidJUnitRunner
# Driver: inštalácia app/test APK z demo-gap-audit-driver-build, potom:
adb -s emulator-5566 shell am instrument -w -r -e class 'eu.taxido.mobile.DriverUiDeviceTest,eu.taxido.mobile.DriverComponentsDeviceTest,eu.taxido.mobile.LoginUiDeviceTest,eu.taxido.mobile.EarningsUiDeviceTest,eu.taxido.mobile.KeyboardInsetsDeviceTest,eu.taxido.mobile.PasswordVisibilityDeviceTest' eu.taxido.mobile.debug.test/androidx.test.runner.AndroidJUnitRunner
# Samostatná malá konfigurácia, potom obe rovnaké sady:
adb -s emulator-5566 shell wm size 960x1704
adb -s emulator-5566 shell wm density 480
# Po testoch obnovené:
adb -s emulator-5566 shell wm size reset
adb -s emulator-5566 shell wm density reset
```

Guardované capture argumenty `taxido.capture`, `pillCapture`, `keyboardCapture`, `visibilityCapture` sa neposkytli. Sady s nepodmieneným capture (napr. CustomerUiDeviceTest, RidePresentationDeviceTest) sa z tohto auditu nespúšťali; neboli vymazané, upravené ani deklarované ako PASS. V auditnom emulátore môžu byť historické súbory z východiskového AVD; nevytvárala sa nová galéria a historické obrázky sa nemazali. Zvolený emulátor používal dočasnú read-only vrstvu; pôvodný AVD aj fyzický telefón ostávajú mimo zmien.

**Čo Android testy nepotvrdzujú:** MainActivity→reálny Spring login/booking na zariadení, Google Maps/Places coverage, fyzický GNSS, FCM delivery, turn-by-turn na vozidle, platbu a rovnaké bookingId v dvoch APK. UI hosty používajú syntetické identity/repositories. JVM testy overujú auth/booking/quote/parsing/recovery/nav/tracking algoritmy vrátane fake/stub providerov; nie aktiváciu providerov.

**Backend príkaz:** z `backend/` `./mvnw.cmd -B -ntp verify`, bez filtra, skip flags, retries alebo úpravy assertions. Výstup bol uložený do ignorovaného `backend/target/demo-gap-audit-verify.log`; do reportu sa prenášajú iba sanitizované súčty/chyby. Docker Desktop bol spustený pre izolované Testcontainers; neprebehol `compose up`, pripojenie na existujúcu demo/produkčnú DB ani ručná migrácia existujúceho volume. Niektoré historické fixture testy cielene testujú upgrade z pre-V36 seed do aktuálnych migrácií; to nie je autorizácia novej runtime hotovosti.

**Finálny Backend výsledok:** 2 014 testových položiek v 93 čerstvých triedach = **2 012 úspešných, 1 failure, 0 errors, 1 skipped**. Maven potvrdil rovnaké agregáty; `BUILD FAILURE`, exit 1, 26:06 min, koniec 2026-11-26 12:21:03 Europe/Bratislava. Započítali sa iba XML tried pomenovaných v tomto behu a s novým timestampom; historické reporty v target sa nesčítavali.

Jediný failure je `AutomaticDispatchMultiJvmIntegrationTest.hardProcessCrashAfterOfferCommitRecoversOriginalActiveOffer` (DG-12), L53: očakávané pôvodné `active_offer_id`, výsledok null. Príčina ostáva UNKNOWN; hypotéza času restartu verzus 15-sekundové offer okno sa neprezentuje ako potvrdená oprava. Žiadne opakovanie, skip alebo oslabenie assertion sa nevykonalo.

Jediný skip je existujúci opt-in `GeographicDatabaseBenchmarkTest.compareDiscoveryAndAcceptedGpsWrites`; samostatný benchmark nebol aktivovaný. Žiadny payment/security/concurrency test sa auditom nevylúčil. Backend build sa po test failure neuzavrel ako úspešný package/release; nepoužíva sa starý JAR ako dôkaz nového build PASS.

Dokončené integračné triedy zahŕňajú Android auth HTTP, Customer/Booking creation/state/lists/receipts, quote/routing, dispatch/acceptance/arrival/start/completion, owner-scoped ride tracking, refresh/session/security/least privilege, payment foundations a earnings pravidlá. Napríklad CustomerDispatchDriverHttpLifecycleIntegrationTest 2/2, RideCompletionIntegrationTest 93/93, RideLocationIntegrationTest 55/55 a DriverEarningsIntegrationTest 8/8 prešli. Earnings testy pritom potvrdzujú dnešné pravidlá vrátane vypnutých nových DEMO zápisov, nie funkčný nový zárobok podľa briefu. Názov `RideTrackingLiveIntegrationTest` označuje izolované reálne HTTP/DB zaťaženie 20 jázd a kontrolu nulových provider volaní, nie GPS/Google live gate.

Tieto výsledky majú úroveň INTEGRATION_TEST_VERIFIED pre príslušné vrstvy a konkrétne prípady. Nepridávajú automaticky COMPLETE mobilným položkám alebo LIVE_E2E_VERIFIED. Historické backend PASS z STATUS sa neprepisujú; tento audit má vlastnú neúspešnú source-scoped evidenciu.


**Dostupnosť historického mobilného E2E harnessu:** [CrossAppE2eDeviceTest.create/customerCreatesCashAndObservesEveryDriverAndroidTransition](../../mobile/customer-android/app/src/androidTest/java/eu/taxido/customer/CrossAppE2eDeviceTest.kt) (L50) stále požaduje UI „Hotovosť“ a „Potvrdiť objednávku“. Aktuálny BookingScreen má iba nový GoPay tok. Driver counterpart [CustomerCrossAppDeviceTest](../../mobile/driver-android/app/src/androidTest/java/eu/taxido/mobile/CustomerCrossAppDeviceTest.kt) používa historické UI selektory. Tento historický CASH harness preto nie je dôkaz aktuálnej kompatibility; nebol spustený so zmenenými pravidlami ani prepisovaný na falošný PASS. `run_integration_gate.py --gate fullapp` je iný controlled CARD web/Driver scenár, nie požadovaná dvojica Android APK. To dopĺňa presný dôvod UNVERIFIED pri E2E-01/14.

### Identita auditovaných Android binárnych artefaktov

| APK | SHA-256 |
|---|---|
| customer / outputs/apk/debug/app-debug.apk | `ae75edd42221fdff7b60827563c220fe338b479c5b7b97ea6a7078aa3c29bf0e` |
| customer / outputs/apk/androidTest/debug/app-debug-androidTest.apk | `6108e18bdfba6ef9e6bf9977af32e1a561d61678c2d8dcc5204c918391b15a75` |
| driver / outputs/apk/debug/app-debug.apk | `3e5f05c6474059bd3aa7a15fe1a312aa0ba622c405294725ddcdcde348345e52` |
| driver / outputs/apk/androidTest/debug/app-debug-androidTest.apk | `1af48326d195e30a0c94687c14a54f700ca868f0b484af043cdf2d6b81afc2af` |

Debug APK a test APK nie sú release artefakty ani store schválenie. Vlastný podpis/release/AAB reprodukcia sa v tomto audite nespúšťali. Lokálne privátne logs a XML zostávajú ignorované alebo mimo Git; report obsahuje súhrn bez raw HTTP, tokenov, environment hodnôt, logcat alebo osobných dát.

**Zachovanie pracovného stromu:** porovnanie SHA-256 s úvodným manifestom potvrdilo zachovanie pôvodných bajtov všetkých **3 494** pôvodných tracked/untracked neignorovaných súborov. V `docs/README.md` sa zachoval celý pôvodný obsah a iba sa pripojil navigačný odkaz; pri porovnaní sa tento presný doplnok odpočítal. Jediná nová neignorovaná cesta je tento report. Žiadna pôvodná cesta nebola odstránená, žiadny zdrojový/config/dependency/migračný súbor sa nezmenil. Vetva a HEAD zostali rovnaké, index je prázdny. Read-only auditný emulátor bol ukončený, jeho `wm size/density` overrides predtým resetované. Fyzický telefón sa nemenil.

Algoritmus source identity: `git ls-files -co --exclude-standard -z`, deduplikované zoradené relatívne cesty → SHA-256 binárneho obsahu alebo `MISSING`; SHA-256 UTF-8 `json.dumps(map, sort_keys=True)` s predvoleným JSON escaping/separátormi. Nový report a pripojený indexový odkaz nevytvárajú novú testovanú zdrojovú revíziu. Ignorované build výstupy a privátna lokálna konfigurácia sú mimo manifestu; APK hashes a sanitizované konfiguračné hranice sú uvedené samostatne.


### E2E-01 až E2E-14

| Scenár | Názov | Výsledok | Presný dôvod / čiastkový dôkaz |
|---|---|---|---|
| E2E-01 | Happy path | UNVERIFIED | DG-01: nový CASH zakázaný; DG-02/03/04 navyše bránia plnému sledovaniu/navigácii/histórii. Existujúci backend HTTP lifecycle s controlled CARD nie je tento mobile CASH scenár. |
| E2E-02 | Odmietnutie ponuky | UNVERIFIED | Backend decline/ďalší kandidát má existujúce integračné testy; žiadny aktuálny spoločný Customer/Driver APK test s reálnym dispatchom. |
| E2E-03 | Vypršanie ponuky | UNVERIFIED | Serverové TTL a monotónny Driver countdown majú testy. Nový dual-APK runtime neprebehol; crash/offer recovery regresia DG-12 ostáva otvorená. |
| E2E-04 | Zrušenie zákazníkom | UNVERIFIED | API/UI SEARCHING cancel existujú; ASSIGNED cancel dnešné pravidlá nepovoľujú. Párový APK scenár pred prijatím neprebehol. |
| E2E-05 | Zrušenie vodičom | UNVERIFIED | Chýba Driver CANCEL/ABORT command/endpoint a terminálna navigácia; DG-08. Scenár nie je vykonateľný v dnešnom klientovi. |
| E2E-06 | Vodič nenájdený | UNVERIFIED | Existuje EXPIRED/Search deadline; activation závisí od workerov. Žiadny nový spoločný timeout UX scenár. |
| E2E-07 | Výpadok internetu | UNVERIFIED | JVM recovery/transport testy existujú; Customer foreground outage mení epochu (DG-10). Nie je vykonaný výpadok oboch APK pri tej istej živej jazde. |
| E2E-08 | Reštart aplikácie | UNVERIFIED | Durable pending/session a server active read majú regresie; žiadny nový force-stop počas tej istej mobilnej jazdy. Draft ani guidance sa automaticky nepersistujú. |
| E2E-09 | Strata GPS | UNVERIFIED | Core validuje denied/disabled/stale/freshness; nový fyzický GPS outage/recovery neprebehol, Customer reader OFF. |
| E2E-10 | Vypršanie relácie | UNVERIFIED | JVM a backend refresh/ownership tests sú samostatné vrstvy; žiadny spoločný APK refresh počas aktívnej jazdy. |
| E2E-11 | Duplicitné akcie | UNVERIFIED | Mutex, durable intent, serverové receipts/locks a integračné concurrency tests existujú; nie nové dvojité kliky vo všetkých štyroch mutáciách dvoch živých APK. |
| E2E-12 | Vypršanie cenovej ponuky | UNVERIFIED | Quote expiry/reprice s vedomým potvrdením má JVM/serverové testy; tento živý Android checkout scenár neprebehol. |
| E2E-13 | Push notifikácie | UNVERIFIED | Customer transport chýba; Driver Firebase config OFF. Loopback/provider stub, unit test alebo handler injection nie sú reálne doručenie foreground/background. |
| E2E-14 | Nasledujúca jazda | UNVERIFIED | Reset spotrebovaného quote/Driver shift recovery existujú; druhá nová CASH jazda je zakázaná a nová Driver história/earning nevznikajú. Dvojica mobilných jázd sa nespustila. |

**0/14 aktuálnych požadovaných mobilných E2E scenárov potvrdených.** UNVERIFIED neznamená 14 automaticky nájdených produkčných chýb. Štyri P0 sú konkrétne dokázané medzery/povinné vypnuté schopnosti; ostatné obmedzenia sú uvedené pri scenároch.

## G. Demo readiness

| Rozsah | COMPLETE | PARTIAL | UI_ONLY | BACKEND_ONLY | MISSING | BROKEN | UNVERIFIED | NOT_REQUIRED | Povinný menovateľ | COMPLETE / povinné |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Customer | 3 | 42 | 3 | 8 | 16 | 1 | 73 | 6 | 146 | 3/146 = 2.05 % |
| Driver | 6 | 43 | 2 | 0 | 14 | 0 | 52 | 4 | 117 | 6/117 = 5.13 % |
| Spoločná integrácia/technika | 4 | 18 | 0 | 0 | 0 | 0 | 60 | 1 | 82 | 4/82 = 4.88 % |

Vzorec je `COMPLETE / (všetky evidované povinné položky − NOT_REQUIRED) × 100`. Customer má 152 položiek, Driver 121; spoločný register má 69 technických kontrol + 14 synchronizačných situácií. Stavová matica D je reprezentácia týchto tokov, nepočíta sa druhýkrát. Extra obrazovky a nepovinné funkcie vo E nemajú skryté príspevky do menovateľa.

Nízke čísla vyjadrujú **prísne preukázané splnenie briefu**, nie percento napísaného kódu. Napríklad auth transport môže mať úspešné izolované testy, ale celý požadovaný mobilný login/restore počas jazdy je bez nového runtime dôkazu UNVERIFIED. COMPLETE riadky tu označujú konkrétne overené UI/validáciu/stavy v uvedenom syntetickom scope. Čiastočne overený modul neznamená COMPLETE všetkých jeho požiadaviek. Percento nikdy nenahrádza E2E ani neprebije P0.

## H. Prioritizovaná implementačná roadmapa

Balíky sú návrh ďalšej práce; tento audit ich nezačal. P0 poradie neznamená oprávnenie aktivovať providerov alebo meniť finančnú politiku.

| ID | Názov / nálezy | Aplikácie | Závislosti | Priorita / komplexnosť | Akceptácia a testy |
|---|---|---|---|---|---|
| DEMO-01 | Uzavrieť politiku CASH a izolovaného demo earning; DG-01, DG-03 policy časť | Produkt, Backend/DB, Customer | Výslovné rozhodnutie vlastníka k ADR-004 | P0 / L | Jednoznačný schválený kontrakt; následná nová migrácia/API/UI iba podľa rozhodnutia. CASH happy path, idempotencia/TTL, nulové PSP volania a žiadne reálne vyrovnanie. |
| DEMO-02 | Pripraviť spoločné neprodukčné prostredie a natívnu navigáciu; DG-04 | Backend, obe APK | DEMO-01 pre nový booking; schválené credentials/coverage | P0 / M | Rovnaký HTTPS backend, test identity, routing/dispatch, reálne Maps/Places a pickup/VIA/dropoff guidance; key restrictions, outage/quota a presná APK provenance. |
| DEMO-03 | Zapojenie Customer ↔ Driver ride tracking; DG-02 | obe APK, Backend | DEMO-02 a testovacia jazda | P0 / M | Existujúci jeden GPS/FGS owner; vedomý consent, server point/freshness, permissions, 401/offline/background/process death/terminal cleanup a ďalšia jazda. |
| DEMO-04 | Nová Driver história a demo zárobok; DG-03 | Driver, Backend/DB | DEMO-01; žiadne payouts | P0 / L | Jedno dokončenie → jeden autorizovaný history/earning záznam, presná cena a rozdiel gross/earning; duplicate COMPLETE, immutable ledger, paging, owner isolation a druhá jazda. |
| DEMO-05 | Customer ride detail, dokončenie a safety vstup; DG-05, CUST-09 pomoc | Customer, existujúci Backend kontrakt | Stabilný read/payment policy | P1 / M | Meno/foto/farba/rating/payment history mapping, dostupná základná pomoc, nullable legacy a duplicate/cross-owner rating testy; kontakt len cez schválený kontrakt. |
| DEMO-06 | Plánovanie a zrozumiteľné geografické údaje; DG-06, DG-07 | obe APK; Backend iba pre chýbajúci kontrakt | DEMO-02 | P1 / M | Cestná geometria, Home location/recenter, kapacita a Driver address labels; žiadna lokálna cena/ETA/earning fikcia. VIA, lat/lon, coverage, dlhé adresy a layout tests. |
| DEMO-07 | Cancel/abort policy a terminálna synchronizácia; DG-08 | obe APK, Backend/DB | Produktové pravidlá pre povolené fázy | P1 / M | Autorizovaný terminálny výsledok oboch APK, uvoľnenie kapacity, tracking/navigation cleanup; race/duplicate/ownership a ďalšia jazda. |
| DEMO-08 | Push a dostupnosť upozornení; DG-09 | Backend, obe APK | Schválený Firebase projekt a event kontrakt | P1 / M | Foreground/background/tap + stale offer, logout a denied permission; inbox iba ak potvrdený scope. Žiadne vydávanie provider HTTP accept za doručenie. |
| DEMO-09 | Customer recovery pri dočasnom výpadku; DG-10 | Customer | Session/security review | P1 / M | Zachovanie vlastného kontextu bez stale autorizácie; outage vs revocation, 401/refresh, process death a account switch testy. |
| DEMO-10 | Diagnostika a oprava crash/restart regresie; DG-12 | Backend/QA | Časová evidencia offer TTL/restartu | P1 / M | Pôvodný multi-JVM crash/fencing/expiry invariant prejde bez skip/retry alebo oslabenia assertions; až podľa príčiny zmeniť test či produkčný kód. |
| DEMO-11 | Customer Next/focus na malom displeji; DG-13 | Customer | Reprodukcia presnej focus iterácie | P1 / S | Pôvodný AccountProfile test prejde na oboch veľkostiach, s 200 % fontom, password toggle a error textom; bez náhradného kliknutia druhého poľa v teste. |
| DEMO-12 | Vizuálne doladenie a záverečné overenie; DG-11 + všetky P0 | obe APK, QA | P0 a relevantné P1 uzavreté | P2 polish; E2E je výstupná podmienka / M | Neutrálne texty/asset fallback, bounds/IME/200 % font/landscape/TalkBack; potom všetkých 14 E2E scenárov, dve APK, reálna navigácia/GPS a samostatný výslovný vizuálny súhlas. |

Samostatný reálny GoPay Sandbox Android lifecycle je P3 pre hotovostnú definíciu. Nepoužiť jeho aktiváciu ako automatickú náhradu DEMO-01. Základná history/earning je P0, denné dashboardy a wallet/payout nie sú blokery happy path.

## I. Finálny verdict a hranice

**DEMO_NOT_READY** podľa dodaného Android ↔ Android hotovostného briefu. P0 sú DG-01, DG-02, DG-03 a DG-04 v uvedenom kontrolovanom variante/prostredí. Žiadny E2E happy path nebol vyhlásený za úspešný na základe kompilácie, unit testu, testového providera alebo historického reportu.

Neoverené ostávajú live provider aktivácia, spoločné nasadenie/config, skutočné FCM doručenie, natívne guidance s pohybom, fyzický GPS/FGS/OEM/Doze, dve zariadenia počas jednej jazdy, platobné operácie, release signing/distribúcia, nasadená DB a vizuálny súhlas. Pripojený fyzický telefón nebol používaný ani aktualizovaný; jeho existujúce sessions/dáta ostali mimo auditu. Programmatické UI kontroly na izolovanom emulátore nevytvárajú fyzický ani live E2E dôkaz.

Audit prešiel runtime entry points, oba app grafy, hlavné obrazovky/ViewModely/repositories/parsery, manifesty/build gates, auth/security/pending stores, state-machine/booking/dispatch/payment/earning/tracking hranice, súvisiace migrácie, existujúce testy a relevantné D1/D2/architektonické dokumenty. Nešlo o riadok-po-riadku audit každého backend modulu, legacy webu, každej migrácie alebo všetkých build dependencies. Záver o absencii toku je založený na entry pointoch, destinations, transport allowliste a repository-wide hľadaní príslušných commands, nie iba na názve obrazovky.

**Documentation impact:** tento výslovne vyžiadaný konsolidovaný report a jeden navigačný odkaz v `docs/README.md`; vlastnícke schopnosti/activation v FEATURE_MATRIX a historické výsledky v STATUS sa neprepisujú. **Zdrojový kód, dizajn, konfigurácia, závislosti a migrácie neboli auditom zmenené.** Bez stagingu, commitu, pushu, stash/reset/clean/switch alebo implementácie opráv. Výstupy buildov/testov sú ignorované alebo mimo repozitára. Záverečná kontrola zachovania pôvodných súborov je vo F.
