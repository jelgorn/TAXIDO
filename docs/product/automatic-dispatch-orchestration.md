# AD03 — autonómny sekvenčný dispatch

Implementácia nad AD01/AD02, default-off. Aktuálny stav overenia vlastní [STATUS](../STATUS.md#dispatch-h3-01). Pôvodnú etapu zachytáva [historická evidencia AD03](automatic-dispatch-ad03-evidence/README.md). Živý Google, fyzické GPS a mobilné doručovanie majú samostatné pilotné overenia.

## GOPAY-05A: alternatívny privátny OSRM ETA provider

K 2026-11-17 (HEAD `c2c4ccda76cf21177135a0f0d7379deb33a449d5` + WIP) existujúce
`DriverPickupEtaProvider` podporuje GOOGLE, OSRM a DISABLED. OSRM používa Table API mnohí vodiči
→ jeden pickup, duration + road distance, bez traffic/fallback_speed. Fare OSRM konfigurácia je
samostatná; dispatch origin vlastní `taxido.dispatch.automatic.osrm`. Privátny IPv4 allowlist,
loopback opt-in, no proxy/redirect, bounded response, snap, rozmery/null/čísla, deadline, concurrency,
retry accounting, circuit breaker a per-booking/distribuované rezervácie zostávajú fail-closed.
OSRM nečerpá GoogleCallBudget. Statické OSRM ETA nepreukazuje živé dopravné informácie.

Výber PostGIS kandidátov, fencing/lease, ranking, SYSTEM ponuka a Driver ownership/lifecycle sa
nemenia. Skutočný OSRM + izolovaný Spring/PostGIS Driver/capture test a bezpečnostné hranice
vlastní [STATUS GOPAY-05A](../STATUS.md#gopay05a); GoPay v tomto teste je kontrolovaný provider.
Nový B sa nesmie aktivovať podľa historického A alebo Google pilotného súhlasu.

## Audit a vlastníctvo

Základ `6fef97068d3fc0a1e7749cce0256f6b9466a1d14`: AD02 `evaluate(UUID)` má NEVER, nemá scheduler ani persistentný claim. Dve nezávislé evaluation mohli vybrať rôzne páry. Permanentný UNIQUE `(booking_id,driver_id)` chráni historický pár, nie sekvenčnosť celej objednávky. ADMIN mohol mať viac OFFERED. OFFERED nemení booking na ASSIGNED a nevytvára ACTIVE rezerváciu; vlastníkom tejto zmeny ostáva explicitný DRIVER ACCEPT. AD02 GoogleCallBudget je per JVM.

Audit zahŕňa architektúru, ETA, SYSTEM command, AD02 evidenciu, AD01 location, I16 admin command/console, I17 offers, I18 active ride, I19 integráciu a roadmap. Preskúmané boli V1–V24, ich granty a owning Booking/Dispatch/Driver/Fleet/Location writerov, expiration/reconciliation, discovery a provider budget. [Lock graph a failure matrix](automatic-dispatch-ad03-evidence/lock-order.md) vznikli pred V25.

Booking/Offer/Reservation zostávajú autoritami business stavu. `automatic_dispatch_state` uchováva iba workflow: mode, aktuálny offer, owner token, generáciu/lease, čas ďalšieho pokusu, trvalé počítadlá a bounded outcome. Neukladá GPS, kontakt, pickup, provider payload ani credentials. Reconciler nepotrebuje spätnú závislosť na koordinátore.

## Transakcie a recovery

1. Bounded discovery nájde SEARCHING booking s budúcim nenulovým deadline a trvalo overenou GoPay CARD autorizáciou; historické CASH sa iba čítajú a nevstupujú do nového dispatchu. Obnovuje aj splatný AUTO workflow.
2. Krátka REQUIRES_NEW transakcia zamkne Booking SKIP LOCKED a následne workflow SKIP LOCKED. Nový náhodný owner + zvýšená generácia + DB lease určujú jediný aktuálny claim. Pri objednávke s historickou ponukou a bez workflow vznikne TERMINAL stav s dôvodom MANUAL_HISTORY. Existujúci MANUAL_TAKEOVER ostáva mimo automatickej koordinácie.
3. `prepareAutomatic` pod business lockmi overí skutočný Booking a všetky jeho ponuky. Neakčná fyzická OFFERED sa najprv bezpečne uzavrie cez existujúcu reconciliation logiku. Ak ešte existuje akčná ponuka, nastaví WAITING_OFFER a nič ďalšie neposiela.
4. Bez akčnej ponuky skontroluje deadline, response window, maximálny počet evaluation a vek workflow. Zapíše začiatok evaluation. Booking bez deadline je fail-closed; historická semantika Bookings sa nemení.
5. AD02 provider a ranking bežia mimo business transakcie a zámkov. PostgreSQL filtruje aktuálne GPS cez rozsah zemepisnej šírky a Haversine s existujúcou toleranciou presnosti. Hľadanie rozširuje polomer na 5/10/20 km a odošle najviac 20 kandidátov na kolo do ETA. Poradie určuje cestný čas, cestná vzdialenosť a UUID. Pri výpadku ostáva stav ETA_PROVIDER_UNAVAILABLE. CI používa izolovaný Matrix stub.
6. Každý skutočný provider attempt si pred HTTP rezervuje DB budget v samostatnej krátkej transakcii. Aj provider retry sa účtuje znova.
7. Hardened `createAutomaticOffer` pod Fleet → sorted Accounts → Booking → Coordination → Driver → Vehicle → Location → Offer lockmi opäť overí owner/generáciu/lease aj nemenný GPS/ETA context, readiness a kapacitu. Nový offer, SYSTEM audit a active_offer_id sa potvrdia atomicky. Deferred DB trigger odmietne aj lease, ktorá vyprší až medzi finálnou aplikačnou kontrolou a commitom.
8. Výsledok bez committed offer naplánuje bounded retry iba pod stále platným claimom. Stale owner nedokáže prepísať plán nového ownera. Po chybe pri dokončení ostáva konzervatívna lease recovery.

Pád pred commitom rollbackne oba zápisy. Pád po commite ponechá pôvodný active_offer_id; nový proces obnovuje workflow zo skutočných tabuliek a čaká na pôvodnú ponuku. Neexistuje samostatný post-commit zápis koordinátora, ktorý by mohol stratiť offer. Lokálny semaphore obmedzuje počet threadov; primárnu distribuovanú bezpečnosť poskytuje PostgreSQL.

DECLINED/EXPIRED/REVOKED zostávajú v histórii a permanentný pár sa nikdy neobnoví. Nová evaluation vyžaduje čerstvé GPS a ETA. ACCEPT/ARRIVED/IN_PROGRESS/COMPLETED, CANCELLED a EXPIRED zastavia AUTO workflow. Booking zablokuje ďalšiu ponuku už pred následným workflow recovery. Čakajúca automatická ponuka drží kapacitu vodiča a vozidla medzi automatickými ponukami. V13 rezervácia jazdy vznikne až pri DRIVER ACCEPT.

[V32](../../backend/src/main/resources/db/migration/V32__automatic_offer_response_window.sql) vynucuje pre nové automatické ponuky presne 15 sekúnd medzi PostgreSQL `created_at` a `expires_at`. Čiastočné unikátne indexy chránia súbežné automatické ponuky na úrovni bookingu, vodiča a vozidla. Pri commite ACCEPT alebo DECLINE databáza znovu overí deadline. Existujúce záznamy si zachovajú svoje uložené termíny. Na prijatie sa pod zámkom znova overí spôsobilosť vodiča, vozidla aj GPS. Server používa čerstvé a dostatočne presné hlásenie polohy ako signál funkčnej služby. Pri náhlom odpojení platnosť poslednej vzorky prirodzene dobehne.

Worker plánuje ďalšiu kontrolu najneskôr na `expires_at` a v predvolenom sekundovom cykle zachytáva skoršiu stratu eligibility. Terminálny stav ponuky umožní prevzatie práce v najbližšom cykle. Android číta `serverNow` a `expiresAt` a odpočíta čas pomocou monotónnych hodín zariadenia. Po dosiahnutí nuly deaktivuje akcie a obnoví stav zo servera.

## Odstránené manuálne kontrakty

Podľa [ADR-003](../architecture/adr-003-postgis-automatic-dispatch.md) sa nevytvárajú manuálne ponuky
ani takeover. Admin queue/candidates a deferred admin ride-abort/read API sú odstránené.
Historické MANUAL_TAKEOVER záznamy zostávajú čitateľné a bez automatického prevzatia.
Neprijaté historické manuálne ponuky sú neakčné; reconciliation ich môže uzavrieť.

## Fairness, čas a výpadky

Výber je bounded na max-bookings-per-batch. Primárne poradie je `coalesce(next_attempt_at,booking.created_at)`, potom search deadline, createdAt a UUID. Je to vedomý kompromis oproti striktne najbližšiemu deadline: obslúžená čakajúca ponuka sa posunie do ďalšieho pollu a nemonopolizuje prvé dve worker pozície. Staré neobslúžené bookings zostanú pred novými. SKIP LOCKED zabráni jednému zamknutému Bookingu zablokovať celý batch.

NO_DRIVER/NO_ETA/provider outage/budget denial necháva Booking pravdivo SEARCHING. Exponenciálny backoff je ohraničený min/max, evaluation aj provider rounds/elements majú trvalé limity. Pri vyčerpaní alebo nedostatočnom response window workflow skončí ATTEMPTS_EXHAUSTED; nový Booking status nevzniká. Jeho EXPIRED vykoná owning BookingExpirationWorker podľa search deadline. Pending offer sa kontroluje aj pri vyčerpanom evaluation limite; ďalšia ponuka nevzniká bez jeho uzavretia.

Automatické response window je pevné PT15S. Ak konfigurácia výslovne obsahuje `taxido.dispatch.automatic.response-window`, musí mať hodnotu PT15S. Konfigurovateľná manuálna TTL politika bola odstránená. Viac pokusov zvyšuje náklady ETA a dlhší search timeout predlžuje čakanie zákazníka.

## Jediný geografický engine

Povinný PostGIS/GiST používa ST_DWithin a zoradený spatial stream s eligibility pred LIMIT.
H3, Haversine discovery a výber runtime režimu sú odstránené. Migračné a startup
predpoklady vlastní [backend](../architecture/backend.md#19-postgis-a-automatický-dispatch).
Pôvodný experimentálny benchmark ostáva historickým dôkazom v STATUS.

## Persistentný ETA budget

V25 má singleton quota lock a presne 120 recyklovaných slotov. V kĺzavých 60 sekundách sa spoločne medzi všetkými JVM počíta počet HTTP attempts a súčet matrix elements. Každý attempt vrátane retry rezervuje 1 request a N elements pred sieťou; prvý attempt geografického roundu navyše 1 round. Na Bookingu ostávajú monotónne eta_rounds/eta_requests/eta_elements. Odmietnuté rezervácie nič nespotrebujú; rezervácia po ktorej proces spadne sa nerefunduje. Reštart neobnovuje platné jednotky.

Limity používajú existujúce AD02 `calls-per-minute` (default 60, max 120), `elements-per-minute` (default/max 120), `max-rounds` (default/max 3), `booking-elements` (default/max 60). Rounds sú trvalé cez celý workflow, nie nový bezplatný balík pri každom retry. Lokálne AD02 concurrency, circuit breaker a GoogleCallBudget zostávajú ďalšími konzervatívnymi hranicami.

FINOPS-01B pridáva V48 k spravovaným Google Matrix pokusom. Mesačný a denný súčet elementov
sa rezervujú v rovnakej transakcii ako V25. Pri finančnom zamietnutí sa V25 zápisy rollbacknú.
Google Matrix vyžaduje claim aj pri internej invokácii. Pricing využíva vlastné V48 riadky pre
Routes pokusy. Limity pokrývajú serverové adaptéry v jednej DB a scope. Prevádzkové Google
projektové kvóty a klientské SDK patria do CLOUD-01. [Overenie](../STATUS.md#finops-01b)

## Foreground web GPS

Jediný owner v DriverWorkspace zdieľa súhlas a aktuálne vozidlo medzi `/vodic` a `/vodic/ponuky`. Dashboard už nemá druhý GPS owner ani duplicitné čítanie aktívneho vozidla. Mimo týchto ciest sa eligibility/súhlas vypne. Account/session generation, hidden-tab pause, OFFLINE/logout, single-flight a 5s throttle ostávajú v AD01 hooku. Súhlas ani GPS sa nezapisujú do browser storage. Návrat z aktívnej jazdy vyžaduje nový vedomý súhlas.

Testový browser používa výslovný syntetický Geolocation shim. Nejde o fyzický GPS smoke. Foreground web pri zhasnutej obrazovke negarantuje príjem ani odpoveď vodiča; Android I20–I22 a notifikácie/background delivery zostávajú osobitné rozhodnutia.
