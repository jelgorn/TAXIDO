# Mobilné push doručovanie — MD01 a DEMO-08-I

Push je minimálny signál na serverové čítanie. Dispatch vlastní ponuky a rezervácie, Bookings stav jazdy,
Payments potvrdený platobný stav a Identity účty a relácie. Android používa existujúcich vlastníkov príkazov.
Rozsah vychádza z [DG-09, DEC-05, DEC-07 a AC-08](DEMO-PLAN-01.md). Perzistentný inbox je DEFERRED.

## Transakčný invariant a hranice modulov

```mermaid
sequenceDiagram
    participant AD03
    participant Dispatch
    participant DB as PostgreSQL
    participant Worker as Notifications worker
    participant FCM
    participant Android
    AD03->>Dispatch: createAutomaticOffer(decision)
    Dispatch->>DB: locks + nový SYSTEM OFFERED + audit
    Dispatch->>DB: PushEvents (MANDATORY): event + device generation snapshot
    Dispatch->>DB: AD03 coordination + COMMIT
    Worker->>DB: SKIP LOCKED claim + COMMIT
    Worker->>Dispatch: send-time actionable read
    Worker->>DB: fenced attempt + global pacing + COMMIT
    Worker->>FCM: HTTP v1 (bez DB/business lockov)
    FCM-->>Worker: provider accepted / sanitized error
    Worker->>DB: fenced terminal/retry confirmation
    FCM-->>Android: minimálny signál
    Android->>Android: generic notification podľa permission
    Android->>Dispatch: po vedomom tap: /me + vlastný bearer GET
    Android->>Dispatch: iba po potvrdení vodiča existujúci ACCEPT
```

V45 rozširuje tabuľky založené vo V26. `PushEvents` má propagation MANDATORY. Dispatch zapisuje novú SYSTEM
ponuku, potvrdené stiahnutie a uvoľnenie rezervácie, Bookings potvrdený prechod a GoPay lifecycle nový stav
po autoritatívnom pozorovaní a zápise platby. Replay existujúcej ponuky, COMPLETE a callback opakuje pôvodný
výsledok. `UNIQUE(offer_id,event_type)` a `UNIQUE(booking_id,event_type)` ohraničujú logické udalosti aj pri
opakovanom volaní. Rollback zahŕňa event aj delivery. Po commite zostávajú trvalé.

Notifications používa aplikačné porty `PushOfferAccess`, `PushBookingAccess` a `PushPaymentAccess`.
Business lock ordering Fleet → Accounts → Booking → Driver/Vehicle → Offer ostáva zachovaný.
Outbox zápis nepreberá registračný advisory lock. Sieťový provider odmietne volanie v DB transakcii.

DB constraint viaže Customer event na `(booking_id,owner_account_id)`, Driver offer na `(offer_id,driver_id)`
a Driver ride update na pôvodnú rezerváciu `(reservation_id,booking_id,driver_id)`.
Delivery obsahuje snapshot registračnej generácie, status, attempts, due time, claim owner/generation/lease
a výsledok. Šifrovaný FID zostáva iba v registrácii. Fan-out vyberá existujúce aktívne povolené registrácie
rovnakej roly, application ID a prostredia. Nová registrácia dostáva až nasledujúce udalosti.

## Registrácia zariadenia

| App | Metódy a cesta | Čítanie identity |
|---|---|---|
| Customer | `PUT/DELETE /api/v1/customers/me/devices/{installationId}` | Živá MOBILE bearer family a CUSTOMER rola |
| Driver | `PUT/DELETE /api/v1/drivers/me/devices/{installationId}` | Živá MOBILE bearer family, DRIVER rola a vlastný profil |

PUT vyžaduje UUID inštalácie v URL a JSON s `applicationId`, `environment`, `contextId`,
`firebaseInstallationId`, `notificationsEnabled` a `installationSecret`. Odpoveď oboch metód
je `{registrationId,generation,active}` s `Cache-Control: no-store`. DELETE používa vlastnú
rodinu registrácie. Opakovaný PUT zachováva generáciu pri rovnakej väzbe. Zmena účtu, family, contextu, FID
alebo povolenia generáciu zvyšuje. Pri Customer musí zmena účtu, family alebo FID meniť aj context.
Pri opätovnom priradení inštalácie server overuje dôkaz inštalácie. Aktívny FID má jeden routing záznam.
Customer a Driver majú samostatný app scope, limit zariadení a šifrovaný lokálny binding.

## Matica udalostí

