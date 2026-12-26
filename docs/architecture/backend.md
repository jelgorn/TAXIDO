# Vnútorná architektúra backendu TAXIDO

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT |
| owner | Backend maintainer; vlastníci domén |
| scope | Backend moduly, application hranice, bezpečnosť, transakcie a orchestrácia |
| sources | [Java](../../backend/src/main/java/eu/taxido/backend), [Maven](../../backend/pom.xml), [konfigurácia](../../backend/src/main/resources/application.yaml), [boundary test](../../backend/src/test/java/eu/taxido/backend/ModuleBoundaryTest.java), [dátový model](data-model.md) |

## API-02 — Kompatibilita REST a realtime

RT-02A pridáva explicitný bootstrap a reconciliation pod `active-v2`. Pôvodný bootstrap a SSE envelope v1 zachovávajú svoj kontrakt. Aktívny stav, historyAction, pravidlá pre uloženie kurzora a REST históriu určuje [ADR-005](adr-005-transactional-realtime.md#rt-02a--aktívny-snapshot-pre-54-a-55).

### REST a rollout N/N-1

- **N** je kandidát na nasadenie. **N-1** je bezprostredne predchádzajúca verzia každého klienta
  a backendu, ktorú maintainer výslovne podporuje v danom rolloute. Zaznamenaj SHA, verziu artefaktu
  a dôkaz o distribúcii alebo schválení. CI artefakt ani posledný commit na `main` sám neurčuje podporu.
  Pre technický DEMO gate vlastník schválil spoločný historický baseline H
  `efcf4eb45016f31f7bd5796c3ce76383256c3787`. Over pre každý klientsky typ H → H,
  H → N, N → N a rollback N → H. Distribúcia, podpora release verzií a povolenie aditívneho
  rollout-u majú samostatné dôkazy v [STATUS](../STATUS.md).
- REST reader validuje povinné hodnoty, explicitnú nullability, typy, jednotky, menu, korelácie,
  timestampy a bezpečnostné predpoklady. Odpoveď premietne do známych polí. Nové nepovinné polia,
  vnorené metadáta a iné poradie členov sú kompatibilné v otvorenej projekcii iba po overení
  všetkých podporovaných readerov. Unknown hodnoty sa neprenášajú do stavu, logov, UI ani úložiska.
  Nepovinné pole nesmie byť podmienkou existujúceho toku pri rollbacku.
  Kontrolované REST readery odmietajú opakovaný názov člena pred validáciou povinných polí.
- Uzavreté kontrakty zahŕňajú verziované perzistentné snapshoty, recovery markery
  a úzke GPS projekcie/receipts s presným tvarom. Historický H vyžaduje presné
  kľúče aj pri Driver ride history a DEMO/Sandbox earnings
  vrátane vnorených polí. Tieto REST odpovede si zachovávajú pôvodný tvar pre historické readery.
  Producer Driver histórie a zárobkov vynecháva kontakt a telefón zákazníka pred serializáciou.
  Bezpečnostné pravidlá backendu pre requesty platia samostatne vrátane zákazu nedefinovaných
  polí, falošných enum hodnôt a implicitných konverzií číselných a booleovských vstupov.
- Zmena povinného poľa, typu, nullability, presnosti, meny, jednotiek, identity, vlastníctva,
  významu stavu alebo recovery error code je breaking. Nová enum hodnota je breaking pre
  reader bez bezpečnej behaviorálnej vetvy. Existujúci Customer stav UNKNOWN je iba neakčný
  stav zobrazenia. Neznámy stav nemôže potvrdiť platbu, jazdu, ponuku ani predĺžiť readiness lease.
- Pred breaking zmenou zaznamenaj dôvod a dotknuté toky, publikuj opt-in kontrakt alebo
  zachovaj pôvodnú projekciu, over staré aj nové klienty a obe strany backend rollout/rollbacku.
  Až po potvrdení migrácie a ukončení podpory N-1 možno starý tvar vyradiť. Ak podporu alebo
  kompatibilitu nevieme preukázať, odlož nové polia na problémových endpointoch. API-02 ponecháva
  existujúci výstup backendu. #32 (TXD-015) si ponecháva finančné hranice, lock order, rollback a
  idempotentný replay. #30 (TXD-008) si ponecháva presný ingress allowlist a default deny.
- Pri rollbacku vypni SSE pred zmenou producenta a ponechaj autorizované REST čítania a commands.
  Nevymazávaj durable recovery marker a neopakuj mutáciu po neplatnej alebo stratenej odpovedi.
  Existujúce session, CSRF, bearer, consent, ownership, idempotency a FINOPS pravidlá platia
  rovnako počas rollout aj rollbacku.

### Realtime kontrakt a historický fixture API-02

REST wire zmluva, verzia event envelope, verzia payloadu daného typu, formát uloženého doménového
snapshotu a vydanie aplikácie sú samostatné osi. `schemaVersion` je verzia envelope. Ak typ
vyžaduje samostatný verzovaný payload, RT-01 určí jeho verziu a podporované kombinácie.
Poradové číslo business zmeny vyjadruje `aggregateRevision`. Cursor je nepriehľadný údaj doručenia.

Historický API-02 [fixture](../../contracts/fixtures/realtime/booking-changed.json) má identitu `eventId`,
`eventType`, `schemaVersion`, `aggregateId`, `aggregateRevision`, `recipient`, `cursor`,
`expiresAt` a `payload`. Reprezentuje bezpečný pokyn na opätovné autorizované čítanie rezervácie.
Aktuálny RT-01 katalóg a pravidlá verzie v1 vlastní [ADR-005](adr-005-transactional-realtime.md).
[V1 fixture](../../contracts/fixtures/realtime/v1-booking-changed.json) dopĺňa `aggregateType` a
`occurredAt`, používa `payload.snapshotId` a ponecháva recipient scope na serveri.
Pri aplikovaní sa vyžaduje overený účet/rola, aktuálna session epocha, scope rezervácie a povolenie
na daný údaj vrátane consentu, ak je potrebný. PII, prihlasovacie údaje a neznámy payload sa
nepublikujú ani nelogujú. Session a scope sa overujú pri doručení aj pred použitím výsledku čítania.

| Prijatý event | Správanie a cursor |
| --- | --- |
| Známy podporovaný typ s aditívnymi poľami | Validuj povinné polia a použi iba známu projekciu. Cursor potvrď až po úspešnej reconciliácii v rovnakej epoche. |
| Chýbajúce povinné pole, neplatný typ, expirácia alebo medzera v revízii | Nič nepouži, cursor ponechaj a spusti jedno koordinované REST zosúladenie so serverovým watermarkom. |
| Neznámy typ alebo nepodporovaná verzia | Predpokladaj kritický event a použi rovnaké zosúladenie. Ignorovanie je prípustné iba pre typ výslovne klasifikovaný spoločným kontraktom ako bezpečný na preskočenie. Počiatočný zoznam je prázdny. Payload si výnimku nemôže udeliť. |
| Opakovaná nekompatibilita po zosúladení | Preruš stream tejto session a pokračuj existujúcim REST režimom. Ďalšie pripojenie až pri zmene kompatibility, session alebo schválenej politiky. |
| Cudzí účet/aggregate, odobratý consent alebo stará epocha | Odmietni bez publikovania, logovania obsahu alebo posunutia cursoru. Zneplatni neplatnú subscription bez sprístupnenia cudzieho stavu. |
| Už reconciliovaná revízia | Bez opätovnej aplikácie. Replay, deduplikácia, compacted watermark a bezpečný posun riešia RT-01/02. |

RT-01 [#52](https://github.com/jelgorn/TAXIDO/issues/52) vlastní transakčný outbox, katalóg,
commit ordering, retenčné pravidlá a snapshot watermark. RT-02 [#53](https://github.com/jelgorn/TAXIDO/issues/53)
vlastní autorizované SSE doručenie, replay, deduplikáciu, backpressure, ACK a fallback.
RT-03 [#54](https://github.com/jelgorn/TAXIDO/issues/54) integruje Driver stream s jedným koordinátorom,
15 s readiness lease, samostatnou expiráciou ponuky a overením pred príkazom.
RT-04 [#55](https://github.com/jelgorn/TAXIDO/issues/55) integruje Customer/Web session, booking,
payment a location recovery. REST vlastní commands, GPS, snapshots a autoritatívne čítania.
SSE aktivácia vyžaduje samostatný rollout gate.

## 1. Účel a hranice

Google spotrebné kvóty sa spravujú iba v Google Cloud. Pricing uplatňuje per-account limit záväzných
quote; Dispatch pred každým Matrix pokusom potvrdí claim (owner, generation, lease) v transakcii a
po commite ho overí znova. Adaptéry uplatňujú timeouty, ohraničené retry a circuit breaker.
[Overenie](../STATUS.md)

Tento dokument vlastní vnútornú architektúru. [Overview](overview.md) vlastní systémový kontext,
[data-model](data-model.md) konceptuálny DB model a [Flyway](../../backend/src/main/resources/db/migration) fyzické DDL.
[FEATURE_MATRIX](../FEATURE_MATRIX.md) vlastní implementáciu/aktiváciu a [STATUS](../STATUS.md) vykonané overenia.

### Platby a dispatch

PostgreSQL 17/PostGIS je povinný priestorový engine od V34.
V35 ponecháva automatické SYSTEM offers a ruší manuálny ADMIN dispatch/read/takeover/abort.
Historické ABORTED a pôvodné audity zostávajú čitateľné. Nové Bookings sú iba CARD po serverom
overenej GoPay autorizácii; DEMO platby zostávajú historické reads.
Durable GoPay worker, callback/status observations a finančné operácie sú implementované, predvolene OFF.
AUTHORIZED nie je CAPTURED; COMPLETE iba frontuje CAPTURE, nie vykonaný settlement alebo earnings.
V41 je `V41__customer_ride_details.sql`; skutočnú Flyway identitu kontroluje Full-App fixture/provenance test.
Podrobnosti vlastní [payment lifecycle](web-payment-intent-lifecycle.md), [dispatch ADR](adr-003-postgis-automatic-dispatch.md)
a [STATUS](../STATUS.md). Staršie DOC-03C toky/DEMO a recovery opisy nižšie opisujú pôvodné etapy;
pri odlišnosti má prednosť táto aktuálna hranica a sekcia 19. Nejde o nový runtime/testový PASS.

<a id="persistent-snapshots"></a>
### Perzistentné snapshoty ceny a potvrdenia vytvorenia objednávky

`PriceQuoteSnapshotV2` a `BookingCreationReceiptV2` definujú jediný perzistentný formát.
Cenové a tarifné údaje sú oddelené od potvrdených miest a výsledku routingu. Čítačka quote
obnoví uloženú cenu, vstupy z `pricing_quote.confirmed_inputs` a výsledok z `pricing_quote_route`.
Kodek odmieta poškodené finančné polia a desatinný JSON zápis v celočíselných poliach.

Pricing pri tvorbe bookingu odovzdáva Bookings cenový JSON a zoradené miesta cez `BookingQuoteSnapshot`.
Bookings uloží cenu a zastávky v rovnakej transakcii ako väzbu platby a audit. Payment intent aj nový
booking vyžadujú kompletný vlastnený a platný quote. Replay sa vyhodnotí pred čítaním quote.
Obnoví pôvodný výsledok, kontakt a cenu. Zastávky skladá cez `booking_route_stop` z uložených booking stopov.

Formát úložiska (`2`), poradová verzia tarify a algoritmus `LEGACY_KM_MIN_V1` majú samostatné významy.
Výsledok routingu obsahuje odhad metrov a trvania, región, obce a voliteľnú plánovanú geometriu. Tarifa a breakdown uchovávajú
použitú sadzbu, minimum, komponenty a DPH. Existujúci algoritmus počíta z kilometrov a minima,
DPH aplikuje na nezaokrúhlený základ, net a gross zaokrúhľuje na centy `HALF_UP` a VAT ukladá ako
`gross − net`. Čítačka obnovuje uložené hodnoty bez výpočtu podľa dnešnej tarify.
Dohodnutá suma a mena sú relačne viazané medzi quote, bookingom, intentom a payment recordom.
Budúce pravidlá môžu dostať vlastnú verziu tarify/algoritmu a snapshot formát iba pri zmene štruktúry.
[Vlastníctvo a inventár](data-model.md#persistent-json) · [Overenie](../STATUS.md)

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
| [pricing](../../backend/src/main/java/eu/taxido/backend/pricing): quote, tariff administration a public ride-options API; QuoteService/TariffService | Tarify, overená trasa, serverový quote/expiry; verejný odhad nie je quote | CUSTOMER quote, ADMIN tarifa; verejný odhad má samostatnú admission. [PricingIntegrationTest](../../backend/src/test/java/eu/taxido/backend/PricingIntegrationTest.java), [RoutingQuoteIntegrationTest](../../backend/src/test/java/eu/taxido/backend/RoutingQuoteIntegrationTest.java) |
| [bookings](../../backend/src/main/java/eu/taxido/backend/bookings): BookingController/BookingService | Snapshot, stops, creation replay, stavový automat, search deadline a transition audit | CUSTOMER ownership; trusted application metódy pre Dispatch/Payments. [BookingCreationIntegrationTest](../../backend/src/test/java/eu/taxido/backend/BookingCreationIntegrationTest.java), [BookingStateIntegrationTest](../../backend/src/test/java/eu/taxido/backend/BookingStateIntegrationTest.java) |
| [dispatch](../../backend/src/main/java/eu/taxido/backend/dispatch): DriverOfferController, DriverBookingController; historické ADMIN dispatch/recovery API vyradené V35; DispatchService | Offers, capacity/release, automatická koordinácia/kvóta, fulfillment, ride GPS | Vlastný DRIVER, ADMIN alebo vlastník CUSTOMER podľa API; rezervácia/receipts. [DispatchAcceptanceIntegrationTest](../../backend/src/test/java/eu/taxido/backend/DispatchAcceptanceIntegrationTest.java), [AutomaticDispatchMultiJvmIntegrationTest](../../backend/src/test/java/eu/taxido/backend/AutomaticDispatchMultiJvmIntegrationTest.java) |
| [payments](../../backend/src/main/java/eu/taxido/backend/payments): PaymentIntentController, PaymentController, PaymentIntentRetentionController; PaymentIntentService/PaymentService | Durable GoPay intent/operácie, payment records/observations/events, legacy receipts, schválená retention | Vlastník intentu; explicitné GoPay ADMIN operácie a schválený cleanup; nové DEMO writes vypnuté. [BookingCreationIntegrationTest](../../backend/src/test/java/eu/taxido/backend/BookingCreationIntegrationTest.java), [RuntimeLeastPrivilegeIntegrationTest](../../backend/src/test/java/eu/taxido/backend/RuntimeLeastPrivilegeIntegrationTest.java) |

Administration, automatický dispatch, ride lifecycle a tracking nie sú ďalšie samostatné top-level domény:
administrácia je rozdelená medzi vlastníkov, ride a orchestration patria Dispatch + Bookings,
driver discovery GPS patrí Drivers. Technické korene [configuration](../../backend/src/main/java/eu/taxido/backend/configuration) a
[infrastructure](../../backend/src/main/java/eu/taxido/backend/infrastructure) obsahujú spoločné zapojenie/validáciu, nie ďalší business ledger.

Administratívne ukončenie driver/vehicle assignmentu zapisuje `END_ASSIGNMENT.occurred_at`
z presného `DriverVehicleAssignment.endedAt()` po normalizácii na mikrosekundy, v rovnakej transakcii.
Zápisy mena a fotografie používajú rovnaký aplikačný `Clock` ako entita `Driver` a presnosť na mikrosekundy.
JDBC výraz `GREATEST(updated_at, ?)` porovnáva čas s aktuálnou hodnotou v riadku pri UPDATE.
Aj stavové zmeny entity zachovajú už uložený čas pri spätnom posune hodín. Onboarding s menom
vracia `updatedAt` priamo z JDBC `UPDATE … RETURNING`, takže výsledok nezávisí od objektu Driver
v JPA persistence context. Profilový zápis a nový obrázok ostávajú v jednej transakcii.
Ride snapshoty a pôvodné fotografie sú historické. [Nezávislé finálne review](../STATUS.md).

## 5. Skutočné medzimodulové závislosti

Tabuľka sumarizuje pozorované Java odkazy na cudzie application hranice, nie celý call graph.

| Volajúci modul | Cudzie application moduly |
|---|---|
| Identity | žiadny z ostatných doménových modulov |
| Customers | Identity |
| Vehicles | Identity |
| Drivers | Identity, Vehicles |
| Pricing | Identity |
| Bookings | Customers, Pricing, Identity, Payments |
| Payments | Bookings, Customers, Pricing, Identity |
| Dispatch | Bookings, Drivers, Vehicles, Identity, Pricing |

Bookings ↔ Payments je skutočná obojstranná spolupráca; application porty oddeľujú konkrétne adaptéry,
neznamená to acyklický doménový graf. Application vrstva sama nie je automaticky čisto doménová.

Nasledujúci diagram je zámerne vybraný orchestration pohľad; ostatné závislosti sú v tabuľke.

```mermaid
flowchart LR
    D[Dispatch] --> B[Bookings]
    B --> C[Customers]
    B --> P[Pricing]
    B --> M[Payments]
    M --> B
    D --> R[Drivers a Vehicles]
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

<a id="driver-readiness-rt-00"></a>
### Driver readiness RT-00

`DispatchService.readiness` otvára read-only transakciu PostgreSQL `REPEATABLE READ` pred
overením aktívnej identity a načítaním Driver profilu, aktuálneho priradenia a vlastnej rezervácie
s booking detailom. JDBC aj JPA čítania sa pripájajú k rovnakej transakcii. Zmeny prítomnosti,
priradenia alebo rezervácie commitnuté počas čítania sú viditeľné až v neskoršom snapshote.
Profil a aktuálne priradenie číta Driver application rozhranie. Dispatch a Booking overujú a
projektujú vlastnú rezerváciu v existujúcich hraniciach. Čítanie neberie writer lock.
Autorita príkazov a GPS zápisov zostáva na ich pôvodných endpointoch.
[HTTP a Android kontrakt](../../mobile/driver-android/README.md).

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
  Výnimkou je zopakovanie tej istej rotácie po stratenej odpovedi, pozri [ochranu prihlásenia](#login-protection).
  Logout/password reset majú príslušné revokačné hranice.
- [IdentityAccountAccess](../../backend/src/main/java/eu/taxido/backend/identity/application/IdentityAccountAccess.java) a doménové služby revalidujú účet/rolu
  aj po čakaní na zámky. CUSTOMER vlastní profil/quote/booking, DRIVER vlastnú ponuku a prijatú jazdu;
  pôvodné ADMIN ride recovery je od V35 vyradené.
- Google je podmienené web OIDC: [GoogleOidcFlow](../../backend/src/main/java/eu/taxido/backend/identity/infrastructure/GoogleOidcFlow.java) viaže ticket/state
  na browser a krátky DB ledger, používa PKCE a kontrolované link/unlink; nejde o mobilnú Google auth implementáciu.
- Tokenové hashe a verification HMAC chránia rozdielne dáta.
  Provider secrets/šifrovací kľúč sa dodávajú konfiguráciou mimo dokumentácie; žiadny raw token, GPS payload alebo credential
  nemá byť pridaný do diagnostiky. DB least privilege a provisioning roly vlastní [data-model](data-model.md).

Testové definície hraníc: [WebAuthenticationIntegrationTest](../../backend/src/test/java/eu/taxido/backend/WebAuthenticationIntegrationTest.java),
[AndroidAuthenticationHttpIntegrationTest](../../backend/src/test/java/eu/taxido/backend/AndroidAuthenticationHttpIntegrationTest.java),
[GoogleOidcIntegrationTest](../../backend/src/test/java/eu/taxido/backend/GoogleOidcIntegrationTest.java) a RuntimeLeastPrivilegeIntegrationTest z mapy modulov.
Ide o deklarované kontroly; tento dokument netvrdí ich nové vykonanie ani live OIDC overenie.

## 8. Doménové stavy a invarianty

[BookingStateMachine](../../backend/src/main/java/eu/taxido/backend/bookings/domain/BookingStateMachine.java) povoľuje SEARCHING → ASSIGNED/CANCELLED/EXPIRED,
ASSIGNED → ARRIVED → IN_PROGRESS → COMPLETED. Pôvodné ADMIN recovery do ABORTED je od V35 vyradené; historický stav zostáva čitateľný.
WAITING_PAYMENT enum/historický stav nie je aktívna implementovaná payment fáza.

Offer je samostatný stav: OFFERED môže skončiť DECLINED/EXPIRED/REVOKED/ACCEPTED.
Decline platí pred prijatím; nie je stornom prijatej jazdy.
Customer cancel platí do začiatku jazdy; uvoľnená prijatá jazda sa do dispatchu vráti iba na rozhodnutie zákazníka
(V80, [pravidlá](../product/booking-rules.md#uvoľnenie-priradenia-náhradný-vodič-a-obnova)).
Booking má najviac jednu aktívnu capacity reservation; od V80 môžu pred ňou zostať uvoľnené pokusy
(`ASSIGNMENT_RELEASED`). Ukončená jazda druhé priradenie nedostane.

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
| C. Vznik Bookingu | [BookingService](../../backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java) má READ_COMMITTED; zamkne účet, overí request hash/replay, profil/kontakt a quote; uloží Booking/stops/CREATE audit/replay receipt. UNIQUE quote a durable receipt dopĺňajú aplikačné kontroly | BookingCreationIntegrationTest; vzniká iba cez aktuálne autorizovaný intent, verejný create endpoint neexistuje |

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

E–F. [DispatchService.accept](../../backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java) je READ_COMMITTED:
Shared zámok priradenia vozidiel, účtové zámky v stabilnom poradí, Booking, eligibility Driver/Vehicle, potom ponuky a capacity kontrola.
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
Historický ADMIN abort z aktívnych assigned/execution stavov mal vlastný reason/idempotency receipt a atómový release; od V35 nemá vykonávacie API;
nie je náhradou decline ani automatickým reassignmentom.
Testy: [DriverArrivalIntegrationTest](../../backend/src/test/java/eu/taxido/backend/DriverArrivalIntegrationTest.java), [RideStartIntegrationTest](../../backend/src/test/java/eu/taxido/backend/RideStartIntegrationTest.java),
[RideCompletionIntegrationTest](../../backend/src/test/java/eu/taxido/backend/RideCompletionIntegrationTest.java),
[BookingReceiptIntegrityIntegrationTest](../../backend/src/test/java/eu/taxido/backend/BookingReceiptIntegrityIntegrationTest.java).
Pôvodný `RideRecoveryIntegrationTest` dokumentoval historický ADMIN abort kontrakt a v aktuálnom strome už nie je.
Dnešnú neprístupnosť manuálnych dispatch/recovery endpointov chráni [AdminDispatchOfferIntegrationTest](../../backend/src/test/java/eu/taxido/backend/AdminDispatchOfferIntegrationTest.java).

**Geografická kontrola príchodu.** `POST /api/v1/drivers/me/bookings/{bookingId}/arrive`
prijíma režim `STANDARD` alebo `MANUAL`. Pri štandardnom potvrdení môže vrátiť
`409 ARRIVAL_<OUTCOME>`. Driver získa aktuálny režim z existujúceho pohľadu aktívnej jazdy.
Backend zaznamená úspešný prechod a skutočný výsledok kontroly v tej istej transakcii.
[Zdroje GPS, nastavenia a kompatibilita](adr-006-google-routing.md#driver-arrival-geofence-01).

<a id="driver-arrival-start-recovery"></a>
**Terminál ARRIVE/START (#50).** `GET /api/v1/drivers/me/bookings/{bookingId}/arrival-start-status`
vyžaduje bearer session s rolou DRIVER. Odpoveď `200` s `Cache-Control: no-store` obsahuje
`bookingId`, `driverId`, `vehicleId`, terminálny `status` (`ABORTED` alebo `COMPLETED`),
`arrivalConfirmed` a `startConfirmed`. Čítanie v jednom read-only MVCC snapshote viaže
ukončený booking na uvoľnenú vlastnú rezerváciu, prijatú ponuku a ASSIGN audit. Príznaky
účinku vyžadujú audit ARRIVE alebo START s rovnakým účtom, vodičom, rezerváciou a časom fázy.
Vozidlo sa číta z pôvodnej rezervácie aj po zmene priradenia vodiča. Doklad potvrdzuje
historický business prechod pre rezerváciu a operáciu. Konkrétny HTTP pokus nemožno
z dokladu identifikovať, pretože tieto POST-y nemajú samostatný idempotency key.
Oprávnený vodič dostane pre cudzí, neznámy alebo stále aktívny booking rovnaké `404`.
Odpoveď obsahuje iba uvedené identifikátory a stavové polia.

Android ingress povoľuje presný GET s UUID podľa #30. Kompatibilita zmeny podľa #31:

| Driver APK | Backend | Android ingress | Výsledok |
|---|---|---|---|
| Staršia | Starší alebo nový | Starší alebo nový | Pôvodné endpointy. Staršia APK nevolá terminálny GET. |
| Nová | Nový | Nový | Terminálny doklad dostupný pre oprávneného vodiča. |
| Nová | Nový | Starší | Ingress odmietne novú cestu s `404`. |
| Nová | Starší | Nový | Požiadavka prejde ingressom a starší backend ju odmietne. Predvolená security konfigurácia vracia `403`. |
| Nová | Starší | Starší | Ingress odmietne novú cestu s `404`. |

Pri nedostupnej ceste nová APK ponechá neistý intent v journali. Samotné odmietnutie
nepotvrdí príkaz a čítanie nepridá business POST. Pre release manifest #94 treba pripnúť
zhodnú sadu Driver APK (variant, podpis, hash a compile-time HTTPS origin), backend JAR
(checkout SHA, Git tree a inventár V64), ako aj revíziu a hash Android ingress konfigurácie
s týmto GET pravidlom. Fyzické overenie patrí tejto zostave.
[API-02 #31](https://github.com/jelgorn/TAXIDO/issues/31) · [Release manifest #94](https://github.com/jelgorn/TAXIDO/issues/94).

[Klientsky kontrakt](../../mobile/driver-android/README.md).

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

TXD-002 oddeľuje GoPay a SMTP od doterajšieho spoločného `taskScheduler`. Každý z troch
schedulerov v [SchedulingConfiguration](../../backend/src/main/java/eu/taxido/backend/configuration/SchedulingConfiguration.java)
má jedno vlákno. Spring pre každý fixed-delay job registruje jednu opakovanú úlohu, ktorá sa
preplánuje až po skončení ticku. Backlog GoPay a e-mailov zostáva v PostgreSQL. Workery ho
spracúvajú priamo na svojich scheduleroch bez ďalšej fronty pre položky.
SSE vlastní poslucháča, 50 ms časovač kontroly spojení a scheduler
obnovy (predvolene 250 ms, s koalescovaným zobudením cez PostgreSQL LISTEN). Pool SSE zápisov má
predvolene 4 vlákna a frontu 640.

| Worker | Scheduler a predvolený fixed delay | Práca a kapacita |
|---|---|---|
| [AutomaticDispatchWorker](../../backend/src/main/java/eu/taxido/backend/dispatch/infrastructure/AutomaticDispatchWorker.java) | `taskScheduler`, 1 s | `automatic.worker-enabled` vyžaduje search, offers, ETA a oba expiry workery. DB scan max. 20 bookingov predvolene. Vlastný executor a semafor obmedzujú počet rozpracovaných vyhodnotení na 2 predvolene (1–4). ETA HTTP beží mimo transakcie. DB claim/lease/generation, backoff a rolling-minute quota medzi JVM zostávajú v dispatchi. |
| [BookingExpirationWorker](../../backend/src/main/java/eu/taxido/backend/bookings/infrastructure/BookingExpirationWorker.java) | `taskScheduler`, 30 s | `search.worker-enabled` a platná search policy. Bounded DB dávka pod BookingService (predvolene 100), SEARCHING → EXPIRED s auditom a SKIP LOCKED. |
| [DispatchReconciliationWorker](../../backend/src/main/java/eu/taxido/backend/dispatch/infrastructure/DispatchReconciliationWorker.java) | `taskScheduler`, 30 s | `offers.worker-enabled`. Bounded DB dávka (predvolene 100), TTL/eligibility revalidácia, EXPIRED/REVOKED. Prijatie ponuky sa riadi 15-sekundovým deadline podľa PostgreSQL. |
| Identity cleanup a [GoogleOidcFlow](../../backend/src/main/java/eu/taxido/backend/identity/infrastructure/GoogleOidcFlow.java) purge | `taskScheduler`, 60 min a 1 min | Lokálny DB cleanup nezávislý od SMTP. OAuth ledger sa čistí aj priebežne. |
| Driver a ride location cleanup | `taskScheduler`, 1 min | Samostatné `location.cleanup-enabled` a `cleanup-delay`. Krátke transakcie a bounded SKIP LOCKED dávky. Retencia je v [dátovom modeli](data-model.md). |
| [GoPayWorker](../../backend/src/main/java/eu/taxido/backend/payments/infrastructure/GoPayWorker.java) | `goPayScheduler`, 1 s | Explicitný opt-in, default OFF. Sekvenčne do 16 operácií v batche, plus do 16 expirovaných lease a 16 kandidátov na binding. |
| [IdentityEmailDispatcher](../../backend/src/main/java/eu/taxido/backend/identity/infrastructure/IdentityEmailDispatcher.java) | `identityMailScheduler`, 1 s, prvý tick po 1 s | `taxido.identity.delivery-enabled`, OFF v základnej konfigurácii a v stagingovej šablóne. Najviac jedno overenie, jeden reset a jedno oznámenie za tick. DB claim zaznamená bounded retry, potvrdenie nasleduje po SMTP. |

GoPay používa connect timeout 3 s a limit 8 s na jeden HTTP pokus vrátane tela (max. 64 KiB).
Ohraničený retry zostáva pre bezpečný status GET. SMTP má 5 s na connect, read a write.
Dispatch ETA má predvolene 500 ms na connect, 2,5 s na odpoveď a 4 s na celé kolo.
Pri zatváraní kontextu provider schedulery odmietnu novú prácu a zrušia čakajúce opakovania.
Workery prestanú claimovať ďalšie položky na hranici operácií. Aktívna práca môže dobehnúť
počas Spring lifecycle fázy (predvolene 30 s podľa `spring.lifecycle.timeout-per-shutdown-phase`).
Pri jej vypršaní deštrukcia schedulera preruší aktívny tick a
počká najviac 10 s na scheduler, kým Spring začne rušiť závislosti daného workera.
GoPay HTTP klient ukončí pri deštrukcii aj nedokončené výmeny. Prerušený GoPay
exchange ponechá operáciu pod existujúcim 90 s lease. Po expirácii lease pokračuje recovery
cez stav UNKNOWN a overený status, prípadne cez REVIEW pre CREATE bez provider ID. SMTP môže
pri nejednoznačnom výsledku doručiť e-mail znovu podľa existujúcej retry politiky.

Šablóna [backendovej systemd jednotky](../../ops/staging/taxido-staging.service.example) nastavuje
`TimeoutStopSec=120s`. Pri predvolenom Spring nastavení je súčet limitov čakania 80 s
(30 s na graceful HTTP shutdown, 30 s na spoločnú scheduler lifecycle fázu, 10 s + 10 s
na deštrukciu GoPay/SMTP schedulerov).
Zvyšok je rezerva na uvoľnenie ostatných zdrojov. [Staging nástroj](../../ops/staging/deploy_backend.py)
čaká na `systemctl stop` 130 s vrátane rezervy na návrat príkazu. Efektívnu hodnotu a čas
ukončenia overuje hostový smoke.

Spoločný JDBC pool, DB zámky a dlhý DB cleanup môžu naďalej zvyšovať lag core jobov. Lokálne
meranie izolácie a stav hostového overenia eviduje [STATUS](../STATUS.md).

I. [PaymentIntentService](../../backend/src/main/java/eu/taxido/backend/payments/application/PaymentIntentService.java)
a [GoPayLifecycle](../../backend/src/main/java/eu/taxido/backend/payments/application/GoPayLifecycle.java)
používajú durable V36–V39 provider/outbox/observation/audit. Checkout capability
je default false a povoľuje sa iba explicitne overenému Sandbox lifecycle. Callback je verejný GET
id hint; finančnú autoritu má autentifikovaný v3 status. AUTHORIZED a platný pôvodný quote založia
jediný Booking; COMPLETED frontuje capture, cancellation/expiry/abort void, ADMIN approval full refund.
Sieť beží mimo DB transakcií; UNKNOWN finančné POST sa neopakujú naslepo. Aktuálny [payment lifecycle](web-payment-intent-lifecycle.md)
vlastní kontrakty/operatívu; [STATUS](../STATUS.md) výsledky. Demo adaptéry sú iba testové typy;
nové syntetické earnings/payouts sú vypnuté, historické čítanie zachované.

## 12. Provider adaptéry

Routing/ETA, Google Identity a SMTP sú odlišné hranice. Routing implementácie sú v
[pricing/infrastructure](../../backend/src/main/java/eu/taxido/backend/pricing/infrastructure); ETA provider v [dispatch/infrastructure](../../backend/src/main/java/eu/taxido/backend/dispatch/infrastructure).
DISABLED/stub/isolated-test cesty nepreukazujú živú integráciu. GoPay HTTP klient je zatiaľ neaktivovaná v3 hranica; pôvodný DemoPaymentAdapter je iba v testových zdrojoch.

## 13. Konfigurácia a aktivácia

Základné hodnoty sú v YAML; ďalšie constraints a defaults v
[AutomaticDispatchSettings](../../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchSettings.java),
[AutomaticOrchestrationSettings](../../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticOrchestrationSettings.java) a
[GoPayConfiguration](../../backend/src/main/java/eu/taxido/backend/payments/infrastructure/GoPayConfiguration.java); CARD application capability zostáva vypnutá nezávisle od transport configu.
Tieto triedy sú dôležité aj pre kľúče, ktoré nemajú explicitný riadok v základnom YAML.
Opt-in worker môže pri neplatnej kombinácii konfigurácie odmietnuť štart.

Tento text nie je druhá matica ON/OFF ani deployment runbook.
Pri zmene flagov aktualizovať owning konfiguráciu a FEATURE_MATRIX v povolenom scope;
prípadný nový vykonaný gate evidovať v STATUS s presnou revíziou.
Provider credentials, Google Console a device oprávnenia nemožno overiť z existencie beanov.

## 14. Observability a chyby

Micrometer počítadlá/timery v dispatchi rozlišujú outcome a recovery.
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

> TAXIDO-GOPAY-01: nasledujúca schéma a pôvodné dôkazy opisujú historický DEMO ledger.
> Nové syntetické accrual/confirmation sú vypnuté, owner read zostáva. Reálny capture/earnings bridge
> ani obchodná commission policy nie sú implementované; aktuálne podmienky vlastní [payment lifecycle](web-payment-intent-lifecycle.md).


Rozšírenie z 6. 11. 2026 nad `70472235a79f697e645e1405962f8e64b75b093f` + necommitnuté EARN-01 zmeny;
predchádzajúce sekcie uchovávajú svoj pôvodný rozsah kontroly. Aktuálne overenie vlastní [STATUS](../STATUS.md).
[Earnings](../../backend/src/main/java/eu/taxido/backend/earnings) vlastní ledger a read API,
[V31](../../backend/src/main/resources/db/migration/V31__driver_demo_earnings_ledger.sql) jeho fyzické invarianty.
Dispatch a Payments volajú iba application hranicu EarningsService; Earnings neimportuje Dispatch ani cudzie repositories.

`DispatchService.completeRide()` po overení prijatej rezervácie, dokončení Bookingu a release receipte
volá `EarningsService.completed()` v rovnakej povinnej transakcii. Cena a mena pochádzajú z BookingPaymentAccess,
vodič/vozidlo/ponuka z prijatej rezervácie, nie z dnešného administratívneho priradenia alebo HTTP sumy.
Chyba ledgeru rollbackne COMPLETE, audit aj release. Rovnaký COMPLETE možno po oprave opakovať;
úspešný replay existujúcu položku nemení. Jazdy dokončené pri vypnutom flagu ani pred V31 sa spätne neakruujú.

COMPLETE nevolá settlement. Demo ledger potvrdenie `PAYMENT_CONFIRMED_DEMO` už žiadna produkčná cesta
nezapisuje (demo platby boli nahradené GoPay), takže nové demo zárobky ostávajú `EARNING_RECORDED`.
GoPay jazdy používajú samostatný sandbox ledger; potvrdenie sa odvodzuje z `payment_record` v stave `CAPTURED`.

Zárobok má stav `EARNING_RECORDED` alebo `PAYMENT_CONFIRMED_DEMO` odvodený z nemenných eventov.
COMPLETED je stav jazdy, nie finančné potvrdenie.
DEMO potvrdenie je simulácia, nie prevod do banky, payout ani disponibilný zostatok.
Driver share = gross booking amount − platform commission; nejde o čistý príjem po dani alebo bankových poplatkoch.
Ledger nemení pôvodný tarifný net/VAT/gross snapshot a nepridáva daňové ani fleet payout pravidlá.

Čítanie historického API vyžaduje schému V31 a existujúce owner kontroly.
Pôvodný flag `taxido.earnings.demo.enabled=true` dnes odmietne startup, pretože CARD capability
je vždy false. Žiadna konfigurácia neobnoví novú syntetickú platbu alebo commission policy.
Historické verzie/sadzby a HALF_UP výpočty zostávajú nemenné; ich pôvodné unit kontroly používajú
výlučne explicitný test double. Obchodná sadzba a driver payouts zostávajú neschválené/neimplementované.

| GET API | Kontrakt |
|---|---|
| `/api/v1/drivers/me/earnings/summary` | `currency`, `totalCompletedRides`, `grossRideValue`, `totalPlatformCommission`, `totalDriverEarnings`, `pendingDemoConfirmation`, `confirmedDemoEarnings` |
| `/api/v1/drivers/me/earnings?page=0&size=20` | `items`, `page`, `size`, `hasMore`; item: `earningId`, `bookingId`, `completedAt`, `currency`, `grossAmount`, `platformCommission`, `driverEarning`, `status` |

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
{"items":[{"earningId":"00000000-0000-4000-8000-000000000001","bookingId":"00000000-0000-4000-8000-000000000002","completedAt":"2026-11-06T12:00:00Z","currency":"EUR","grossAmount":10.00,"platformCommission":1.00,"driverEarning":9.00,"status":"EARNING_RECORDED"}],"page":0,"size":20,"hasMore":false}
```

Android integrácia EARN-02 zostáva mimo tejto zmeny. Schválenie komerčnej provízie, právne/daňové účtovanie,
retencia, viac mien, fleet split a reálne payouts sú samostatné business rozhodnutia.

## 19. PostGIS a automatický dispatch

PostgreSQL 17 a PostGIS v schéme taxido_geo sú povinné. Nie je dostupný prepínač geografickej
stratégie ani SQL/H3 fallback. Pri štarte sa overuje extension, generovaný bod a platný GiST index.
Runtime nemá oprávnenie inštalovať extension; bootstrap owner ju provisionuje pred migráciami.

Jedna driver_current_location drží poslednú prijatú lat/lng/accuracy/observed_at/received_at vzorku.
V34 generuje geo_point geography(Point,4326), zachováva GPS dáta a odstráni H3 odvodenia z V33.
Core V34 preberá aj už aplikovanú optional spatial V1 bez jej opätovného vykonania.
Pôvodné SQL a optional histories sú nemenná migračná história, nie aktívne stratégie.

ST_DWithin s maximálnou accuracy vytvorí indexovateľný predvýber. Zoradený spatial stream
pokračuje cez vlastnícku driver/vehicle eligibility, freshness, kapacitné a historické
vylúčenia a presný ST_DWithin(radius + accuracy_meters, false). Až potom platí LIMIT.
OFFSET 0 zachová zoradený priestorový stream pred parametrizovanými eligibility lookupmi;
žiadny počet kandidátov sa tým neoreže. Poradie používa PostGIS sférickú vzdialenosť a driver UUID.
Cestné ETA, jeho rozpočet a finálne ranking zostávajú v existujúcom dispatchi.

Ponuky vytvára len interná automatická evaluation capability. Nie sú HTTP matching spúšťače,
admin ponuky, queue/candidates, manual takeover ani deferred admin ride abort/read endpointy.
Výnimkami sú auditované incidentové ukončenie jazdy `POST /api/v1/admin/bookings/{id}/incident-abort`
([ADR-003](adr-003-postgis-automatic-dispatch.md)) a rozhodnutie o zadržanej platbe
`POST /api/v1/admin/bookings/{id}/payment-decision` (nižšie).
Generic ADMIN, approvals a pricing zostávajú. Flotilový modul bol odstránený; podporovaní sú iba samostatní vodiči. Pôvodné tvrdenie POSTGIS checkpointu o DEMO settlement je nahradené ADR-004: nové DEMO finančné zápisy sú vypnuté, história sa zachováva.
V35 runtime zákaz dopĺňa odstránené application metódy. Migration owner môže obnovovať históriu.
Existujúce MANUAL_TAKEOVER a bookingy s manuálnymi ponukami sa automaticky neprideľujú;
historické neprijaté ponuky nie sú akčné. Historické prijaté jazdy používajú svoje pôvodné receipts.

Durable koordinácia ostáva v PostgreSQL: generation/fencing, leases, budget, sequential offer,
reconciliation a crash recovery. V32 naďalej vyžaduje expires_at = created_at + 15 sekúnd
a deferred commit kontrolu odpovede. Provider I/O ani čakanie na odpoveď nedržia business transakciu.

CUSTOMER/DRIVER polygon checks používajú ST_Covers a partial active GiST. Aktivácia zón je
samostatný default-OFF flag; vyžaduje schválené riadky s approval_reference. Syntetická Bratislava
je neaktívny DRAFT. Existujúce zákaznícke pokrytie trasy a ceny sa nemenia.

Provisioning, backup/restore a rollback vlastní [runbook](../../backend/README.md#postgis-only).
Benchmark a aktuálne výsledky vlastní [STATUS](../STATUS.md).

<a id="ride-detail-01"></a>
## RIDE-DETAIL-01 — zákaznícky detail, snapshot a hodnotenie

Owner: Backend/DB maintainer. Scope: aditívny kontrakt zákazníckeho detailu v dirty WIP z 2026-11-19;
aktiváciu a výsledky testov vlastní [STATUS](../STATUS.md).

- `POST /api/v1/quotes` prijíma voliteľné `labels` v poradí pickup, dropoff (bez medzizastávok; neprázdne `stops` v požiadavke je 400): `name` (200),
  `formattedAddress` (500), `placeId` (300), `source` (`PLACES|MAP|GPS|MANUAL|UNKNOWN`). Počet
  musí zodpovedať bodom. Text je neoverený klientsky opis, nikdy cenová/geografická autorita.
  Vo V63 Pricing ukladá prípustné opisy a súradnice pod ID ponuky mimo výsledku routingu.
  Booking číta vlastné potvrdené zastávky. `verification=UNVERIFIED` označuje neoverenú klientsku
  deklaráciu. Výsledok Google Places zostáva vo vyhľadávaní.
  [Uloženie a povolené zdroje](data-model.md#data-fix-03i--miesta-výsledok-routingu-a-finančný-dôkaz).
- V41 trigger v existujúcej transakcii `dispatch_capacity_reservation` zmrazí vodiča, identitu
  fotografie a konkrétne vozidlo (ID, značka, model, farba, EČV, kategória). Dispatch vlastní čítanie
  cez interný port `BookingRideData`, bez cudzieho repository alebo reverznej závislosti Bookings → Dispatch.
  Aktívne čítanie vyžaduje platnú ACTIVE rezerváciu a acceptance receipt; COMPLETED vyžaduje pôvodnú
  RELEASED/RIDE_COMPLETED rezerváciu. Lifecycle ostáva nezmenený: nové priradenie po ASSIGNED
  nie je podporované. Zmena administratívneho driver-vehicle assignmentu neprepíše vozidlo jazdy.
- Existujúci `GET /api/v1/bookings/{id}` po ownership kontrole pridáva `driver`, `vehicle`,
  `payment` a prípadné `rating`. Driver obsahuje iba doménové `driverId`, `displayName`,
  `profileImageReference`, skutočný `ratingAverage` (null pri nule) a `ratingCount`.
  Payment je existujúci `PaymentView`, vrátane GOPAY/DEMO/NONE a SANDBOX/PRODUCTION,
  bez odvodenia úhrady zo stavu jazdy. Tvorivý idempotency receipt sa nemení na živý detail.
  Detail stopov poskytuje perzistentný opis, súradnice, pôvod a verification; history list `stops`
  obsahuje iba position/kind/name/formattedAddress. Zostáva jedným ohraničeným SQL čítaním
  bez súradníc, kontaktov, profilov, idempotency alebo finančných snapshotov.
  `routeGeometry` je voliteľná plánovaná geometria pre dokončenú jazdu. Bez nej zostáva dostupný
  detail, zastávky a finančný receipt.
- `POST /api/v1/bookings/{id}/rating` prijíma `{stars:1..5}`. Len vlastná COMPLETED jazda
  so známym snapshotom; jedna nemenná hodnota na booking. Booking lock, unikátny PK, FK na
  snapshot aj ownera a DB trigger na COMPLETE audit bránia cudziemu/duplicitnému hodnoteniu.
  `RATING_NOT_ALLOWED` a `RATING_EXISTS` sú 409, neplatné číslo 400, cudzia jazda 404.
  Agregát je priemer a počet číselných hodnotení, nie textových recenzií.
- Registrácia vodiča (V74): účet vzniká [spoločnou registráciou](#registration), potom len vlastné dáta prihláseného účtu: `GET /api/v1/driver-registration`, `PUT .../personal`, `.../vehicle`,
  `.../files/{PROFILE|LICENCE_FRONT|LICENCE_BACK|VEHICLE}`, `GET .../files/{kind}`, `POST .../complete`.
  Dokončenie pridelí rolu DRIVER (`SELF_REGISTRATION` audit) a profil `PENDING`; ONLINE a dispatch podmienky sa nemenia.
  Vozidlo z registrácie je iba údaj profilu: záznam `vehicle`, jeho kategóriu a priradenie vytvára ADMIN.
- Upload je surové JPEG/PNG telo do 8 MiB; kontrola veľkosti, signatúry a rozmerov (200–6000 px, max 12,6 Mpx, pri
  16-bitovom PNG polovica)
  predchádza dekódovaniu, uloží sa iba nanovo zakódovaný obraz pod serverovým UUID v
  `taxido.driver-registration.storage-dir` (`TAXIDO_DRIVER_FILES_DIR`) mimo DB; 30 uploadov za deň na účet.
  Naraz sa prijíma najviac 8 tiel a dekódujú 2 obrazy, ďalší upload dostane 503 `UPLOAD_BUSY`.
  Profilová fotografia sa navyše zapíše do existujúcej zákazníckej cesty (`driver_profile_image`).
- Súbor je na disku skôr než jeho referencia v DB; nahradený sa zmaže až po commite. Pri rollbacku sa nový súbor
  odstráni, pri neznámom výsledku commitu ostáva. Osirotené a nedopísané súbory (`.part`) staršie než 24 h bez
  referencie v DB odstraňuje hodinové čistenie; zapína ho `TAXIDO_DRIVER_FILES_CLEANUP_ENABLED`, iba keď adresár
  patrí jedinej DB. Referencia bez súboru sa v API správa ako chýbajúca fotografia, takže ju vodič nahrá znova.
  Staging adresár, limit ingressu a záloha: [runbook](../operations/staging-deployment.md#doklady-vodičov).
  **Produkčné obmedzenie:** reálne doklady sa nesmú spracúvať pred vyriešením právneho základu, retencie,
  schvaľovania, mazania a overením obnovy zo zálohy.
- Admin onboarding vodiča má voliteľné `displayName`; admin vytvorenie vozidla voliteľné `color`.
  Existujúce requesty ostávajú platné. `GET/PUT /api/v1/admin/drivers/{id}/customer-profile`
  číta/mení display name. `PUT .../customer-profile/image` prijíma PNG/JPEG do 512 KiB a
  1024×1024 px; server dekóduje a zapíše PNG bez pôvodných metadát (max. 2 MiB).
  Žiadne vzdialené URL/SVG. `PUT /api/v1/admin/vehicles/{id}/color` mení farbu;
  administratívny GET vozidla ju poskytuje. Nejde o verejný profilový endpoint.
- Fotografie sú immutable verzované DB objekty, snapshot drží konkrétnu verziu.
  `GET /api/v1/bookings/{id}/driver-image` overí ownera a snapshot, vracia PNG `no-store`,
  `nosniff`. Web používa originový endpoint s cookie, bez Next image proxy cache.
  Chýbajúca fotografia znamená neutrálny avatar. Staré bookingy bez snapshotu nepreberajú
  dnešné meno/fotografiu/vozidlo a nemožno ich hodnotiť bez overeného historického vodiča.
  Nevzniká nové automatické mazanie; finálna produkčná retenčná lehota pre nové PII objekty
  zostáva NEEDS_REVIEW vlastníkom privacy/prevádzky spolu s existujúcou retenciou bookingov.


<a id="registration"></a>
## Registrácia: najprv e-mail (V83)

Účet ani heslo neexistujú, kým vlastník schránky nepreukáže adresu. Rozpracovaná registrácia je v samostatnej tabuľke
`identity_registration` a neprihlasuje. Pravidlá vlastní
[RegistrationService](../../backend/src/main/java/eu/taxido/backend/identity/application/RegistrationService.java); iná cesta k účtu s heslom nie je.

| Krok | Vstup | Výsledok |
|---|---|---|
| `POST /api/v1/auth/registration` | email | 202, `registrationToken` (1 h). Odpoveď je rovnaká, aj keď účet existuje |
| `POST /api/v1/auth/registration/resend` | registrationToken, email | 202; starý kód platí, kým sa neodošle nový. 400 `INVALID_REGISTRATION` po vyčerpaní alebo vypršaní |
| `POST /api/v1/auth/registration/verify` | registrationToken, email, code | 200, `completionToken` (15 min, jednorazový); inak 400 `INVALID_VERIFICATION` |
| `POST /api/v1/auth/registration/complete` | registrationToken, completionToken, email, password | Účet s rolou CUSTOMER a prihlásenie. Web používa `/api/v1/web/auth/registration/complete` (cookies, CSRF) |

- Každé začatie vytvorí vlastnú registráciu s vlastným kódom (10 min). Cudzie začatie pre tú istú adresu ju nezmení.
- DB drží iba HMAC kódu viazaný na registráciu, adresu a účel, a hashe oboch tokenov.
- Ak účet existuje, do schránky príde oznámenie namiesto kódu. Dokončenie nikdy nezmení existujúce heslo: 409 `EMAIL_ALREADY_REGISTERED`.
- Súbežné dokončenia rozhodne unikátna adresa účtu; uspeje jedno. Vypršané registrácie sa mažú každú hodinu.
- V83 zmazala nedokončené účty starého postupu bez profilu a dokumentov; ostatným neovereným zrušila heslo a relácie. Overené účty nemení.

<a id="login-protection"></a>
## Ochrana prihlásenia a obnova relácie (V83)

Znalosť e-mailu nesmie stačiť na zablokovanie účtu. Nesprávne heslá sa preto počítajú podľa toho, kto ich zadáva,
úspešné prihlásenie počítadlo nezvyšuje a účet sa nikdy nezablokuje natrvalo. Rozhoduje
[PasswordAttempts](../../backend/src/main/java/eu/taxido/backend/identity/application/PasswordAttempts.java), ostatné endpointy
[IdentityRateLimiter](../../backend/src/main/java/eu/taxido/backend/identity/application/IdentityRateLimiter.java). Počítadlá sú v PostgreSQL
(`identity_rate_limit`), takže platia pri súbehu, po reštarte aj pre viac inštancií.

| Čo sa počíta | Limit | Dôvod |
|---|---|---|
| Nesprávne heslo: e-mail + IP | 5 voľných, potom čakanie 1, 2, 4… min, najviac 1 h | Preklepy nevadia; hádanie z jednej siete klesne na desiatky pokusov denne. NIST SP 800-63B-4 uvádza rastúce čakanie 30 s až 1 h |
| Nesprávne heslo: známe zariadenie | rovnako, vlastné počítadlo | Zariadenie, z ktorého sa vlastník už prihlásil, cudzie pokusy nespomalia ([OWASP Device Cookies](https://community.owasp.org/Slow_Down_Online_Guessing_Attacks_with_Device_Cookies)) |
| Nesprávne heslo: celý účet, iba neznáme zariadenia | 10 voľných, potom 1, 2, 4… min, najviac 20 min | Brzdí útok z mnohých IP na jeden účet (asi 85 pokusov denne). Kratší strop, lebo sa týka aj nového zariadenia vlastníka |
| Nesprávne heslo: IP, všetky účty | 30 / 15 min, neplatí pre známe zariadenia | Skúšanie uniknutých hesiel na mnohých účtoch |
| Overenia hesla: IP | 300 / 15 min | Ochrana výkonu (hash hesla je drahý); rezerva pre firmu alebo mobilnú sieť za jednou IP |
| Začatie registrácie: IP | 20 / 15 min, po minutí polovice hodinového rozpočtu 3 / 15 min; 3 / h na e-mail + IP | Bežný človek potrebuje jednu registráciu |
| Začatie registrácie: adresa | 10 / h a 30 / deň zo všetkých sietí | Cudziu schránku nemožno zahltiť ani hádať kódy donekonečna |
| Registračné e-maily spolu | 300 / h (`TAXIDO_IDENTITY_MAILS_PER_HOUR`); e-maily na obnovu hesla majú rovnaký, ale samostatný rozpočet | Útok z mnohých sietí nezahltí SMTP ani databázu a nezastaví obnovu hesla |
| Oznámenie „účet už existuje“ | 1 / 24 h na adresu | Vlastník účtu nedostáva opakované správy |
| Jedna registrácia | 1 h, najviac 5 kódov s odstupom 60 s, najviac 5 chybných pokusov na kód | Limit má každá registrácia vlastný, takže cudzie pokusy kód vlastníka neznehodnotia |
| Overenie kódu | 60 / 15 min na IP, 15 / h na registráciu + IP | Bez spoločného limitu na adresu, ktorý by cudzí človek vyčerpal |
| Dokončenie registrácie | 60 / 15 min na IP, 10 / h na registráciu + IP | Výpočet hashu hesla je drahý |
| Žiadosť o obnovu hesla | 20 / 15 min na IP, 3 / h na e-mail + IP | Počet e-mailov na účet navyše drží samotná žiadosť (3 / 15 min, odstup 60 s) |
| Potvrdenie obnovy hesla | 30 / 15 min na IP, 10 / 15 min na odkaz | Bez zmeny; token má 256 bitov |
| Obnova relácie | 60 neplatných / 15 min na IP, spolu 3000 / 15 min na IP | Úspešné obnovy viacerých ľudí za jednou IP nesmú nikoho odhlásiť; 1000 zariadení po jednej obnove za 15 min s trojnásobnou rezervou |
| Google prihlásenie | 60 / 15 min na IP | Bez zmeny |

- Nesprávne pokusy sa pamätajú 24 h od posledného. Odmietnutá požiadavka nič nezapisuje, takže čakanie nepredlžuje.
  `Retry-After` je skutočný zvyšok v sekundách. Odpovede sú rovnaké pre existujúci aj neznámy e-mail.
- Známe zariadenie nesie náhodný token: web HttpOnly cookie `TAXIDO_DEVICE`, aplikácie hlavičku `X-Device-Token` v požiadavke
  aj odpovedi prihlásenia. DB drží hash (`identity_known_device`, 90 dní, najviac 10 na účet). Token nikoho neprihlasuje.
- Obnova hesla zruší čakanie účtu aj danej siete, zabudne všetky známe zariadenia a za známe označí iba to, ktoré ju
  potvrdilo. Je to cesta pre vlastníka, ktorý sa počas útoku prihlasuje z nového zariadenia.
- IP je adresa spojenia; hlavičky proxy platia iba so `server.forward-headers-strategy=framework` za nginx, ktorý ich prepisuje.
- Limity platia rovnako pre ADMIN účty. Log obsahuje `Security event` LOGIN_DELAYED, LOGIN_ADDRESS_LIMITED, ADMIN_LOGIN,
  ADMIN_LOGIN_FAILED, ADMIN_ACCESS_DENIED a REFRESH_REUSED s ID účtu, bez e-mailu, IP, hesla, kódu a tokenu.

**Stratená odpoveď obnovy.** Klient pred odoslaním uloží náhodné tajomstvo (43 znakov base64url) a pošle ho v `X-Refresh-Attempt`.
Server k spotrebovanému tokenu uloží jeho hash a nástupcu. Rovnaký token s rovnakým tajomstvom vydá nový pár, iba kým
nebol nástupca použitý; nepoužitý nástupca zanikne. Bez tajomstva, s iným tajomstvom alebo po použití nástupcu ide o krádež
a celá rodina sa zruší. Klient bez hlavičky má pôvodné prísne správanie.

Známe hranice: nové zariadenie vlastníka počas prebiehajúceho útoku z mnohých sietí čaká najviac 20 min alebo obnoví heslo;
dva a viac cudzích zdrojov vedia znehodnotiť overovací kód; celkový počet registračných e-mailov z mnohých IP obmedzuje iba
rýchlosť odosielania.

<a id="ride-detail-02"></a>
## AUTH-UX-01 — verification a password recovery (2026-11-25)

Baseline `922305777777205a7f04eee7b667a8019c778ad7` + WIP, samostatné [overenie a gates](../STATUS.md). IdentityService, PasswordResetService, RefreshSessionService a durable SMTP dispatcher zostávajú jedinými ownermi. Voliteľný mobile login parameter po password proof obnoví verification UI bez session. Credential-bound oprava pending adresy používa obmedzenú V42 funkciu a generické 202; neznižuje OTP budget. Reset odkazy vznikajú výhradne z explicitného HTTPS originu, majú token vo fragmente a sú spotrebované iba confirm POST. V42 dopĺňa last_requested_at pre resend cooldown; atómová zmena hesla, revokácia všetkých sessions a outbox notice zostávajú v jednej transakcii. SMTP mimo DB lockov, hashed/one-use credentials a web cookie/CSRF hranice sú zachované. [Klientský kontrakt a prevádzková konfigurácia](customer-auth.md).


<a id="sandbox-driver-earnings"></a>
## DEMO-04-E Sandbox zárobky vodiča

Aditívna [V43](../../backend/src/main/resources/db/migration/V43__sandbox_driver_earnings.sql)
pridáva nemenné `sandbox_earning_terms`, `sandbox_driver_earning` a read-only projekciu
`sandbox_earning_read` v existujúcom Earnings module. V31 zostáva historický owner ledger
s `PAYMENT_CONFIRMED_DEMO`. V43 nemení jeho schému, riadky ani receipts.

Prvý úspešný Booking create po schválenom čase ukladá snapshot policy v tej istej transakcii
ako autorizovaný Sandbox GoPay binding. Idempotentný replay použije pôvodný Booking.
Policy v1 ukladá EUR/CARD/SANDBOX, referenciu a čas účinnosti, 10 % z grossTotal s DPH a
HALF_UP na dve desatinné miesta. COMPLETE vytvára jeden základný záznam v transakcii
Booking a release. DB vynucuje pôvodný Booking/rezerváciu/Drivera, jedinečnosť oboch ID,
autoritatívny gross a `gross = commission + earning`. Chyba zápisu rollbackne COMPLETE.
Runtime má SELECT/INSERT na tabuľkách a SELECT na projekcii. Obe tabuľky odmietajú UPDATE/DELETE.

Projekcia vychádza z pôvodného payment id, aktuálneho verified payment eventu a jeho stavu.
AUTHORIZED je PENDING. CAPTURED potvrdí zárobok. Neistá operácia alebo REVIEW odloží potvrdenie.
Plný REFUNDED receipt nesie auditovateľnú korekciu rovnú zápornému pôvodnému zárobku. Net
záznam a čisté súhrny tej jazdy sú nula. Pôvodné sumy a oba audity zostanú uložené. VOIDED
nie je potvrdený a v súhrne je nulový. Čiastočná refundácia zostáva REVIEW.
Návrh na samostatné schválenie odvodí zostávajúci gross z overeného capture mínus kumulatívne
overený refund. Od zostávajúceho gross odpočíta províziu vypočítanú pôvodnou sadzbou
a HALF_UP na centy. Prírastok korekcie je takto vypočítaný cieľový zárobok mínus doteraz
evidovaný čistý zárobok. Autoritu pre každý prírastok musí dať jedinečný Payments receipt.
CANCELLED, EXPIRED a ABORTED nemajú completed earning. Earnings iba číta
existujúcu autoritu Payments a prechody nevyvoláva.

| Owner GET, no-store | Odpoveď |
|---|---|
| `/api/v1/drivers/me/earnings/sandbox/summary[?date=YYYY-MM-DD]` | `currency,timeZone,date,allTime,day`. Default je serverový deň Europe/Bratislava. Interval od lokálnej polnoci vrátane do ďalšej bez nej. Totals obsahujú počet základných jázd, gross/commission/earning po korekciách, potvrdenú a čakajúcu sumu, počet REVIEW/UNKNOWN a refundovaných jázd. Voliteľné `from=YYYY-MM-DD` (najviac 31 dní po `date`) doplní `days[{date,totals}]` z tej istej transakcie; appka tak číta celé obdobie jedným dopytom. |
| `/api/v1/drivers/me/earnings/sandbox?page=0&size=20` | `items,page,size,hasMore`. Page 0–10000, size 1–100, poradie `completed_at DESC, booking_id DESC`. |
| `/api/v1/drivers/me/earnings/sandbox/{bookingId}` | Pôvodné sumy, stav platby a evidencie, snapshot policy, korekcia a čistý zárobok. Neznámy aj cudzí záznam majú rovnakú 404. |

Writer pre nové objednávky je default OFF. Vyžaduje schválený izolovaný runtime s profilom
`local` alebo `test`, `taxido.earnings.sandbox.enabled=true`, `activation-at` (ISO instant),
`activation-reference` a existujúci Sandbox checkout guard. Profily prod/production
zapnutie odmietajú. Pri vypnutí prijímania nových snapshotov izolovaný profil môže dobehnúť
už prijaté záväzky. Prenos prijatého bookingu mimo izolovaného profilu zlyhá pri COMPLETE
a zachová retry. Aktivácia, reálna platba a nasadenie majú samostatné schválenia.
Očakávaná schéma pre tento JAR je V43 aj pri vypnutom writere.
[Overenie](../STATUS.md).

## Integrita jazdy a zadržanie platby (V79)

Dokončenie jazdy a zachytenie platby sú samostatné rozhodnutia. Server si k jazde ukladá iba vzdialenosti
(`ride_evidence`, bez súradníc): najbližšie priblíženie k nástupu, po START najbližšie priblíženie k cieľu,
najväčšie vzdialenie od nástupu a čas poslednej polohy. Od každej vzdialenosti sa odpočíta nahlásená presnosť GPS.
Bod, na ktorý sa od predchádzajúceho nedalo dostať, sa ako dôkaz nepočíta.

- **ARRIVE MANUAL** odmietne `409 ARRIVAL_TOO_FAR`, ak najnovšia známa poloha aj po zohľadnení presnosti a veku
  dokazuje, že vodič nie je do `taxido.dispatch.integrity.manual-arrival-radius-meters` (500 m) od nástupu.
  Bez akejkoľvek polohy je manuálny príchod povolený, ale sám nič nedokazuje.
- **COMPLETE** jazdu vždy dokončí. Platbu zadrží (`payment_hold`), ak príchod nebol STANDARD a vodič nikdy nebol
  videný pri nástupe (`PICKUP_NOT_CONFIRMED`), alebo ak je cieľ ďalej ako 500 m, vozidlo sa od nástupu nevzdialilo
  o viac ako arrival radius a nebolo pri cieli (`NO_MOVEMENT`). Bez čerstvej polohy (výpadok GPS/internetu) stačí,
  že od START uplynul čas, za ktorý sa vzdušná vzdialenosť dá prejsť rýchlosťou
  `max-speed-meters-per-second` (55 m/s).
  Rovnako ju zadrží (`EARLY_END_REQUESTED`, V81), ak zákazník počas jazdy požiadal o predčasné ukončenie, incident nie
  je uzavretý a po START sa nikde nezaznamenala poloha do 500 m od cieľa. Pri dosiahnutom cieli sa účtuje bežne.
- Zadržaná jazda nemá CAPTURE ani zárobok vodiča; DB trigger CAPTURE odmietne. ADMIN rozhodne cez
  `payment-decision` s telom `{"decision":"CAPTURE"|"RELEASE","note":"…"}`. Bez rozhodnutia GoPay worker po
  `taxido.payments.ride-review-window` (72 h, najviac 96 h) rezerváciu uvoľní (VOID). Otvorené prípady:
  `SELECT booking_id,reason,review_deadline FROM taxido.payment_hold WHERE decision IS NULL`; backend ich zapisuje
  do logu ako `RIDE_PAYMENT_HELD`. Worker musí bežať, inak rezerváciu uvoľní až GoPay.
- **Operations:** `GET /api/v1/admin/operations/holds?state=OPEN|DECIDED|ALL&page=` (po 50) a akcie `CAPTURE_HELD` /
  `RELEASE_HELD` volajú tú istú službu ako `payment-decision`, navyše s `Idempotency-Key` a `operations_audit`.
  Služba odmietne CAPTURE zrušenej či vypršanej rezervácie (`409 PAYMENT_AUTHORIZATION_INVALID`).
  Prehľad počíta nevyriešené zadržania a zaseknuté uvoľnenia (termín prešiel o 5 min, alebo rozhodnuté uvoľnenie
  nie je potvrdené do 15 min či jeho operácia zlyhala). Zaseknuté loguje aj watcher ako `RIDE_HOLD_RELEASE_OVERDUE`.

Pravidlá nechránia pred podvrhnutou (mock) GPS polohou.

## Rezervácia zrušená alebo expirovaná u GoPay (V82)

Dôkazom je iba autentifikované čítanie stavu platby (`CANCELED`/`TIMEOUTED`) pri autorizovanej, nezachytenej
platbe bez nášho uvoľnenia. Notifikácia len naplánuje čítanie; živá rezervácia sa navyše overuje najviac raz za
5 minút. Nedostupnosť, timeout, 429 a 5xx nie sú zrušenie. Fakt sa zapíše raz do `lost_reservation` a taký
intent sa už nedá zachytiť (trigger), ani administrátorským rozhodnutím.

- Nezačatá jazda (`SEARCHING`/`ASSIGNED`/`ARRIVED`): worker cez Dispatch uvoľní vodiča, objednávka je `CANCELLED`
  s dôvodom `PAYMENT_RESERVATION_LOST`, receipt `VOIDED`. Nová rezervácia sa bez zákazníka nevytvorí; štart je zablokovaný.
- Začatá alebo dokončená jazda: dokončí sa normálne, receipt je `RECONCILIATION_REQUIRED`, zárobok ostáva `REVIEW`
  a panel ju má vo filtri „Dokončené bez platby“. Automatické opakované účtovanie ani kompenzácia vodiča neexistuje.
