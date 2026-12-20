# I21 — Android DRIVER operations

27. 10. 2026, existujúci `dev`, základ I20 `c102ab8c2a35ce86f43ae2abc4a6229747f73dfd`.
[Ponuky a recovery](android-driver-offers.md), [výsledky a reprodukcia](android-driver-evidence/README.md).

## Audit a architektúra

Zdroj pravdy: aktuálne Java `DriverController`, `DriverLocationController`, `DriverView`,
`AssignedVehicleView`, `VehicleView`, `DriverLocationPolicy`, `DriverOfferController`, `OfferView`,
`AcceptanceView`, `DriverBookingController`, `DispatchService`, `DispatchPolicy`, `AutomaticDispatchWorker`
a driver/location/dispatch integračné testy. Porovnané sú I20 foundation/auth/evidence, I17 offers,
AD01, AD03 orchestration/operations, roadmap a I15 fulfillment. Historické evidence zostávajú nezmenené.

Jeden existujúci Gradle app modul; bez nového DI frameworku, dependency alebo lokálneho booking automatu.
Compose → `DriverViewModel` → `DriverRepository` → jediný I20 `AuthRepository.request` → `MobileHttpApi`.
`TaxidoApplication` vytvára samostatný `DriverCommands` s jedným process-wide command mutexom.
Role guard používa overené `/auth/me`: DRIVER aj kombinované DRIVER roly povoľujú DRIVER oblasť;
CUSTOMER-only, ADMIN-only a ich kombinácia bez DRIVER ju neukážu.

Existujúci `key(epoch)` zostáva. DRIVER ViewModelStore patrí priamo tomuto subtree a pri jeho
odpojení sa vyčistí; nie je uložený v nekeyed Activity store. Repository je pripnutý k identite
a epoch pred HTTP aj po odpovedi. UI neposiela vlastný bearer a neukladá identity do Intent extras.
Navigácia medzi šiestimi DRIVER panelmi zachováva rovnakého location ownera.

Zmenené produkčné Android časti: app composition/MainActivity, Home role guard, úzke rozšírenie
auth/HTTP query hranice, `core/location`, `feature/driver`, `feature/offers` a dve foreground permissions.
Backend production, migrácie V1–V25, web production, I20 session ciphertext formát a toolchain sa nemenia.
Backend má iba nové test-only fixture a HTTP integration test. Kompletný zoznam zmenených súborov
je v [evidencii](android-driver-evidence/changed-files.txt).

## Kontrakty pod /api/v1

| Metóda / cesta | Úspech / používané polia |
|---|---|
| GET `/drivers/me` | DriverView: driverId, accountId, approvalStatus, online, approvedAt?, createdAt, updatedAt |
| GET `/drivers/me/vehicles` | AssignedVehicleView[]: assignmentId, vnorený vehicle, assignedAt, endedAt? |
| GET `/drivers/me/active-vehicle` | VehicleView: vehicleId, registrationNumber, brand, model, passengerCapacity, category, approvalStatus, active, createdAt, updatedAt |
| PATCH `/drivers/me/presence` | Presne JSON boolean `online`; 200 DriverView s rovnakým accountId/driverId a požadovaným boolean |
| PUT `/drivers/me/location` | Numeric latitude, longitude, accuracyMeters a pôvodný ISO observedAt; 200 receipt bez súradníc |
| GET `/drivers/me/active-booking` | Minimálna projekcia bookingId, status, arrivedAt?, startedAt?, driverId, vehicleId; stops sa zahodia |

Profile, active-vehicle a active-booking majú explicitný absent 404. Offer 404 nie je empty list.
UUID majú celý kanonický zápis; UTC timestamp musí byť platný kalendárny instant. Boolean/numeric
typy sa nekoercujú zo stringov. Nullable timestamps musia byť prítomné, aj keď sú null.
Approval: PENDING/APPROVED/REJECTED/SUSPENDED. Java kategórie: ECONOMY/BUSINESS/FIRST_CLASS/XX7.
Kapacita vozidla je 1–8. Aktívne vozidlo a jeho approval/activity sa zobrazujú samostatne od
aktuálneho assignment. Žiadne vymyslené meno vodiča, ETA alebo lokálna dostupná kapacita.

