# MD02 — služba vodiča a vlastníctvo GPS

## RT-05 — kontinuita ONLINE smeny

DriverShift vlastní vedome spustenú lokálnu smenu. DriverLocationService spravuje
jednu location FGS a DriverLocationOwner serializuje GPS zdroj a uploader. Stlačenie
Home alebo odchod z Activity ponechá bežiacu FGS pri platnom systémovom oprávnení.
Online stav a spôsobilosť na dispatch potvrdzuje server pôvodným kontraktom.

Počas REFRESHING sa zruší lokálna autorita rozpracovaných GPS operácií a skryje sa
potvrdenie polohy. Dispatch provider môže zostať otvorený do pôvodného deadline.
Po úspešnej rotácii rovnakého účtu, Driver roly a identity epochy sa existujúci koordinátor
pripojí cez nový SSE snapshot a používa existujúci REST fallback. Nový readiness GET
potvrdí stav. Idle vodič po novom fixe obnoví dispatch bez ride grantu. Aktívna jazda
pokračuje s potvrdeným bookingom a pri zapnutej ochrane trackingu s novým grantom
a fixom získaným po jeho potvrdení. Vzorky si nesú pôvodný acquire timestamp.

Readiness platí 15 s od začiatku GET podľa monotónnych hodín. SSE režim obnovuje
readiness na 10 s od začiatku posledného úspešného GET. REST režim služby používa
existujúcu kadenciu 5–10 s. Pri 10 s zostáva 5 s na prijatie ďalšieho výsledku.
Timeout je 8 s. Po chybe sa autorita uzavrie a bežný automatický backoff rastie
do 60 s. HTTP 429 uplatní aj dlhší Retry-After na plánované a ručne vyžiadané
readiness. Úspešný read môže obnoviť autoritu po výpadku siete. Oneskorené odpovede,
vzorky a GPS potvrdenia podliehajú kontrole session a generácie. Heartbeat nemení deadline.
Ak GET začne v 10. sekunde a trvá 6 s, staré oprávnenie vyprší v 15. sekunde.
GPS upload a prijatie ponuky sa pozastavia aj pri oneskorenom watchdogu. Po odpovedi
v 16. sekunde môže tá istá smena obnoviť dispatch po získaní nového GPS fixu.

Logout, revokácia, zmena účtu alebo epochy, strata oprávnenia, potvrdený OFFLINE,
explicitné vypnutie a definitívny service stop rušia lokálne vlastníctvo. Pri obnove
procesu je potrebná nová vedomá aktivácia zo zobrazenej aplikácie. Navigácia a
už potvrdené ride príkazy zostávajú v existujúcom lifecycle.

