# I26-BE01 — aktuálna poloha prijatej jazdy

Backend checkpoint na `dev`, základ a overený `origin/dev`:
`a5bd7b8e4644fecd9e7fc905eeaae0de1e0266e2`. Rozpracovaný DRV-QA-01 sa nemení.
Toto je backendový kontrakt, **zákazník zatiaľ nevidí živý pohyb vodiča**.
React, Android runtime/UI, Google konfigurácia, navigačné účtovanie a Firebase sú mimo rezu.
[API a reprodukcia](i26-backend-contract.md).

## Audit a rozhodnutie

Preskúmané AD01 controller/service/policy/repository, BookingService/BookingRepository/state machine,
BookingFulfillmentReads, DispatchService/Repository, DriverService, IdentityAccountAccess/session filter,
SecurityConfiguration a V24–V26 vrátane grantov. Kontext:
[AD01](driver-location-foundation.md), [MD02](android-driver-shift-service.md),
[Android obmedzenia](android-background-location.md), [dispatch ADR](automatic-dispatch-architecture.md),
[AD03](automatic-dispatch-orchestration.md), [I15](booking-fulfillment-details.md),
[mobilná architektúra](mobile-product-architecture.md), [roadmap](frontend-mvp-roadmap.md).
Tento explicitne objednaný backend rez rozširuje historický plán I26; nie je povolením implementovať klientov.

AD01 `PUT /drivers/me/location` ostáva interným dispatch zdrojom s pôvodnou ONLINE politikou,
30 s freshness a 2 s minimálnym intervalom. MD02 po potvrdenom ACCEPT/active-booking ukončí
dispatch GPS aj FGS. Backend ho znovu nespúšťa ani nerozširuje AD01 na ride tracking.
Zdieľa sa iba presný štvorpoľový JSON parser a základná GPS validácia; tracking má samostatné nastavenia.

Dispatch orchestruje nový ride-specific zápis/read cez owning application hranice.
Bookings je jediný vlastník stavových prechodov; nepribúda stav ani lifecycle writer.
Dispatch zostáva vlastníkom accepted rezervácie. Drivers vlastní approval a Identity živé sessions/role.
Booking read na tento účel načítava len status a owner, bez kontaktu, ceny alebo zastávok.

## Oprávnenia a prijatá identita

| Operácia | Povinné podmienky |
|---|---|
| DRIVER PUT | Živá session, ACTIVE verified účet s aktuálnou DRIVER rolou, vlastný APPROVED profil, rezervácia pre tento booking/driver, tri povolené Booking stavy, ACTIVE accepted rezervácia a oba immutable receipts |
| CUSTOMER GET | Živá CUSTOMER session/rola/účet, SQL owner filter, tri povolené stavy, ACTIVE accepted rezervácia a oba receipts; publikovaný bod musí patriť tejto rezervácii/driverovi a živému autorizovanému zdroju |
| Zdroj uloženého bodu | Stále APPROVED driver, ACTIVE verified DRIVER účet a neprerušená/neexpirovaná session, ktorá konkrétny bod zapísala |

Povolené sú výhradne ASSIGNED, ARRIVED a IN_PROGRESS. SEARCHING, WAITING_PAYMENT a všetky
terminálne stavy sú fail-closed. Ani OFFERED, path UUID, klientsky driver/account ID, ADMIN či Fleet
rola samy nedávajú právo sledovať alebo zapisovať. Foreign a unknown Booking GET majú totožné 404.
Vodič môže používať iba vlastnú rezerváciu; neprijíma sa driverId/accountId v JSON.

Accepted offer receipt kontroluje bookingId, driverId, vehicleId, ACCEPTED/respondedAt a DRIVER audit.
Booking ASSIGN receipt kontroluje booking/driver/reservation a rovnaký acceptedAt. Ide o existujúce
metódy DispatchRepository.acceptedReceipt a BookingService.confirmedAssignment, nie nový význam ACCEPT.
Vozidlo je **rezervované vozidlo**, nie dnešný administratívny assignment.
OFFLINE alebo jeho neskoršia výmena samy neukončujú prijatú jazdu ani tracking oprávnenie.
Suspension/strata role/session však nový zápis odmietnu a už uložený bod prestane byť publikovateľný.
Žiadna z týchto kontrol nemení Booking alebo neuvoľňuje kapacitu; operatívne ukončenie používa existujúci abort.