Redesign Driver Android povolí nový ONLINE príkaz až po načítaní schváleného profilu a
aktívneho schváleného vozidla s platným priradením. Zmenu priradenia vykonáva správca.
Server na presence endpointe vyžaduje schválený profil. ONLINE samo neznamená matchable. Fleet, category, kapacitu
a GPS freshness rozhoduje server. OFFLINE neukončí prijatú jazdu. Po strate PATCH odpovede sa číta
DriverView; požadovaný stav sa neprepne optimisticky. Nové mutácie vyžadujú dostupné pending úložisko.

<a id="driver-experience-02"></a>
### Domovská mapa a dostupnosť vodiča

Mapa je hlavná plocha v stavoch OFFLINE aj ONLINE. Spodný panel zobrazuje stav potvrdený serverom.
Offline vodič môže prejsť online alebo vyriešiť aktuálny blokátor. Online vodič môže prejsť offline.
Ak treba obnoviť polohu počas ONLINE, panel ponúkne aj príslušnú nápravu. Zmena dostupnosti počas
odosielania zablokuje akciu a zobrazí načítavanie. Nejasný výsledok odkazuje na overenie pôvodného príkazu.

Vozidlo a kapacita ostávajú v účte. Zoznam ponúk je dostupný na domovskej obrazovke počas ONLINE a platná prichádzajúca ponuka
sa otvorí aj priamo z mapy cez existujúci tok ponúk. Presné povolenie a zapnutá poloha sú podmienkou
začatia služby, spolu so schváleným vodičom a aktívnym schváleným vozidlom. Samostatná oprava
povolenia vodiča nepripojí online. Prvé vedomé spustenie služby zachováva právne oznámenie a potvrdenie.

