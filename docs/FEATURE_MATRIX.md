# Matica schopností TAXIDO

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT |
| owner | Vlastníci komponentov; koordinuje maintainer repozitára |
| scope | Implementačný rozsah, aktivácia a navigácia cez backend, DB a tri klienty |
| sources | [Register autority](README.md), [evidence register](STATUS.md#overenie), [backend zdroje](../backend/src/main/java/eu/taxido/backend), [migrácie](../backend/src/main/resources/db/migration), [web](../web/src), [Customer](../mobile/customer-android), [Driver](../mobile/driver-android) |
| checked_at | 2026-11-07 |
| checked_ref | 1e1e64ed5bcf5fdd4039770bedb703801e4fb52a + WIP DRV-LOCATION-UX-01; historické overenia zachovávajú vlastnú revíziu |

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
nemá testovanú revíziu. CI-BE je zlyhaný celkový beh, nie per-feature PASS. Historický H-05C má
priznané obmedzenie provenance a nenahrádza nové overenie HEAD. Počty testov sa nekopírujú do matice.

## Schopnosti

| ID / funkčný rozsah | Komponenty / zodpovedná rola | Implementácia | Aktivácia | Overenie a provider/device gate | Kanonická navigácia / obmedzenie |
|---|---|---|---|---|---|
| AUTH-01: password auth, session/refresh/logout a autorizácia | BE, DB, WEB, CA, DA; Backend a vlastníci klientov | IMPLEMENTED | ON | S; CI-WEB unit/build; CI-BE celkovo FAIL; aktuálny DA WIP N | [T1](#t1). Scope sú existujúce transporty: cookie/CSRF na webe, bearer v APK; fyzické/device a súčasný WIP nie sú overené. |
| AUTH-02: serverová/webová Google OIDC integrácia | BE, DB, WEB; Backend/Web | IMPLEMENTED | OPT_IN | S; live provider N | [Google authentication](product/google-authentication.md), [Google controller](../backend/src/main/java/eu/taxido/backend/identity/api/GoogleAuthenticationController.java), [runtime default](../backend/src/main/resources/application.yaml). Nepotvrdzuje Android Google login ani živý callback. |
| PROFILE-01: vlastný Customer profil | BE, DB, WEB, CA; Backend/Web/Customer | IMPLEMENTED | ON | S; CI-WEB unit/build; live/device N | [T2](#t2). Scope je existujúci GET/create/patch; Driver osobné doklady/onboarding nie sú tento kontrakt. |
| QUOTE-01: trasa a autorizovaný server quote | BE, DB, WEB, CA; Backend/pricing a klienti | IMPLEMENTED | OPT_IN | S; H-05C používa syntetický routing; live Google/GPS N | [T2](#t2). Vyžaduje routing/coverage/tarifu; klient nepočíta cenu. |
| QUOTE-02: anonymné ride-options odhady | BE, DB čítanie, WEB; Backend/Web | IMPLEMENTED | OFF | S; CI-WEB unit/build; produkčný proxy/quota a live provider gate neuzavretý | [Public pricing referencia](architecture/anonymous-pricing-and-availability.md), [service](../backend/src/main/java/eu/taxido/backend/pricing/application/PublicRideOptionsService.java), [default flag](../backend/src/main/resources/application.yaml). Odhad nie je autorizovaný quote ani booking. |
| BOOKING-01: CASH create, durable recovery, detail/list/cancel | BE, DB, WEB, CA; Backend a Customer klienti | IMPLEMENTED | ON | S; CI-WEB unit/build; H-05C; aktuálne cross-app/device N | [T3](#t3). Scope je existujúci lifecycle; routing a ďalšie závislosti vyžadujú konfiguráciu; CASH nie je PAID. |
| DRIVER-01: profil/priradenie, presence, offers a ARRIVE/START/COMPLETE/recovery | BE, DB, DA; Backend/Driver | PARTIAL | OPT_IN | S pre baseline/core; CI-BE celkovo FAIL; H-05C dokazuje Driver HTTP, aktuálny DA WIP/device N | [T4](#t4). Core existuje; stav aktuálnej WIP prezentácie je UNKNOWN. Offers/dispatch potrebujú flags; aktuálny Next web nie je pôvodný Driver web. |
| DISPATCH-01: automatické sekvenčné SYSTEM offers a capacity | BE, DB, DA; Backend/dispatch | IMPLEMENTED | OFF | S; H-05C scheduled worker so simulovaným Matrix; live ETA/provider N | [T4](#t4). Scope je AD03 koordinácia; default-off, bounded rollout; eligibility zahŕňa CASH aj durable autorizovaný CARD. |
| PAYMENT-01: interné demo CASH/CARD intents a settlement | BE, DB, WEB; Backend/payments, Web | IMPLEMENTED | OPT_IN | S; H-05C; CI-BE celkovo FAIL; reálne peniaze NOT_APPLICABLE | [T5](#t5). Výhradne demo scope, CARD intent pred bookingom; CA/DA kartová platba nie je súčasťou tohto scope. |
| PAYMENT-02: reálny PSP, SCA/webhook/refund a účtovné potvrdenie | BE/DB/klienti podľa budúceho kontraktu; produkt/payments | UNSUPPORTED | NOT_APPLICABLE | S; provider overenie N | [Hranica demo platieb](architecture/web-customer-full-ride-e2e.md). Demo settlement ani CASH metóda nie sú reálne prijatie peňazí. |
| TAXIDO-EARN-01: nemenný Driver DEMO earnings ledger a owner read API | BE, DB; Backend/payments | IMPLEMENTED | OFF | [EARN-01](STATUS.md#earn01); reálne peniaze NOT_APPLICABLE; Android integrácia N | [Kontrakt a aktivácia](architecture/backend.md#17-taxido-earn-01-interný-demo-ledger-vodiča), [V31](../backend/src/main/resources/db/migration/V31__driver_demo_earnings_ledger.sql). Explicitná verzia/sadzba, izolované demo/uat; COMPLETE a potvrdenie platby sú oddelené. |
| TAXIDO-EARN-02: Driver Android čítanie DEMO zárobkov | DA; Driver/Backend maintainer | IMPLEMENTED | Server podľa EARN-01 | [EARN-02](STATUS.md#earn02) | [Driver README](../mobile/driver-android/README.md#zárobky). Owner bearer API, explicitná obnova a stránkovanie. |
| TAXIDO-DEMO-01: Customer Web → Driver APK → DEMO ledger v spoločnom lokálnom prostredí | WEB, DA, BE, DB; vlastníci klientov/Backend | IMPLEMENTED | OPT_IN, iba izolovaný fixture | [DEMO-01](STATUS.md#demo01); CASH/CARD cez skutočný browser aj APK; živé/fyzické gates NOT_RUN | [Spustenie, manuálna jazda, ADMIN zúčtovanie a zastavenie](demo/README.md#demo-01-customer-web-a-driver-apk-v-jednom-prostredí). Jedna Spring/PostgreSQL inštancia, AD03 SYSTEM ponuka, syntetické GPS/routing/Matrix a explicitná DEMO policy. Produkčné defaults sa nemenia. |
| TAXIDO-LOCAL-DEMO-DB-01: perzistentné lokálne demo pre manuálne testovanie | WEB, DA, BE, DB; maintainer repozitára | IMPLEMENTED | OPT_IN, lokálny Compose | [Overenie perzistencie](STATUS.md#local-demo-db-01) | [START, STOP, Inspect a RESET](demo/README.md#perzistentné-lokálne-demo). PostgreSQL 17.11/V31 na samostatnom named volume, autorizované provisioning API a výslovné potvrdenie RESET. |
| TAXIDO-GOOGLE-01: adresný výber, Google road geometry a Driver HOME mapa | WEB, BE, DA; Web/Backend/Driver maintainers | IMPLEMENTED; web Maps/Places/Routes live overené, Android ride workflow overený bez navigácie | OFF default; explicitný lokálny opt-in s credentials | [GOOGLE-01](STATUS.md#google01), [LIVE WEB](STATUS.md#google01-live-web), [Web → APK CASH](STATUS.md#google-demo02); Android Navigation/device/visual gates oddelené | [Web](product/google-maps-integration.md), [Routes](product/google-routes-pricing.md), [Navigation SDK](product/google-navigation-integration.md), [aktivácia](demo/README.md#voliteľný-google-režim-taxido-google-01). Serverová cena a existujúci lifecycle; emulované GPS, lokálne DEMO sadzby a syntetický Matrix. |
| TRACK-01: autorizovaná ride location API a web zobrazenie | BE, DB, WEB; Backend/Web | IMPLEMENTED | OPT_IN | S; H-05C syntetický Driver HTTP upload; live Maps/fyzický GPS N | [T6](#t6). Scope sú read/write a web text/map; foreground opt-in, ownership/expiry; mapa navyše potrebuje Google konfiguráciu. |
| TRACK-02: Customer Android tracking tok | BE, DB, CA; Customer/Backend | PARTIAL | OFF | S; testové definície existujú, aktuálny device/live N | [T6](#t6), [core kontrakt](product/i26-customer-tracking-core.md). Čítací core existuje, produkčný renderer/aktivácia chýba; predvolený RideViewModel tracking nezapína. |
| TRACK-03: Driver upload polohy aktívnej jazdy v debug/UAT | BE, DB, DA; Driver/Backend | PARTIAL | OPT_IN | S; [historický integračný gate](product/i26-live-integration-gate.md); aktuálny WIP/fyzický gate N | [T6](#t6), [build flags](../mobile/driver-android/app/build.gradle.kts). Core existuje, aktuálne WIP zapojenie UNKNOWN; release OFF. Nezamieňať s AD01 dispatch location. |
| LOCATION-01: Driver dispatch GPS a user-started shift FGS | BE, DB, DA; Driver/Backend | IMPLEMENTED; DRV-LOCATION-UX-01 unified setup a shift lifecycle | Explicitný ONLINE, presná poloha; customer sharing voliteľné, ride feature gate zachovaný | [UX overenie](STATUS.md#drv-location-ux01); fyzické GPS/OEM/screen-off samostatné gates | [AD01](product/driver-location-foundation.md), [MD02 service](product/android-driver-shift-service.md), [ADR-001](architecture/adr-001-driver-shift-location.md), [location owner](../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location), [V24](../backend/src/main/resources/db/migration/V24__driver_current_location.sql). Jeden owner/FGS; acknowledgement nie je aktívny GPS ticket ani OS grant. |
| NAV-01: integrovaná Driver Google Navigation hranica | DA; Driver maintainer | IMPLEMENTED | OPT_IN | S; [historická fake/SDK evidencia](product/android-navigation-evidence/README.md); aktuálny live/device N | [Navigation owner](../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/navigation/DriverNavigationOwner.kt), [provider boundary](product/navigation-provider-boundary.md). Scope je natívny adaptér/owner; SDK init nie je route/guidance PASS a nemení serverové ride prechody. |
| PUSH-01: Driver device registration, outbox a push transport | BE, DB, DA; Backend/Driver | IMPLEMENTED | OFF | S; CI-BE obsahuje FCM failure; [historická evidencia](product/mobile-push-evidence/README.md); live doručenie/fyzický device N | [Push delivery](product/mobile-push-delivery.md), [device API](../backend/src/main/java/eu/taxido/backend/notifications/api/DeviceController.java), [V26](../backend/src/main/resources/db/migration/V26__mobile_device_registration_and_push_outbox.sql). Scope je MD01 transport; Customer push nie je potvrdený týmto riadkom. |
| DELIVERY-01: produkčné support/recruitment podania | WEB a budúci server kontrakt; produkt/Web | UNSUPPORTED | NOT_APPLICABLE | S; vykonané doručenie N | [Web completeness hranice](architecture/web-production-completeness.md). Prototyp formulára nie je doručená správa. |
| PLATFORM-01: KMP/iOS | Budúci mobilný scope; produktový vlastník | PLANNED | NOT_APPLICABLE | S; testovaná implementácia neexistuje | [Produktové rozhodnutie](product/mobile-product-architecture.md). ON HOLD; nevytvára závislosť dnešných dvoch Android projektov. |

## Navigácia podstatných tokov

Nasledujúce odkazy vedú na existujúce súbory alebo úzke adresáre; schémy sa sem nekopírujú.
Odkazy na Driver core nepreukazujú funkčnosť aktuálnej necommitnutej prezentačnej vrstvy.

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

<a id="t4"></a>
### T4: Automatický dispatch a Driver lifecycle

[Customer booking](#t3) → [Booking discovery/eligibility](../backend/src/main/java/eu/taxido/backend/bookings/repository/BookingRepository.java)
→ [AutomaticDispatchOrchestrator](../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchOrchestrator.java)
→ [AutomaticDispatchRepository](../backend/src/main/java/eu/taxido/backend/dispatch/repository/AutomaticDispatchRepository.java), [V25](../backend/src/main/resources/db/migration/V25__automatic_dispatch_coordination.sql).
Ponuku číta [DriverRepository](../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverRepository.kt);
[Driver offer API](../backend/src/main/java/eu/taxido/backend/dispatch/api/DriverOfferController.java) a [Driver booking API](../backend/src/main/java/eu/taxido/backend/dispatch/api/DriverBookingController.java)
→ [DispatchService](../backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java) a [BookingService](../backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java)
→ [DispatchRepository](../backend/src/main/java/eu/taxido/backend/dispatch/repository/DispatchRepository.java), [V13 capacity](../backend/src/main/resources/db/migration/V13__atomic_dispatch_acceptance.sql) a ďalšie lifecycle migrácie
→ [multi-JVM test](../backend/src/test/java/eu/taxido/backend/AutomaticDispatchMultiJvmIntegrationTest.java), [Driver HTTP lifecycle test](../backend/src/test/java/eu/taxido/backend/CustomerDispatchDriverHttpLifecycleIntegrationTest.java), [Driver command test](../mobile/driver-android/app/src/test/java/eu/taxido/mobile/ActiveRideCommandsTest.kt).
Lokálny ADMIN dispatch je samostatný fallback; nepreukazuje automatické SYSTEM vytvorenie ponuky.

<a id="t5"></a>
### T5: Demo payment intent pred CARD bookingom

[Web payment intent adaptér](../web/src/lib/api/payment-intents.ts)
→ [PaymentIntentController](../backend/src/main/java/eu/taxido/backend/payments/api/PaymentIntentController.java)
→ [PaymentIntentService](../backend/src/main/java/eu/taxido/backend/payments/application/PaymentIntentService.java), [DemoPaymentPolicy](../backend/src/main/java/eu/taxido/backend/payments/application/DemoPaymentPolicy.java) a autorizovaná [BookingService](../backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java)
→ [PaymentIntentRepository](../backend/src/main/java/eu/taxido/backend/payments/repository/PaymentIntentRepository.java), [V28](../backend/src/main/resources/db/migration/V28__demo_payments.sql), [V29](../backend/src/main/resources/db/migration/V29__payment_intents_before_booking.sql), [V30](../backend/src/main/resources/db/migration/V30__bounded_demo_intent_retention.sql)
→ [policy test](../backend/src/test/java/eu/taxido/backend/DemoPaymentPolicyTest.java), [Booking integrity test](../backend/src/test/java/eu/taxido/backend/BookingReceiptIntegrityIntegrationTest.java), [web intent test](../web/tests/payment-intents.test.ts), [historický HTTPS tok](architecture/web-customer-full-ride-e2e.md).
Kanonickú sémantiku vlastní [intent lifecycle](architecture/web-payment-intent-lifecycle.md). Žiadny reálny PSP sa tým nevyhlasuje za implementovaný.

<a id="t6"></a>
### T6: Poloha aktívnej jazdy

[Driver RideTracking](../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/RideTracking.kt)
→ [RideLocationController](../backend/src/main/java/eu/taxido/backend/dispatch/api/RideLocationController.java)
→ [RideLocationService](../backend/src/main/java/eu/taxido/backend/dispatch/application/RideLocationService.java)
→ [RideLocationRepository](../backend/src/main/java/eu/taxido/backend/dispatch/repository/RideLocationRepository.java), [V27](../backend/src/main/resources/db/migration/V27__ride_current_location.sql)
→ [web reader](../web/src/lib/api/driver-location.ts) / neaktivovaný [Customer core](../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/CustomerTracking.kt)
→ [server integration test](../backend/src/test/java/eu/taxido/backend/RideLocationIntegrationTest.java), [web test](../web/tests/driver-location.test.ts), [Customer test](../mobile/customer-android/app/src/test/java/eu/taxido/customer/CustomerTrackingTest.kt), [Driver tracking test](../mobile/driver-android/app/src/test/java/eu/taxido/mobile/RideTrackingTest.kt).
[API/privacy](product/i26-backend-contract.md) určuje význam read/write hraníc; klientsky opt-in nesmie obísť serverovú autorizáciu a expiry.

## Údržba

Vlastník mení riadok spolu so zmenou schopnosti, kontraktu, aktivačnej hranice alebo relevantného dôkazu.
Nová revízia bez nového behu nezíska automaticky starý PASS. Nový výsledok sa registruje v STATUS
a sem sa pridá odkaz; schémy, výsledkové počty a changelog sa neduplikujú.
Rozšírenie scope potrebuje vlastné dôkazy, nie iba premenovanie PARTIAL na IMPLEMENTED.
