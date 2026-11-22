# Architektúra súčasného systému TAXIDO

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT |
| owner | Architekt; vlastníci backendu, webu a oboch Android aplikácií |
| scope | Kontext, kontajnery, zodpovednosti a komunikačné hranice implementovaného systému |
| sources | [Register autority](../README.md), [backend](../../backend/src/main/java/eu/taxido/backend), [konfigurácia](../../backend/src/main/resources/application.yaml), [matica](../FEATURE_MATRIX.md), [overenia](../STATUS.md#overenie) |
| checked_at | 2026-11-21 |
| checked_ref | 8a6a3cd8bcb59d34c8daef37125be57b137a530a + P6 documentation WIP; statická kontrola bez nových aplikačných/live behov. |
| checked_scope | CLEANUP-15: aktuálne kontajnery, CARD-only toky a commitnutý P3/P4; výsledky vlastní STATUS#cleanup-15. |

## 1. Účel a rozsah

Toto je kanonický prehľad **implementovanej architektúry**, nie nový produktový plán ani dôkaz nasadenia.
Vysvetľuje hranice systému a vedie ku kódu a tematickým referenciám. Controllery a validácia vlastnia API,
Flyway vlastní schému, [FEATURE_MATRIX](../FEATURE_MATRIX.md) implementáciu/aktiváciu a [STATUS](../STATUS.md) výsledky overení.
Prehľad nekopíruje úplné API kontrakty, DDL ani prevádzkové nastavenia.

## 2. Aktuálny implementačný baseline

Staticky kontrolovaný HEAD na `dev` je `8a6a3cd8bcb59d34c8daef37125be57b137a530a` + P6 dokumentačný WIP.
P1–P5 vrátane Customer CARD/recovery, natívneho Driver UI a opravy Full-App E2E sú lokálne commitnuté.
Presné commity, testované identity a pôvod predchádzajúcich behov drží [STATUS](../STATUS.md#cleanup-15).
Pôvodný DOC-03A opisoval `6c601749a27fc4b3fa3880c8d895140eb0614ccc` a vtedajší Driver WIP;
jeho hosted výsledky patrili merge checkoutu `c32c1da0a78bd2a347291620de3190d71e7c9e45`.
CLEANUP-15 je statická dokumentačná kontrola, bez nového aplikačného/device/live behu.

| Označenie v tomto prehľade | Význam |
|---|---|
| Implementovaný komponent | Produkčný zdroj alebo aplikačný projekt v repozitári; nasadenie a release ostávajú samostatné gates |
| Podmienená integrácia | Adaptér existuje, ale potrebuje konfiguráciu, oprávnenia a príslušný opt-in; live funkčnosť sa netvrdí |
| Lokálna/testovacia závislosť | Compose služba, izolovaná DB alebo fixture; nie dôkaz produkčnej topológie |
| Staging príklad | Verzionovaná konfigurácia bez potvrdenia, že bola nasadená |
| WIP / plán | Neoverený lokálny obsah alebo budúce rozhodnutie; nie nový aktuálny komponent |

## 3. Systémový kontext — C4 Level 1

Diagram zobrazuje TAXIDO ako jeden systém voči používateľom a externým systémom.
Prerušované provider vzťahy znamenajú podmienenú implementovanú cestu, nie potvrdenú živú službu.

```mermaid
flowchart LR
    Customer["Cestujúci"] -->|"Web alebo Customer Android"| Taxido["TAXIDO<br/>Objednávka, dispatch a priebeh jazdy"]
    Driver["Vodič"] -->|"Driver Android"| Taxido
    Operator["ADMIN alebo oprávnený člen flotily"] -->|"Autorizované API"| Taxido
    Taxido -.->|"Routing, ETA, mapy, Places, navigácia"| Google["Google geografické služby"]
    Taxido -.->|"Web OIDC"| Oidc["Google Identity"]
    Taxido -.->|"CARD autorizácia a finančné operácie; default OFF"| GoPay["GoPay v3"]
    Taxido -.->|"Driver push"| Firebase["Firebase Cloud Messaging"]
    Taxido -.->|"Overenie emailu a password reset"| Smtp["SMTP server"]
    Taxido -.->|"Alternatívny routing"| Osrm["Konfigurovaný OSRM endpoint"]
```

Google routing pre server, mapové SDK klientov a Google OIDC sú odlišné integrácie s vlastnými konfiguráciami.
GoPay je implementovaný podmienený PSP adaptér s durable lifecycle, predvolene OFF. Historické DEMO sú iba čitateľná história; diagram nepreukazuje live finančný tok.
Backendové ADMIN/fleet API neznamená existenciu samostatnej administrátorskej webovej aplikácie.

## 4. Kontajnerová architektúra — C4 Level 2

Kontajnery sú aplikácie/procesy a dátové úložisko, nie samostatne nasadzované backendové domény.
Plné šípky opisujú aplikačné hranice; prerušované šípky konfiguráciu, voliteľnú integráciu alebo príklad.

```mermaid
flowchart TB
    Browser["Prehliadač zákazníka<br/>React klient a Spring cookies"]
    CA["Customer Android APK<br/>Kotlin / Compose"]
    DA["Driver Android APK<br/>Natívny UI model / P4 commitnutý"]
    Admin["Oprávnený ADMIN / fleet API klient"]
    subgraph Server["Serverová hranica TAXIDO"]
        Next["Next.js / Node 24<br/>App Router, obsah a proxy allowlist"]
        Backend["Java 21 / Spring Boot<br/>Jeden modulárny monolit vrátane workerov"]
        DB[("PostgreSQL 17 / PostGIS<br/>Spoločná schéma taxido")]
    end
    Edge["nginx HTTPS<br/>Verzionovaný staging príklad"]
    Migration["Explicitný Flyway krok<br/>Mimo štartu aplikácie"]
    Mailpit["Mailpit<br/>Lokálny SMTP sink"]
    Geo["Google služby / OSRM<br/>Podľa konkrétneho adaptéra"]
    GoPay["GoPay v3<br/>Default OFF"]
    Fcm["Firebase Cloud Messaging<br/>Podmienené"]
    Mail["SMTP server<br/>Podmienené"]
    Browser -->|"Stránky, assets, same-origin API"| Next
    Browser -.->|"HTTPS v staging príklade"| Edge
    Edge -.->|"Všetky webové cesty"| Next
    Next -->|"Allowlist HTTP preposlania"| Backend
    CA -->|"JSON + bearer; konfigurovaný API origin"| Backend
    DA -->|"JSON + bearer; konfigurovaný API origin"| Backend
    Admin -->|"API mimo Next allowlistu"| Backend
    Backend -->|"JDBC / JPA; taxido_app"| DB
    Migration -.->|"DDL; taxido_migration"| DB
    Backend -.->|"Routing, Matrix alebo OIDC"| Geo
    Browser -.->|"Google Maps / Places"| Geo
    CA -.->|"Google Maps / Places"| Geo
    DA -.->|"Google Navigation SDK"| Geo
    Backend -.->|"Durable operácie a S2S overenie; opt-in"| GoPay
    Backend -.->|"FCM HTTP v1"| Fcm
    Fcm -.->|"Notifikácia, potom overenie cez API"| DA
    Backend -.->|"Lokálne doručovanie"| Mailpit
    Backend -.->|"Schválené SMTP doručovanie"| Mail
```

Zdroj topológie: [Next konfigurácia](../../web/next.config.ts), [Maven](../../backend/pom.xml),
[lokálny Compose](../../backend/compose.yaml), [nginx príklad](../../ops/staging/nginx-next.conf.example),
[Next service](../../ops/staging/taxido-next.service.example) a [backend service](../../ops/staging/taxido-staging.service.example).
Serverový diagram je logický model a konfiguračný príklad, nie inventár potvrdeného deploymentu.
Mobilné a ADMIN šípky nepredpokladajú priechod cez Next: ich verejný HTTPS ingress týmto nginx príkladom nie je doložený.

## 5. Prehľad backendových modulov

[Maven projekt](../../backend/pom.xml) vytvára jednu Spring Boot aplikáciu s Web MVC, Security, JPA/JDBC,
PostgreSQL, Flyway, mailom a Actuatorom. Doménové balíky nie sú mikroservisy ani samostatné Maven projekty.
Bežná cesta je controller/DTO → application služba → vlastná repository/domain vrstva.
Konfigurácie a provider adaptéry sú v `infrastructure`; konkrétne vrstvy sa medzi modulmi líšia.

| Modul v [Java strome](../../backend/src/main/java/eu/taxido/backend) | Vlastná zodpovednosť a persistence |
|---|---|
| [identity](../../backend/src/main/java/eu/taxido/backend/identity) | Účty, credentials, roly, opaque sessions/refresh rodiny, overenie emailu, reset hesla, externá identita a doručovanie |
| [customers](../../backend/src/main/java/eu/taxido/backend/customers) | Customer profil, kontaktné údaje a prístup k vlastnému profilu |
| [drivers](../../backend/src/main/java/eu/taxido/backend/drivers) | Driver profil/onboarding, presence, väzba na vozidlo a aktuálna dispatch poloha |
| [vehicles](../../backend/src/main/java/eu/taxido/backend/vehicles) | Vozidlo, schvaľovanie a audit |
| [fleet](../../backend/src/main/java/eu/taxido/backend/fleet) | Flotily, členstvo, affiliations vodičov/vozidiel a oprávnenia v scope flotily |
| [pricing](../../backend/src/main/java/eu/taxido/backend/pricing) | Tarify, serverový quote, routing a oddelené verejné odhady |
| [bookings](../../backend/src/main/java/eu/taxido/backend/bookings) | Booking snapshot, stavové prechody, idempotencia, search deadline, recovery a audit |
| [dispatch](../../backend/src/main/java/eu/taxido/backend/dispatch) | Ponuky, prijatá kapacita, koordinácia automatického dispatchu, fulfillment a aktuálna poloha jazdy |
| [payments](../../backend/src/main/java/eu/taxido/backend/payments) | Durable GoPay intent/operácie, S2S authorization/binding, receipts/observations a audit; historické DEMO reads |
| [notifications](../../backend/src/main/java/eu/taxido/backend/notifications) | Driver device registrácia, push outbox/delivery, pacing a provider hranica |

Moduly spolupracujú cez application služby/porty v tom istom JVM. Napríklad Dispatch volá Booking a Driver
application hranice; Notifications vlastní svoje SQL a cez port kontroluje použiteľnosť ponuky.
Payments a Bookings spolupracujú cez application služby/porty; nepredpokladá sa všeobecná acyklickosť všetkých závislostí.
[ModuleBoundaryTest](../../backend/src/test/java/eu/taxido/backend/ModuleBoundaryTest.java) stráži konkrétne importové a SQL hranice,
nie kompletný formálny dependency model všetkých modulov.

Worker nie je ďalšia služba: schedulery pre email, expiration, dispatch, push a retention bežia v aplikácii.
[AutomaticDispatchOrchestrator](../../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchOrchestrator.java)
oddeľuje claim, výpočet ETA mimo business transakcie a následnú revalidovanú zmenu.
[QuoteService](../../backend/src/main/java/eu/taxido/backend/pricing/application/QuoteService.java),
[PaymentIntentService](../../backend/src/main/java/eu/taxido/backend/payments/application/PaymentIntentService.java)
a [PushDelivery](../../backend/src/main/java/eu/taxido/backend/notifications/application/PushDelivery.java)
tiež oddeľujú provider I/O od DB transakcií. Nejde o všeobecný prísľub distribuovanej exactly-once delivery.

## 6. Vlastníctvo dát a persistence

Jeden PostgreSQL obsahuje spoločnú schému `taxido`. Vlastníctvo je na úrovni doménových služieb/repositories,
nie samostatnej databázy alebo DB loginu pre každý modul. Cudzie kľúče, unique constraints, triggery,
auditové receipts a aplikačné zámky spoločne chránia medzidoménové invarianty.

- [Flyway V1–V41](../../backend/src/main/resources/db/migration) sú autoritou verzionovanej schémy. Migrácie sa neprepisujú.
  [Maven profil migration](../../backend/pom.xml) spúšťa migráciu explicitne; runtime má Flyway a SQL init vypnuté a Hibernate `validate`.
- [Bootstrap](../../backend/docker/postgres/bootstrap.sql) oddeľuje vlastníka bootstrapu, `taxido_migration` a `taxido_app`.
  [V20](../../backend/src/main/resources/db/migration/V20__runtime_least_privilege.sql) zužuje runtime oprávnenia a používa
  oddelené NOLOGIN roly pre vybrané provisioning funkcie. Backend nepoužíva migračné credentials.
- JPA repositories sa používajú napríklad pre Customer/Driver/Vehicle; lifecycle a koordinácia majú aj explicitné
  [Booking SQL](../../backend/src/main/java/eu/taxido/backend/bookings/repository/BookingRepository.java)
  a [Dispatch SQL](../../backend/src/main/java/eu/taxido/backend/dispatch/repository/DispatchRepository.java) cez JdbcTemplate.
  Zmeny kapacity a booking stavu sa musia zachovať v existujúcich transakčných hraniciach.
- Identity vlastní serverové sessions/refresh a tokenové hashe. Pricing vlastní quote; Booking uchováva prijatý snapshot,
  Payments durable finančný stav a historické demo receipts, Dispatch ponuky/rezervácie. Klientská kópia týchto dát nepridáva autoritu.
- [Driver dispatch poloha V24](../../backend/src/main/resources/db/migration/V24__driver_current_location.sql) a
  [ride poloha V27](../../backend/src/main/resources/db/migration/V27__ride_current_location.sql) majú rozdielny účel.
  Ride tracking je aktuálny bod s freshness/expiry a cleanup, nie katalóg histórie trás.
- Android APK majú oddelené privátne úložiská a Keystore kľúče: [Customer session](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/security/AndroidSessionStore.kt),
  [Customer booking recovery](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/security/AndroidBookingStore.kt)
  a [Driver session](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/security/AndroidSessionStore.kt).
  Pending command/booking identity slúži recovery, nie lokálnemu potvrdeniu serverovej mutácie.

Detail ERD sa tu neudržiava paralelne s DDL. Stav skutočne nasadenej DB sa z migračných súborov neodvodzuje.

## 7. Komunikačné hranice klientov

| Klient | Implementované rozdelenie zodpovednosti | Hranica a obmedzenie |
|---|---|---|
| Next.js web | [app](../../web/src/app) vlastní App Router stránky/layout; React komponenty a [features](../../web/src/features) interakcie; [lib/api](../../web/src/lib/api) transport, validáciu odpovedí a session | Node proces obsluhuje web a presné externé rewrites na Spring. Nejde o static-only frontend ani o druhú autoritu účtov/cien. Preview je povolené iba explicitne v `next dev`; produkčný build vyžaduje backend režim. Driver stránka je marketing, nie Driver/Admin workspace. |
| Customer Android | [CustomerApplication](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/app/CustomerApplication.kt) zostavuje vlastný auth/network/repositories graf; [CustomerNavigation](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/app/CustomerNavigation.kt) a ViewModels vlastnia Compose stav | Samostatný Gradle projekt a APK `eu.taxido.customer` s debug suffixom. [MobileHttpApi](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/network/MobileHttpApi.kt) volá Spring priamo; profil → trasa/quote → GoPay card intent/Custom Tabs → serverový Booking → detail/história/recovery. [RideViewModel](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideViewModel.kt) nezapína tracking v bežnom composition roote. |
| Driver Android — commitnutý core | [TaxidoApplication](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/app/TaxidoApplication.kt), [AuthRepository](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/auth/AuthRepository.kt) a [DriverRepository](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverRepository.kt) vlastnia bootstrap/session a Driver API | Samostatný Gradle projekt a APK `eu.taxido.mobile`, debug suffix `.debug`. Presence, offers, active booking a lifecycle patria serveru. [DriverShift](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/DriverShift.kt) / FGS vlastnia vedomý štart GPS; [DriverNavigationOwner](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/navigation/DriverNavigationOwner.kt) vlastní navigačný lifecycle. SDK callback nevyvoláva ride prechod. |
| Driver Android — natívne UI / P4 | Commitnutý MainActivity pripája DriverWorkspace s vlastnými UI modelmi. AuthRepository revaliduje reláciu pri návrate; ponuky používajú monotónny čas | Jeden DriverShift/FGS owner pre GPS a samostatný NavigationOwner. Debug map renderer má release izoláciu. Push je iba impulz na autorizované čítanie; fyzická GPS, live guidance, vizuál a release zostávajú samostatné gates. |

REST/JSON cez `/api/v1` je spoločná serverová hranica. Next má allowlist, nie generický passthrough;
Android používa vlastný API origin a OkHttp bez cookie jaru. Mobilné adaptéry vyžadujú HTTPS,
okrem explicitných debug loopback/emulator výnimiek. Oba klientské auth owners rušia zastarané odpovede pri zmene identity;
mutácie sa nesmú automaticky prehrať ako bezpečné GET recovery.

## 8. Autentifikácia a bezpečnostné hranice

[SecurityConfiguration](../../backend/src/main/java/eu/taxido/backend/configuration/SecurityConfiguration.java)
rozlišuje web cookie transport, mobilný bearer transport a samostatnú verejnú ride-options hranicu.
Spring Security používa stateless HTTP security context, **ale sessions/refresh stav existuje v DB**.

- Web používa [SpringClient](../../web/src/lib/api/client.ts) a [WebSession](../../web/src/lib/api/session.ts).
  Session/refresh cookies sú podľa [WebCookiePolicy](../../backend/src/main/java/eu/taxido/backend/identity/infrastructure/WebCookiePolicy.java)
  v HTTPS režime host-only, Secure, HttpOnly a SameSite=Lax. Čitateľná CSRF cookie má iný účel;
  klient bootstrapuje CSRF a posiela príslušný header pri chránených mutáciách.
- Android [Customer auth](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/auth/AuthRepository.kt)
  a [Driver auth](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/auth/AuthRepository.kt) majú oddelenú refresh recovery.
  Access credential je v pamäti, refresh v chránenom úložisku; server viaže refresh rodiny aj na transport.
  Next nevydáva vlastné JWT a nepreberá bearer správu APK.
- Roly CUSTOMER/DRIVER/ADMIN z API a security matchery nestačia samy: application služby kontrolujú live session,
  vlastníctvo, schválenie, platnú rezerváciu a scope flotily podľa operácie. Neznáme cesty sú default-deny.
  Verejný odhad má osobitnú admission/quotu a nie je autorizovaným quote ani bookingom.
- Klientská navigácia, Google nav ETA, push signál ani lokálny pending záznam nemenia serverový stav.
  [AndroidPush](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/push/AndroidPush.kt) prijíma signál ponuky;
  otvorenie musí viesť k novému overeniu cez autorizované API. Prenos GPS má samostatné ownership/privacy pravidlá.

## 9. Hlavné systémové toky

Odkazy na testové triedy identifikujú scope existujúcich kontrol; nie nový per-feature PASS v DOC-03A.
Aktuálnu hosted evidenciu a limity drží [STATUS](../STATUS.md#overenie).

| Tok / začínajúci klient | API a doménová zodpovednosť | Persistence | Overenie / detail / limit |
|---|---|---|---|
| A. Autentifikácia — web, CA, DA | Web `/api/v1/web/auth/*`, APK `/api/v1/auth/*`; Identity overí credentials, vydá session a rotuje refresh; klient načíta `/me` | Identity účet, session, refresh rodina/credential; oddelený klientský refresh store | [Web HTTP test](../../backend/src/test/java/eu/taxido/backend/WebAuthenticationIntegrationTest.java), [Android HTTP test](../../backend/src/test/java/eu/taxido/backend/AndroidAuthenticationHttpIntegrationTest.java). [Web auth referencia](../development/web-next-auth-integration.md) je checkpoint; live OIDC má vlastný gate. |
| B. Customer booking — web a CA | Profil a `POST /api/v1/quotes`; Pricing vlastní trasu/cenu/expiry. Explicitné prijatie quote → GoPay intent/overená autorizácia → Booking; Bookings revaliduje vlastníctvo, kontakt, quote a idempotenciu | Pricing quote a Booking snapshot/stops/creation receipt/audit, nie klientom navrhnutá cena | [Booking creation test](../../backend/src/test/java/eu/taxido/backend/BookingCreationIntegrationTest.java), [Customer create test](../../mobile/customer-android/app/src/test/java/eu/taxido/customer/BookingCreateTest.kt), [T3](../FEATURE_MATRIX.md#t3). CARD ide cez tok G vrátane Customer Android durable intent/recovery; staré CASH sú iba história. |
| C. Automatický dispatch — interný worker po Customer bookingu | Worker objaví SEARCHING booking; Coordination získa claim/lease, Discovery overí Driver/vehicle/fleet/capacity/fresh GPS, ETA adaptér vypočíta kandidátov; Dispatch pod zámkami revaliduje a vytvorí SYSTEM offer. Nemá verejný orchestration trigger | Booking eligibility, automatic dispatch stav/audit/kvóta a dispatch offer/audit; ponuka sama nerezervuje prijatú kapacitu | [Multi-JVM test](../../backend/src/test/java/eu/taxido/backend/AutomaticDispatchMultiJvmIntegrationTest.java), [historický web/Driver HTTP tok](web-customer-full-ride-e2e.md). Worker, offers, search a provider potrebujú príslušnú konfiguráciu; nové jazdy vyžadujú durable autorizovaný CARD; legacy CASH nie je nový dispatch vstup. |
| D. Prijatie ponuky — DA | `GET /api/v1/drivers/me/offers`, `POST .../{offerId}/accept`; Dispatch overí live Driver ownership, aktuálnu ponuku, vozidlo a dostupnú kapacitu; volá Booking application hranicu | Jedna transakcia rezervácie kapacity, ACCEPTED/audit a ASSIGNED booking; konkurenčné ponuky sa uzavrú | [Acceptance test](../../backend/src/test/java/eu/taxido/backend/DispatchAcceptanceIntegrationTest.java), [Driver operations](../product/android-driver-operations.md). Push nezastupuje čítanie/accept a nepotvrdzuje doručenie na fyzický device. |
| E. Ride lifecycle — DA, web/CA čítajú | Driver `.../bookings/{id}/arrive`, `/start`, `/complete` → Dispatch + Bookings: ASSIGNED → ARRIVED → IN_PROGRESS → COMPLETED. ADMIN abort/recovery bolo vyradené V35; historické ABORTED zostáva čitateľné | Booking prechody a immutable audit, prijatá rezervácia a jej uvoľnenie; príslušný payment lifecycle ostáva oddelený | [Completion test](../../backend/src/test/java/eu/taxido/backend/RideCompletionIntegrationTest.java), [cross-client HTTP test](../../backend/src/test/java/eu/taxido/backend/CustomerDispatchDriverHttpLifecycleIntegrationTest.java), [T4](../FEATURE_MATRIX.md#t4). COMPLETED neznamená PAID ani vizuálny/device PASS. |
| F. Tracking — DA upload, web read; CA read core vypnutý | Dispatch GPS `PUT /drivers/me/location` vlastní Drivers. Aktívna ride poloha používa `PUT /drivers/me/bookings/{id}/location` a Customer `GET /bookings/{id}/driver-location`, všetko pod `/api/v1`; RideLocationService kontroluje assignment, session a freshness | Oddelené aktuálne Driver/ride body, čas príjmu/pozorovania a expiry; nie spoločná história GPS ani údaje v Booking DTO | [Ride location test](../../backend/src/test/java/eu/taxido/backend/RideLocationIntegrationTest.java), [privacy kontrakt](../product/i26-backend-contract.md), [Customer core](../product/i26-customer-tracking-core.md). Driver ride upload je debug/UAT opt-in, release OFF; P4 debug/UAT zapojenie je commitnuté, fyzická GPS a release nie sú schválené. |
| G. Platby — nové CARD, historické CASH/DEMO read | Capability je predvolene false. Po samostatnom opt-in GoPay worker overí autorizáciu S2S a trusted binding vytvorí Booking; COMPLETE iba frontuje CAPTURE | Durable intent, operation/outbox, observations, callbacks a immutable receipts V36–V40. Callback sám nepotvrdzuje platbu; neistá operácia sa slepo neopakuje | [Aktuálny lifecycle](web-payment-intent-lifecycle.md), [overenie a gates](../STATUS.md#cleanup-15). AUTHORIZED nie je CAPTURED; Full-App používa mock, nie live PSP. |

```mermaid
flowchart TD
    Quote["Customer explicitne prijme serverový quote"] --> Method{"Platobná metóda"}
    Method -->|"CASH"| Rejected["409 CASH_NOT_SUPPORTED"]
    Method -->|"CARD"| Capability{"Checkout capability; default OFF"}
    Capability -->|"OFF"| Disabled["Nová objednávka nedostupná"]
    Capability -->|"explicitne aktivované"| Intent["Durable intent a GoPay autorizácia"]
    Intent -->|"S2S overené AUTHORIZED"| Booking["Trusted Booking transakcia<br/>SEARCHING + snapshot + audit"]
    Booking --> Worker["Podmienene zapnutý automatický worker<br/>Claim, discovery, ETA, revalidácia"]
    Worker --> Offer["SYSTEM offer<br/>Zatiaľ bez prijatej kapacity"]
    Offer --> Accept["Driver explicitne prijme cez API"]
    Accept --> Assignment["Transakcia rezervácie a ASSIGNED"]
    Assignment --> Ride["ARRIVED → IN_PROGRESS → COMPLETED"]
```

Diagram zachytáva implementovanú CARD cestu s default-OFF checkoutom, nie celý stavový automat ani live schválenie.
Expiry, decline, cancellation, konflikty, explicitná recovery a platobné receipts zostávajú v owning službách a referenciách.

## 10. Hranice externých providerov

| Hranica | Zdroj implementácie a konfiguračná podmienka | Čo sa tým nepotvrdzuje |
|---|---|---|
| Server routing | [PricingConfiguration](../../backend/src/main/java/eu/taxido/backend/pricing/infrastructure/PricingConfiguration.java) vyberá DISABLED / GOOGLE / OSRM; versionovaný default je DISABLED | Nefunguje automaticky iba prítomnosťou Google/OSRM adaptéra; coverage, credentials a live kvalita sa overujú samostatne |
| Dispatch road ETA | [AutomaticDispatchConfiguration](../../backend/src/main/java/eu/taxido/backend/dispatch/infrastructure/AutomaticDispatchConfiguration.java), [settings](../../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchSettings.java) a [worker settings](../../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticOrchestrationSettings.java): automatika aj worker predvolene OFF | Google Routes Matrix nie je klientská navigácia; syntetický Matrix test nemeria živú premávku |
| Klientské mapy/Places/nav | [Web map config](../../web/src/features/route/map-config.ts), Customer [composition root](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/app/CustomerApplication.kt), [Driver Google adaptér](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/navigation/google/GoogleDriverNavigationEngine.kt) | Inicializácia SDK, existencia kľúča alebo viewportu nie je live guidance ani fyzická GPS verifikácia |
| Google OIDC | [GoogleOidcConfiguration](../../backend/src/main/java/eu/taxido/backend/identity/infrastructure/GoogleOidcConfiguration.java) a Identity web API; versionovane vypnuté | Webová federácia nie je dôkaz Android Google loginu ani správne nasadeného callbacku |
| FCM | [PushConfiguration](../../backend/src/main/java/eu/taxido/backend/notifications/infrastructure/PushConfiguration.java), [FcmHttpProvider](../../backend/src/main/java/eu/taxido/backend/notifications/infrastructure/FcmHttpProvider.java), Driver AndroidPush; serverové registration/send defaults OFF | Provider acceptance nie je doručenie/otvorenie. Registrácia, prostredie/APK identita a oprávnenia musia súhlasiť; Customer push sa nepredpokladá |
| SMTP | [IdentityEmailDispatcher](../../backend/src/main/java/eu/taxido/backend/identity/infrastructure/IdentityEmailDispatcher.java): doručovanie predvolene OFF; claim/queue commit pred SMTP | Mailpit je lokálny sink bez relaya, nie živá doručiteľnosť |
| GoPay v3 HTTP klient | [GoPayConfiguration](../../backend/src/main/java/eu/taxido/backend/payments/infrastructure/GoPayConfiguration.java), [GoPayPaymentGateway](../../backend/src/main/java/eu/taxido/backend/payments/infrastructure/GoPayPaymentGateway.java) | Implementovaný durable checkout/worker/callback, predvolene OFF. Fixné Sandbox/Production URL a oddelené credentials; historické V40 A nie je aktuálny V41 runtime ani produkčná aktivácia. |

Aktivačné stavy vlastní matica; uvedené defaults sú iba hranice interpretácie diagramov, nie hodnoty nasadeného env.
Serverové secrets sa neprenášajú do klientskych mapových konfigurácií. Súkromné env ani provider účty neboli kontrolované.

## 11. Runtime a deployment

- [Lokálny Compose](../../backend/compose.yaml) obsahuje PostgreSQL 17.11 a Mailpit, s loopback portmi a DB volume.
  Neobsahuje automatický deployment backendu/Next. Java a Node sa spúšťajú samostatne; bežné lokálne hranice sú 8081 a 3001.
- [Staging konfigurácia](../../ops/staging/application-staging.properties) zachováva loopback Spring, explicitnú migráciu,
  DB validation a obmedzený health endpoint. Systemd príklady oddeľujú backend a Node používateľa/proces.
  [Next HTTPS runbook](../development/web-next-https-deployment-gate.md) vlastní webový TLS/proxy postup.
- nginx-next príklad posiela **aj `/api` cez Next allowlist**, nie priamo na ľubovoľný Spring endpoint.
  Je to webová ingress konfigurácia. Produkčné routovanie natívnych Driver/Admin API, TLS, forwarding a dostupnosť
  pre fyzické telefóny musia dostať vlastné potvrdenie; tento prehľad neprehlasuje verejný Spring port.
- [Backend CI](../../.github/workflows/backend-ci.yml) overuje Java/Maven, Linux Docker/Testcontainers a sanitizáciu reportov;
  [Frontend CI](../../.github/workflows/frontend-ci.yml) Node, typecheck, lint, unit/navigation testy a backend-enabled build.
  PR do `main` a manuálny dispatch sú odlišné udalosti; postup vlastní [Git workflow](../development/workflow.md).
  CI neobsahuje deployment ani automatický fyzický Android/live-provider gate.
- Testcontainers DB, routing/Matrix/FCM/GoPay loopback fixtures a historický testový demo adapter sú rozlíšené testovacie alebo simulačné vstupy.
  Historický HTTPS customer tok používa reálne Spring/PostgreSQL vrstvy so syntetickými providermi a Driver HTTP klientom;
  nie je náhradou dvoch fyzických APK. V DOC-03A sa tieto služby ani fixtures nespúšťali.

## 12. Známe limity a otvorené rozhodnutia

- Driver P4 UI/resource zapojenie je commitnuté; predchádzajúce overenia majú identity v STATUS. Customer tracking reader existuje,
  ale bežný composition root ho nezapína; Driver ride tracking je debug/UAT opt-in s release OFF.
- Stav nasadenia, verejný mobilný ingress, živí provideri, fyzické zariadenia, vizuálny súhlas a release GO
  sa nedajú odvodiť zo zdrojových adaptérov ani z hosted backend/web PASS. Ich gate vlastní STATUS.
- Live PSP a Customer push sa z GoPay/mock E2E a Driver push implementácie nesmú domyslieť.
  [Produktové rozhodnutie](../product/mobile-product-architecture.md) drží KMP/iOS ON HOLD;
  [navigation boundary](../product/navigation-provider-boundary.md) opisuje rozhranie, nie hotovú alternatívu Google.
- OpenAPI producent zostáva samostatná téma. ADR register vlastní index a konceptuálny ERD dátový model; nejde o generovaný API/DDL katalóg.
  Tento dokument zavádza iba systémový context/container prehľad. Historický [target architecture](../migration/target-architecture.md)
  zostáva pôvodným návrhom; staršie tvrdenia o Vite, CASH-only dispatch alebo starom staging webe nie sú zdrojom dnešnej topológie.

## 13. Navigácia k autoritatívnym zdrojom

| Otázka | Vlastník odpovede |
|---|---|
| Kontext a kontajnery systému | Tento prehľad; autoritu jednotlivých domén naďalej prideľuje [index](../README.md) |
| Implementácia / aktivácia / zdrojové toky | [FEATURE_MATRIX](../FEATURE_MATRIX.md), potom owning zdroje; jej historické CI ID sa nezamieňajú za nové výsledky |
| Presne čo, kde a na ktorom SHA prešlo | [STATUS](../STATUS.md#overenie); nový dokumentačný HEAD nie je automaticky testovaný checkout |
| API, bezpečnosť a DB | [Java controllery/služby](../../backend/src/main/java/eu/taxido/backend), [SecurityConfiguration](../../backend/src/main/java/eu/taxido/backend/configuration/SecurityConfiguration.java), [Flyway](../../backend/src/main/resources/db/migration) |
| Podrobné klientské a business toky | [T1–T6](../FEATURE_MATRIX.md#t1), [web lifecycle](web-booking-lifecycle.md), [payment intent lifecycle](web-payment-intent-lifecycle.md), [tracking privacy](../product/i26-backend-contract.md), [navigation boundary](../product/navigation-provider-boundary.md) |
| Spustenie a prevádzka | [Backend README](../../backend/README.md), [web README](../../web/README.md), [Customer foundation](../product/android-customer-foundation.md), [Driver operations](../product/android-driver-operations.md), [Next HTTPS runbook](../development/web-next-https-deployment-gate.md); rešpektovať ich checkpointy a limity |
| Pravidlá aktualizácie / rozhodnutí | [GOVERNANCE](../GOVERNANCE.md), [AGENTS](../../AGENTS.md); pri zmene hranice aktualizovať tento prehľad, pri zmene API/DDL owning zdroj, pri novom výsledku STATUS |
