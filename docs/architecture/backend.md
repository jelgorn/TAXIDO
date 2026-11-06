# Vnútorná architektúra backendu TAXIDO

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT |
| owner | Backend maintainer; vlastníci domén |
| scope | Backend moduly, application hranice, bezpečnosť, transakcie a orchestrácia |
| sources | [Java](../../backend/src/main/java/eu/taxido/backend/), [Maven](../../backend/pom.xml), [konfigurácia](../../backend/src/main/resources/application.yaml), [boundary test](../../backend/src/test/java/eu/taxido/backend/ModuleBoundaryTest.java), [dátový model](data-model.md) |
| checked_at | 2026-11-05 |
| checked_ref | 9844bf60cba50f9a59312c6e0270975f593ae263 |

## 1. Účel a baseline

Staticky preskúmaný baseline je uvedený v checked_ref na vetve dev; obsahuje prijaté DOC-03A a DOC-03B.
Backend zdroje sa v tejto úlohe nemenili. Nesúvisiaci Driver Android WIP nie je predmetom overenia.
Podľa lokálne známej origin/dev zostávajú nepushnuté dokumentačné commity 6c60174, c80a660 a 9844bf6;
remote sa v DOC-03C neobnovoval. Nejde o novú hosted CI ani runtime verifikáciu.