[Architektúra](../architecture/adr-005-transactional-realtime.md#kontinuita-driver-smeny-rt-05)
· [Overenie](../STATUS.md#rt-05--kontinuita-driver-smeny-56).

## RT-05 — adaptívny dispatch GPS

Predvolene platí pôvodný sampling aj upload po 5 s. Izolovaný Driver debug build môže použiť
`-Ptaxido.uat.adaptiveGps=true`. Rollback je zostaviť a použiť APK bez parametra alebo s hodnotou
`false`. Release build má adaptívnu policy vypnutú.

| Účel | Požadovaný interval vzoriek | Najkratší interval medzi pokusmi o PUT |
|---|---:|---:|
| OFFLINE | vypnuté | vypnuté |
| ONLINE, pohyb alebo neznáma rýchlosť | 5 s | 8 s |
| ONLINE, potvrdené státie | 8 s | 10 s |
| Cesta k zákazníkovi a aktívna jazda | 5 s | pôvodných 15 s pri posune alebo 30 s pri státí, s 10 s odstupom od odpovede |

Vstup do státia vyžaduje najmenej 15 s súvislých spoľahlivých fixov s rýchlosťou do 1 m/s.
Neznáma alebo nespoľahlivá rýchlosť a medzera medzi fixmi nad 8 s začnú potvrdenie odznova.
Pri potvrdenom státí vráti rýchlejšiu kadenciu fix s rýchlosťou od 2 m/s alebo výpadok
spoľahlivej rýchlosti nad 16 s. Pre klasifikáciu sa používa odhad presnosti polohy do 35 m
a odhad presnosti rýchlosti do 1,5 m/s.

Existujúca sekundová kontrola `DriverLocationOwner` vyhodnocuje hranicu aj bez GPS callbackov.
Používa monotónny čas získania poslednej spoľahlivej rýchlosti. Presne pri 16 s státie ešte
platí. Prvá kontrola po prekročení hranice obnoví sampling 5 s a PUT interval 8 s. Platný callback
môže túto kontrolu vykonať aj medzi tickmi. Rýchlosť staršia ako 16 s sa do klasifikácie nezapočíta.
Ďalší vstup do státia vyžaduje nové súvislé potvrdenie. Pri prepnutí kadencie platí existujúci
retry deadline a každá čakajúca vzorka naďalej podlieha kontrole platnosti pred odoslaním.

Existujúci `DriverLocationOwner` drží v dispatch režime najviac jednu čakajúcu platnú vzorku.
Samostatný upload používa monotónne hodiny, pôvodný čas merania, kontrolu readiness pri
odoslaní a najviac jeden PUT naraz. Pri opakovanej chybe je lokálny backoff 10, 20, 40 a potom
60 s. Dlhší serverový `Retry-After` má prednosť. Presný `422 LOCATION_STALE` z dispatch PUT
zahodí odoslanú vzorku a pri platnej autorite ďalší pokus použije čerstvý fix. Strata oprávnenia,
ukončenie služby alebo nový GPS binding zneplatnia vzorky z predošlého kontextu. Po obnove
readiness začne nová hranica podľa monotónneho času úspešnej kontroly vrátane kontroly
čakajúceho príkazu. Staršie fixy sa vyradia aj pri oneskorenom callbacku.

Dispatch GPS má na serveri 30 s freshness a 2 s minimálny odstup. Readiness lease a offer expiry
majú každý vlastný limit 15 s. Ride PUT má serverový minimálny odstup 10 s a freshness 45 s.
Uber uvádza približne 4 s medzi prijatými bodmi počas jazdy. Pre TAXIDO by taká kadencia
prekročila limit ride PUT. [Uber Engineering](https://www.uber.com/mx/en/blog/scaling-real-time-traffic/)

`LocationManager` používa existujúci GPS a network provider a umožňuje upraviť interval
registrácie. Fused Location Provider z Google Play services môže kombinovať senzory a
nastaviť prioritu spotreby či dávkovanie. Zmena zdroja vyžaduje fyzické porovnanie čerstvosti,
batérie a obnovy po vypnutí polohy na cieľových zariadeniach. [LocationManager](https://developer.android.com/reference/android/location/LocationManager)
· [Android location settings](https://developer.android.com/develop/sensors-and-location/location/change-location-settings)

[Výsledky a aktivačné brány](../STATUS.md#rt-05-fix-02).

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

Pri dočasnej chybe čítania sa autorita zruší a uploady sa pozastavia, ale platný
dispatch receipt ostáva do pôvodnej expirácie ([obnova stavu](android-driver-operations.md#driver-state-recovery-01)).

`AuthRepository.verifyIdentity` používa rovnakú session a koordinovaný I20 refresh; prechodný výpadok
samotného read-only `/me` nevymaže použiteľnú session. 401 využije pôvodný single-use ROTATING marker;
neistý refresh zostáva fail-closed. Epoch/identity mismatch, logout a bezpečné lokálne vymazanie session
odpoja uploads. REFRESHING zneplatní lease; pokračovanie vyžaduje nový úspešný read.
403, OFFLINE, suspension, chýbajúce vozidlo/assignment alebo pending ONLINE/OFFLINE, ACCEPT či DECLINE
službu ukončia. Pending ARRIVE, START, COMPLETE alebo ABORT iba pozastaví uploads; služba ostáva spustená
([obnova stavu](android-driver-operations.md#driver-state-recovery-01)).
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