GET s chýbajúcim, expirovaným alebo už neautorizovaným bodom vracia 204. Klient nesmie zachovať marker
ako živý. Po COMPLETE/ABORT vracia owner GET 409, ďalší PUT je odmietnutý, aj keby cleanup nebežal.
Jazda B má iný PK a rezerváciu: bod jazdy A nikdy nie je fallback pre B.

## Transakcie, poradie zámkov a súbeh

PUT používa READ_COMMITTED a poradie **Account → Booking → Driver → Location**.
Predbežný vlastný lookup neposkytuje oprávnenie; po čakaní nasleduje refresh driver approval,
revalidácia živej session/role a ACTIVE rezervácie/receiptov. Booking lock je úzky status SELECT FOR UPDATE.
Je kompatibilný s existujúcim Fleet → sorted Accounts → Booking → Driver → Vehicle → Reservation grafom.
Nepribúdajú Fleet/Vehicle/Offer locky, pretože rezervovaná identita je immutable a dnešný assignment
nie je autoritou prijatej jazdy. Account/Booking locky serializujú ACCEPT/COMPLETE/ABORT a eligibility writers.
Lock timeout je existujúcich 5 s; SQL zlyhanie skončí bezpečným 503 bez aplikačného retry.
Žiadny externý/provider request sa nekoná v tejto transakcii.

PostgreSQL `clock_timestamp()` po eligibility lockoch je autoritou receivedAt, rate limitu a freshness.
Minimálny interval používa predchádzajúci **uložený** receivedAt, nie lokálne JVM počítadlo alebo IP.
Atómový upsert navyše kontroluje rovnakú rezerváciu/driver, striktne rastúci observedAt a interval.
Trigger bráni zmene korelačnej identity a spätnému observedAt/receivedAt.
Pri spätnom skoku DB času nie je nový sample prijatý pred pôvodným intervalom; read odmieta budúci receivedAt.
Identity má svoj existujúci server Clock. Prevádzka potrebuje synchronizované hodiny; tento rez neopravuje
ľubovoľný chybný DB/Identity systémový čas ani nedokazuje pravosť GPS zariadenia.

Identická ešte platná vzorka vráti pôvodný receipt bez UPDATE, bez zmeny source session a bez predĺženia expiry.
Rovnaký čas s odlišným bodom alebo starší čas je 409; príliš skorý novší sample 429.
Ak v súbehu vyhrá staršia vzorka, novšia môže dostať 429. Garancia je monotónnosť **prijatých** bodov,
nie prijatie každej najnovšej meranej vzorky. Bez tohto rozlíšenia nemožno zároveň garantovať tvrdý interval zápisov.
Klient čaká na nový aktuálny sample a ďalšie povolené okno; nevytvára offline replay queue.

GET má jednu read-only REPEATABLE_READ transakciu, žiadne row locky ani zápisy.
Každý nový GET po terminal/revoke commite je uzavretý okamžite bez závislosti na cleanupe.
Rozbehnutý GET môže dokončiť konzistentný snapshot spred súbežného commitu; odoslané bajty nemožno odvolať.
Databázový čas sa číta na konci, takže pomalý read nevydá bod, ktorý už v tejto chvíli expiroval.

## V27 a retencia

`ride_current_location` má booking_id PK/FK, reservation_id a driver_id s composite FK na skutočnú
rezerváciu, source_session_id FK a iba latitude/longitude/accuracy/observedAt/receivedAt.
Vehicle ID je jednoznačne určené nemennou rezerváciou a accepted receiptom; neduplikuje sa do GPS tabuľky.
Source session UUID je nevyhnutná interná authorization provenance: umožňuje po odhlásení skryť bod okamžite.
Nie je to token, nový verejný identifikátor ani pole v odpovedi. Čítanie overuje aj zhodu session účtu s driverom.
Vymazanie session cez existujúcu Identity retenciu kaskádovo odstráni bod; nemožno zablokovať session cleanup
dlhou GPS retenciou. Index source_session_id ohraničuje tento FK cleanup lookup.

Numerické CHECK odmietajú neplatné rozsahy/NaN/Infinity; timestamptz musí byť finite, s technickým
oknom -5 min/+1 min. Aplikačné limity sú užšie. PK drží najviac jeden aktuálny bod na jazdu.
Nie je trasa, GPS audit, kontakt, telefón, adresa, provider payload ani credential.