| Udalosť | Príjemca | Kľúč deduplikácie | TTL | Priorita a kanál | Stav pri odoslaní |
|---|---|---|---|---|---|
| `OFFER_AVAILABLE` | Driver ponuky | offerId + eventType | Po pôvodnú deadline, pri AD03 najviac 15 s | HIGH · `driver_offers_v1` | Dispatch potvrdí vlastnú akčnú SYSTEM ponuku |
| `OFFER_UNAVAILABLE` | Driver ponuky | offerId + eventType | 120 s | NORMAL · tichá oprava | Dispatch má REVOKED alebo EXPIRED |
| `DRIVER_RIDE_COMPLETED`, `DRIVER_RIDE_ABORTED` | Driver pôvodnej rezervácie | bookingId + eventType | 300 s | NORMAL · tichá aktualizácia | Dispatch potvrdí uvoľnenú rezerváciu s príslušným dôvodom |
| `ASSIGNED`, `ARRIVED`, `IN_PROGRESS` | Customer vlastník jazdy | bookingId + eventType | 600 s | HIGH · `customer_ride_updates_v1` | Booking je v danom stave |
| `COMPLETED`, `CANCELLED`, `ABORTED`, `EXPIRED` | Customer vlastník jazdy | bookingId + eventType | 3 600 s | HIGH · `customer_ride_updates_v1` | Booking je v danom terminálnom stave |
| `CAPTURED`, `VOIDED` | Customer vlastník jazdy | bookingId + eventType | 3 600 s | HIGH · `customer_ride_updates_v1` | Aktuálny potvrdený GoPay stav. CAPTURED vyžaduje COMPLETED |

Driver stiahnutie ruší zobrazenú ponuku a bráni opätovnému zobrazeniu staršej správy. Stav jazdy
sa overí vlastným GET, ak je dotknutá jazda práve otvorená. Vlastná Driver akcia ostáva potvrdená
v pôvodnom UI bez duplicitného systémového hlásenia.

## FCM kontrakt a transport

Audit 27. 10. 2026 overil Firebase Messaging **26.0.1** (main modul, bez KTX), kompatibilný s ponechaným
AGP 9.4.1/Kotlin 2.4.21/minSdk 26/API 37. Aktuálne SDK používa `register()`/`onRegistered(FID)` a manifest
`firebase_messaging_installation_id_enabled=true`. Deprecated getToken/onNewToken sa nepoužívajú.
Server posiela HTTP v1 `message.fid`, nie legacy `message.token`.

Zvolený je malý HTTP v1 adaptér + oficiálna Google OAuth2 ADC knižnica **1.54.0**, nie celý Admin SDK.
Admin SDK by priniesol nepotrebné služby a vlastné retry/executor správanie; explicitný HTTP pokus ponecháva
retry, deadline a výsledky v durable queue. Produkčný endpoint je pevný
`https://fcm.googleapis.com/v1/projects/{validatedProjectId}/messages:send`, bez redirectov či trust-all TLS.
Loopback URL a syntetický OAuth existujú iba v `src/test` adaptéri.

Správa je data-only s `restricted_package_name`, prioritou podľa matice a TTL zo zostávajúceho času.
Payload obsahuje presne `version=1`, `eventType`, `eventId`, `offerId` alebo `bookingId`, `expiresAt`,
`contextId`, `applicationId` a `environment`. Žiadny raw názov, kontakt, poloha, adresa, suma, stav incidentu,
provider payment ID ani auth údaj. HIGH používa používateľsky viditeľný kanál.
Poskytovateľ môže HIGH deprioritizovať. Zmena povolenia po poslednej kontrole môže pretekať s odoslaním.

## Claim, retry a zlyhania

Worker je default-off, jeden send naraz na JVM a bounded batch (default 10). Používa samostatný scheduler,
aby FCM neblokovalo AD03. PostgreSQL SKIP LOCKED a owner/generation/lease umožnia takeover po páde;
zápis výsledku aj rezervácia pokusu vyžadujú aktuálnu neexpirovanú generáciu. Default lease 15 s > provider
deadline 10 s + rezerva; DB transakcie majú 3 s timeout. Proces nemá neobmedzený provider thread queue.
Shutdown zastaví nové pokusy a bounded čaká na aktuálny pokus; po prerušení je outcome UNKNOWN.

