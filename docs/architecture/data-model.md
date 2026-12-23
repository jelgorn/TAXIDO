# Dátová architektúra TAXIDO

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| checked_ref_pay_08 | 2026-12-12 · V64, lokálny kandidát nad `d3440cc2be9b9c98894f7e6201918e34321e55bf`. [Overenie](../STATUS.md#pay-08). |
| checked_ref_data_fix_03i | 2026-12-11 · V63 v lokálnom kandidátovi nad `c5221e0072bc66e6969f72df5e50bb3c8eb0c81b`. [Overenie](../STATUS.md#data-fix-03i). |
| checked_ref_data_fix_03a | 2026-12-01 · baseline `97423d246ea5cee2f4799a531e73af09588477a8` + WP01 WIP. [Overenie](../STATUS.md#data-fix-03a). |
| checked_ref_data_fix_02 | 2026-11-30 · V51 a lokálny kandidát nad `d747184ce01dbf35b4a7db4b5823a66fe4b48a62`. [Overenie](../STATUS.md#data-fix-02). |
| checked_ref_finops_02 | 2026-11-29. V50 v lokálnom WIP nad `592a959f6cac416d76dc12ad5856d209da7f3485`. [Rozsah a overenie](../STATUS.md#finops-02). |
| checked_ref_finops_01b | 2026-11-28. Pracovný strom nad `beb4fbef1a6d87f859ef8afe7308de9948cab963`. [Overenie](../STATUS.md#finops-01b). |
| status | CURRENT |
| owner | Backend/DB maintainer; vlastníci domén |
| scope | Konceptuálny dátový model, vlastníctvo, významné väzby a integračné invarianty |
| sources | [Flyway](../../backend/src/main/resources/db/migration), [bootstrap](../../backend/docker/postgres/bootstrap.sql), [Java](../../backend/src/main/java/eu/taxido/backend), [systémový prehľad](overview.md), [overenia](../STATUS.md#overenie) |
| checked_at | 2026-11-25 |
| checked_ref | 922305777777205a7f04eee7b667a8019c778ad7 + AUTH-UX-01 WIP; aktuálna source identity a overenia v STATUS#auth-ux-01. Predchádzajúca referencia: 8a6a3cd8bcb59d34c8daef37125be57b137a530a + P6 documentation WIP; statická kontrola bez nových aplikačných/live behov. |
| checked_scope | AUTH-UX-01: Identity V42, Customer verification/recovery a web fallback; konfigurácia a overenie v STATUS#auth-ux-01. Predchádzajúci scope: CLEANUP-15: aktuálne migračné poradie V1–V41; pôvodný V31 inventár/ERD je historický podklad s aditívnymi rozšíreniami nižšie. Predchádzajúce rozsahy: RIDE-DETAIL-01 (2026-11-19): nová sekcia; ostatné sekcie zachovávajú pôvodnú provenance. Evidencia a source identity v STATUS#ride-detail-01. RIDE-DETAIL-02 (2026-11-19): hardening a nové dôkazy/návrhy, vlastné source identity v STATUS#ride-detail-02. |

## 1. Účel a overený baseline

FINOPS-01B pridáva vo [V48](../../backend/src/main/resources/db/migration/V48__google_usage_budget.sql)
usage counter pre logický billing scope, druh jednotky a obdobie. V50 používa UTC deň a
mesiac v `America/Los_Angeles` z jednej DB vzorky. Routes eviduje HTTP
pokusy, Matrix elementy. Routes súčet zahŕňa samostatne evidované čerpanie public a demo. Rozdiel
medzi celkovým a non-owned stropom chráni owned quote. Tabuľka obsahuje iba agregáty.

`taxido_app` môže agregáty čítať a volať ohraničenú rezervačnú funkciu. Politiku pri prvom commite
obdobia zadáva dôveryhodná konfigurácia deploymentu. Funkcia odmietne zmenu uloženej politiky.
V50 pridáva singleton `google_billing_policy` spravovaný vlastníkom DB. Funkcia odmietne
nepripnutý alebo odlišný scope. Runtime číta `google_usage_period` a nemá práva na zápis
bindingu ani counterov. Legacy agregáty ostávajú uložené. Pri nejednoznačnom cutoveri
rezervácie čakajú na uzavretie blokovaných období. Schválená retencia je
90 uzavretých dní a 13 uzavretých mesiacov. V48 neposkytuje runtime mazanie ani cleanup worker.
[Zdrojový stav a overenie](../STATUS.md#finops-01b)

Pred AUTH-UX-01 bol zdrojový rozsah Flyway V1–V41 na revízii uvedenej v metadátach; AUTH-UX-01 pridáva V42 v samostatnom scope nižšie. V34 vyžaduje PostGIS, V35 ruší manuálny dispatch/recovery, V36–V40 zavádzajú durable CARD-only GoPay a V41 zákaznícky detail jazdy. Aktuálne rozšírenia sú uvedené nižšie; živá DB sa v CLEANUP-15 nekontrolovala. [Výsledky](../STATUS.md#cleanup-15).

**Historický DOC-03B baseline:**

Statická kontrola vychádza z HEAD `c80a6600f3a1a3b1697d5ca502a212bb34de2f96` na `dev`, ktorý už obsahuje DOC-03A.
Prejdené boli migrácie V1–V30, verzionovaná PostgreSQL konfigurácia, repositories, služby a relevantné testové definície.
**Živá schéma nebola kontrolovaná a DB testy neboli v DOC-03B spustené.** Záver opisuje deklarovanú schému po V30,
nie stav lokálnej, staging ani produkčnej databázy. Skoršie výsledky majú vlastnú revíziu v STATUS.
Driver WIP nie je súčasťou nového databázového overenia. Tento dokument nevytvára API ani nové business pravidlá.

## 2. Fyzická schéma ako zdroj pravdy

[Migrácie](../../backend/src/main/resources/db/migration) po historickom EARN-01/V31 kumulatívne vytvárali **57 aplikačných tabuliek v schéme `taxido`**; nejde o počet dnešnej V41 schémy.
Flyway schema history je technická evidencia nástroja, nie ďalšia doménová tabuľka v tomto počte.
[Bootstrap](../../backend/docker/postgres/bootstrap.sql) vytvára schému a roly; `public` nie je aplikačný namespace.
Použitý lokálny/testovací PostgreSQL je podľa [Compose](../../backend/compose.yaml) 17.11; verzia nasadenej DB je UNKNOWN.

Čítať treba celé poradie, nie iba prvé CREATE TABLE. Napríklad V10 pôvodne povoľuje iba CASH, V28 pridáva CARD,
V29 vyžaduje intent pre nový CARD a V30 mení guard pre schválené mazanie intentov.
Typy, presné názvy constraints/indexov, delete actions a oprávnenia určuje SQL; tento prehľad nie je jeho kópia.

| Migrácie | Zodpovednosť zmeny |
|---|---|
| V1–V4 | Metadata, Identity, refresh rodiny a password reset |
| V5–V8 | Customer, Driver/Vehicle, onboarding audit a fleet |
| V9–V12 | Tarify/quote, Booking snapshot a idempotencia, search deadline, dispatch ponuky |
| V13–V15 | Atómová akceptácia/kapacita, príchod a štart jazdy |
| V16–V19 | Dokončenie/abort, release receipts, commit-time lifecycle integrita a historické uzavretia |
| V20–V23 | Least privilege, Google identita/OAuth, nové email kódy, ADMIN offer actor |
| V24–V27 | Aktuálna Driver poloha, automatický dispatch, push outbox a ride tracking |
| V28–V30 | Demo payments, intent pred Bookingom a schvaľovaná retention |
| V31 | Nemenný Driver DEMO earnings account, commission snapshot, accrual a payment confirmation event |
| V32–V35 | 15-sekundové automatické ponuky, historický H3 experiment, povinný PostGIS a dispatch bez manuálneho takeover |
| V36–V40 | CARD-only GoPay foundations, durable provider operácie/observations, integrita autorizácie a guards |
| V41 | Customer ride detail: adresné snapshoty, rating a súvisiace read väzby |
| V42 | Obmedzená oprava pending identity e-mailu; reset last_requested_at pre 60 s resend cooldown |
| V51 | Explicitná verzia JSONB cenových snapshotov a booking creation receipt |
| V52 | Dôkaz bezpečného legacy DEMO výberu, izolácia cleanupu a konečná kontrola termínu sandbox admission. [Platobný kontrakt](web-payment-intent-lifecycle.md#legacy-intent-retention-v52). |

Kandidát V52 nahrádza telá `taxido.cleanup_payment_intents` a `taxido.reserve_staging_sandbox_quote` pri zachovaní vlastníkov, ACL, podpisov funkcií a auditu. Fyzické väzby k intentu zahŕňajú jeho eventy, booking, payment record, GoPay payment a reconcile request. GoPay operácie, observations, audity, notification buckets a sandbox rezervácie sú odvodené cez provider parent alebo jeho identitu. Booking sa kontroluje aj cez spoločný quote. Sandbox approval môže rezervovať quote bez priameho FK na quote alebo intent. Cleanup pri `READ COMMITTED` kontroluje oba identifikátory pod zdieľaným zámkom. Admission získa write lock pred riadkom approval a budgetom a po zápise overí všetky tri termíny. Všetky existujúce constraints a triggery ostávajú v platnosti. [Finálne overenie](../STATUS.md#data-fix-03a-final).

<a id="persistent-json"></a>
### Perzistentné JSONB kontrakty

| Tabuľka a stĺpec | Aktuálny obsah |
|---|---|
| `pricing_quote.snapshot` | `PriceQuoteSnapshotV2` uchováva cenu, tarifu, účelový čas a vlastníctvo. |
| `booking.quote_snapshot` | Nemenná kópia finančného quote V2. Metre a trvanie pochádzajú z dostupného payloadu trasy. |
| `booking_creation_idempotency.response_snapshot` | `BookingCreationReceiptV2` uchová pôvodnú cenu, identitu a kontakt. Replay číta dostupné zastávky z DB projekcie. |
| `pricing_quote.confirmed_inputs` | Body v poradí pickup, dropoff (uložený JSON drží konštantné prázdne `stops`) a voliteľné opisy s klientom deklarovaným pôvodom. |
| `pricing_quote_route.route` | Metriky, geografická klasifikácia pre nacenenie a voliteľná plánovaná geometria. Tag poskytovateľa, služba a čas získania sú na riadku výsledku. |
| `dispatch_offer.route_preview` | Stĺpec garantuje prázdne pole. Náhľad otvorenej ponuky vzniká pri čítaní z oprávnených údajov trasy. |
| `identity_oauth_transaction.authorization_request` | Existujúci krátkodobý objekt obnovy OAuth požiadavky pri callbacku. |

V62 vyžaduje formát 2 vo všetkých troch finančných a idempotentných snapshotoch. Migrácia odmietne
databázu s V0/V1 ešte pred zmenou záznamov. Ilustračné migrácie finančného ledgeru na predchádzajúcich
schémach zostávajú v testoch. Verzie taríf, provízií, realtime a endpointov majú vlastné kontrakty.


Pri budúcej zmene JSON tvaru treba overiť aj kľúče používané v databázových CHECK a triggeroch.

## 3. Inventár dátových domén

Každý názov nižšie je skutočná tabuľka `taxido.<názov>`. Historický V31 zoznam pokrýva vtedajších 57 tabuliek vrátane auditov,
koordinačných a retenčných tabuliek. „Vlastník“ znamená backendovú zodpovednosť, nie samostatný DB login.

| Doména / modul | Vlastnené tabuľky | Účel, hlavné invarianty a migrácie |
|---|---|---|
| Bootstrap / infrastructure | `application_metadata` | Technické metadata; V1, runtime zápis odobratý vo V20 |
| Identity / identity | `identity_account`, `identity_credentials`, `identity_account_role`, `identity_session`, `identity_email_verification`, `identity_rate_limit`, `identity_refresh_family`, `identity_refresh_credential`, `identity_password_reset`, `identity_password_reset_notice`, `identity_role_grant_audit`, `identity_external_identity`, `identity_auth_method_audit`, `identity_oauth_transaction` | Účet, credentials, transportovo viazané sessions/refresh, email/reset, Google väzba a audity. Unique normalizovaný email, tokenové hashe, role/provisioning hranice; V2–V4, V7, V20–V22 |
| Customer / customers | `customer_profile` | Najviac jeden profil na účet, kontaktné údaje; V5, composite owner kľúč V10 |
| Driver / drivers | `driver_profile`, `driver_vehicle_assignment`, `driver_administration_audit`, `driver_current_location` | Approval, online presence, historické priradenia a posledný dispatch GPS bod; V6–V7, V13, V19, V24 |
| Vehicle / vehicles | `vehicle`, `vehicle_administration_audit` | Vozidlo, kapacita/kategória, approval a audit; V6–V7 |
| Fleet / fleet | `fleet`, `fleet_membership`, `fleet_driver_affiliation`, `fleet_vehicle_affiliation`, `fleet_audit` | Členstvo a historická príslušnosť; iba jeden aktuálny fleet affiliation pre daného vodiča/vozidlo, nie zákaz histórie; V8, V19 |
| Pricing / pricing | `pricing_tariff_version`, `pricing_quote` | Verzie taríf, scoped aktivácia a immutable quote snapshot/owner/cena/expiry; V9, dodatočný binding key V29 |
| Booking / bookings | `booking`, `booking_stop`, `booking_transition_audit`, `booking_creation_idempotency` | Prijatý snapshot, lifecycle, stops, audit a durable replay receipt; V10–V18, V28–V29 |
| Dispatch / dispatch | `dispatch_offer`, `dispatch_offer_audit`, `dispatch_capacity_reservation`, `dispatch_capacity_release_audit`, `automatic_dispatch_state`, `automatic_dispatch_audit`, `automatic_dispatch_quota`, `automatic_dispatch_quota_slot`, `ride_current_location` | Ponuky, rezervovaná kapacita, jej uvoľnenie, workflow lease/generation, spoločná kvóta a aktuálna ride poloha; V12–V19, V23, V25, V27 |
| Payments / payments | `payment_record`, `payment_event`, `payment_intent`, `payment_intent_event`, `legacy_card_booking`, `payment_intent_retention_policy`, `payment_intent_cleanup_audit` | Demo finančný stav, autorizácia pred Bookingom, immutable receipts, legacy register a schválený cleanup; V28–V30 |
| Notifications / notifications | `mobile_device_registration`, `push_event`, `push_delivery`, `push_pacing` | Driver device identita, šifrovaný routing, outbox fan-out, delivery lease a globálny pacing; V26 |
| Driver Earnings / earnings | `earning_account`, `earning_commission_policy`, `driver_earning`, `earning_event` | V31: stabilný účet vodiča, nemenná DEMO policy a pôvodný gross snapshot; UNIQUE Booking/rezervácia, presný completed/released FK a accepted vehicle/offer attribution. Event sequence 1 akruuje, 2 potvrdzuje iba existujúci úspešný DEMO PaymentEvent. Žiadny mutable balance ani delete/retention mechanizmus. |

EARN-01 dodatok (6. 11. 2026, baseline `70472235a79f697e645e1405962f8e64b75b093f` + dirty EARN-01):
Každá zo štyroch earnings tabuliek má runtime iba SELECT/INSERT. Nemennosť UPDATE/DELETE strážia triggery aj pri prístupe vlastníka schémy.
FK viažu účet na Driver/account, zárobok na pôvodný booking payment snapshot, completed timestamp a prijatú uvoľnenú rezerváciu.
Deferred triggery vyžadujú accrual receipt a správny owner/vozidlo/ponuku, pri confirmation presný úspešný settlement event.
PK/UNIQUE vynucujú jednu akruálnu položku na Booking a eventy 1/2 bez duplikátov; PostgreSQL overí aj HALF_UP províziu a rozklad gross.
Projekcie sú SELECT nad ledgerom; história ani policy sa neprepisujú. Neexistuje všeobecný runtime UPDATE/DELETE/TRUNCATE/DDL grant
ani nový SECURITY DEFINER vstup. Podrobné významy/konfiguráciu vlastní [backend](backend.md#17-taxido-earn-01-interný-demo-ledger-vodiča),
čerstvé migračné/ACL overenie [STATUS](../STATUS.md#earn01). Pôvodný DOC-03B baseline vyššie zostáva historicky rozlíšený.

## 4. Konceptuálny ERD

Všetky ERD hrany v tomto dokumente zobrazujú **existujúce FK**, nie odhadované joins.
`||` znamená presne jeden parent, `o|` nula alebo jeden, `o{` nula až mnoho.
Minimá detí vyjadrujú FK/unique vrstvu; ďalšie povinné receipts a stavové pravidlá vysvetľujú triggery nižšie.
Composite FK je v obrázku zhrnutý jednou hranou. Nie všetky FK, actor stĺpce a auditové tabuľky sú zakreslené.
ERD typ čiary neklasifikuje logickú väzbu; logické referencie bez FK sú výslovne oddelené v sekcii 5.

```mermaid
erDiagram
    identity_account ||--o| customer_profile : "FK account_id UNIQUE"
    customer_profile ||--o{ booking : "FK customer_id a owner_account_id"
    pricing_quote ||--o| booking : "FK quote_id UNIQUE"
    booking ||--o{ dispatch_offer : "FK booking_id"
    driver_profile ||--o{ dispatch_offer : "FK driver_id"
    dispatch_offer ||--o| dispatch_capacity_reservation : "FK accepted_offer kontext UNIQUE"
    booking ||--o| payment_record : "FK booking snapshot UNIQUE"
```

Ponuka nie je rezervácia. V13 rezervácia referencuje aj stav ACCEPTED tej istej ponuky cez generated stĺpec
a odložený composite FK. Booking, quote, ponuka a rezervácia si preto nemožno zamieňať ako jedno lifecycle úložisko.

## 5. Doménové väzby a kardinality

### Identity

```mermaid
erDiagram
    identity_account ||--o| identity_credentials : "FK a PK account_id"
    identity_account ||--o{ identity_account_role : "FK account_id"
    identity_account ||--o{ identity_refresh_family : "FK account_id"
    identity_refresh_family ||--o{ identity_refresh_credential : "FK family_id"
    identity_refresh_family o|--o{ identity_session : "nullable composite FK family_id account_id"
    identity_account ||--o| identity_email_verification : "FK account_id UNIQUE"
    identity_account ||--o| identity_external_identity : "FK a UNIQUE account provider GOOGLE"
```

Účet môže existovať bez password credentials, napríklad pri federácii. Google identita má PK `(provider,subject)`
a UNIQUE `(account_id,provider)`; CHECK v tomto baseline povoľuje iba GOOGLE, teda najviac jednu takú väzbu na účet.
Email samotný nie je provider subject. Family má transport WEB/MOBILE.
Partial UNIQUE na refresh credential povoľuje najviac jeden nespotrebovaný credential na family, nie iba jeden historický credential.
`identity_session.family_id` je nullable kvôli starším sessions. OAuth transakcia má osobitné nullable account/session FK,
hashovaný ticket/state a krátkodobý authorization request, nie úložisko Google refresh tokenov.

### Fleet a administratívne priradenie vozidla

```mermaid
erDiagram
    identity_account ||--o| driver_profile : "FK account_id UNIQUE"
    driver_profile ||--o{ driver_vehicle_assignment : "FK driver_id"
    vehicle ||--o{ driver_vehicle_assignment : "FK vehicle_id"
    fleet ||--o{ fleet_membership : "FK fleet_id"
    identity_account ||--o{ fleet_membership : "FK account_id"
    fleet ||--o{ fleet_driver_affiliation : "FK fleet_id"
    driver_profile ||--o{ fleet_driver_affiliation : "FK driver_id"
    fleet ||--o{ fleet_vehicle_affiliation : "FK fleet_id"
    vehicle ||--o{ fleet_vehicle_affiliation : "FK vehicle_id"
```

Historické assignment/affiliation záznamy sú 1:N. Partial UNIQUE `WHERE ended_at IS NULL` obmedzuje aktuálne priradenia:
jedno aktívne vozidlo na Driver a naopak, jedno aktuálne fleet affiliation na Driver/Vehicle,
jedno aktuálne členstvo pre pár fleet/account. Neznamená to, že účet nemôže byť členom viacerých flotíl.

### Booking a dispatch

```mermaid
erDiagram
    pricing_tariff_version ||--o{ pricing_quote : "FK tariff_version_id"
    booking ||--o{ booking_stop : "FK booking_id"
    booking ||--o| booking_creation_idempotency : "FK booking_id UNIQUE"
    booking ||--o{ booking_transition_audit : "FK booking_id"
    driver_vehicle_assignment ||--o{ dispatch_offer : "composite FK assignment driver vehicle"
    booking ||--o| dispatch_capacity_reservation : "FK booking_id"
    booking ||--o| automatic_dispatch_state : "FK a PK booking_id"
    automatic_dispatch_state ||--o{ automatic_dispatch_audit : "FK booking_id"
```

Hoci `booking_id` rezervácie nemá samostatný všeobecný UNIQUE, schéma po V30 v uvedenom baseline povoľuje
v platnom commitnutom stave najviac jednu rezerváciu na Booking, vrátane historickej `RELEASED` rezervácie.
V13 kombinuje najviac jednu `ACCEPTED` ponuku na Booking s `accepted_offer_id NOT NULL UNIQUE`
a `DEFERRABLE INITIALLY DEFERRED` composite FK na totožný Booking/Driver/Vehicle a generated stav `ACCEPTED`.
Partial UNIQUE indexy pre `ACTIVE` samostatne obmedzujú aktívnu kapacitu na booking/driver/vehicle.
V18 navyše pre overované assigned/execution stavy vyžaduje práve jednu rezerváciu a zhodné receipts.
Automatická koordinácia má nullable composite FK `(active_offer_id,booking_id)` na ponuku toho istého Bookingu.
Audit uvoľnenia je naviazaný na rezerváciu, terminálny Booking a pri abort aj zodpovedajúci audit; odložené väzby sú cyklické.

### Payments

```mermaid
erDiagram
    pricing_quote ||--o| payment_intent : "composite FK quote owner cena expiry UNIQUE"
    identity_account ||--o{ payment_intent : "FK owner_account_id"
    payment_intent ||--o{ payment_intent_event : "FK intent_id"
    booking o|--o| payment_intent : "intent.booking_id nullable UNIQUE FK"
    booking ||--o| payment_record : "composite FK snapshot UNIQUE"
    payment_intent o|--o| payment_record : "record.intent_id nullable UNIQUE FK"
    payment_record ||--o{ payment_event : "FK payment_id"
```

Existuje aj opačný nullable UNIQUE FK `booking.payment_intent_id` na intent. Obrázok ho nekreslí druhýkrát;
V29 deferred triggers kontrolujú vzájomný binding všetkých troch záznamov aj úspešnú autorizáciu.
Neúspešný nový intent nemusí a nesmie automaticky vytvoriť Booking. CASH a historické CARD záznamy nemožno
interpretovať ako povinne patriace k intentu. `legacy_card_booking` má PK/FK na Booking a zachováva pre-V29 výnimky.

### Lokácia a push

```mermaid
erDiagram
    driver_profile ||--o| driver_current_location : "FK a PK driver_id"
    booking ||--o| ride_current_location : "FK a PK booking_id"
    identity_session ||--o{ ride_current_location : "FK source_session_id CASCADE"
    driver_profile ||--o{ mobile_device_registration : "composite FK driver account"
    dispatch_offer ||--o| push_event : "FK offer_id UNIQUE"
    push_event ||--o{ push_delivery : "FK event_id CASCADE"
    mobile_device_registration ||--o{ push_delivery : "FK registration_id"
```

Ride bod má aj composite FK na rezerváciu/booking/driver. Dispatch bod V24 nemá session FK ani históriu vzoriek.
Device má account FK a nullable refresh-family FK `ON DELETE SET NULL`; aplikácia znovu overuje aktívnu rodinu a Driver oprávnenie.
Delivery je UNIQUE pre `(event_id,registration_id)`; generation sa musí revalidovať pri doručení.

| Logická referencia bez príslušného priameho FK | Kde sa význam kontroluje |
|---|---|
| `booking.tariff_version_id` → tarifa | V10 je to snapshot hodnota a JSON CHECK, nie priamy tariff FK; Booking odkazuje na quote. Payment binding používa ďalšie composite constraints |
| `fleet_audit.target_id` | Polymorfný cieľ operácie; FleetService/Repository, nie univerzálny FK |
| `automatic_dispatch_state.claim_owner`, `push_delivery.claim_owner` | UUID vlastníka workera/lease, nie identity account FK |
| `automatic_dispatch_quota_slot` → singleton quota | Aplikačný zamykací protokol; slot tabuľka nemá parent quota FK |
| `push_delivery.registration_generation` | Porovnanie s device generation v PushDelivery; nie FK na verziu registrácie |
| `payment_intent_cleanup_audit.intent_ids` | Pole identít odstránených intentov zámerne bez FK; musí zostať čitateľné po zmazaní |

## 6. Vlastníctvo a prístup zo Springu

Jeden monolit používa spoločnú DB a runtime rolu. Doménové vlastníctvo sa vynucuje application hranicami,
SQL umiestnením a vybranými [ModuleBoundaryTest](../../backend/src/test/java/eu/taxido/backend/ModuleBoundaryTest.java), nie loginom pre každý modul.
Customers/Drivers/Vehicles používajú JPA repositories; Drivers/Vehicles majú aj SQL/audit adaptéry. Identity, Pricing,
Bookings, Dispatch, Payments a Notifications majú explicitné JdbcTemplate repositories. Všetku persistence nemožno označiť za JPA.

| Doména | Repositories / zodpovedná služba | Relevantná testová definícia |
|---|---|---|
| Identity | [identity/repository](../../backend/src/main/java/eu/taxido/backend/identity/repository), IdentityService/RefreshSessionService | [RefreshSessionIntegrationTest](../../backend/src/test/java/eu/taxido/backend/RefreshSessionIntegrationTest.java) |
| Customer | [customers/repository](../../backend/src/main/java/eu/taxido/backend/customers/repository), CustomerService | [CustomerIntegrationTest](../../backend/src/test/java/eu/taxido/backend/CustomerIntegrationTest.java) |
| Driver/Vehicle | [drivers/repository](../../backend/src/main/java/eu/taxido/backend/drivers/repository), [vehicles/repository](../../backend/src/main/java/eu/taxido/backend/vehicles/repository), DriverService/VehicleService | [DriverOnboardingIntegrationTest](../../backend/src/test/java/eu/taxido/backend/DriverOnboardingIntegrationTest.java) |
| Fleet | [FleetRepository](../../backend/src/main/java/eu/taxido/backend/fleet/repository/FleetRepository.java), FleetService | [FleetIntegrationTest](../../backend/src/test/java/eu/taxido/backend/FleetIntegrationTest.java) |
| Pricing | [PricingRepository](../../backend/src/main/java/eu/taxido/backend/pricing/repository/PricingRepository.java), QuoteService | [RoutingQuoteIntegrationTest](../../backend/src/test/java/eu/taxido/backend/RoutingQuoteIntegrationTest.java) |
| Booking | [BookingRepository](../../backend/src/main/java/eu/taxido/backend/bookings/repository/BookingRepository.java), BookingService | [BookingReceiptIntegrityIntegrationTest](../../backend/src/test/java/eu/taxido/backend/BookingReceiptIntegrityIntegrationTest.java) |
| Dispatch | [dispatch/repository](../../backend/src/main/java/eu/taxido/backend/dispatch/repository), DispatchService/AutomaticDispatchCoordination | [DispatchAcceptanceIntegrationTest](../../backend/src/test/java/eu/taxido/backend/DispatchAcceptanceIntegrationTest.java), [AutomaticDispatchMultiJvmIntegrationTest](../../backend/src/test/java/eu/taxido/backend/AutomaticDispatchMultiJvmIntegrationTest.java) |
| Payment | [payments/repository](../../backend/src/main/java/eu/taxido/backend/payments/repository), PaymentIntentService/PaymentService | [BookingCreationIntegrationTest](../../backend/src/test/java/eu/taxido/backend/BookingCreationIntegrationTest.java), [RuntimeLeastPrivilegeIntegrationTest](../../backend/src/test/java/eu/taxido/backend/RuntimeLeastPrivilegeIntegrationTest.java) |
| Lokácia | [DriverLocationRepository](../../backend/src/main/java/eu/taxido/backend/drivers/repository/DriverLocationRepository.java), [RideLocationRepository](../../backend/src/main/java/eu/taxido/backend/dispatch/repository/RideLocationRepository.java) | [DriverLocationIntegrationTest](../../backend/src/test/java/eu/taxido/backend/DriverLocationIntegrationTest.java), [RideLocationIntegrationTest](../../backend/src/test/java/eu/taxido/backend/RideLocationIntegrationTest.java) |
| Push | [PushRepository](../../backend/src/main/java/eu/taxido/backend/notifications/repository/PushRepository.java), PushDelivery | [MobilePushIntegrationTest](../../backend/src/test/java/eu/taxido/backend/MobilePushIntegrationTest.java) |

## 7. Integrita, constraints a indexy

### Identita riadkov

Tabuľky prevažne používajú UUID `id`. Výnimky sú dôležité: `application_metadata.metadata_key`,
`identity_credentials.account_id`, composite PK `identity_account_role(account_id,role)` a
`identity_rate_limit(scope,subject_hash)`, `identity_external_identity(provider,subject)`,
`booking_creation_idempotency(owner_account_id,operation,key_hash)`,
`automatic_dispatch_state.booking_id`, location PK uvedené v ERD a číselné singleton/slot/policy kľúče.
Release audit má UUID `id` ako PK a samostatné UNIQUE `reservation_id`; nezamieňať tieto kľúče.
Foreign keys zahŕňajú aj approval/actor identity; ERD je zámerne nekreslí všetky.

### Vrstvy ochrany

- CHECK pravidlá overujú povolené stavy, časové poradie, rozsahy GPS, finite časy, hash formáty a sumy.
  Pricing/Booking používajú EUR a presné numeric hodnoty; gross musí súhlasiť s net + VAT a JSON snapshotom.
  V24/V27 DB technické GPS limity sú širšie než aktuálna aplikačná freshness/accuracy politika; tieto vrstvy nie sú totožné.
- V10 composite customer/owner FK viaže profil na správny účet. Unique quote_id zabraňuje druhému Bookingu z toho istého quote.
  Unique owner/operation/key a request hash chránia replay; kontrola request konfliktu patrí aj službe.
- [V13](../../backend/src/main/resources/db/migration/V13__atomic_dispatch_acceptance.sql) používa partial UNIQUE na ACTIVE capacity
  pre booking, driver a vehicle a UNIQUE accepted offer per booking. FK na ACCEPTED kontext je DEFERRABLE INITIALLY DEFERRED.
- [V16–V18](../../backend/src/main/resources/db/migration/V18__booking_state_receipt_integrity.sql) kombinujú immediate edge guards,
  composite FK a deferred receipt triggery. Samotná aktualizácia `booking.status` nestačí: assignment, accepted ponuka,
  arrival/start a terminal release musia mať konzistentné identity/časy/audity v tom istom commite.
  WAITING_PAYMENT a explicitné historické completed/aborted riadky bez nových časov majú priznané výnimky; nejde o nové podporované prechody.
- [V19](../../backend/src/main/resources/db/migration/V19__immutable_historical_closures.sql) zmrazí uzavreté intervaly a terminálne ponuky.
  Neopravuje minulé fakty. V23 pridáva skutočný ADMIN actor iba novým manuálnym ponukám, nie falošný backfill.
- [V25](../../backend/src/main/resources/db/migration/V25__automatic_dispatch_coordination.sql) chráni monotónnu generation/counters,
  režimy koordinácie a lease platnosť pri commite. Nie je náhradou Booking/Offer/Reservation business autority.
- [V28](../../backend/src/main/resources/db/migration/V28__demo_payments.sql) viaže payment record na presný Booking payment snapshot,
  stráži revízie/receipts a nemenné payment events. [V29](../../backend/src/main/resources/db/migration/V29__payment_intents_before_booking.sql)
  pridáva presný quote/owner/tariff/amount/currency/expiry FK, najviac jeden intent na quote,
  contiguous event revisions a jediný AUTHORIZE_STARTED/BOOKING_CREATED event. Nový CARD potrebuje durable úspešnú autorizáciu a vzájomný binding.
  V30 povoľuje iba schválenú úzku výnimku z mazania intent history; finančné records sa tým nemažú.

### Významné prístupové indexy

Indexy pre owner/created/id podporujú listy a keyset poradie; samotný index ešte nedokazuje query výkon.
Partial indexy pokrývajú SEARCHING deadline, OFFERED expiry/reconciliation, AUTO next_attempt a PENDING/CLAIMED delivery.
Tarify majú scoped version/active uniqueness; refresh má jeden nespotrebovaný credential na family.
Device installation je unique pre application/environment/installation a aktívny token hash je partial unique.
Location retention používa received_at indexy; payment intent backlog má status/expiry/id index.
Plný fyzický zoznam a predicates zostávajú v migráciách; EXPLAIN ani objemový profil DB sa v DOC-03B nemerali.

## 8. Transakcie, zámky a súbeh

- [BookingService](../../backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java) vytvára Booking, stops, audit
  a replay receipt v transakcii. [DispatchService](../../backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java)
  pri accept rezervuje kapacitu, uzavrie ponuky a priradí Booking atómovo; complete/abort uvoľnia kapacitu so zodpovedajúcimi receipts.
  Deferred constraints preto neznamenajú eventual consistency medzi samostatnými commitmi.
- Repositories používajú FOR UPDATE a vybrané FOR UPDATE SKIP LOCKED pre bounded workers.
  Existujú aj advisory locks: Fleet kontext (exclusive/shared), tarify/quote a device registrácia.
  Poradie účtových, Booking, Driver/Vehicle a offer zámkov treba zachovať podľa konkrétnej služby; nejde o jeden univerzálny globálny lock.
- Automatický dispatch a push používajú DB lease/generation fencing a spoločné kvótové/pacing riadky pre viac JVM.
  Expirácia lease sama nedokazuje, že externý provider nič nevykonal; UNKNOWN nie je bezpečné premeniť na úspech alebo slepý retry.
- [QuoteService](../../backend/src/main/java/eu/taxido/backend/pricing/application/QuoteService.java), automatická ETA evaluácia,
  [PaymentIntentService](../../backend/src/main/java/eu/taxido/backend/payments/application/PaymentIntentService.java) a
  [PushDelivery](../../backend/src/main/java/eu/taxido/backend/notifications/application/PushDelivery.java) oddeľujú príslušné provider I/O od business DB transakcií.
  CARD intent má samostatné durable authorization receipts, potom atómový Booking/payment binding cez MANDATORY hranicu.
  Toto tvrdenie sa nevzťahuje paušálne na každé volanie staršieho interného demo payment adaptéra.
- JPA a JdbcTemplate sa používajú v existujúcich Spring transakciách; zmena prístupovej vrstvy nesmie obísť doménové lock/receipt hranice.

### Realtime outbox V53–V54

[V53](../../backend/src/main/resources/db/migration/V53__transactional_realtime_outbox.sql)
derivuje invalidácie z existujúcich owner zápisov v tej istej transakcii. `realtime_policy`
drží epochu a default OFF, `realtime_head` poslednú pozíciu účtu a roly, `realtime_revision`
poradie zmeny v agregáte a `realtime_event` nemennú replay projekciu. Outbox nemá FK na
business históriu. Účet a agregát sú linkovateľné UUID. Runtime má SELECT a aplikácia
nepoužíva priame zapisovacie oprávnenie. Fyzický cleanup a erasure ostávajú na schválení.
[V54](../../backend/src/main/resources/db/migration/V54__realtime_projection_invalidations.sql)
do rovnakého outboxu premieta nový rating a zmeny odvodenej platnosti ponúk.
[Kontrakt, lock order a retencia](adr-005-transactional-realtime.md).

## 9. Bezpečnosť a DB roly

[Bootstrap](../../backend/docker/postgres/bootstrap.sql), [príprava V20 rolí](../../backend/docker/postgres/prepare-v20-roles.sql)
a [V20](../../backend/src/main/resources/db/migration/V20__runtime_least_privilege.sql) rozlišujú:

| Rola | Účel a hranica |
|---|---|
| `taxido_bootstrap` v lokálnom Compose | Inicializácia DB/rolí; nie runtime credential backendu |
| `taxido_migration` | Vlastník schémy a explicitný migračný login; bez CREATEROLE/SUPERUSER v bootstrap definícii |
| `taxido_app` | Spoločný runtime login, USAGE schémy a konkrétne table/column grants; žiadne všeobecné DDL oprávnenie |
| `taxido_role_writer` | NOLOGIN vlastník vybraných SECURITY DEFINER provisioning funkcií; runtime jeho členstvo nezdedí |
| `taxido_admin_provisioner` | NOLOGIN oprávnenie pre dedikovaný lokálny first-admin provisioning principal; nie HTTP ani migračný login |

Role granty a prvý ADMIN sa nerobia ľubovoľným INSERT runtime roly do role tabuľky. SECURITY DEFINER vstupy
majú vlastné validácie, obmedzený EXECUTE a fixný search_path; nejde o všeobecnú obchádzku doménovej autorizácie.
V26 push cleanup a V30 intent cleanup sú ďalšie úzke definer vstupy; ich existencia nedáva runtime všeobecný DELETE.
Presné efektívne ACL sú výsledkom všetkých GRANT/REVOKE v poradí migrácií, nie iba počiatočného bootstrapu.

Least privilege sa kombinuje so Spring session/role/ownership kontrolami, nejde o tvrdenie o per-user DB login alebo row-level-security politike.
Tokenové hashe nie sú plaintext credentials; device routing ciphertext potrebuje aplikačný kľúč mimo DB dát.
Údaje, environment secrets ani účty v živej DB sa pri tejto kontrole nečítali.

## 10. Lifecycle migrácií

[Maven migration profil](../../backend/pom.xml) má explicitné Flyway ciele, filesystem location, validate-on-migrate,
createSchemas=false a cleanDisabled=true. [Runtime konfigurácia](../../backend/src/main/resources/application.yaml)
používa `taxido_app`, vypnutý Flyway/SQL init a Hibernate ddl-auto=validate. Compose bootstrap sa uplatňuje na novú DB.
Existujúce migrácie/checksumy sa neprepisujú; oprava potrebuje novú migráciu a kompatibilitný test.

Migrácia môže meniť dáta: V22 zahadzuje neupgradovateľné staré email proofs, V29 vypĺňa legacy CARD register.
Preflight vo V18/V19 kontroluje historické receipt väzby a pri nekonzistencii skončí chybou namiesto vymyslenej opravy.
Nie každý enum stav je aktívne podporovaný business prechod. Historické výnimky sa nesmú spätne dopĺňať falošnými timestampmi.
DOC-03B žiadnu migráciu, bootstrap ani Flyway clean nevykonal.

## 11. Retention a cleanup

| Dáta | Implementovaný mechanizmus a limit |
|---|---|
| Identity operatívne dáta | IdentityRepository cleanup odstraňuje rate-limit/email okná po dodatočnom dni a expirované sessions/refresh rodiny po 7 dňoch; CASCADE väzby rešpektujú schému. PasswordResetRepository má reset expiry + 1 deň a notices created + 7 dní; OAuth ledger sa purguje po expiry |
| Driver/ride GPS | Uchováva sa iba posledný bod. DriverLocationRepository/RideLocationRepository mažú bounded batches LIMIT 500 so SKIP LOCKED; retention je konfigurovateľná, verzionovaný default 5 minút. Read freshness a fyzické zmazanie sú rozdielne hranice |
| Push V26 | `cleanup_mobile_push()` maže najviac 500 events starších než expiry + 7 dní (delivery cez CASCADE), revokuje/sanitizuje neaktívne device po 30 dňoch a maže staré revoked device bez delivery referencií v bounded batch |
| Payment intents V30 | Default OFF. Schválená policy vyžaduje approval reference, 7–3650 dní a batch 1–100. Funkcia znovu overuje live ADMIN/session, zamkne policy a idempotentný batch; eligible sú staré REJECTED/EXPIRED bez Bookingu, payment record, autorizácie či claimu. Events/intent zmaže s immutable cleanup receipt v jednej transakcii |
| Business a finančná história | Žiadny všeobecný automatický purge Bookings, reservations, payment records alebo auditov sa tým nezavádza. UNKNOWN/PENDING/AUTHORIZED ani úspešne autorizované EXPIRED intenty nie sú V30 cleanup kandidáti |

V30 nemá automatický scheduler: je to explicitný schválený ADMIN batch cez application hranicu.
Cleanup audit uchováva minimálne identity už zmazaných pokusov; nesmie byť modelovaný FK na odstránené riadky.
Ochrana histórie môže byť kombináciou runtime ACL, immediate guardu a deferred constraint, nie vždy rovnakým triggerom.
Nie je to schválený všeobecný GDPR/finančný retenčný plán ani prísľub nulového rastu DB.

## 12. Limity a otvorené otázky

- Bez introspekcie živej DB nie sú potvrdené drift, skutočné ACL/owner, aplikované checksumy, objemy, bloat, query plány ani backup/restore pripravenosť.
- Tento konceptuálny ERD vyberá významné FK a negeneruje úplný fyzický diagram. Vlastníctvo dát neznamená nezávislé mikroservisy alebo databázy.
- RLS ani nové tenant/partitioning pravidlá sa tu nezavádzajú. Reálna platobná integrácia, právna retention a archivačný režim potrebujú samostatné rozhodnutia.
- Prípadný budúci fyzický ERD možno generovať z izolovanej DB vytvorenej presne migráciami a z pg_catalog FK/unique/nullable údajov.
  Musí zaznamenať commit a toolchain, oddeliť aplikované SQL od logických referencií a mať drift kontrolu. Generátor sa v DOC-03B nezavádza.

## 13. Navigácia a dôkazy

Fyzickú schému vlastní [Flyway](../../backend/src/main/resources/db/migration), konceptuálne vysvetlenie tento dokument,
systémové kontajnery [overview](overview.md). [Index](../README.md) registruje autoritu;
[FEATURE_MATRIX](../FEATURE_MATRIX.md) vlastní implementáciu/aktiváciu a [STATUS](../STATUS.md#overenie) vykonané overenia.
Testové odkazy v sekcii 6 sú definície, nie nový PASS tohto HEAD.

Osobitne relevantné sú [BookingReceiptIntegrityIntegrationTest](../../backend/src/test/java/eu/taxido/backend/BookingReceiptIntegrityIntegrationTest.java)
(deferred receipts, rollback, migračné historické výnimky), [HistoricalClosureIntegrityIntegrationTest](../../backend/src/test/java/eu/taxido/backend/HistoricalClosureIntegrityIntegrationTest.java)
(nemenné uzavretia) a [RuntimeLeastPrivilegeIntegrationTest](../../backend/src/test/java/eu/taxido/backend/RuntimeLeastPrivilegeIntegrationTest.java)
(runtime oprávnenia a retenčné hranice). Podrobný payment kontrakt vlastní [intent lifecycle](web-payment-intent-lifecycle.md).
Historické migračné reporty sa týmto dokumentom neprepisujú.

## PostGIS a prevádzkové zóny

V35 uchováva jednu poslednú prijatú vzorku na vodiča v `driver_current_location`.
Autoritatívne sú lat/lng, presnosť a GPS časy. V34 generuje `geo_point geography(Point,4326)`
v poradí longitude/latitude. GiST `driver_current_location_geo_idx` podporuje `ST_DWithin`
a priestorové poradie. Existujúci GPS cleanup a pravidlá prijatia vzorky ostávajú v platnosti.

`dispatch_operating_zone` používa schvaľované MultiPolygon 4326 s nezávislým CUSTOMER
alebo DRIVER účelom. Partial GiST nad aktívnymi zónami podporuje `ST_Covers`.
Runtime má SELECT. Zóny sú predvolene vypnuté a Bratislava je neaktívny DRAFT.

V33 a optional SQL sú súčasťou nemennej Flyway histórie. V34 preberá už aplikovanú optional
spatial V1, prípadne spatial model vytvorí, a odstraňuje H3 stĺpce, index a trigger. V35
zakazuje nové manuálne ponuky a takeover pre runtime. Historické ponuky, rezervácie,
ABORTED bookingy a audity zostávajú uložené. PostGIS v `taxido_geo` vlastní bootstrap owner.
Spustenie a upgrade opisuje [runbook](../../backend/README.md#postgis-only).


## GoPay v3 card-only extension (GOPAY-02)

V64 adds durable mutation send certainty, the STATUS budget and a REVIEW reason to the
existing GoPay operation. The immutable review request links its actor and original operation
to the candidate payment ID and evidence reference. A terminal verification outcome can be
written once. VERIFIED references a matching STATUS observation created under the current lease.
Operation audits and provider observations remain append-only. A reviewed mutation can settle
only through matching provider evidence and the existing booking, amount, currency and
authorization constraints. V2 pricing and receipt snapshots are untouched by the upgrade.
Legacy UNKNOWN CREATE without a provider ID enters REVIEW. Known-ID UNKNOWN work is given a new
STATUS budget. Existing active leases retain their fencing. [Recovery contract](web-payment-intent-lifecycle.md#txd-005006-durable-recovery)

PAY-08 uses V64 as shipped. The locked `gopay_payment` facts drive receipt transitions.
Immutable observations keep `UNIQUE(operation_id,lease_token)`. A financial event references
the durable mutation, including when a STATUS observation confirms it. The receipt advances
once per new effect and retains `UNIQUE(payment_id,revision)`, `UNIQUE(actor_account_id,key_hash)`,
all FKs, and the deferred receipt checks. A historical receipt already regressed by the
previous implementation can regain CAPTURED with an appended RECONCILE revision. Historical
events and the original settlement time are preserved. Sandbox earnings still derive their
status from the existing receipt, provider and operation joins over immutable earning terms.
[Settlement contract](web-payment-intent-lifecycle.md#pay-08-confirmed-settlement-and-status-replay)

V36–V39 are append-only changes after the existing V35 head. Existing migration contents remain
unchanged. New CASH is rejected and existing CASH rows frozen. PaymentIntent retains consent and
quote ownership, with generated EUR cents and a GOPAY mode. Provider snapshots, fenced operations,
S2S observations, coalesced notification hints, append-only revision audit and reconciliation request
identities extend that owner. Existing PaymentRecord/Event distinguish AUTHORIZED, CAPTURED,
VOIDED, REFUNDED and RECONCILIATION_REQUIRED from historical DEMO. Financial facts require
matching provider observations/leases and eligible Booking state; current auth proof guards binding.
No card data, OAuth secret/token or raw payload is stored. Full schema authority remains the
[migrations](../../backend/src/main/resources/db/migration); [lifecycle](web-payment-intent-lifecycle.md)
explains ownership and transitions. Activation and real Sandbox evidence remain separate.

## RIDE-DETAIL-01 / V41

Schému vlastní [V41](../../backend/src/main/resources/db/migration/V41__customer_ride_details.sql).
Driver vlastní nullable `display_name` a `image_id`, immutable `driver_profile_image` (serverový PNG,
actor, čas); Vehicle vlastní nullable `color`. Pricing vlastní immutable `pricing_quote_place` podľa
pozície bodu. Booking kopíruje adresné popisy/pôvod/verification do `booking_stop` pri vytvorení.
Ani opis ani Place ID nemenia cenové/geografické rozhodnutia.

Dispatch vlastní immutable `dispatch_ride_snapshot` viazaný na konkrétnu kapacitnú rezerváciu;
trigger ho vytvorí atomicky pri INSERT rezervácie. Runtime má iba SELECT, trigger je SECURITY DEFINER
s fixným search_path a bez PUBLIC EXECUTE. Nezavádza nový dispatch ani prechod stavu.
Booking vlastní `booking_driver_rating`: owner FK, snapshot composite FK, jedna hodnota 1–5 na jazdu,
index driver_id, DB validácia vodiča cez COMPLETE audit. Runtime nemá UPDATE/DELETE ratingu ani snapshotu.

Migrácia nič nemaže ani nevymýšľa historické dáta. Staré opisy sú null/UNKNOWN/UNVERIFIED, staré
rezervácie bez snapshotu sa nedopĺňajú dnešnými profilmi. Fotografia ostáva verziou z priradenia;
rating priemer je aktuálny agregát skutočných hodnotení. API/retencia: [backend](backend.md#ride-detail-01).


<a id="ride-detail-02-retention"></a>
## RIDE-DETAIL-02 — privacy a retenčný návrh na schválenie

**DRAFT / NEEDS_REVIEW — kandidátske produktové lehoty, nie právne určenie povinností ani zapnutý cleanup.**
V41 nemení retenčnú politiku. Verzie fotografií, snapshoty, opisy a ratingy sa dnes automaticky nemažú.
Owner-only čítanie a `no-store` neobmedzujú fyzickú dobu uchovania; stará fotografia ostáva prístupná
vlastníkovi dokončenej jazdy aj po neskoršej zmene profilu. Rast a trvanie prístupu sú otvorené privacy riziko.

| Dáta | Kandidátske pravidlo na schválenie | Nutná technická a schvaľovacia hranica |
|---|---|---|
| Aktuálna fotografia vodiča | Počas aktívneho zákazníckeho profilu; po nahradení/ukončení prejde medzi historické verzie | Privacy/product owner musí schváliť účel; aktívne jazdy a aktuálny profil sa nesmú poškodiť |
| Historická fotografia | Zobrazenie a uchovanie do 90 dní od poslednej terminálnej jazdy, ktorá verziu používa; bez current-profile/active-ride referencie | Návrh vyžaduje explicitný redacted stav, schválenú novú migráciu, kontrolované oprávnenia a audit. Dnešné immutable FK/ACL nedovoľujú jednoduchý DELETE; žiadny CASCADE ani mazanie finančnej histórie |
| Adresy, meno vodiča, EČV a identifikovateľné ratingy v zákazníckej histórii | Kandidát 12 mesiacov na zákaznícke zobrazenie; dlhšia podkladová evidencia len podľa osobitne schváleného účelu/rozvrhu | Neznamená automatické fyzické zmazanie po 12 mesiacoch; finančné/auditné lehoty určuje príslušný vlastník. Anonymizácia ratingu nesmie porušiť owner/snapshot FK alebo zavádzať falošný agregát |
| Nepoužité staré fotografie | Kandidát 30 dní po nahradení, iba ak nemajú žiadnu profilovú ani ride referenciu | Schválený bounded batch + audit, žiadne nové runtime DELETE privilégium v tejto úlohe |
| Backup/export kópie | Kandidát rotácie 35 dní a obmedzeného šifrovaného prístupu | Prevádzka musí overiť skutočné zálohy, obnovu a prenesenie redakčných požiadaviek; toto nie je tvrdenie aktuálnej konfigurácie |

Otvorená reklamácia/bezpečnostné vyšetrovanie môže mať explicitný, časovo kontrolovaný hold s vlastníkom;
po jeho skončení sa znovu posúdi oprávnený účel. Pred aktiváciou treba schváliť lehoty a právny základ,
vlastníkov rozhodnutí, zákaznícky prístup, exporty/backups, výnimky a audit. Implementácia musí zvládnuť
súbežný nový assignment bez odmazania fotografie a zachovať booking/payment/reservation/audit väzby.
Žiadne z týchto pravidiel sa v RIDE-DETAIL-02 nezačalo vykonávať a žiadne historické údaje sa nemažú.

## AUTH-UX-01 — Identity V42 (2026-11-25)

Na baseline `922305777777205a7f04eee7b667a8019c778ad7` + AUTH-UX-01 WIP pribúda V42; predchádzajúci V41 inventár vyššie je historický scope. `correct_pending_email(uuid,text)` je SECURITY DEFINER s fixným search_path a iba EXECUTE grantom pre runtime. Mení výhradne pending účet bez verified timestampu, rešpektuje unikátnosť adresy; aplikačná služba pred volaním vyžaduje heslo a zachováva OTP rozpočty. Nový `identity_password_reset.last_requested_at` zachováva existujúce challenge, credential hashe, TTL, účely a permissions; resend rotuje verifier až po 60 s. Nevzniká paralelný session/token model ani nová tabuľka. Živá DB nebola migrovaná. [Kontrakt](../product/android-customer-authentication.md), [overenie](../STATUS.md#auth-ux-01).

## DATA-FIX-03I — miesta, výsledok routingu a finančný dôkaz

ARCHITECTURE-SIMPLIFICATION-02 v existujúcej schéme V68 spracuje Place ID vo vstupe do Google Routes.
`pricing_quote.confirmed_inputs` uchová dočasný bod a označenie PLACES bez názvu, adresy alebo ID.
`booking_stop` preberie iba prevádzkový bod a jeho pôvod. V65 a V67 riadia cleanup quote a booking
súradníc. Účtovná verzia snapshotu, historické ceny a GoPay väzby používajú existujúce tabuľky.

V62 držala vstupné body, opisy aj výsledok routingu v `pricing_quote_route`. Zastávky uložené
pri vytvorení jazdy mali len poradie a druh. Ich čítanie, vrátane replayu, záviselo od payloadu trasy.
V63 používa existujúci `booking_stop` pre potvrdené miesta a jeden stĺpec na `pricing_quote` pred
checkoutom. Alternatíva so samostatnou tabuľkou by duplikovala alebo nahradila existujúce väzby na zastávky
a rozšírila zápis aj migráciu. V63 ponecháva projekciu `booking_route_stop` s rovnakými stĺpcami, priamo nad `booking_stop`.

| Údaj a vlastník | Zápis a pôvod | Čítanie a životný cyklus |
|---|---|---|
| Potvrdené vstupy · Pricing | `POST /quotes` validuje body, poradie a zodpovedajúce opisy. Uloží ich pod tým istým quote ID v `confirmed_inputs` v transakcii s cenou a výsledkom routingu. | Nový checkout vyžaduje platný vlastnený quote s kompletnými vstupmi a metrikami. Zmena bodu alebo poradia vyžaduje nový quote. Expirácia ukončí možnosť vytvorenia, údaje môže ponechať. |
| Miesta jazdy · Bookings | Vytvorenie kopíruje presné potvrdené vstupy z uzamknutého quote do `booking_stop`. `source` je deklarovaný spôsob výberu/súradníc. Prítomný `name` alebo `formatted_address` je samostatný neoverený klientsky opis. `verification=UNVERIFIED` je stav overenia oboch. Place ID je v existujúcom wire kontrakte, uloženie je blokované. | Dispatch, aktívna navigácia, detail, zoznam a creation replay čítajú booking stop podľa svojich oprávnení. Historické zastávky bez dostupného V62 zdroja zachovajú poradie a neznámu polohu. |
| Výsledok routingu · Pricing | `pricing_quote_route` uchová dôveryhodné metre, sekundy, voliteľnú plánovanú polyline, klasifikáciu pokrytia, provider tag a odvodenú službu. `acquired_at` je čas prijatia výsledku backendom, pri existujúcom V62 výsledku ostáva neznámy. | Nový checkout vyžaduje výsledok s platnými metrikami. Existujúca jazda používa potvrdené miesta. Customer detail môže zobraziť geometriu, Driver história voliteľné metriky, podľa dostupnosti. |
| Dohodnutá cena · Pricing a Bookings | V2 `pricing_quote.snapshot` a `booking.quote_snapshot`, relačná suma, mena a verzia tarify, s existujúcim zaokrúhľovaním. | Stabilná cena a rozpis pre booking a účtenku. Odstránenie metrík môže znemožniť reprodukovať výpočet. Prijatá cena ostáva čitateľná. |
| Platba, replay a zárobky · Payments, Bookings a Earnings | Existujúci autorizovaný intent, payment record, V2 creation receipt a ledgery vrátane verzie provízie. | Recovery a finančné čítania pracujú s uloženými identitami a finančnými faktami. Zastávky replay pridáva z `booking_stop`. |

V63 presúva vstupy z V62 v jednej migrácii. Ak dostupný V62 výsledok nepasuje k uloženému počtu
a poradiu zastávok, migrácia zlyhá bez čiastočného presunu. Chýbajúce zdroje, ktoré už vo V62
viedli k neznámej polohe, sa nedopočítavajú. Finančné riadky a V2 formát sa nemenia.
Správca po schválení môže samostatne odstrániť geometriu alebo výsledok routingu. Prípadný postup
musí vylúčiť platné ponuky, rozpracovaný checkout a aktívne jazdy a posúdiť kópie rovnakého obsahu
v oboch úložiskách miest. Runtime má naďalej SELECT/INSERT. V63 nezavádza automatické vyradenie ani novú retenčnú lehotu.
Historické výsledky v `pricing_quote_route` naďalej môžu obsahovať metriky a plánovanú geometriu
od poskytovateľa. Finančné V2 snapshoty zachovávajú sumy odvodené z výpočtu, pričom trasa a
súradnice zostávajú v príslušných prevádzkových úložiskách. Staršie zálohy môžu obsahovať pôvodný
V62 formát. Ich životnosť a povolené použitie riešia D04 a pravidlá záloh.

[Migrácia V63](../../backend/src/main/resources/db/migration/V63__separate_confirmed_places.sql) ·
[API a kompatibilita](../product/google-routes-pricing.md#aktuálny-kontrakt-v2) · [Overenie](../STATUS.md#data-fix-03i).

**Retenčný kontrakt V65–V67.** V65 a V67 definujú retenciu dočasných bodov so zdrojom `PLACES` a čítanie existujúcich snapshotov. Nový priamy zápis z výberu Places je blokovaný, kým tarifný resolver vyžaduje klasifikáciu súradníc voči coverage bunkám. Ponuka používa existujúcu expiráciu, predvolene päť minút. Minútový cleanup odstráni jej `confirmed_inputs` bez zásahu do ceny. Pri terminálnom stave jazdy databáza v rovnakej transakcii odstráni súradnice Places zastávok. Minútový cleanup má pre nedokončené jazdy strop 24 hodín. Poradie, pôvod bodu a finančné snapshoty zostávajú. [Lokálny postup](../demo/README.md#lokálne-taxido-demo-s-google-api-a-gopay-sandbox)

## História jázd a súkromie D04-FIX-02

Rozhodnutie vlastníka ruší 29/30-dňovú politiku pôvodného draftu. Nasledujúca tabuľka opisuje
historický stav V62. Aktuálne uloženie vlastní [DATA-FIX-03I](#data-fix-03i--miesta-výsledok-routingu-a-finančný-dôkaz).
V1–V60 zostávajú v
histórii Flyway. V61 oddeľuje oprávnené údaje trasy do `pricing_quote_route` a V62 vyžaduje V2
pre quote, booking a idempotentné potvrdenie vytvorenia. V62 zastaví upgrade nad V0/V1.
Čisté dev prostredie sa inicializuje na novej PostgreSQL/PostGIS databáze.
[Postup a syntetický seed](../demo/README.md#čistá-lokálna-databáza-a-syntetický-seed-v2).

| Pôvod a účel | Uloženie a prístup |
|---|---|
| Oprávnené body z GPS, nezávislý výber, syntetické dáta | Jeden záznam `pricing_quote_route` s provider tagom a označením pôvodu bodov. Runtime má SELECT a INSERT. `booking_route_stop` spája body s poradím zastávok. |
| Finančné a obchodné fakty | V2 finančný snapshot, tarifa, DPH, platba, refund, účtovné korekcie a zárobky používajú existujúce kontrakty. Replay obnovuje pôvodnú cenu a identitu a pripája zastávky z oprávneného zdroja. |
| Zákazník | Vlastník jazdy vidí vlastnú históriu, dostupné zastávky, plánovanú trasu s pôvodom, cenu a platobné potvrdenie. Päťminútová platnosť quote riadi checkout. |
| Vodič | Akceptovaná aktívna jazda sprístupňuje presné podklady pre navigáciu a autorizovaný kontakt. Po ukončení sa vracia identifikátor, čas, stav, kategória, povolený odhad metrov a trvania a finančný prehľad. Zárobky sa naďalej čítajú z ledgera. Presné body, plné adresy, kontakty a geometria do výstupu histórie nevstupujú. Podľa rozhodnutia vlastníka (2026-12-23) sa obmedzenie presných adries týka obdobia pred prijatím ponuky (iba oblasti) a po ukončení jazdy, nie aktívnej jazdy. História vodiča obsahuje iba názov ulice nástupu a cieľa bez čísla domu (`pickupStreet`, `destinationStreet`). Server ho vypočíta pri vytvorení objednávky (V70 `booking_stop.approximate_place`) rovnako pre web aj Android, a len z textu napísaného človekom (`source=MANUAL`). Názvy z Google (Places, geokódovanie bodu z mapy alebo GPS) nemajú potvrdené povolenie na uloženie a neukladajú sa; riadok sa vtedy vodičovi nezobrazí. Žiadne ďalšie volanie Google API sa pre históriu nerobí. Schválený zdroj popisných približných oblastí aktuálne chýba. |
| Places a Places UI Kit | Vyhľadávací náhľad ostáva v klientovi. Zákazník pre odhad a quote nezávisle zvolí bod na mape alebo získa polohu zariadenia. Server odmieta deklarované Places polia a Place ID pred volaním routera. |
| Google Routes a Matrix | Živá aktivácia zostáva vypnutá. Živé výsledky Google Routes nepatria do V2 úložiska. Testovací server na loopback používa syntetické odpovede s vlastným označením. Existujúce krátke ETA okno a rozpočtové počítadlá majú samostatný účel. |
| GPS vodiča a sledovanie jazdy | Existujúca kontrola čerstvosti a krátke technické TTL zostávajú účinné. |

Produkčné oprávnenia poskytovateľov, GDPR retencia a mazanie, životný cyklus záloh a konečná lehota
histórie ostávajú otvorené v [issue #69](https://github.com/jelgorn/TAXIDO/issues/69). Verejné podmienky
opisujú rozsah služieb. Aktivačné rozhodnutie vyžaduje konkrétnu zmluvu, billing a povolenia pre dané polia.
[Google EEA podmienky](https://cloud.google.com/terms/maps-platform/eea/maps-service-terms).
[História a potvrdenia Uber](https://help.uber.com/en-GB/riders/article/how-do-i-get-a-copy-of-this-trips-receipt?nodeId=9728e3dc-cbe6-4e91-aac2-203d8a8e4461).
[Súkromie cestujúcich Uber](https://help.uber.com/en/riders/article/privacy-protection-for-riders?nodeId=74ecf382-9922-40d9-b4f6-6e5b6f30bea4).