Retenčný index je `(received_at,booking_id)`. Worker každú minútu zmaže najviac 500 bodov starších
než 5 min cez FOR UPDATE SKIP LOCKED. Viac JVM sa bezpečne vyhne zamknutým riadkom.
Pri backlogu/odstávke fyzické odstránenie mešká; kapacita jedného workera je nominálne 500 riadkov/min.
Vznik backlogu treba monitorovať počtom/vekom bez GPS labels. Retencia nie je tvrdý maximálny čas vymazania
pri nefunkčnej DB/workeri; publikovanie má nezávislé 45 s okno a authorization gates.
WAL, repliky a zálohy vyžadujú existujúcu samostatnú prevádzkovú privacy politiku.

V1–V26 sa nemenia. V27 je explicitná Flyway migrácia cez taxido_migration pred nasadením aplikácie;
runtime migrácia pri štarte zostáva vypnutá. taxido_app má SELECT/DELETE a len konkrétne INSERT/UPDATE
kĺpce; nemá UPDATE korelačnej identity, table-wide INSERT/UPDATE, TRUNCATE, DDL, vlastníctvo ani
PUBLIC execute trigger funkcie. Rollback aplikácie neresetuje schému ani historické migrácie.

## Náklady, výkon a počiatočná batériová politika

Upload/read nemajú závislosť na Google Maps/Routes/Matrix/Geocoding/Places/Navigation ani inom routing providerovi.
**0 platených provider calls na GPS request.** Existujúce quote/dispatch/navigation volania majú vlastné nezmenené rozpočty.
Bez Redis, Kafka, PostGIS, ďalšej databázy, WebSocket, SSE alebo Firebase transportu GPS.

Hot path používa indexed lookup jednej konkrétnej jazdy/drivera/session a bounded receipt EXISTS.
Nie je N+1, GPS história ani listovanie driverov. Opakovaný GET overuje práva znova, nevykonáva GPS UPDATE
a nevytvára serverovú cache, ktorá by prežila revokáciu. Meranie a request/query model sú v [kontrakte](i26-backend-contract.md).
Throttling obmedzuje **zmeny uloženého bodu**, nie celkový počet prichádzajúcich HTTP requestov;
aj odmietnutie/duplikát spotrebuje bounded autorizačné SQL. Ingress volumetrická ochrana zostáva prevádzková vrstva.

Navrhovaný klient: pohyb 10–15 s, distance filter 20–25 m, stacionárny heartbeat 25–30 s,
customer poll 10–15 s iba pri sledovaní. Freshness 45 s necháva oproti 30 s heartbeat asi 15 s rezervu;
pri oneskoreniach alebo poll fázovaní môže byť správny výsledok 204. Sú to návrhy, nie SLA.
GPS zdroj môže merať častejšie pre navigáciu; upload má stále jediného ownera, single-flight a serverový interval.
Pri chybe bounded exponenciálny backoff, bez dorovnávania vynechaných bodov.

## I26-DRV01 a otvorené gates

Budúci Android rez musí riešiť explicitný handoff existujúceho DriverLocationOwner z dispatch účelu
na prijatú jazdu. Dnes MD02 po ACCEPT končí. Nepridať druhý nezávislý TAXIDO GPS/upload owner;
znovupoužitie GPS z navigácie a jeho batériový prínos sa musí zmerať bez zmeny Navigation billing politiky.
Session/account/booking generation musí izolovať callbacks aj responses a po A→B vyhodiť bod A.

Potrebný je zrozumiteľný súhlas s customer sharing, príslušná location FGS notification a legálny
while-in-use/foreground startup. Žiadny automatický FGS štart z nepovoleného background kontextu,
boot/FCM recovery alebo sľub nepretržitého trackingu. Permission revoke, STOP, logout, process death,
terminálny stav a strata session musia zrušiť sampling/upload aj lokálny marker/receipt.
Obnova vyžaduje fresh server reads a novú aktuálnu vzorku, nie uloženú queue.

Lokálny STOP alebo odobratie Android location permission nie sú serverová revokácia session.
Bez doručeného serverového signálu môže posledný bod pri stále platných serverových právach zostať
čitateľný do pôvodnej expiry, najviac 45 s pri defaultoch; rozbehnutý committed PUT nemožno lokálne odvolať.
Tento rez nepridáva clear/DELETE command ani nesľubuje jeho účinok pri strate siete.

NOT RUN / otvorené: Android implementácia a customer renderer/polling, fyzický GPS/battery/OEM,
background/lock/Doze a permissions, stage HTTPS/proxy logging review, dlhodobý load a DB clock monitoring,
Play/privacy/release schválenia a D2B externé gates. Screenshoty sa negenerujú; vizuálne schválenie PENDING.
Backendový test ani lokálny benchmark tieto fyzické/live gates neuzatvára.