Pred HTTP sa znova overí current registration/generation/app/environment/permission, 30-dňová čerstvosť,
MOBILE family, aktívny účet a rola, pôvodný príjemca a doménová čerstvosť podľa matice. Bez obnovovania TTL.
Revokácia po poslednej kontrole môže pretekať s už začatým externým sendom; sieťové volanie nedrží DB lock.
Také in-flight alebo už prijaté správy nie je možné spätne odvolať z FCM. Klient preto nezávisle overuje context a owner GET.

| Provider výsledok | Postup |
|---|---|
| 200 s platným message name | ACCEPTED = prijaté poskytovateľom, nikdy Android-delivered |
| 404 + typed FcmError UNREGISTERED | TERMINAL a revoke iba rovnakej registration generation |
| 400 / iná 404 | INVALID_PAYLOAD, bez odvodenej revokácie FID |
| 401/403 / ADC failure | CREDENTIAL_FAILURE, terminal event a 5-min globálny cooldown |
| 429 | QUOTA, min. 60 s exponential backoff + jitter, Retry-After |
| 5xx | UNAVAILABLE, min. 10 s exponential backoff + jitter, Retry-After |
| timeout/transport/nepotvrdený outcome | UNKNOWN, rovnaký bounded retry režim |

Maximálne 5 send pokusov (konfigurovateľné 1–10). Backoff do 5 min, Retry-After má prednosť (parser
akceptuje sekundy aj HTTP-date, ochranný cap 1 deň). Ak ďalší pokus presahuje expiresAt, delivery skončí
EXPIRED. Pri 15-sekundovom AD03 okne preto quota retry spravidla už nie je užitočné. Response window
sa nemení kvôli testom. Spoločný DB pacing rad drží minimálne 200 ms medzi pokusmi naprieč JVMs;
provider outage cooldown platí aj pre nové eventy. Toto je konzervatívny deployment limit, nie per-driver label.

Transport je **at-least-once**: pád po FCM acceptance pred DB confirmation môže zopakovať tú istú správu.
Klienti vedú krátkodobé no-backup značky deduplikácie a používajú stabilný notification tag s onlyAlertOnce.
Customer uchová najviac 64 značiek poradia a jedného použitia tapu podľa jazdy a aktuálneho contextu.
Driver uchová najviac 64 značiek na svoj ledger. Udalosť udeľuje iba možnosť vykonať existujúce owner čítanie.

## Android permission, callback a tap

Obe APK majú notification channel a vysvetlený explicitný POST_NOTIFICATIONS request na API 33+.
Denial sa zobrazuje ako obmedzená dostupnosť; opakované povolenie je vedomé tlačidlo, po denial vedie do
system settings. Customer ich má v Upozorneniach a Driver v Poloha a upozornenia. UI kontroluje aj app-level a channel block. FCM registrácia a systémové permission majú
oddelené stavy. Chýbajúca Firebase konfigurácia sa pravdivo zobrazuje ako nedostupné reálne push.

`onRegistered` spustí krátku application-scoped synchronizáciu cez existujúci AuthRepository; SDK uchová
aktuálny FID a ďalší foreground/vedomý refresh obnoví neúspešnú offline registráciu. PUT/DELETE sa po refresh
automaticky nereplayujú. Odpoveď starého epochu nemôže zapísať binding. Žiadny druhý auth/command manager.

`onMessageReceived` validuje presný typ, verziu, app, environment, UUID, expiráciu, rolu a context.
Pri bootstrap/refresh sa držia iba obmedzené signály z uloženého contextu. Po obnovení session sa overí
identita a expirácia. Callback môže vytvoriť generické lokálne upozornenie s explicitným immutable PendingIntent.
Customer hint v popredí využije existujúci `RideViewModel` a jeho rozpočet čítania.
Používateľ tapom spustí čerstvé `/me`, kontrolu contextu a owner `GET /api/v1/bookings/{bookingId}`.
Nedostupný detail má bezpečný návrat do aplikácie. Cold start čaká na výsledok obnovenia session.
Zmena identity zahodí starý context a odstráni upozornenia predchádzajúceho účtu.

Driver tap vyvolá nové `/me`, session/role/epoch kontrolu a owner GET ponuky v pôvodnom DriverViewModel.
Po TTL alebo stiahnutí server vráti neakčný detail. Cudzie ID vráti 404. Existujúci I21 confirmation flow
a DriverCommands mutex naďalej vlastnia ACCEPT/DECLINE. Push nevykoná príkaz ani nezapne GPS, FGS alebo ONLINE.

## Kontrolované overenie