Offline panel môže zobraziť potvrdený súčet dnešnej sandbox evidencie z existujúceho
`GET /drivers/me/earnings/sandbox/summary` pre deň v `Europe/Bratislava`. Súčet je označený ako
sandbox a pri chýbajúcom alebo neplatnom dennom súhrne sa celý údaj skryje.
[Overenie DRIVER-EXPERIENCE-02](../STATUS.md#driver-experience-02).

<a id="driver-readiness-rt-00"></a>
### Readiness kontrakt RT-00

`GET /api/v1/drivers/me/readiness` je owner read pre platnú DRIVER session. Odpoveď `200`
má `Cache-Control: no-store` a tri polia:

| Pole | Hodnota |
|---|---|
| `profile` | Vlastný `DriverView` v rovnakom tvare ako `GET /drivers/me` |
| `activeVehicle` | `VehicleView` z jediného aktuálneho priradenia alebo explicitné `null` |
| `activeBooking` | Vlastný `DriverBookingView` v tvare `GET /drivers/me/active-booking` alebo explicitné `null` |

OFFLINE aj neschválený profil sú hodnoty v `profile`. OFFLINE môže mať vlastnú aktívnu jazdu.
Bez platnej autentifikácie endpoint vráti `401`, pri odmietnutom prístupe `403` a pri
chýbajúcom Driver profile `404`. Sieťová chyba alebo vypršané lokálne overenie vedú k pozastaveniu
oprávnenia v klientovi. Klient z nich nevyvodzuje absenciu vozidla alebo jazdy.
Existujúce samostatné endpointy si zachovávajú kontrakty vrátane `404` pri absencii.
[Transakčná hranica](../architecture/backend.md#driver-readiness-rt-00).

Jeden `DriverSessionCoordinator` pre identitu a epoch poskytuje UI a FGS poslednú použiteľnú
projekciu a samostatné oprávnenie odvodené z čítania. Zdieľa rozbehnuté kompatibilné čítania.
V zdravom stave obnovuje readiness každých 5 s pri viditeľnom UI alebo aktívnej službe.
Samostatný REST offers fallback číta zvolenú stranu pri viditeľnom UI, schválenom ONLINE vodičovi
a absencii aktívnej jazdy. Obrazovka Moje vozidlo načíta históriu priradení pri otvorení
alebo na vyžiadanie obnovenia. Detail ponuky, história jázd, rozšírený profil a kontakt používajú
vlastné kontrakty podľa potreby. Kontakt zostáva viazaný na zobrazenú aktívnu jazdu.

GPS pipeline zostáva vo vlastníctve `DriverShift` a `DriverLocationOwner`. Lokálny lease trvá
najviac 15 s od monotónneho času začiatku overeného readu. Upload overí vek, epoch, credential
revision, väzbu na profil alebo booking, consent a povolenia. Receipt ani lokálna udalosť lease
neobnovia. Plánované čítania a GPS upload čakajú počas mutácie. Príkaz má nútený nový read a server
revaliduje všetky vlastnícke a business podmienky.
Individuálna expirácia ponuky používa svoj existujúci časový kontrakt.

Invalidácia od príkazu alebo budúceho transportu budí tú istú readiness slučku. RT-00 používa REST
a existujúcu procesnú a session životnosť. [Overenie](../STATUS.md#rt-00).

### Zobrazenie jazdy a kontakt (#46)

Active Ride číta posledný overený snapshot zo session koordinátora. Pri pomalej alebo
neúspešnej obnove ostávajú údaje jazdy a body trasy viditeľné s označením posledného overenia.
Readiness rozhoduje o dostupnosti príkazov a každý zápis má vlastné serverové overenie.
Definitívne zamietnutie, koniec jazdy a zmena vlastníka odstránia dotknutú projekciu.
Prehliadacia mapa spravuje markery podľa vlastníka jazdy a pozície zastávky.

Korelovaná odpoveď ARRIVE alebo START aktualizuje fázu v display projekcii koordinátora.
Zápisy a GPS čakajú na nové platné readiness. Pri obnove intentu potvrdená absencia z
`GET /api/v1/drivers/me/active-booking` (404 s `ACTIVE_BOOKING_NOT_FOUND`) alebo potvrdená
nová jazda odstráni pôvodnú trasu. Chyba čítania ponechá poslednú projekciu. COMPLETE intent
ostáva uložený do získania korelovaného dokladu. Obnova ho môže čítať bez odoslania POST.

Recovery GET zachytí reláciu, revíziu credentials, foreground vlastníka a verziu projekcie
pri začatí čítania. Potvrdená aktuálna jazda vodiča alebo jej absencia môže aktualizovať
zobrazenie aj pri pending intente pre iný booking. Pri rozpore s medzičasom publikovaným
serverovým stavom koordinátor ponechá tento stav na zobrazenie, zruší autoritu a vyžiada
readiness. Zmena epoch alebo credentials a zmena vlastníka obrazovky ohradia starú odpoveď.
Rovnaké recovery pozorovanie bez súbežného čítania nepredĺži platnosť readiness.

Kontakt sa načíta samostatne pre viditeľnú a povolenú jazdu schváleného vodiča. Výsledok platí
len pre aktuálnu session, vlastníka obrazovky, rezerváciu a vozidlo. Kontakt vyčistí odchod z
obrazovky, strata oprávnenia alebo scope. Stav načítavania a chyby patria kontaktu. Contact GET
má jeden pokus na scope, manuálne obnovenie umožní opakovať dočasnú chybu. Pri 401 sa kontakt
skryje. Existujúci readiness tok ďalej overuje session a spravuje potrebnú rotáciu.

Projekcia používa doménový snapshot koordinátora. SSE a resync patria do #54. Hardening
session transportu patrí do #49. [Overenie](../STATUS.md#client-fix-05).

### Obnova pôvodného príkazu (#50)

- **ACCEPT.** Ak odpoveď chýba, klient načíta detail pôvodnej ponuky zo scope
  prihláseného vodiča. Trvalý stav `ACCEPTED` potvrdí prijatie. Trvalo uložené
  `EXPIRED`, `REVOKED` alebo `DECLINED` vylúčia jeho účinok. Lokálny countdown
  a odvodený `effectiveStatus` nad uloženým `OFFERED` nechávajú výsledok otvorený.
  Bežný automatický dispatch vyžaduje existujúci worker, ktorý zapisuje expiráciu ponuky.
  Aktívna jazda zodpovedá tomuto prijatiu iba pri zhode bookingu, vodiča a vozidla.
- **ARRIVE a START.** Pri pôvodnej aktívnej jazde je dôkazom zodpovedajúca fáza.
  Pri terminále sa overí pôvodný booking na `GET /api/v1/drivers/me/bookings/{bookingId}/arrival-start-status`.
  Potvrdený audit dokazuje účinok operácie na pôvodnej rezervácii. Autoritatívne ukončená jazda bez dôkazu
  pôvodného účinku dostane vlastný výsledok. Chýbajúci endpoint, nepriradená jazda,
  neplatný scope alebo chyba ponechajú intent uložený. Jazda B ostáva v živej projekcii.
- **Journal a opakovanie.** Obrazovka Obnova príkazu ponúka `Overiť výsledok` aj bez GPS
  alebo platného readiness lease. Pri ACCEPT a DECLINE má používateľ iba čítanie. Nový ACCEPT
  potrebuje pôvodnú 15 s ponuku, readiness, čerstvú polohu a serverovú admission.
  Pri podporovanom explicitnom retry iného príkazu klient viaže potvrdenie na uložený
  intent. COMPLETE používa existujúci replay voči rovnakému bookingu a jeho receipt.
- Journal sa zapíše pred odoslaním. Neistotu po reštarte spracuje existujúci owner
  a pred novým príkazom musí vyriešiť pôvodný intent. Počas čítania vlastní journal
  ten istý command mutex. Uzavretie ARRIVE, START a ACCEPT vyžaduje rovnaký účet,
  session epoch a credential revision. Nový proces ani samotná obnova nespustia smenu.

[Serverový kontrakt](../architecture/backend.md#driver-arrival-start-recovery) ·
[Overenie a fyzická brána](../STATUS.md#client-fix-09).

<a id="driver-experience-08"></a>
### Chyby a obnova v pracovnej obrazovke vodiča

Pri neoverenom stave dostupnosti alebo jazdy klient označí posledné známe údaje a zablokuje akcie,
ktoré potrebujú aktuálnu serverovú autoritu. Výpadok zoznamu ponúk má vlastnú hlášku v tejto sekcii.
Obnova pôvodného príkazu zobrazuje slovenský názov operácie a čas vytvorenia. Identifikátory a
technické stavy ostávajú v existujúcich dátových kontraktoch, zabezpečenom zázname príkazu a
interných diagnostikách podľa ich pôvodného rozsahu.

| Situácia | Pokračovanie a krok vodiča | Automatická obnova a autorita |
|---|---|---|
| Neaktuálna alebo nepresná poloha pri nástupe | Obnoviť GPS polohu. Keď je vodič na mieste, môže použiť existujúci manuálny príchod podľa serverových pravidiel. | Klient čaká na aktuálnu vzorku v časovom limite a obnoví stav nástupu. |
| Zamietnuté povolenie alebo približná poloha | Povoliť presnú polohu. Ak je fáza overená, ostávajú dostupné podporované manuálne akcie jazdy. | Systémové povolenie vyžaduje súhlas vodiča. Návrat z Androidu obnoví readiness. |
| Vypnutá poloha zariadenia | Zapnúť polohu v Androide. Manuálne akcie naďalej závisia od serverovej fázy. | Klient pri návrate overí povolenie a dostupnosť polohy. |
| Vypršaná alebo stiahnutá ponuka | Pokračovať zo zoznamu ponúk. Uzavretú ponuku už nemožno prijať. | Klient odlíši stiahnutie potvrdené serverom od uplynutia lehoty. Pri stratenej odpovedi rozhodnutia má autoritu uložený stav pôvodnej ponuky. |
| Zrušená alebo inak ukončená aktívna jazda | Po potvrdení, že jazda už nie je aktívna, sa možno vrátiť na mapu. | Readiness potvrdí neprítomnosť aktívneho priradenia. Dôvod ukončenia, dokončenie a úhrada potrebujú vlastný serverový údaj. |
| Výpadok siete počas ONLINE | Obnoviť stav po návrate spojenia. UI zobrazuje poslednú známu dostupnosť a čaká s novými akciami. | REST koordinátor obnovuje čítanie s odstupom. |
| Výpadok siete počas jazdy | Obnoviť stav. Posledné overené údaje jazdy zostanú označené a stavové akcie čakajú na overenie. | Readiness obnoví pôvodnú alebo novú fázu podľa servera. |
| HTTP 503 alebo obmedzenie požiadaviek | Obnoviť stav neskôr. Hláška označí dočasne nedostupnú službu. | Čítanie rešpektuje existujúci odstup a dostupný čas ďalšieho pokusu. Stratený výsledok mutácie patrí do Obnovy príkazu. |
| Odpojenie a návrat SSE | Pri čerstvom REST stave môže vodič pokračovať. Pri zlyhaní čítania použije Obnoviť stav. | Koordinátor obnoví stream z poslednej použitej pozície alebo použije existujúci REST fallback. |
| Oneskorená, duplicitná alebo chýbajúca udalosť | Vodič pokračuje podľa overeného stavu bez samostatného hlásenia jednotlivých udalostí. | Staré a duplicitné udalosti nepridajú účinok. Pri medzere sa overí nový snapshot. |
| Stratená odpoveď príkazu | Overiť pôvodný príkaz. Ďalšie mutácie čakajú na jeho výsledok. | Overenie číta pôvodnú ponuku, jazdu alebo potvrdenie. Podporované zopakovanie zostáva viazané na pôvodný príkaz a výslovné potvrdenie vodiča. |
| Opätovné otvorenie aplikácie v rôznych fázach jazdy | Počkať na overenie prihlásenia a jazdy. Pri otvorenom príkaze overiť jeho výsledok. | Obnoví sa serverová fáza, úhrada vyžaduje samostatný potvrdený údaj. Navigáciu vodič spustí vedome. |
| Vypršané prihlásenie | Prihlásiť sa znova. Chránené údaje sa skryjú. | Existujúci vlastník relácie najprv vykoná povolenú rotáciu. Po vypršaní relácie potrebuje nové prihlásenie. |
| Zmena z druhého autorizovaného zariadenia | Pokračovať v serverom potvrdenej fáze, prípadne znovu overiť stav. | REST alebo overená realtime projekcia nahradí staršiu fázu. Rozpracovaný príkaz sa overuje voči svojej pôvodnej identite. |
| Nedostupná navigácia | Podľa príčiny upraviť polohu alebo vedome spustiť navigáciu znova pri bezpečnom státí. Overená jazda sa dá ovládať v paneli jazdy. | Čakanie na štart a trasu má časový limit. Navigačné udalosti neurčujú fázu jazdy. |
| Čakajúca úhrada | Obnoviť úhradu a zárobok. Jazdu možno po potvrdení dokončenia opustiť. | Obnova číta stav platby a evidenciu. Finančný výsledok a korekciu určuje server. |
| Nedostupné zárobky alebo história | Skúsiť znova na dotknutej obrazovke. Pri strate prístupu sa prihlásiť znova alebo overiť oprávnenie účtu. | Čítania sú ohraničené a používajú existujúce stránkovanie. |

[Overenie DRIVER-EXPERIENCE-08](../STATUS.md#driver-experience-08).

### Vlastný profil DEMO-06

`GET /api/v1/drivers/me/profile` dopĺňa `displayName`, `profileImageReference`,
`ratingAverage` a `ratingCount`. Meno pochádza z existujúceho spravovaného Driver profilu.
Bookings poskytuje vlastný agregát z dokončených a ohodnotených jázd bez údajov o hodnotiteľoch.
Pri nule je priemer prázdny. Approval aj aktívne priradené vozidlo zostávajú v pôvodných read
kontraktoch. `passengerCapacity` označuje kapacitu konkrétneho vozidla.
Detail sa číta na profilovej obrazovke. Pôvodný `GET /drivers/me` a idempotentná presence
odpoveď majú svoj pôvodný tvar.

`GET /api/v1/drivers/me/profile-image` vyžaduje Driver rolu a berie identitu z relácie. Vracia
vlastné PNG s no-store alebo 404 pri chýbajúcej fotografii. Android drží fotografiu v pamäti
viditeľného aktuálneho profilu. Pri odchode a zmene účtu sa zobrazenie zruší. Chýbajúca
fotografia používa existujúci avatar. [Overenie](../STATUS.md#demo-06).

<a id="driver-gps-readiness-01"></a>

## GPS pripravenosť pred ponukou (DRIVER-GPS-READINESS-01)

AS-IS (pred zmenou):

```mermaid
stateDiagram-v2
    [*] --> CONFIRMED: PUT prijatý serverom
    CONFIRMED --> BEZ_RECEIPTU: provider nedostupný, neplatná vzorka alebo chyba uploadu
    CONFIRMED --> BEZ_RECEIPTU: nový upload práve beží
    BEZ_RECEIPTU --> BLOKOVANY_ACCEPT: klient ACCEPT odmietne
    note right of BEZ_RECEIPTU
      Server má v tom čase stále platnú polohu (30 s).
      Server naopak pri zastaranej polohe ponuku ihneď zrušil.
    end note
```

TO-BE:

```mermaid
stateDiagram-v2
    [*] --> PRIPRAVENY: serverom potvrdený receipt
    PRIPRAVENY --> PRIPRAVENY: výpadok GPS, siete alebo 429 (receipt platí do expirácie)
    PRIPRAVENY --> NESPOSOBILY: receipt expiroval (vodič zostáva ONLINE)
    NESPOSOBILY --> PRIPRAVENY: nová platná potvrdená vzorka
    PRIPRAVENY --> BEZ_AUTORIZACIE: strata povolenia, logout, iná identita, zastavenie služby
    NESPOSOBILY --> BEZ_AUTORIZACIE
```

Rozlišované stavy a ich vlastník:

| Stav | Autorita |
|---|---|
| ONLINE presence | server; výpadok GPS ju nemení |
| Potvrdená poloha | server (`received_at`, `observed_at`, 30 s) |
| Spôsobilosť na novú ponuku | server pri discovery a znova pod zámkami pri vydaní |
| ACCEPT | server, z poslednej uloženej polohy; klient posiela jeden POST bez súradníc |
| Aktívna jazda, tracking grant, Navigation SDK | nezmenené |

Pravidlá:

- Klient drží potvrdený receipt do jeho expirácie aj počas uploadu, `UNAVAILABLE`, chyby siete
  alebo 429. Stratu oprávnenia, `UNAUTHORIZED`, `FORBIDDEN`, `CONFLICT` a zmenu relácie
  ho ruší ihneď. ACCEPT už nevyžaduje stav služby `RUNNING`.
- Pri otvorenej ponuke s expirovanou polohou klient najviac 6 s obnovuje polohu tým istým
  `DriverLocationOwner`. Po kliknutí ACCEPT sa na nový fix ani PUT nečaká.
- Server pri zastaranej polohe otvorenú ponuku nezruší. Vráti `actionable=false`
  s `GPS_UNAVAILABLE`, ACCEPT odmietne a DECLINE povolí. Ponuka skončí odpoveďou alebo
  po 15 s, takže ďalší kandidát môže dostať ponuku najviac o zvyšok okna neskôr.
- Experiment `taxido.dispatch.automatic.gps-freshness-reserve-seconds`: `-1` (default, vypnuté),
  `0`, `2`, `5`. Pri zapnutí platí `gpsExpiresAt >= offerExpiresAt + rezerva` v PostGIS
  dotaze pred `LIMIT` a znova pod zámkami pri vydaní ponuky.

Overenie a otvorené brány: [STATUS](../STATUS.md#driver-gps-readiness-01).

<a id="driver-state-recovery-01"></a>

## Obnova stavu (DRIVER-STATE-RECOVERY-01)

Spring a PostgreSQL ostávajú jedinou obchodnou autoritou. Klient pri obnove nevytvára
vlastný stav jazdy.

| Udalosť | Služba polohy | Upload | Potvrdený receipt |
|---|---|---|---|
| Opätovné čítanie bez chyby (po príkaze, hinte alebo invalidácii) | beží, provider ostáva najviac do konca existujúceho read lease | pozastavený | ostáva do expirácie pri rovnakej credential revision |
| Command store zaneprázdnený obnovou | bez reštartu providera | podľa read lease | bez zmeny |
| Nepotvrdený ARRIVE, START, COMPLETE alebo ABORT | ostáva spustená, pokračuje sama po vyriešení príkazu | pozastavený | zahodený |
| Nepotvrdený ONLINE/OFFLINE, ACCEPT alebo DECLINE | ukončí sa (nezmenené) | nie | zahodený |
| Výpadok siete alebo neúspešný read (dočasná chyba) | ostáva spustená, stav „čaká sa na spojenie“ | pozastavený | dispatch receipt ostáva do pôvodnej expirácie, potom sa provider uvoľní |
| Strata povolenia, logout, iná identita, 403 | ukončí sa alebo sa odpojí ihneď | nie | zahodený |
| Výmena procesu | zdieľanie sa samo neobnoví, vodič ho obnoví vedome | nie | zahodený |

Platnosť receiptu, dostupnosť siete, platnosť relácie, povolenie na nový upload
a dispatch spôsobilosť sú samostatné veci. Zachovaný receipt nepovoľuje upload ani
obchodný príkaz počas výpadku a nepredlžuje expiráciu. Strata povolenia, logout,
zmena účtu, 403 alebo definitívna strata scope ho zahodia ihneď. Pravidlo platí pre
dispatch receipt; receipt zdieľania polohy počas jazdy sa riadi grant lease a nezmenil sa.

Keď systém ohlási novú overenú sieť a posledné čítanie zlyhalo na dočasnej chybe,
`DriverSessionCoordinator` preruší backoff a načíta stav ihneď (najviac raz za 5 s,
`Retry-After` platí). Výpadok samotného servera bez zmeny siete Android neohlási,
vtedy ostáva backoff 10/20/40/60 s. Obchodné príkazy sa automaticky neopakujú.
Nečinné HTTP spojenia klient zatvára po 20 s, aby ďalší GET nepoužil spojenie,
ktoré server alebo proxy už zavreli.

Stratená odpoveď COMPLETE sa nevyrieši automaticky. Vodič overí stav a príkaz
výslovne zopakuje; server neprepíše `completedAt`.

## Foreground GPS

Použitý je platformový `LocationManager`: bez Google Play Services dependency, Fused SDK, služby
na pozadí alebo foreground service. Jeden listener obsluhuje dostupný NETWORK a pri FINE aj GPS
provider. Chýbajúci provider má explicitný UNAVAILABLE stav, vypnuté systémové služby DISABLED.
Nečíta sa last-known fix a nevzniká náhradný bod. Callback sa odregistruje cez flow awaitClose.

Používateľ musí zvoliť „Zdieľať polohu počas používania aplikácie“. Login ani ONLINE súhlas nevytvoria.
Súhlas zostáva iba v pamäti ownera. Viditeľnosť sa viaže na Activity RESUMED; PAUSE/STOP ruší zdroj
aj in-flight upload. Návrat číta serverový profil/vozidlo/assignment pred pokračovaním. Logout,
epoch/account/role boundary a zánik ViewModelStore ownera zrušia a vymažú GPS stav. Pozorovaný OFFLINE
alebo neschválený profil ruší aj súhlas. Permission revoke sleduje AppOps aj každá vzorka;
prenos sa ruší, pri 401/403 sa zber zastaví. Server vždy nezávisle overuje živé oprávnenie.

| Runtime stav | Správanie |
|---|---|
| Bez súhlasu | Bez location requestu aj bez permission promptu |
| Súhlas, bez grantov | Spoločný request FINE + COARSE; čaká sa na rozhodnutie |
| Zamietnuté | DENIED, žiadny upload; vypnutie a nový vedomý súhlas umožnia nový prompt podľa pravidiel Androidu |
| Iba COARSE | Approximate-only informácia; NETWORK provider ak existuje; accuracy nad 100 m sa neodošle |
| FINE + COARSE | GPS/NETWORK callbacky, stále bez predpokladu presného alebo čerstvého fixu |
| Služby vypnuté / provider chýba | Dva odlišné stavy, žiadny syntetický fix |
| Background alebo chýbajúca readiness | Odpojený zdroj, zrušený upload |

Android 12+ potrebuje spoločný FINE/COARSE request a môže pri zmene precise → approximate reštartovať
proces: [Android runtime permissions](https://developer.android.com/develop/sensors-and-location/location/permissions/runtime).
Provider API: [LocationManager](https://developer.android.com/reference/android/location/LocationManager).
Manifest pridáva iba ACCESS_COARSE_LOCATION a ACCESS_FINE_LOCATION. ACCESS_BACKGROUND_LOCATION,
ForegroundService, FCM a background polling sa nepridávajú.

## Validácia a skutočný serverový receipt

`LocationSample` obsahuje pôvodnú platformovú latitude/longitude/accuracy, `Location.time` a
`elapsedRealtimeNanos`; jeho toString je redigovaný. Finite/range kontroly: ±90/±180°, accuracy >0
a najviac AD01 default 100 m. Vek podľa monotónneho času je menej než 20 s (rezerva voči serverovým
30 s); rozdiel wall-clock veku a monotónneho veku je najviac 2 s. Staršie/rovnaké observedAt alebo
monotónny sample sa po predchádzajúcom pokuse neodošlú. Pôvodný observedAt sa nikdy neprepíše na now.

Medzi pokusmi je najmenej 5 s, vrátane chýb a pause/resume v rámci ownera. Jeden upload naraz;
vzorky počas uploadu sa nefrontujú do histórie. Zrušenie nevytvára automatický PUT replay.
Serverová politika môže byť nakonfigurovaná inak: odmietnutie je pravdivý REJECTED stav, nie zmena
serverového limitu klientom. Lokálny throttle nie je cross-process garancia serverového rate limitu.

Receipt má presne driverId, observedAt, receivedAt, expiresAt. Driver aj pôvodný observedAt
(serverová mikrosekundová normalizácia) musia sedieť; expiry musí byť konzistentná s bounded AD01
politikou. Potvrdená freshness sa ráta zo serverového receipt okna a monotónneho času začiatku
requestu, konzervatívne najviac 30 s. Po vypršaní sa receipt prestane zobrazovať ako aktuálny.
Lokálne SEARCHING/INACCURATE/STALE/UPLOADING a serverom CONFIRMED sú odlišné stavy.

Žiadne súradnice, GPS história alebo súhlas nejdú do SharedPreferences, DataStore, SavedStateHandle,
Intent, logcat, crash SDK alebo evidence obrázkov. App nepridáva telemetriu. Existujúci FLAG_SECURE
a vylúčenie backup/cloud/device-transfer zostávajú. Stop zberu neznamená okamžité zmazanie posledného
bodu zo servera: platí iba do pôvodnej AD01 expiry; DB retencia je samostatná politika.

## Hranice I22

Panel aktívnej jazdy potvrdzuje iba serverom vrátený minimálny kontext a pomenúva pripravený priestor
I22. Nevolá customer-contact a neuchováva presné stops. ARRIVE/START/COMPLETE sa v Android I21
neimplementujú. Fyzický GPS/Keystore a spoľahlivé doručovanie so zhasnutou obrazovkou zostávajú
samostatné gates, nie sľub odvodený z emulátora.
