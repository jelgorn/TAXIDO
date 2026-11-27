# I22 — Android driver: aktívna jazda a bezpečná obnova

Implementované na `dev` 27. 10. 2026 nad I20/I21 a AD03. [Výsledky a reprodukcia](android-driver-active-ride-evidence/README.md).
Backend je jedinou autoritou stavov, časov, kontaktu a rezervovanej kapacity. DEMO-06 rozširuje
údaje v existujúcom kontrakte aktívnej jazdy.

## Predštartové storno DEMO-07

Vodič môže zrušiť vlastnú ASSIGNED alebo ARRIVED jazdu. Vyberie jeden dôvod
`DRIVER_UNAVAILABLE`, `VEHICLE_BREAKDOWN` alebo `SAFETY_INCIDENT` a potvrdí akciu.

| Metóda | Cesta | Payload |
|---|---|---|
| POST | `/api/v1/drivers/me/bookings/{bookingId}/abort` | Povinné `driverId`, `vehicleId` a `reason` z pôvodnej aktívnej jazdy |
| GET | `/api/v1/drivers/me/bookings/{bookingId}/abort` | Server číta pôvodný Driver receipt pre uvedené booking UUID |

Obe odpovede 200 majú `bookingId`, `driverId`, `vehicleId`, `status=ABORTED`, `reason` a
`abortedAt` z atómového zápisu. Vyžadujú živé Driver oprávnenie, vlastníctvo, ACCEPTED a
ASSIGN dôkazy a zhodný release. 404 pri chýbajúcom receipte ponechá neistý intent.
Pôvodný POST sa dá výslovne zopakovať, pričom zmena dôvodu alebo vozidla vyvolá konflikt.

Jediný `DriverCommands` uloží ABORT pred odoslaním. V1 envelope pre ABORT pridáva povinný
`abortReason`. Ostatné V1 záznamy si zachovajú osem kľúčov a čítajú sa bez prepisu.
Pri strate odpovede alebo reštarte sa vykoná owner GET. Potvrdenie viaže pôvodné UUID
a platný dôvod zo servera. Pri súbehu platí dôvod víťazného abortu. Overený IN_PROGRESS
alebo COMPLETED pôvodnej jazdy uzavrie zámer ako konflikt. Nová aktívna jazda ani chýbajúci
active read nepotvrdzujú výsledok pôvodného abortu.
Potvrdený receipt odpojí starý detail, navigáciu a ride upload. Dispatch GPS obnovuje
existujúca služba podľa serverovej presence, oprávnenia a súhlasu.

