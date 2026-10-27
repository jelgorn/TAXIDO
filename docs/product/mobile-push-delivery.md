# MD01 — bezpečné mobilné push doručovanie

Push je minimálny signál na serverové čítanie. Dispatch zostáva jediným vlastníkom offer/rezervácie,
Identity vlastní session/role a pôvodný Android DriverCommands vlastní všetky business mutácie.
Žiadny push callback nevolá ACCEPT/DECLINE, nevytvára ASSIGNED a nepredlžuje response window.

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

Úzky `PushEvents.offerCreated` má propagation MANDATORY a používa rovnaký datasource/transaction manager
ako Dispatch. Nová SYSTEM ponuka (vrátane existujúcej internej SYSTEM capability) zapisuje event po
insert offer; ADMIN fallback event nevytvára. Permanent pair replay vracia pôvodný receipt pred týmto bodom.
UNIQUE(offer_id) chráni aj opakované event-writing volanie. Rollback oboch INSERTov a koordinácie nezanechá
publikovateľný event. Po commite a páde procesu zostávajú event/delivery trvalé.

Notifications nečíta cudzie SQL. Dispatch implementuje `PushOfferAccess` cez vlastný `pushActionable()` read
a vlastné existujúce validity pravidlá. Nevzniká opačná závislosť Notifications na Dispatch implementácii.
Business lock ordering Fleet → Accounts → Booking → Driver/Vehicle → Offer ostáva zachovaný; outbox zápis
nepreberá registračný advisory lock. FK môže krátko čakať na súbežný device update v rámci pôvodného
Dispatch lock timeoutu; registračný tok nepreberá opačné business locks. Sieťový provider má dodatočný transaction-active guard.

Event má len eventId, offerId, driverId, typ, createdAt/expiresAt. Delivery má registrationId a jej generation,
status, attempts, due time, claim owner/generation/lease a bounded outcome. Ciphertext nie je v outboxe.
Fanout zachytí iba vtedy existujúce povolené registrácie správnej application/environment; nové registrácie
nedostávajú historické eventy. Permission=false má registráciu, ale nevytvára sa pre ňu delivery.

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

Správa je data-only, Android HIGH s restricted_package_name a floor(zostávajúce sekundy ponuky) TTL.
Payload obsahuje presne `eventType=OFFER_AVAILABLE`, `version=1`, eventId, offerId, expiresAt, contextId,
applicationId a environment. Neobsahuje account/driver/customer identitu, kontakt, GPS, adresy, cenu ani credentials.
HIGH sa používa iba pre časovo citlivú používateľsky viditeľnú ponuku; pri nepovolených notifikáciách sa nový
send nevykonáva. Neskoršia zmena systémového permission je nevyhnutný race a poskytovateľ môže HIGH deprioritizovať.

## Claim, retry a zlyhania

Worker je default-off, jeden send naraz na JVM a bounded batch (default 10). Používa samostatný scheduler,
aby FCM neblokovalo AD03. PostgreSQL SKIP LOCKED a owner/generation/lease umožnia takeover po páde;
zápis výsledku aj rezervácia pokusu vyžadujú aktuálnu neexpirovanú generáciu. Default lease 15 s > provider
deadline 10 s + rezerva; DB transakcie majú 3 s timeout. Proces nemá neobmedzený provider thread queue.
Shutdown zastaví nové pokusy a bounded čaká na aktuálny pokus; po prerušení je outcome UNKNOWN.

Pred HTTP sa znova overí current registration/generation/app/environment/permission, 30-dňová čerstvosť,
MOBILE family, aktívny účet a DRIVER rola, pôvodný driver a Dispatch actionable (status/expiry/booking,
approval, assignment, vehicle, Fleet a kapacita). Neakčná ponuka je STALE; neexistuje TTL renewal.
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
EXPIRED. Pri bežnom AD03 20-sekundovom okne preto quota retry spravidla už nie je užitočné. Response window
sa nemení kvôli testom. Spoločný DB pacing rad drží minimálne 200 ms medzi pokusmi naprieč JVMs;
provider outage cooldown platí aj pre nové eventy. Toto je konzervatívny deployment limit, nie per-driver label.

Transport je **at-least-once**: pád po FCM acceptance pred DB confirmation môže zopakovať tú istú správu.
Nevzniká nová offer ani rezervácia. Klient má bounded no-backup dedup ledger 64 event UUID/expiry bez
offer/účtu/FID, stabilný notification tag a onlyAlertOnce. Ani opakovaná notifikácia neautorizuje mutáciu.

## Android permission, callback a tap

Existujúca Driver APK má notification channel a vysvetlený explicitný POST_NOTIFICATIONS request na API 33+.
Denial sa zobrazuje ako obmedzená dostupnosť; opakované povolenie je vedomé tlačidlo, po denial vedie do
system settings. Nastavenia sú v profile/dostupnosti vodiča. UI kontroluje aj app-level a channel block. FCM registrácia a systémové permission majú
oddelené stavy. Chýbajúca Firebase konfigurácia sa pravdivo zobrazuje ako nedostupné reálne push.

`onRegistered` spustí krátku application-scoped synchronizáciu cez existujúci AuthRepository; SDK uchová
aktuálny FID a ďalší foreground/vedomý refresh obnoví neúspešnú offline registráciu. PUT/DELETE sa po refresh
automaticky nereplayujú. Odpoveď starého epochu nemôže zapísať binding. Žiadny druhý auth/command manager.

`onMessageReceived` validuje presný typ/verziu/app/environment/UUID/krátku expiráciu a aktuálny potvrdený
DRIVER/account/context. Callback nerobí dlhý GET, neotvára Activity a neposiela business POST. Generic
notification používa explicitný immutable PendingIntent bez externého deep link URL. Background callback
len prezentuje; foreground signal môže obnoviť existujúci offers read. Pri bootstrap/refresh sa môže v pamäti
podržať najviac jeden signál zodpovedajúci uloženému contextu; po existujúcom I20 bootstrap sa znova overí
aktuálny účet, rola a TTL. Callback sám nespúšťa auth refresh ani dlhý GET. Anonymná/odvolaná session alebo
obnova dlhšia než offer TTL signál zahodí; transport nie je garancia okamžitého cold-start doručenia.

Tap vyvolá nové `/me`, session/role/epoch kontrolu a vyberie konkrétne offerId v pôvodnom DriverViewModel.
Ten načíta vlastný OfferView cez bearer GET. Cudzie ID je 404; stale/expired detail zostáva neakčný. Tap po TTL
tiež revaliduje serverový stav. Existujúci I21 confirmation flow a DriverCommands mutex zostávajú jedinou
cestou k ACCEPT/DECLINE; pending ACCEPT/COMPLETE naďalej blokuje konfliktné mutácie. Neexistuje nový booking
status, klientsky ETA, autoaccept, background GPS, foreground service, full-screen intent ani background polling.

Oficiálne zdroje: [Messaging releases](https://firebase.google.com/support/release-notes/android),
[Android FID registrácia](https://firebase.google.com/docs/cloud-messaging/android/get-started),
[HTTP v1 Message/fid](https://firebase.google.com/docs/reference/fcm/rest/v1/projects.messages),
[error mapping](https://firebase.google.com/docs/cloud-messaging/error-codes),
[retry pravidlá](https://firebase.google.com/docs/cloud-messaging/scale-fcm),
[Android notification permission](https://developer.android.com/develop/ui/views/notifications/notification-permission).

Reprodukcia a hranice dôkazu: [MD01 evidencia](mobile-push-evidence/README.md), [rollout/runbook](mobile-push-operations.md).
