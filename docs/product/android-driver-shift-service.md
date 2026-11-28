# MD02 — služba vodiča a vlastníctvo GPS

## DEMO-03 — controlled debug/UAT

Obe APK podporujú explicitný build flag `-Ptaxido.uat.rideTracking=true`. Driver musí počas
vedomého ONLINE setupu zvoliť voliteľné zdieľanie so zákazníkom. Presné GPS oprávnenie,
čerstvý serverový profil a vlastný aktívny booking zostávajú podmienkami. Bez súhlasu môže
ONLINE služba obsluhovať dispatch a GPS pre aktívnu jazdu je vypnuté.

`DriverShift` riadi prepnutie existujúceho source a FGS medzi dispatch a ride účelom.
ASSIGNED, ARRIVED a IN_PROGRESS môžu publikovať cez autorizované ride PUT. Terminálny stav
ukončí ride účel. Ak vodič ostáva schválený ONLINE, služba obnoví dispatch po serverovej kontrole.
STOP, logout, zmena účtu a strata presnej polohy ukončia lokálnu aktivitu. Po STOP môže serverový
bod zostať čitateľný do pôvodnej expiry. Po terminálnom stave sa owner GET uzavrie okamžite.
[Zapojenie oboch APK a dôkazy](../STATUS.md#demo-03).

## Nadväznosť DRV-LOCATION-UX-01 (2026-11-07)

Aktuálny shift setup spája explicitné ONLINE, úvodné vysvetlenie a combined FINE/COARSE request.
Po grante dokončí pôvodnú aktiváciu bez druhého potvrdenia. Vyžaduje presnú polohu; denial má
kontextovú obnovu, nie automatické opakovanie. [ADR-001](../architecture/adr-001-driver-shift-location.md)
zachytáva privacy hranice; [STATUS](../STATUS.md#drv-location-ux01) vlastní aktuálne overenie.

Account/purpose-versioned acknowledgement obsahuje voliteľné customer sharing (default false),
nie aktívnu GPS autorizáciu. Ďalší vedomý ONLINE neopakuje platné vysvetlenie, ale overí OS grant.
Login/boot/restart službu nezapínajú. Jeden shift/FGS/owner prechádza dispatch → vlastná aktívna
jazda → dispatch bez ride consent popupu, iba pri zapnutej voliteľnej voľbe a feature gate.
Opt-out drží počas jazdy GPS zber vypnutý. Detail jazdy nemá kartu zdieľania polohy. Stop a receipt diagnostika sú v nastaveniach; Stop je dostupný aj v notifikácii.
Pri prerušenom GPS má jazda iba inline upozornenie a kontextové Obnoviť polohu, bez karty.
OFFLINE, logout/epoch, odobratie presnej polohy alebo neplatná autorizácia zrušia uploady.

Existujúce UI reads obnovujú ride lease bez druhého foreground pollingu. Background FGS má
ohraničené serverové overovanie; throttle, freshness, retention a owner API ostávajú zachované.
Starší text nižšie opisuje pôvodný MD02 checkpoint vrátane opakovaného START; historické
dôkazy sa spätne nemenia.

Implementácia nad MD01 `f2b1cc13351b89a45a2a992000d85039b7091e66`, existujúci `dev`.
[Android/policy audit](android-background-location.md), [prevádzka](android-driver-availability-operations.md),
[výsledky a reprodukcia](android-background-location-evidence/README.md).

## Rozhodnutie a hranice

ONLINE je serverová presence, služba je lokálny používateľský súhlas so zberom a receipt je potvrdenie
jednej GPS vzorky. Ani jeden lokálny stav nie je rozhodnutie o matchable eligibility. AD01/AD03 na serveri
ďalej vyžadujú živý DRIVER účet, APPROVED/ONLINE profil, správne vozidlo/assignment/Fleet, voľnú kapacitu,
accuracy a freshness. Nie je nový produkčný backend endpoint, zmena schémy ani migrácia; V1–V26 ostávajú.

`TaxidoApplication.driverShift` vytvorí jeden `DriverShift` pripnutý k overenej identite a session epoch.
Ten drží jeden existujúci `DriverLocationOwner`, jediný source/validation/throttle/upload pipeline
a application-scoped main-thread lifecycle. `DriverViewModel` dostane toho istého ownera.
Odchod Activity/disposal odpojí len UI. Zmena účtu/epoch uzavrie starého ownera pred vytvorením nového.
Nevzniká druhý AuthRepository, DriverCommands ani nový token store.

```text
viditeľná explicitná akcia → in-memory STARTING ticket → startForegroundService
→ ServiceCompat.startForeground(location + notification) → živé serverové reads
→ jeden DriverLocationOwner → LocationManager → AD01 PUT → prísny receipt
```

I21 foreground-only súhlas zostáva dostupný. Handoff najprv zruší jeho listener aj upload; až potom
služba aktivuje rovnaký owner. Kým FGS beží, UI zmeny konfigurujú iba projekciu a nemôžu vytvoriť ďalší stream.
STOP zmaže consent aj receipt a nezapne foreground fallback. Nový zber vyžaduje vedomú akciu.

## Používateľský tok a startup

1. I20 bootstrap/login a `/me`, potom čerstvý profil, vozidlo, assignment a active-booking.
2. Existujúci I21 command nastaví ONLINE; výsledok potvrdí receipt/read.
3. V paneli Poloha/Dostupnosť vodič prečíta účel a zvolí „Začať službu a zdieľať polohu“.
4. Ak chýbajú permissions, spoločný FINE/COARSE prompt; po návrate/fresh reads zvolí START znovu.
5. Activity musí byť RESUMED. Kontroluje sa permission, systémová lokalizácia a vhodný provider.
6. V pamäti vznikne jednorazový STARTING ticket, ktorý po 4 s bez aktivácie expiruje. Dvojitý START nič nepridá.
7. Service sa okamžite povýši cez ServiceCompat; GPS sa začne až po nových serverových reads.

Bezpečné odmietnutie SecurityException, IllegalStateException vrátane
ForegroundServiceStartNotAllowedException, zlyhania channel/promotion alebo preteku s PAUSE
ukončí lokálny zber a oznámi SERVICE_INTERRUPTED. Nie je automatický background retry startupu.
Null Intent, samotné vytvorenie Service alebo stará disková session nie sú štartovací súhlas.

## Notification

Samostatný LOW channel `driver_shift_location_v1`, notification ID 2002, typ location, ongoing,
private visibility. Obsahuje účel používania polohy, otvorenie MainActivity a „Zastaviť zdieľanie“.
Obe PendingIntent sú explicitné/immutable. Service je exported=false, stop akcia má internú komponentu
a nový náhodný identifikátor pri každej promotion; stará akcia nemôže zastaviť neskoršiu službu/účet.
Intenty nenesú bearer, credentials, GPS, zákaznícke údaje ani routing ID.

Offer channel MD01 zostáva oddelený. MD01 cleanup ruší iba jeho vlastné notifikácie, aby refresh
neodstránil FGS notifikáciu. POST_NOTIFICATIONS denial neobíde consent; UI vysvetlí systémový Task Manager
a samostatné obmedzenie ponukových upozornení. Notification objekt sa vytvorí aj pri denial.

## Session a serverové revalidácie

Po promotion a potom každých 10 s po dokončení predchádzajúceho cyklu služba číta `/auth/me`, profil,
aktívne vozidlo, assignment a active-booking. Celý cyklus má 8 s deadline a eligibility lease najviac 15 s
od úspechu. Jednosekundový watchdog odpojí upload po jej expiry. Žiadny nekonečne platný ONLINE snapshot.
Platnosť lease sa kontroluje aj pri každej vzorke tesne pred PUT a pred publikovaním receipt;
Doze-pozastavený watchdog preto nemôže povoliť ďalší upload cez expirované overenie.
Pri chybe sa lease zruší hneď a uploads sa pozastavia; sekvenčný backoff 10/20/40/60 s, úspech ho resetuje.
Tieto reads sú obmedzené na vedome spustenú FGS, nejde o background ponukový poll.

`AuthRepository.verifyIdentity` používa rovnakú session a koordinovaný I20 refresh; prechodný výpadok
samotného read-only `/me` nevymaže použiteľnú session. 401 využije pôvodný single-use ROTATING marker;
neistý refresh zostáva fail-closed. Epoch/identity mismatch, logout a bezpečné lokálne vymazanie session
odpoja uploads. REFRESHING zneplatní lease; pokračovanie vyžaduje nový úspešný read.
403, OFFLINE, suspension, chýbajúce vozidlo/assignment alebo pending command službu ukončia.
Externá revokácia sa prejaví pri najbližšom reade/requeste; backend vždy samostatne overuje živé oprávnenie.
Už začaté sieťové bajty/committed PUT nemožno spätne odvolať lokálnym cancel.

## GPS, freshness a batéria

Platformový LocationManager má predvolený interval 5 s, constructor konfiguráciu 5–10 s a dostupné
NETWORK + pri FINE GPS callbacky v jedinom ownerovi. Nemá last-known fallback, syntetické body ani queue.
Approximate-only používa dostupný NETWORK provider; >100 m sa nepokúša uploadovať.
Reuse I21 `LocationValidation`: finite/range/accuracy, pôvodné observedAt, monotónny vek <20 s,
wall/monotonic rozdiel ≤2 s, striktne novšia vzorka, ≥5 s medzi pokusmi a jeden PUT in-flight.
Po HTTP chybe sú nové pokusy ohraničené backoffom do 60 s a vyžadujú novú skutočnú vzorku.
401/503 ani stratený response nereplayujú pôvodný PUT.

AD01 server freshness je default 30 s, serverový min interval 2 s. Receipt overuje driverId, pôvodné
observedAt a konzistentné časové okno. UI potvrdenie expiruje monotónne a nepredlžuje serverové timestamps.
OS/Doze oneskorenie vytvorí STALE, nie nový bod. MD02 neodoberá vlastný ani permanentný WakeLock, exact alarm, optimization whitelist,
WorkManager, boot/FCM štart, GPS história, telemetry alebo customer tracking.
Krátky emulátorový test nie je battery SLA; dlhé meranie a OEM pilot sú v prevádzkovom pláne.

## STOP, aktívna jazda a process death

„Ukončiť službu“ aj notification action okamžite rušia listener, in-flight coroutine/HTTP a receipt/consent,
odstránia FGS a ukončia Service. Znamená to **lokálny stop**. Server môže posledný bod používať do pôvodnej
expiry; pre explicitné ukončenie dostupnosti vodič použije aj „Prejsť OFFLINE“ cez pôvodný DriverCommands.
Toto tlačidlo zastaví zber pred PATCH; sieťová neistota zostáva pôvodným pending flow, nie falošným OFFLINE.

Potvrdený ACCEPT/active-booking ukončí dispatch zber aj FGS (ACTIVE_RIDE). ARRIVE/START/COMPLETE používajú
pôvodný I22 flow. COMPLETE nikdy automaticky neštartuje GPS; po jazde vodič znova vedome spustí službu.
UX kompromis: driver môže zostať ONLINE bez čerstvej GPS a musí znovu zvoliť START. MN01 neskôr samostatne
zdôvodní navigačné používanie polohy počas jazdy.

Service vracia START_NOT_STICKY, consent sa nepersistuje. Task Manager Stop/force-stop/OS kill/reboot
nemajú žiadny boot receiver ani recovery job. Po strate procesu funguje serverová expiry aj bez callbacku.
Nová aplikácia obnoví I20 session a reads, ale GPS zostane vypnuté. I22 v1 ciphertext/pending COMPLETE
zostáva nezmenený a jeho obnova vykonáva iba pôvodné reads/vedomý retry.