Tento dokument vlastní vnútornú architektúru. [Overview](overview.md) vlastní systémový kontext,
[data-model](data-model.md) konceptuálny DB model a [Flyway](../../backend/src/main/resources/db/migration) fyzické DDL.
[FEATURE_MATRIX](../FEATURE_MATRIX.md) vlastní implementáciu/aktiváciu a [STATUS](../STATUS.md#overenie) vykonané overenia.
Nižšie uvedené testy sú odkazy na definície; v DOC-03C sa nové aplikačné testy ani live integrácie nespúšťali.

## 2. Runtime a vstupné body

[TaxidoApplication](../../backend/src/main/java/eu/taxido/backend/TaxidoApplication.java) spúšťa jeden Maven/Spring Boot proces:
Java 21, Spring Boot 4.1.2 podľa pom.xml, Web MVC, Spring Security, JPA/JDBC, PostgreSQL, mail a Actuator.
Vylučuje UserDetailsServiceAutoConfiguration; auth je projektový opaque-token mechanizmus.
[IdentityConfiguration](../../backend/src/main/java/eu/taxido/backend/identity/infrastructure/IdentityConfiguration.java) poskytuje UTC Clock,
PasswordEncoder s PBKDF2, TransactionTemplate a EnableScheduling. Názov tejto konfigurácie neznamená, že scheduling patrí iba Identity.

[Runtime YAML](../../backend/src/main/resources/application.yaml) deklaruje loopback bind, vypnuté SQL init/Flyway,
Hibernate validate a open-in-view=false. Migrácie majú explicitný Maven profil; runtime používa taxido_app.
Tieto súbory nepreukazujú aktuálne nasadenie ani efektívne DB ACL.

## 3. Štýl a hranice

Ide o modulárny monolit rozdelený Java balíkmi, nie samostatnými Maven modulmi alebo mikroservismi.
Bežná cesta je api controller/DTO → application služba → vlastná repository/domain vrstva.
Infrastructure obsahuje adaptéry, konfiguráciu a workery; nie každý modul má všetky vrstvy.
Domain pravidlá existujú aj priamo v službách, SQL a triggeroch; nepredpokladá sa úplná hexagonálna izolácia.

[ModuleBoundaryTest](../../backend/src/test/java/eu/taxido/backend/ModuleBoundaryTest.java) kontroluje vybrané zakázané odkazy v zdrojovom texte
a vlastníctvo SQL. Napríklad Dispatch nemá importovať cudzie repository/domain/API vrstvy a ostatné moduly
nemajú priamo závisieť od Dispatch. Nie je to úplný formálny ani runtime dependency checker.
Globálna security konfigurácia zámerne skladá Identity filter/repository aj Pricing verejný filter.

## 4. Mapa zodpovedností

Každý odkaz na modul vedie na jeho skutočný zdrojový koreň. API podbalík je vstupom HTTP;
application služby sú hranicou aj pre vnútorné volania. Presné tabuľky a migračné referencie vlastní data-model.

| Modul / hlavné vstupy | Business a vlastnená persistence | Prístupová hranica / testové definície |
|---|---|---|
| [identity](../../backend/src/main/java/eu/taxido/backend/identity): IdentityController, WebIdentityController, PasswordResetController, GoogleAuthenticationController; IdentityService, RefreshSessionService | Účty, credentials, roly, sessions/refresh, email/reset, externá identita a OAuth ledger | Transport, live session, rate limits, provisioning. [IdentityIntegrationTest](../../backend/src/test/java/eu/taxido/backend/IdentityIntegrationTest.java), [RefreshSessionIntegrationTest](../../backend/src/test/java/eu/taxido/backend/RefreshSessionIntegrationTest.java) |
| [customers](../../backend/src/main/java/eu/taxido/backend/customers): CustomerController/CustomerService | Vlastný profil a kontaktné údaje, vstupný snapshot pre Booking | CUSTOMER a ownership. [CustomerIntegrationTest](../../backend/src/test/java/eu/taxido/backend/CustomerIntegrationTest.java) |
| [drivers](../../backend/src/main/java/eu/taxido/backend/drivers): DriverController, DriverAdministrationController, DriverLocationController; DriverService/DriverLocationService | Approval, presence, historické vehicle assignments, audit, aktuálny dispatch GPS bod | DRIVER self-service; ADMIN onboarding; eligibility sa revaliduje pri dispatchi. [DriverOnboardingIntegrationTest](../../backend/src/test/java/eu/taxido/backend/DriverOnboardingIntegrationTest.java), [DriverLocationIntegrationTest](../../backend/src/test/java/eu/taxido/backend/DriverLocationIntegrationTest.java) |
| [vehicles](../../backend/src/main/java/eu/taxido/backend/vehicles): VehicleAdministrationController/VehicleService | Vozidlá, kategória/kapacita, approval a audit | ADMIN; application zdroj vozidla pre Driver/Dispatch. [DriversVehiclesIntegrationTest](../../backend/src/test/java/eu/taxido/backend/DriversVehiclesIntegrationTest.java) |
| [fleet](../../backend/src/main/java/eu/taxido/backend/fleet): FleetController/FleetAdministrationController, FleetService | Flotily, členstvá, driver/vehicle affiliations, audit | ADMIN a scoped fleet oprávnenia podľa operácie. [FleetIntegrationTest](../../backend/src/test/java/eu/taxido/backend/FleetIntegrationTest.java) |
| [pricing](../../backend/src/main/java/eu/taxido/backend/pricing): quote, tariff administration a public ride-options API; QuoteService/TariffService | Tarify, overená trasa, serverový quote/expiry; verejný odhad nie je quote | CUSTOMER quote, ADMIN tarifa; verejný odhad má samostatnú admission. [PricingIntegrationTest](../../backend/src/test/java/eu/taxido/backend/PricingIntegrationTest.java), [RoutingQuoteIntegrationTest](../../backend/src/test/java/eu/taxido/backend/RoutingQuoteIntegrationTest.java) |
| [bookings](../../backend/src/main/java/eu/taxido/backend/bookings): BookingController/BookingService | Snapshot, stops, creation replay, stavový automat, search deadline a transition audit | CUSTOMER ownership; trusted application metódy pre Dispatch/Payments. [BookingCreationIntegrationTest](../../backend/src/test/java/eu/taxido/backend/BookingCreationIntegrationTest.java), [BookingStateIntegrationTest](../../backend/src/test/java/eu/taxido/backend/BookingStateIntegrationTest.java) |
| [dispatch](../../backend/src/main/java/eu/taxido/backend/dispatch): DriverOfferController, DriverBookingController, ADMIN dispatch/recovery API; DispatchService | Offers, capacity/release, automatická koordinácia/kvóta, fulfillment, ride GPS | Vlastný DRIVER, ADMIN alebo vlastník CUSTOMER podľa API; rezervácia/receipts. [DispatchAcceptanceIntegrationTest](../../backend/src/test/java/eu/taxido/backend/DispatchAcceptanceIntegrationTest.java), [AutomaticDispatchMultiJvmIntegrationTest](../../backend/src/test/java/eu/taxido/backend/AutomaticDispatchMultiJvmIntegrationTest.java) |
| [payments](../../backend/src/main/java/eu/taxido/backend/payments): PaymentIntentController, PaymentController, PaymentIntentRetentionController; PaymentIntentService/PaymentService | Demo intent/autorizácia, payment records/events, legacy CARD register, schválená retention | Vlastník intentu; demo ADMIN operácie a schválený cleanup. [BookingCreationIntegrationTest](../../backend/src/test/java/eu/taxido/backend/BookingCreationIntegrationTest.java), [RuntimeLeastPrivilegeIntegrationTest](../../backend/src/test/java/eu/taxido/backend/RuntimeLeastPrivilegeIntegrationTest.java) |
| [notifications](../../backend/src/main/java/eu/taxido/backend/notifications): DeviceController, PushEvents/PushDelivery | Driver device registrácie, routing ciphertext, outbox/delivery, globálny pacing | DRIVER mobile family/device context, generation a send-time kontrola ponuky. [MobilePushIntegrationTest](../../backend/src/test/java/eu/taxido/backend/MobilePushIntegrationTest.java), [FcmHttpProviderTest](../../backend/src/test/java/eu/taxido/backend/FcmHttpProviderTest.java) |

Administration, automatický dispatch, ride lifecycle a tracking nie sú ďalšie samostatné top-level domény:
administrácia je rozdelená medzi vlastníkov, ride a orchestration patria Dispatch + Bookings,
driver discovery GPS patrí Drivers. Technické korene [configuration](../../backend/src/main/java/eu/taxido/backend/configuration) a
[infrastructure](../../backend/src/main/java/eu/taxido/backend/infrastructure) obsahujú spoločné zapojenie/validáciu, nie ďalší business ledger.

## 5. Skutočné medzimodulové závislosti

Tabuľka sumarizuje pozorované Java odkazy na cudzie application hranice, nie celý call graph.

| Volajúci modul | Cudzie application moduly |
|---|---|
| Identity | žiadny z ostatných doménových modulov |
| Customers | Identity |
| Vehicles | Identity |
| Drivers | Identity, Vehicles, Fleet |
| Fleet | Identity; resource port implementujú iné moduly |
| Pricing | Identity |
| Bookings | Customers, Pricing, Identity, Payments |
| Payments | Bookings, Customers, Pricing, Identity |
| Dispatch | Bookings, Drivers, Vehicles, Fleet, Identity, Pricing, Notifications |
| Notifications | Drivers, Identity; PushOfferAccess port má implementáciu v Dispatch |

Bookings ↔ Payments je skutočná obojstranná spolupráca; application porty oddeľujú konkrétne adaptéry,
neznamená to acyklický doménový graf. [DispatchPushAccess](../../backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchPushAccess.java)
implementuje Notifications port; Notifications neimportuje Dispatch. Podobne Fleet používa resource port,
nie priamy import Drivers/Vehicles. Application vrstva sama nie je automaticky čisto doménová.

Nasledujúci diagram je zámerne vybraný orchestration pohľad; ostatné závislosti sú v tabuľke.
Prerušovaná spätná väzba znamená runtime callback cez port.

```mermaid
flowchart LR
    D[Dispatch] --> B[Bookings]
    B --> C[Customers]
    B --> P[Pricing]
    B --> M[Payments]
    M --> B
    D --> R[Drivers a Vehicles]
    D --> N[Notifications]
    N -.->|PushOfferAccess implementovaný v Dispatch| D
```

## 6. HTTP a application hranica

Autoritou API sú controllery, DTO a validácia v príslušnom api balíku; tento dokument nie je druhá API špecifikácia.
[SecurityConfiguration](../../backend/src/main/java/eu/taxido/backend/configuration/SecurityConfiguration.java) kontroluje metódu/cestu/rolu.
Služba dopĺňa aktuálnu session, ownership, scope a stav. Trusted application vstup nie je automaticky verejný endpoint.

[BookingController](../../backend/src/main/java/eu/taxido/backend/bookings/api/BookingController.java) prijíma quote/payment method a Idempotency-Key,
nie klientom určenú cenu. [BookingExceptionHandler](../../backend/src/main/java/eu/taxido/backend/bookings/api/BookingExceptionHandler.java)
mapuje doménové a validačné chyby, integrity konflikt na 409 a DB nedostupnosť na 503 s no-store.
Ostatné moduly majú vlastné handlers/error DTO; nepredpokladať jeden univerzálny error mapper.
OpenAPI producent sa týmto dokumentom nezavádza.

## 7. Security architektúra

[SecurityConfiguration](../../backend/src/main/java/eu/taxido/backend/configuration/SecurityConfiguration.java) má tri ordered chains:
verejné ride-options s vlastným filtrom, web cookie transport a zvyšný bearer transport.
Neznáme cesty sú denyAll; ADMIN matcher nie je náhradou aplikačnej autorizácie.
Stateless SecurityContext znamená absenciu servletovej session autority, nie absenciu DB sessions.

- [OpaqueTokenAuthenticationFilter](../../backend/src/main/java/eu/taxido/backend/identity/infrastructure/OpaqueTokenAuthenticationFilter.java) overuje hash opaque credential
  proti DB; odmieta nejednoznačné cookie/bearer kombinácie. DB výpadok neinterpretuje ako platné prihlásenie.
- [WebCookiePolicy](../../backend/src/main/java/eu/taxido/backend/identity/infrastructure/WebCookiePolicy.java) a
  [WebAuthenticationConfiguration](../../backend/src/main/java/eu/taxido/backend/identity/infrastructure/WebAuthenticationConfiguration.java) definujú host-only
  Secure/HttpOnly auth cookies v HTTPS režime, SameSite=Lax a samostatnú čitateľnú CSRF cookie/header.
  Development HTTP výnimka nie je produkčný bezpečnostný režim.
- Mobilná autentifikácia používa bearer access a transportovo viazaný refresh. CSRF výnimka pre overený bearer
  sa viaže na filter attribute; nie je to plošné vypnutie CSRF na každej API ceste.
- [RefreshSessionService](../../backend/src/main/java/eu/taxido/backend/identity/application/RefreshSessionService.java) zamyká účet/rodinu, spotrebuje refresh,
  revokuje starý access a vydá ďalší pár. Replay spotrebovaného credential revokuje rodinu s commitom pred generickou chybou.
  Logout/password reset majú príslušné revokačné hranice.
- [IdentityAccountAccess](../../backend/src/main/java/eu/taxido/backend/identity/application/IdentityAccountAccess.java) a doménové služby revalidujú účet/rolu
  aj po čakaní na zámky. CUSTOMER vlastní profil/quote/booking, DRIVER vlastnú ponuku a prijatú jazdu;
  fleet správa vyžaduje príslušný scope, globálne ADMIN recovery je osobitné oprávnenie.
- Google je podmienené web OIDC: [GoogleOidcFlow](../../backend/src/main/java/eu/taxido/backend/identity/infrastructure/GoogleOidcFlow.java) viaže ticket/state
  na browser a krátky DB ledger, používa PKCE a kontrolované link/unlink; nejde o mobilnú Google auth implementáciu.
- Tokenové hashe, verification HMAC a [RoutingCipher](../../backend/src/main/java/eu/taxido/backend/notifications/infrastructure/RoutingCipher.java) chránia rozdielne dáta.
  Provider secrets/šifrovací kľúč sa dodávajú konfiguráciou mimo dokumentácie; žiadny raw token, GPS payload alebo credential
  nemá byť pridaný do diagnostiky. DB least privilege a provisioning roly vlastní [data-model](data-model.md).

Testové definície hraníc: [WebAuthenticationIntegrationTest](../../backend/src/test/java/eu/taxido/backend/WebAuthenticationIntegrationTest.java),
[AndroidAuthenticationHttpIntegrationTest](../../backend/src/test/java/eu/taxido/backend/AndroidAuthenticationHttpIntegrationTest.java),
[GoogleOidcIntegrationTest](../../backend/src/test/java/eu/taxido/backend/GoogleOidcIntegrationTest.java) a RuntimeLeastPrivilegeIntegrationTest z mapy modulov.
Ide o deklarované kontroly; tento dokument netvrdí ich nové vykonanie ani live OIDC overenie.

## 8. Doménové stavy a invarianty

[BookingStateMachine](../../backend/src/main/java/eu/taxido/backend/bookings/domain/BookingStateMachine.java) povoľuje SEARCHING → ASSIGNED/CANCELLED/EXPIRED,
ASSIGNED → ARRIVED → IN_PROGRESS → COMPLETED a ADMIN recovery do ABORTED z assigned/execution stavov.
WAITING_PAYMENT enum/historický stav nie je aktívna implementovaná payment fáza.

Offer je samostatný stav: OFFERED môže skončiť DECLINED/EXPIRED/REVOKED/ACCEPTED.
Decline platí pred prijatím; nie je stornom prijatej jazdy.
Customer cancel je SEARCHING operácia; prijatá jazda sa nezaraďuje automaticky znovu do dispatchu.
Schéma baseline po V30 povoľuje najviac jednu capacity reservation na Booking vrátane RELEASED histórie.
Uvoľnenie kapacity dovolí vodičovi/vozidlu ďalší Booking, nie druhé priradenie toho istého Bookingu.

Vlastníctvo quote, jednorazový Booking z quote, snapshoty, receipts a historické uzavretia chránia spoločne
application pravidlá a DB obmedzenia. Presná FK/UNIQUE/trigger vrstva je v data-model a migráciách;
testová očakávaná hodnota sa nezamieňa za DB constraint.

## 9. Persistence, transakcie a tok A–C

Customers/Drivers/Vehicles používajú JPA; ďalšie domény explicitné JdbcTemplate repositories.
Drivers/Vehicles majú aj SQL/audit adaptéry. JPA aj JDBC sa zapájajú do existujúcich Spring transakčných hraníc.
Nie je samostatná DB/transakcia pre každý doménový modul.

| Proces / trigger | Vlastník, persistence a ochrana | Referenčný test / aktivačná hranica |
|---|---|---|
| A. Web alebo mobile login/refresh | Identity overí credentials/stav, uloží session/refresh; účet a rodina sa zamykajú pri rotácii. Email verification/reset majú vlastné rate limits a expiry | RefreshSessionIntegrationTest a HTTP testy v sekcii 7; OIDC/email sú samostatné konfiguračné cesty |
| B. POST quotes | [QuoteService](../../backend/src/main/java/eu/taxido/backend/pricing/application/QuoteService.java) má NEVER: overený routing mimo DB transakcie; potom lock/revalidácia účtu a tarify, výpočet a uloženie serverového snapshotu/expiry | RoutingQuoteIntegrationTest; vyžaduje použiteľný routing a tarifu; verejný odhad nenahrádza quote |
| C. POST bookings | [BookingService](../../backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java) má READ_COMMITTED; zamkne účet, overí request hash/replay, profil/kontakt a quote; uloží Booking/stops/CREATE audit/replay receipt. UNIQUE quote a durable receipt dopĺňajú aplikačné kontroly | BookingCreationIntegrationTest; CASH bežná cesta, nový CARD iba cez autorizovaný intent |

MANDATORY metódy Bookings/Payments spájajú súvisiace zápisy v jednej caller transakcii.
Zlyhanie deferred receipts pri commite musí zrušiť celú mutáciu; nejde o eventual consistency oddelených commitov.
Zámky FOR UPDATE, advisory locks a SKIP LOCKED majú konkrétne účely v repositories; neexistuje jeden univerzálny lock order
pre všetky operácie. Príkaz musí dodržať poradie a revalidácie svojej služby.

## 10. Dispatch a ride orchestrácia D–H

D. [AutomaticDispatchOrchestrator](../../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchOrchestrator.java) beží s NEVER.
Coordination claim má samostatnú krátku transakciu; prepare preverí business stav.
[AutomaticDispatchEvaluation](../../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchEvaluation.java) vyberá GPS kandidátov,
volá ETA mimo business DB transakcie a odovzdá ranked decision do DispatchService.
Ten pred vytvorením ponuky znovu preverí snapshot/lease/eligibility/kapacitu.
Ponuka sama kapacitu nerezervuje. [AutomaticDispatchAd02IntegrationTest](../../backend/src/test/java/eu/taxido/backend/AutomaticDispatchAd02IntegrationTest.java)
a [AutomaticOrchestrationIntegrationTest](../../backend/src/test/java/eu/taxido/backend/AutomaticOrchestrationIntegrationTest.java) pokrývajú príslušné scenáre.

```mermaid
sequenceDiagram
    participant C as Customer API
    participant B as BookingService
    participant DB as PostgreSQL
    participant W as Automatic worker
    participant E as ETA provider
    participant D as DispatchService
    C->>B: create z quote
    B->>DB: Booking, snapshot, audit, replay
    B-->>C: výsledok po transakcii
    W->>DB: due scan a fenced claim
    W->>D: prepareAutomatic
    W->>E: ETA mimo business transakcie
    E-->>W: ranked vstupy s expiry
    W->>D: createAutomaticOffer
    D->>DB: revalidácia a offer/audit/outbox v transakcii
```

Worker nájde due prácu cez DB koordináciu; diagram nepredpokladá synchrónny callback z Booking create ani message broker.
PushEvents zapisuje event idempotentne podľa offer_id; delivery fan-out vyberá vhodné device registrácie.
Zápis eventu nie je pod send enabled flagom a diagram neznamená zapnuté doručovanie.

E–F. [DispatchService.accept](../../backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java) je READ_COMMITTED:
Fleet shared kontext, účtové zámky v stabilnom poradí, Booking, eligibility Driver/Vehicle, potom ponuky a capacity kontrola.
Už ACCEPTED offer vracia existujúci receipt po overení živého vlastníctva.
Nové prijatie atómovo vytvorí rezerváciu, ACCEPTED audit, ASSIGNED Booking a revokuje konkurenčné OFFERED ponuky.
DB UNIQUE a deferred composite FK/receipts sú ďalšia obrana proti súbehu.

```mermaid
sequenceDiagram
    participant A as Driver API
    participant D as DispatchService
    participant R as Driver/Vehicle application
    participant B as BookingService
    participant DB as PostgreSQL
    A->>D: accept vlastnej ponuky
    rect rgb(240,245,248)
      Note over D,DB: Jedna READ_COMMITTED transakcia
      D->>B: lockContext / Booking lock
      D->>R: lock a revalidácia eligibility
      D->>DB: lock offers, kontrola occupied
      D->>DB: reservation + ACCEPTED offer/audit
      D->>B: assignDriver + ASSIGN audit
      D->>DB: revoke ostatných ponúk
      Note over D,DB: Commit overí aj deferred FK/receipts
    end
    D-->>A: AcceptanceView po úspešnej transakcii
```

G. Arrive/start vyžadujú vlastnú aktívnu prijatú rezerváciu a confirmed assignment.
Complete spája COMPLETED timestamp/audit s RELEASED rezerváciou a release auditom.
ADMIN abort z aktívnych assigned/execution stavov má vlastný reason/idempotency receipt a atómový release;
nie je náhradou decline ani automatickým reassignmentom.
Testy: [DriverArrivalIntegrationTest](../../backend/src/test/java/eu/taxido/backend/DriverArrivalIntegrationTest.java), [RideStartIntegrationTest](../../backend/src/test/java/eu/taxido/backend/RideStartIntegrationTest.java),
[RideCompletionIntegrationTest](../../backend/src/test/java/eu/taxido/backend/RideCompletionIntegrationTest.java), [RideRecoveryIntegrationTest](../../backend/src/test/java/eu/taxido/backend/RideRecoveryIntegrationTest.java),
[BookingReceiptIntegrityIntegrationTest](../../backend/src/test/java/eu/taxido/backend/BookingReceiptIntegrityIntegrationTest.java).

H. [DriverLocationService](../../backend/src/main/java/eu/taxido/backend/drivers/application/DriverLocationService.java) vlastní dispatch GPS, nie Customer GPS.
[RideLocationService](../../backend/src/main/java/eu/taxido/backend/dispatch/application/RideLocationService.java) prijíma bod od priradeného DRIVER,
v READ_COMMITTED transakcii zamyká účet, Booking a Driver. Následne číta a validuje aktívnu capacity rezerváciu
a znovu overuje accepted-offer receipt aj confirmed assignment; tento SELECT rezervácie nepoužíva explicitný FOR UPDATE.
Samostatne kontroluje poradie, accuracy, freshness a frekvenciu GPS bodov.
CUSTOMER iba číta bod svojej aktívnej jazdy; read overuje zdrojovú session a receipts.
Nevytvára sa história trás ani GPS zdroj od Customer. Fyzická retention je oddelená od read freshness.
Testy: DriverLocationIntegrationTest, [RideLocationIntegrationTest](../../backend/src/test/java/eu/taxido/backend/RideLocationIntegrationTest.java)
a [BookingFulfillmentIntegrationTest](../../backend/src/test/java/eu/taxido/backend/BookingFulfillmentIntegrationTest.java). Zapojenie klientského GPS/FGS nie je backend device dôkaz.

## 11. Background workers, recovery a tok I

[PushConfiguration](../../backend/src/main/java/eu/taxido/backend/notifications/infrastructure/PushConfiguration.java) oddeľuje jednovláknový pushScheduler
od jednovláknového default taskScheduler. AutomaticDispatchWorker používa navyše vlastný executor a semaphore.
Nasledujúce kľúče identifikujú podmienky v kóde, nie stav produkcie; autorita aktivácie zostáva FEATURE_MATRIX.

| Worker / trigger | Podmienka a koordinácia | Recovery / limit |
|---|---|---|
| [IdentityEmailDispatcher](../../backend/src/main/java/eu/taxido/backend/identity/infrastructure/IdentityEmailDispatcher.java), fixed delay 1 s | taxido.identity.delivery-enabled; claim email/reset/notice v krátkej DB transakcii, SMTP mimo nej | Claim zaznamená bounded retry; potvrdenie až po SMTP. Nie exactly-once doručenie |
| Identity cleanup, každú hodinu; [GoogleOidcFlow](../../backend/src/main/java/eu/taxido/backend/identity/infrastructure/GoogleOidcFlow.java) purge každú minútu | Cleanup schedulery nie sú pod email delivery flagom | Expiry okná/retention podľa data-model; OAuth ledger sa aj priebežne purguje |
| [BookingExpirationWorker](../../backend/src/main/java/eu/taxido/backend/bookings/infrastructure/BookingExpirationWorker.java) | search.worker-enabled a platná search policy; bounded batch pod BookingService | Due SEARCHING → EXPIRED s auditom; row locks/SKIP LOCKED |
| [DispatchReconciliationWorker](../../backend/src/main/java/eu/taxido/backend/dispatch/infrastructure/DispatchReconciliationWorker.java) | offers.worker-enabled; bounded offer batch | TTL/eligibility revalidácia, EXPIRED/REVOKED; nemení prijatú jazdu na novú ponuku |
| [AutomaticDispatchWorker](../../backend/src/main/java/eu/taxido/backend/dispatch/infrastructure/AutomaticDispatchWorker.java) | automatic.worker-enabled; overuje search, offers, Google ETA, expiry/reconciliation a časové budgety pri štarte | Semaphore obmedzuje rozpracované lokálne evaluácie; DB claim/lease/generation, backoff a rolling-minute quota medzi JVM |
| [PushWorker](../../backend/src/main/java/eu/taxido/backend/notifications/infrastructure/PushWorker.java) | notifications.push.enabled; named pushScheduler | Sequential processOne, DB claim/generation, pacing; bounded attempts a TTL |
| [PushRetention](../../backend/src/main/java/eu/taxido/backend/notifications/infrastructure/PushRetention.java), každú minútu | Nie je pod send enabled flagom | Bounded DB cleanup; chyba sa počíta metrikou, automaticky nezapína sending |
| [DriverLocationRetentionWorker](../../backend/src/main/java/eu/taxido/backend/drivers/infrastructure/DriverLocationRetentionWorker.java), [RideLocationRetentionWorker](../../backend/src/main/java/eu/taxido/backend/dispatch/infrastructure/RideLocationRetentionWorker.java) | Príslušné location.cleanup-enabled a cleanup-delay | Krátke transakcie, bounded SKIP LOCKED batch; presná retention v data-model |
| Payments | V module nie je scheduled payment worker | Intent create/reconcile a ADMIN demo operácie sú explicitné HTTP príkazy; V30 cleanup je schválený ADMIN batch |

I. [PaymentIntentService](../../backend/src/main/java/eu/taxido/backend/payments/application/PaymentIntentService.java) vytvorí PENDING_AUTHORIZATION intent/event,
v samostatnej transakcii prejde do UNKNOWN s claimom a durable AUTHORIZE_STARTED, zavolá demo adaptér mimo DB transakcie,
potom uloží result podľa claim identity. Úspech pred expiry umožní AUTHORIZED a následný atómový BOOKING_CREATED binding.
Booking/payment zápisy vstupujú cez MANDATORY hranice; DB kontroluje vzájomný binding aj autorizáciu.
Pri neistote GET nespúšťa nový payment pokus; explicitný reconcile POST má vlastný kľúč/rate limit a claim.
Zlyhanie bindingu nesmie vymyslieť neúspech už trvalo zapísanej autorizácie.

[PaymentService](../../backend/src/main/java/eu/taxido/backend/payments/application/PaymentService.java) obsluhuje demo record a ADMIN operácie;
jeho starší interný demo adapter sa volá v transakcii. Nezovšeobecňovať pravidlo o provider I/O mimo DB na túto cestu
ani ju považovať za hotový reálny PSP adapter.
[DemoPaymentPolicy](../../backend/src/main/java/eu/taxido/backend/payments/application/DemoPaymentPolicy.java) vyžaduje flag a profily výlučne z demo/uat/test,
pričom aspoň demo alebo uat musí byť aktívny. Samotný test profil nestačí.
Podrobnosti vlastní [payment intent lifecycle](web-payment-intent-lifecycle.md), retention vlastní data-model.

## 12. Adaptéry a tok J — push/FCM

Routing/ETA, Google Identity, SMTP a FCM sú odlišné hranice. Routing implementácie sú v
[pricing/infrastructure](../../backend/src/main/java/eu/taxido/backend/pricing/infrastructure); ETA provider v [dispatch/infrastructure](../../backend/src/main/java/eu/taxido/backend/dispatch/infrastructure).
DISABLED/stub/isolated-test cesty nepreukazujú živú integráciu. DemoPaymentAdapter je interná simulácia.

J. Dispatch publikuje cez Notifications application hranicu; [PushEvents](../../backend/src/main/java/eu/taxido/backend/notifications/application/PushEvents.java)
vlastní outbox fan-out. Device registrácia neznamená povolenie sendingu.
[PushDelivery](../../backend/src/main/java/eu/taxido/backend/notifications/application/PushDelivery.java) claimne prácu, overí family/device generation,
živého Driver a actionable offer cez port, rezervuje pacing a znovu revaliduje pred sieťovým volaním.
Claim/reserve/finish používajú oddelené REQUIRES_NEW transakcie; provider I/O neudržiava business locks.
UNKNOWN môže viesť k bounded retry v rámci TTL, preto neexistuje všeobecná exactly-once garancia.
ACCEPTED od FCM znamená prijatie providerom, nie doručenie na fyzické zariadenie.

[FcmHttpProvider](../../backend/src/main/java/eu/taxido/backend/notifications/infrastructure/FcmHttpProvider.java) používa pevný TLS FCM HTTP v1 endpoint,
ADC OAuth scope, zakázané redirects, deadline a bounded response body.
Admission synchronizuje active FutureTask; jeden worker a queue kapacity 1 pokrývajú handoff po dokončení.
Dokončenie Future a pripravenosť workera na ďalšiu úlohu sú odlišné udalosti:

- Nedokončený active pokus odmieta ďalší vstup s UNAVAILABLE.
- Dokončený nezrušený pokus povoľuje nový vstup aj pred predchádzajúcim finálnym release();
  bounded handoff queue podrží novú úlohu, kým ju môže vykonať jediný worker.
- Zrušený active pokus drží admission blokovanú do cleanupu v finally jeho run(), ktorý zavolá release().
  Aj task zrušený pred štartom musí prejsť cleanupom bez provider HTTP volania.

Provider execution zostáva ohraničená jedným workerom a handoff queue má kapacitu 1.
Jedno prijaté send vykoná nanajvýš jeden provider HTTP request; admission/handoff ho nesmie zdvojiť a adaptér nerobí interný retry.
Timeout/interruption dáva UNKNOWN, cancel zachová slot do ukončenia; preťaženie/rejection dáva UNAVAILABLE.
429 sa klasifikuje QUOTA, 5xx UNAVAILABLE; generický INVALID_ARGUMENT nesmie revokovať registráciu.
Iba explicitný UNREGISTERED výsledok vedie k príslušnej revokácii; credentials failure má samostatný cooldown.
[FcmHttpProviderTest](../../backend/src/test/java/eu/taxido/backend/FcmHttpProviderTest.java) overuje provider HTTP kontrakt,
klasifikáciu chýb a timeout správanie.
[FcmAdmissionTest](../../backend/src/test/java/eu/taxido/backend/FcmAdmissionTest.java) pokrýva sekvenčný admission,
handoff dokončenej úlohy, saturáciu kapacity, cancellation/cleanup a deterministické concurrency regresie.
Obe triedy používajú kontrolované fixtures bez reálneho Firebase; tieto odkazy neznamenajú nové vykonanie testov.

## 13. Konfigurácia a aktivácia

Základné hodnoty sú v YAML; ďalšie constraints a defaults v
[AutomaticDispatchSettings](../../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchSettings.java),
[AutomaticOrchestrationSettings](../../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticOrchestrationSettings.java),
[PushSettings](../../backend/src/main/java/eu/taxido/backend/notifications/application/PushSettings.java) a DemoPaymentPolicy.
Tieto triedy sú dôležité aj pre kľúče, ktoré nemajú explicitný riadok v základnom YAML.
Opt-in worker môže pri neplatnej kombinácii konfigurácie odmietnuť štart.

Tento text nie je druhá matica ON/OFF ani deployment runbook.
Pri zmene flagov aktualizovať owning konfiguráciu a FEATURE_MATRIX v povolenom scope;
prípadný nový vykonaný gate evidovať v STATUS s presnou revíziou.
Provider credentials, Google Console, ADC a device oprávnenia nemožno overiť z existencie beanov.

## 14. Observability a chyby

Micrometer počítadlá/timery v dispatch/push rozlišujú outcome a recovery.
Default YAML sprístupňuje iba health bez detailov; existencia MeterRegistry neznamená publikovaný metrics endpoint.
Fail-closed filter/handlers vracajú sanitizované chyby; nekopírovať raw provider exception/body do logov.
Durable DB audit/receipts dokazujú konkrétnu mutáciu, nie potvrdenie externého efektu.
Lease expiry ani HTTP timeout nedokazujú, že vzdialený provider nevykonal operáciu.

## 15. Limity a pozorovaný dlh

- Package/application konvencie a textové boundary testy nie sú úplne vynútený modulový systém.
  Obojsmerné Bookings/Payments a port callbacky treba zachovať v dependency review; všeobecný DAG sa netvrdí.
- Verejná dostupnosť nemá autoritatívny worker-health signál:
  [PublicDriverAvailability](../../backend/src/main/java/eu/taxido/backend/dispatch/application/PublicDriverAvailability.java) pri nájdenom kandidátovi vracia AVAILABILITY_UNKNOWN,
  nie garantované pridelenie. Ide o explicitný shortcut v kóde.
- Starší PaymentService má shortcut pre nevyriešenú terminálnu UNKNOWN autorizáciu;
  void/reconciliation a reálny PSP vyžadujú samostatný návrh. Táto dokumentácia ich neimplementuje.
- [Backend README](../../backend/README.md) mieša historické etapy vrátane starých tvrdení o V23/absencii payments/GPS.
  Slúži ako runbook/checkpoint podľa rozsahu; aktuálny backend opis je tu a fyzická schéma vo Flyway.
  Historické reporty sa neprepisovali.
- Nebol overený živý deployment, efektívne ACL, výkon pri produkčnom objeme, paid providers ani fyzické APK.
  Neprítomnosť takého dôkazu nie je nový aplikačný FAIL ani release GO.

## 16. Navigácia a údržba

Zmenu orchestration/security/transaction hranice premietnuť sem s odkazom na kód;
DDL a presné ERD vzťahy upravovať cez migrácie a data-model, API kontrakt cez controllery/DTO.
[Register](../README.md) priraďuje autoritu a [GOVERNANCE](../GOVERNANCE.md) lifecycle.
Pre overenie zachovať oddelenie implementácie, aktivácie, vykonaného testu a release pripravenosti.
Nový testový výsledok patrí do STATUS; historický PASS sa nepreberá ako overenie checked_ref.

## 17. TAXIDO-EARN-01: interný DEMO ledger vodiča

Rozšírenie z 6. 11. 2026 nad `70472235a79f697e645e1405962f8e64b75b093f` + necommitnuté EARN-01 zmeny;
predchádzajúce sekcie uchovávajú svoj pôvodný rozsah kontroly. Aktuálne overenie vlastní [STATUS](../STATUS.md#earn01).
[Earnings](../../backend/src/main/java/eu/taxido/backend/earnings) vlastní ledger a read API,
[V31](../../backend/src/main/resources/db/migration/V31__driver_demo_earnings_ledger.sql) jeho fyzické invarianty.
Dispatch a Payments volajú iba application hranicu EarningsService; Earnings neimportuje Dispatch ani cudzie repositories.

`DispatchService.completeRide()` po overení prijatej rezervácie, dokončení Bookingu a release receipte
volá `EarningsService.completed()` v rovnakej povinnej transakcii. Cena/metóda/mena pochádzajú z BookingPaymentAccess,
vodič/vozidlo/ponuka z prijatej rezervácie, nie z dnešného administratívneho priradenia alebo HTTP sumy.
Chyba ledgeru rollbackne COMPLETE, audit aj release. Rovnaký COMPLETE možno po oprave opakovať;
úspešný replay existujúcu položku nemení. Jazdy dokončené pri vypnutom flagu ani pred V31 sa spätne neakruujú.

`PaymentService` naďalej jediný vlastní settlement a jeho ADMIN/autorizáciu/idempotenciu.
COMPLETE nevolá settlement. Iba jeho nový `DEMO_SUCCEEDED` event vytvorí druhý ledger event
`PAYMENT_CONFIRMED_DEMO` v tej istej transakcii. UNKNOWN, DEMO_REJECTED, UNSETTLED a DEMO_AUTHORIZED
zostávajú bez potvrdenia. Zlyhanie zápisu potvrdenia rollbackne payment update/event; retry používa pôvodný kľúč.
Reálny PSP vyžaduje samostatný durable externý efekt/recovery návrh; tento ledger nič také neaktivuje.

Zárobok má stav `EARNING_RECORDED` alebo `PAYMENT_CONFIRMED_DEMO` odvodený z nemenných eventov.
COMPLETED je stav jazdy, nie finančné potvrdenie. CASH neznamená príjem hotovosti platformou;
CARD aj CASH DEMO potvrdenie je simulácia, nie prevod do banky, payout ani disponibilný zostatok.
Driver share = gross booking amount − platform commission; nejde o čistý príjem po dani alebo bankových poplatkoch.
Ledger nemení pôvodný tarifný net/VAT/gross snapshot a nepridáva daňové ani fleet payout pravidlá.

Pred použitím API musí migračná rola aplikovať V31. Aktivácia zápisu je predvolene OFF.
Vyžaduje `taxido.earnings.demo.enabled=true`, zapnutú existujúcu DemoPaymentPolicy
(výlučne `demo` alebo `uat`, voliteľne `test`, bez iných profilov) a explicitné
`taxido.earnings.demo.policy-version` a `taxido.earnings.demo.commission-rate`.
YAML mapuje `TAXIDO_EARNINGS_DEMO_ENABLED`, `TAXIDO_EARNINGS_DEMO_POLICY_VERSION`,
`TAXIDO_EARNINGS_DEMO_COMMISSION_RATE`. Sadzba nemá predvolenú hodnotu; je podiel v intervale 0..1,
najviac 8 desatinných miest. Neplatná aktivácia odmietne štart. Testy používajú výslovne syntetické sadzby.
BigDecimal zaokrúhli províziu na EUR centy HALF_UP; driver share je presný zvyšok gross.
Nemenná verzia policy sa uloží pri prvom použití; rovnaká verzia s inou sadzbou spôsobí konflikt/rollback.
Nové podmienky vyžadujú novú verziu a nemenia históriu. Obchodná sadzba nie je schválená.

| GET API | Kontrakt |
|---|---|
| `/api/v1/drivers/me/earnings/summary` | `currency`, `totalCompletedRides`, `grossRideValue`, `totalPlatformCommission`, `totalDriverEarnings`, `pendingDemoConfirmation`, `confirmedDemoEarnings` |
| `/api/v1/drivers/me/earnings?page=0&size=20` | `items`, `page`, `size`, `hasMore`; item: `earningId`, `bookingId`, `completedAt`, `paymentMethod`, `currency`, `grossAmount`, `platformCommission`, `driverEarning`, `status` |

API vyžaduje živú session, aktívnu DRIVER rolu a dnešný APPROVED profil; online/aktívne vozidlo nie sú podmienkou čítania histórie.
ADMIN nemá výnimku. Owner sa berie zo session, `driverId` query ho neprepíše, neexistuje foreign detail endpoint.
GET nič nezapisuje, všetky odpovede majú no-store a neobsahujú kontakty zákazníka.
Page je 0..10000, size 1..100, default 0/20; neplatné typy/rozsah vracajú 400.
Poradie je `completed_at DESC, id DESC`; offset stránky sa pri nových jazdách môžu posunúť.
Súhrn agreguje iba vlastné uložené zárobky, nie všetky historické COMPLETED jazdy bez ledgeru.
Prázdny účet má EUR, nulové sumy/count a prázdne items; pri GET sa účet nevytvára.
Čítanie zostáva dostupné aj pri vypnutom zápise ledgeru.
Ak bol existujúci zárobok zúčtovaný pri vypnutom zápise potvrdení, po opätovnej izolovanej aktivácii
ADMIN zopakuje pôvodný settlement príkaz s pôvodným kľúčom. PaymentService použije pôvodný nemenný úspešný
PaymentEvent a idempotentne doplní chýbajúce potvrdenie bez ďalšieho volania adaptéra. Automatický backfill sa nespúšťa.

Syntetický príklad kontraktu (nie skutočné zúčtovanie ani obchodná sadzba):

```json
{"currency":"EUR","totalCompletedRides":1,"grossRideValue":10.00,"totalPlatformCommission":1.00,"totalDriverEarnings":9.00,"pendingDemoConfirmation":9.00,"confirmedDemoEarnings":0.00}
```

```json
{"items":[{"earningId":"00000000-0000-4000-8000-000000000001","bookingId":"00000000-0000-4000-8000-000000000002","completedAt":"2026-11-06T12:00:00Z","paymentMethod":"CASH","currency":"EUR","grossAmount":10.00,"platformCommission":1.00,"driverEarning":9.00,"status":"EARNING_RECORDED"}],"page":0,"size":20,"hasMore":false}
```

Android integrácia EARN-02 zostáva mimo tejto zmeny. Schválenie komerčnej provízie, právne/daňové účtovanie,
retencia, viac mien, fleet split a reálne payouts sú samostatné business rozhodnutia.