[Stavový kontrakt V44](../migration/booking-state-machine.md#storno-a-ukončenie-podľa-dec-04) ·
[Overenie](../STATUS.md#demo-07)

## Projekcie DEMO-06

Pred ACCEPT ostáva `OfferView.routePreview` v presnosti 0,01°. Existujúca privacy politika
ponuky vylučuje presné adresy, cenu zákazníka a odmenu. Pickup distance/ETA zostávajú
vo vyhodnotení AD03 s časom platnosti. Súčasný uložený OfferView ich neobsahuje.

Po ACCEPT vlastná aktívna rezervácia sprístupní `DriverBookingView.stops` s voliteľným
`formattedAddress` a `name` v pôvodnom poradí. Klient uprednostní adresu, potom názov a
nakoniec potvrdené súradnice. Rovnaký údaj použije pre aktuálny navigačný waypoint.
Štítky Places sú opisné. Navigácia používa potvrdené súradnice.

Aditívne `DriverBookingView.trip` číta `distanceMeters` a `durationSeconds` z uloženého quote
snapshotu. Staré snapshoty môžu mať metriky null. Vzdialenosť a čas celej jazdy sa prezentujú
ako odhad z pôvodnej cenovej ponuky. Cena zákazníka v EUR s DPH je dostupná vo vlastnej
terminálnej histórii. Oprávnenie a čerstvosť aktívneho serverového detailu riadi pôvodný Driver
session/booking guard. Odhad nepoužíva žiadny ďalší provider request. Evidovaný earning vzniká
pod pôvodnou 10 % Sandbox policy po COMPLETED.

[Vlastný Driver profil a fotografia](android-driver-operations.md#vlastný-profil-demo-06).

## Architektúra

`DriverWorkspace → DriverScreen/ActiveRideScreen → DriverViewModel → DriverRepository → AuthRepository.request → MobileHttpApi`.
Nový balík `feature/ride` obsahuje DTO, strict parser a Compose obrazovku. Repository, ViewModel,
5-sekundový foreground polling, GPS owner a process-wide `DriverCommands` sú rozšírením I21.
V ACTIVE sekcii jediný read cyklus načíta plnú aktívnu jazdu a následne korelovaný kontakt;
mimo nej zostáva historická minimálna I21 projekcia. `DriverJson.active` a ACCEPT reconciliation
sa nezmenili. Žiadny druhý polling ani nezávislý lifecycle command lock nevznikol.

Pri každom novom refresh sa kontakt synchronne odstráni a fulfillment snapshot sa zneplatní.
Výsledok sa zverejní až po kontrole generation, foreground viditeľnosti a session epoch.
Chyba contact refresh vrátane 404 zneplatní aktuálnosť celej fulfillment projekcie. Staré presné
body sa potom nezobrazujú ako aktuálne a nové lifecycle príkazy čakajú na serverové overenie.
Pri suspendovaní zostáva samostatne čitateľná aktívna jazda, ale kontakt a mutácie sú neprístupné.

## Overené HTTP kontrakty

Všetky cesty majú prefix `/api/v1`. MOBILE bearer, bez Cookie/CSRF; existujúce no-store,
session epoch, role/account hranice, cancellation, 64 KiB limit a release HTTPS ostali zachované.
DriverRepository môže po NETWORK zopakovať jeden bezpečný GET, s novou kontrolou pripnutej session
pred druhým pokusom. Cancellation, protocol chyby a HTTP 503 sa týmto pravidlom neopakujú.
POST/PATCH/PUT/DELETE zostávajú one-shot aj pri NETWORK a po auth refresh.

| Metóda a cesta | Úspech | Význam |
|---|---|---|
| GET `/drivers/me/active-booking` | 200 `DriverBookingView`, 404 bez rezervácie | Vlastná aktuálna ASSIGNED/ARRIVED/IN_PROGRESS |
| GET `/drivers/me/active-booking/customer-contact` | 200 `{bookingId,customer:{name,phoneNumber}}` | Schválený vlastný vodič s aktívnou rezerváciou |
| POST `/drivers/me/bookings/{bookingId}/arrive` | 200 `DriverBookingView` | ASSIGNED → ARRIVED; replay iba v ARRIVED |
| POST `/drivers/me/bookings/{bookingId}/start` | 200 `DriverBookingView` | ARRIVED → IN_PROGRESS; replay v IN_PROGRESS |
| POST `/drivers/me/bookings/{bookingId}/complete` | 200 `CompletionView` | IN_PROGRESS → COMPLETED; oprávnený historický replay |

POST nemajú body ani `Idempotency-Key`. 401 podlieha existujúcemu bezpečnému auth recovery bez
automatického unsafe replay; 403/404/409 a chybný 200 nepredstavujú úspešný receipt. 503 vrátane
`Retry-After: 0` nespúšťa druhý POST. Suspendovaný vodič môže mať active 200, contact 404 a command 409.
Cudzí DRIVER, ADMIN-only a CUSTOMER-only nemajú oprávnenie ovládať túto vlastnú DRIVER rezerváciu.

`DriverBookingView`: bookingId, status, arrivedAt, startedAt, driverId, vehicleId, stops, voliteľné trip.
UUID a ISO timestampy sa striktne parsujú. ASSIGNED má oba časy null; ARRIVED iba arrivedAt;
IN_PROGRESS oba s `startedAt ≥ arrivedAt`. Command response musí mať očakávaný stav a všetky tri pôvodné identity.

Stops: 2–10 objektov s číselnou celočíselnou position 0…n−1, prvý PICKUP, posledný DROPOFF,
vnútri 0–8 VIA. Latitude/longitude musia byť JSON čísla, finite, v −90…90 / −180…180.
Duplicitná/chýbajúca pozícia, nesprávny kind, numeric string či nesprávny typ sú protocol failure.
Presné body zo servera patria do autorizovaného detailu. UI zobrazuje `formattedAddress`,
`name` alebo súradnice, podľa dostupnosti údajov. Navigačný adaptér dostáva súradnice bodu.

`CompletionView`: bookingId, status=COMPLETED, arrivedAt, startedAt, completedAt, driverId,
vehicleId, completed=true. Boolean musí byť JSON boolean a platí `arrivedAt ≤ startedAt ≤ completedAt`.
Receipt musí zodpovedať pôvodnému pending bookingId/driverId/vehicleId; klient nevytvára žiadny čas.

```mermaid
stateDiagram-v2
    ASSIGNED --> ARRIVED: potvrdený ARRIVE
    ARRIVED --> ARRIVED: ARRIVE replay
    ARRIVED --> IN_PROGRESS: potvrdený START
    IN_PROGRESS --> IN_PROGRESS: START replay
    IN_PROGRESS --> COMPLETED: potvrdený COMPLETE / release
    COMPLETED --> COMPLETED: pôvodný oprávnený COMPLETE replay
    ASSIGNED --> ABORTED: potvrdený Driver abort
    ARRIVED --> ABORTED: potvrdený Driver abort
    ABORTED --> ABORTED: pôvodný oprávnený ABORT replay
```

Historický ADMIN diagram je v [etape 3D.4](../migration/ride-recovery-implementation.md).
Každý prechod má samostatné explicitné potvrdenie bookingId. COMPLETE vysvetľuje uzatvorenie
jazdy a uvoľnenie kapacity. Pred otvorením a potvrdením sa znovu overí profil, pôvodná jazda,
fáza a serverové časy. OFFLINE samo jazdu nekončí. Conflict po externom abort nespôsobí lokálny prechod.
Material 3 obrazovka rozlišuje loading/stale, absent, pending, network/server chybu, suspendovaný
profil a receipt. Dark mode a 200 % text overuje Compose device test. Receipt A a aktuálna B
majú vlastné explicitné identity a samostatné zobrazenie.

## Customer-contact a session hranica

Kontakt sa načíta až pre konkrétny čerstvý active snapshot a vlastný APPROVED driverId.
Parser vyžaduje rovnaké bookingId; ViewModel kontroluje session epoch/generation pred publikovaním,
UI opäť kontroluje bookingId, driverId, sekciu, approval, pending a busy. Oneskorený response starej
jazdy po zmene sekcie, účtu alebo bookingId sa zahodí. Meno max. 201 znakov bez riadiacich znakov
zodpovedá spojeniu dvoch 100-znakových mien. Telefón používa skutočný Java kontrakt
`\+[1-9][0-9]{6,14}` (7–15 číslic), bez dial intentu.

Kontakt žije iba v aktuálnom in-memory feature state. Nejde do PendingCommand, saved state,
Bundle, SharedPreferences, DataStore, ciphertextu, telemetry ani logov. DTO má redigovaný toString;
presné body tiež nemajú súradnice v toString. FLAG_SECURE a vypnutý backup ostali zachované.
Kontakt sa odstráni synchronne pri refreshe, command začiatku, odchode z ACTIVE, PAUSE/STOP,
logout/account/role boundary a onCleared; completion/abort/404 sa musia znovu overiť zo servera.
401/403/stale odpovede ho neobnovia. Testy nepersistujú customer meno/telefón/body a nevytvárajú
screenshot evidence. Device failure rule odstráni Compose failure strom s potenciálnym PII z diagnostiky.

## Jeden command manager a v1 kompatibilita

Existujúci `DriverCommands` drží jeden mutex pre PRESENCE/ACCEPT/DECLINE/ARRIVE/START/COMPLETE.
Neistý intent blokuje všetky ďalšie mutácie aj po zmene sekcie či reštarte. Dvojitý submit a súbeh
ACCEPT/COMPLETE sú testované. Pred POST musí úspešne prebehnúť durable save; storage failure
zablokuje odoslanie. Cancellation či logout po odoslaní ponechá pôvodný intent, nevyrába neúspech.

V1 JSON zachováva presne osem kľúčov: accountId, driverId, operation, createdAt, offerId,
bookingId, vehicleId, online. Lifecycle má offerId/online null, pôvodné tri operácie svoj nezmenený
kontrakt. AES-GCM envelope, AAD, AtomicFile `driver-command.v1` a oddelený Keystore alias sa
nemenia. Nezávisle zostavené staré encrypted v1 záznamy sa načítajú bez prepisu. Corrupt ciphertext
je STORAGE chyba a nie prázdny pending. Intent iného účtu sa nezobrazí a neautorizuje nový command.

## Obnova a COMPLETE failure matrix

Bootstrap/RESUME revaliduje /me, obnoví aktívnu identitu a vykoná iba GET reconciliation.
Existujúci Activity auth hook sa vykonáva pri ON_RESUME aj pri návrate po samotnom PAUSE.
Príkazy sa neodosielajú automaticky. ARRIVE dosiahnuté ARRIVED/IN_PROGRESS rovnakej identity
alebo START dosiahnuté IN_PROGRESS môžu uzavrieť pending ako potvrdený **aktuálny serverový stav**;
nejde o tvrdenie doručenia strateného response. ARRIVE sa nereplayuje do neskoršieho IN_PROGRESS.
Nevyriešený retry je vedomý a viazaný na presný pôvodný intent.

| Po neistom COMPLETE A | UI a pending | Povolený ďalší krok |
|---|---|---|
| active 404 | Výsledok dokončenia nie je potvrdený; A zostáva | GET alebo explicitný COMPLETE A |
| contact absent/error | Žiadny kontakt; žiadne odvodenie COMPLETED | Nové serverové overenie |
| active stále A | Bez lokálneho úspechu; A zostáva | GET alebo explicitný COMPLETE A |
| active nová B | B je aktuálna; pending stále A, nové mutácie blokované | Explicitný pôvodný COMPLETE A |
| process death / permission revoke | Dešifrovaný pôvodný A; iba reads | Vedomý retry po novom potvrdení |
| replay error/malformed/wrong identity | A zostáva, bez receipt | GET / pôvodný explicitný retry |
| validný CompletionView A | Receipt A, pending odstránený | Nový active read; B zostáva samostatná |

Backend idempotentný COMPLETE replay používa pôvodnú RELEASED rezerváciu a release evidenciu;
nevytvorí ďalší release/completion audit a nemení B. Active 404, zmena bookingId ani zákaz kontaktu
nikdy nie sú dôkazom úspechu COMPLETE. To je overené na skutočnej transakcii, nielen mock response.

PAUSE/STOP ruší polling a in-flight GET, odpája kontakt aj GPS podľa I21. RESUME spustí jediný
read cyklus. Po process death nie je uložený GPS súhlas; nutný je nový vedomý súhlas. Žiadna
offline mutation queue, background location, foreground service ani push delivery nie sú súčasťou I22.

Po potvrdenom ukončení jazdy vie Driver otvoriť vlastný read-only detail z histórie.
DEMO-04-H číta pôvodnú RELEASED rezerváciu a serverový platobný stav vo vlastnom
lifecycle. [História v Driver architektúre](../../mobile/driver-android/README.md#história-jázd).

## Overenie a produkčné limity

[Samostatná evidencia](android-driver-active-ride-evidence/README.md) obsahuje príkazy, výsledky,
SQL invarianty a zoznam súborov. Reálny scenár používa API 37 APK, platformový LocationManager,
Android Keystore/AtomicFile a Spring/PostgreSQL. Customer história sa overuje cez customer REST;
I22 neimplementuje Android customer UI. Matrix/Pricing sú lokálne stubs a GPS je emulátorový vstup.
Fyzický GPS, hardware-backed Keystore, OEM lifecycle a produkčné TLS/provider nastavenia zostávajú
NEOVERENÉ. Release APK je unsigned; I22 samo neschvaľuje produkčný pilot alebo AD03 rollout.