`MobilePushIntegrationTest` a `MobilePushCustomerIntegrationTest` používajú PostgreSQL, aktuálnu migráciu a
lokálny HTTP v1 stub pre oddelené projekty. Párový test používa testový `AndroidCrossAppFixture`,
`TAXIDO_DEMO08_PUSH=yes`, Customer debug build s `-Ptaxido.uat.push=true` a [runner `--push`](../../mobile/customer-android/scripts/run_cust03_cross_app.py).
Controlled Customer build vyžaduje loopback API a prostredie `test`. Injektovaný FID aj payload vstupujú do
rovnakého registračného a notifikačného kódu. Android generuje lokálny PendingIntent. Cold-start test
spúšťa ekvivalentný vstup z nového procesu. Stav vstupov a výsledkov eviduje [STATUS](../STATUS.md#demo-08-i).

## DEMO-08-V — predpoklady a dôkazy

1. Schváliť dva oddelené **staging Firebase projekty** a zaznamenať ich presné Project ID. Konfigurácia je
   prázdna. Driver používa `TAXIDO_PUSH_PROJECT_ID` a app `eu.taxido.mobile.debug`, Customer
   `TAXIDO_PUSH_CUSTOMER_PROJECT_ID` a app `eu.taxido.customer.debug`. Zaregistrovať presné ID balíkov
   a odtlačky zodpovedajúcich podpisov APK. Release osobitne používa `eu.taxido.mobile` a `eu.taxido.customer`.
2. Dodať do vlastného `local.properties` každej APK pod prefixom `taxido.debug.firebase.` kľúče `appId`,
   `projectId`, `senderId`, Android-restricted `apiKey` a `environment=staging`.
   Pre release zodpovedá prefix `taxido.release.firebase.`. Skontrolovať schválený TLS API origin, oddelenie
   Firebase od Maps kľúčov, staging V45 a read-only preflight. Povoliť Firebase Cloud Messaging API (HTTP v1)
   v schválenej serverovej konfigurácii. Backend potrebuje `TAXIDO_PUSH_ENCRYPTION_KEY` so štandardným base64
   kódovaním 32 náhodných bajtov a spravované ADC s OAuth scope
   `https://www.googleapis.com/auth/firebase.messaging` a oprávnením `cloudmessaging.messages.create`
   v každom schválenom projekte. ADC patrí iba na server.
3. Po schválení zapnúť `TAXIDO_PUSH_REGISTRATION_ENABLED`, `TAXIDO_PUSH_CUSTOMER_REGISTRATION_ENABLED`,
   `TAXIDO_PUSH_DRIVER_UPDATES_ENABLED` a `TAXIDO_PUSH_ENABLED` v stagingu. Povoliť len PUT a DELETE
   na UUID device cestách na mobilnom ingress. Schválenie Firebase aktivácie je samostatné.
4. Odmerať obidve APK na schválenom fyzickom zariadení s Google Play Services a API 33+ a na Samsung Galaxy
   S9 s API 29 pre pred-33 fallback, ak je pre túto bránu schválený. Pokryť runtime permission a kanál,
   režim na pozadí, Doze/OEM úsporu, locked screen, ukončenie procesu a offline návrat.
   Zaznamenať model/OEM, API, app ID, build hash, opt-in a nastavenia batérie v rozsahu schválenej evidencie.
5. Pre každý scenár doložiť provider acceptance aj samostatný FCM príjem, systémovú notifikáciu alebo
   tichú korekciu, tap s čerstvým owner čítaním, FID rotáciu, logout/revokáciu a account switch. Na
   jednom zariadení spustiť obe APK a otestovať rovnakú identitu s oboma rolami, cudzie ID, duplicitné,
   oneskorené a nepovolené správy a absenciu PII. Zaznamenať výsledok aj pre zamietnuté povolenie a blokovaný kanál.

Oficiálne zdroje: [Messaging releases](https://firebase.google.com/support/release-notes/android),
[Android FID registrácia](https://firebase.google.com/docs/cloud-messaging/android/get-started),
[HTTP v1 Message/fid](https://firebase.google.com/docs/reference/fcm/rest/v1/projects.messages),
[error mapping](https://firebase.google.com/docs/cloud-messaging/error-codes),
[retry pravidlá](https://firebase.google.com/docs/cloud-messaging/scale-fcm),
[Android notification permission](https://developer.android.com/develop/ui/views/notifications/notification-permission).

Reprodukcia a hranice dôkazu: [MD01 evidencia](mobile-push-evidence/README.md), [rollout/runbook](mobile-push-operations.md).
