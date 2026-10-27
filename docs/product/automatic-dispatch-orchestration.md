# AD03 — autonómny sekvenčný dispatch

Implementácia nad AD01/AD02, default-off. Stav overenia a presné počty uvádza [evidencia AD03](automatic-dispatch-ad03-evidence/README.md). Živý Google, fyzický GPS a mobilné doručovanie sú samostatné pilotné gates; táto etapa neoprávňuje verejnú prevádzku.

## Audit a vlastníctvo

Základ `6fef97068d3fc0a1e7749cce0256f6b9466a1d14`: AD02 `evaluate(UUID)` má NEVER, nemá scheduler ani persistentný claim. Dve nezávislé evaluation mohli vybrať rôzne páry. Permanentný UNIQUE `(booking_id,driver_id)` chráni historický pár, nie sekvenčnosť celej objednávky. ADMIN mohol mať viac OFFERED. OFFERED nemení booking na ASSIGNED a nevytvára ACTIVE rezerváciu; vlastníkom tejto zmeny ostáva explicitný DRIVER ACCEPT. AD02 GoogleCallBudget je per JVM.

Audit zahŕňa architektúru, ETA, SYSTEM command, AD02 evidenciu, AD01 location, I16 admin command/console, I17 offers, I18 active ride, I19 integráciu a roadmap. Preskúmané boli V1–V24, ich granty a owning Booking/Dispatch/Driver/Fleet/Location writerov, expiration/reconciliation, discovery a provider budget. [Lock graph a failure matrix](automatic-dispatch-ad03-evidence/lock-order.md) vznikli pred V25.

Booking/Offer/Reservation zostávajú autoritami business stavu. `automatic_dispatch_state` uchováva iba workflow: mode, aktuálny offer, owner token, generáciu/lease, čas ďalšieho pokusu, trvalé počítadlá a bounded outcome. Neukladá GPS, kontakt, pickup, provider payload ani credentials. Reconciler nepotrebuje spätnú závislosť na koordinátore.

## Transakcie a recovery

1. Bounded discovery nájde SEARCHING CASH booking s budúcim nenulovým deadline alebo splatný AUTO workflow vyžadujúci recovery.
2. Krátka REQUIRES_NEW transakcia zamkne Booking SKIP LOCKED a následne workflow SKIP LOCKED. Nový náhodný owner + zvýšená generácia + DB lease určujú jediný aktuálny claim. Historická objednávka s ľubovoľnou už existujúcou ponukou sa zaradí MANUAL_TAKEOVER.
3. `prepareAutomatic` pod business lockmi overí skutočný Booking a všetky jeho ponuky. Neakčná fyzická OFFERED sa najprv bezpečne uzavrie cez existujúcu reconciliation logiku. Ak ešte existuje akčná ponuka, nastaví WAITING_OFFER a nič ďalšie neposiela.
4. Bez akčnej ponuky skontroluje deadline, response window, maximálny počet evaluation a vek workflow. Zapíše začiatok evaluation. Booking bez deadline je fail-closed; historická semantika Bookings sa nemení.
5. AD02 provider/ranking beží NEVER, bez business transakcie či row lockov. Používa pôvodný geografický prefilter, top K, 5/10/20 km, Google TRAFFIC_AWARE a duration → distance → GPS observedAt → UUID. Haversine nie je ETA.
6. Každý skutočný provider attempt si pred HTTP rezervuje DB budget v samostatnej krátkej transakcii. Aj provider retry sa účtuje znova.
7. Hardened `createAutomaticOffer` pod Fleet → sorted Accounts → Booking → Coordination → Driver → Vehicle → Location → Offer lockmi opäť overí owner/generáciu/lease aj nemenný GPS/ETA context, readiness a kapacitu. Nový offer, SYSTEM audit a active_offer_id sa potvrdia atomicky. Deferred DB trigger odmietne aj lease, ktorá vyprší až medzi finálnou aplikačnou kontrolou a commitom.
8. Výsledok bez committed offer naplánuje bounded retry iba pod stále platným claimom. Stale owner nedokáže prepísať plán nového ownera. Po chybe pri dokončení ostáva konzervatívna lease recovery.

Pád pred commitom rollbackne oba zápisy. Pád po commite ponechá pôvodný active_offer_id; nový proces obnovuje workflow zo skutočných tabuliek a čaká na pôvodnú ponuku. Neexistuje samostatný post-commit zápis koordinátora, ktorý by mohol stratiť offer. Lokálny semaphore obmedzuje počet threadov; primárnu distribuovanú bezpečnosť poskytuje PostgreSQL.

DECLINED/EXPIRED/REVOKED zostávajú v histórii a permanentný pár sa nikdy neobnoví. Nová evaluation vyžaduje nové čerstvé GPS a ETA. ACCEPT/ARRIVED/IN_PROGRESS/COMPLETED, CANCELLED a EXPIRED zastavia AUTO workflow; ďalší create odmietne samotný business Booking aj pred následným workflow recovery. Rezerváciu stále vytvára iba DRIVER ACCEPT.

## ADMIN fallback

I16 má minimálny prvok **Prevziať manuálne**, volajúci `POST /api/v1/admin/dispatch/queue/{bookingId}/manual-takeover`. Endpoint vyžaduje živého ADMIN a existujúce CSRF/session pravidlá. Úspešný receipt obsahuje bookingId, MANUAL_TAKEOVER a changed; opakovanie vráti changed=false bez ďalšieho auditu. Žiadny public matching trigger nepribudol.

Ak existuje akčná ponuka, takeover vráti `409 AUTOMATIC_OFFER_PENDING`; nič skryto neruší. Nový ADMIN offer na už koordinovanom AUTO/TERMINAL workflow vyžaduje explicitný takeover (`MANUAL_TAKEOVER_REQUIRED`). Historický ADMIN pair replay ostáva kompatibilný a nemení jeho audit. ADMIN create na ešte nekoordinovanej objednávke atomicky zvolí manuálny režim. V MANUAL_TAKEOVER zostávajú viacnásobné manuálne ponuky povolené podľa pôvodného kontraktu.

Vyčerpaný TERMINAL workflow môže ADMIN výslovne prevziať, pokiaľ Booking stále spĺňa readiness. TERMINAL ani MANUAL_TAKEOVER sa nikdy automaticky nevrátia do AUTO. Prijatá jazda sa týmto príkazom nedá zrušiť. Dvaja ADMIN sa serializujú pod Booking/Coordination; audit uchová skutočný account actor.

## Fairness, čas a výpadky

Výber je bounded na max-bookings-per-batch. Primárne poradie je `coalesce(next_attempt_at,booking.created_at)`, potom search deadline, createdAt a UUID. Je to vedomý kompromis oproti striktne najbližšiemu deadline: obslúžená čakajúca ponuka sa posunie do ďalšieho pollu a nemonopolizuje prvé dve worker pozície. Staré neobslúžené bookings zostanú pred novými. SKIP LOCKED zabráni jednému zamknutému Bookingu zablokovať celý batch.

NO_DRIVER/NO_ETA/provider outage/budget denial necháva Booking pravdivo SEARCHING. Exponenciálny backoff je ohraničený min/max, evaluation aj provider rounds/elements majú trvalé limity. Pri vyčerpaní alebo nedostatočnom response window workflow skončí ATTEMPTS_EXHAUSTED; nový Booking status nevzniká. Jeho EXPIRED vykoná owning BookingExpirationWorker podľa search deadline. Pending offer sa kontroluje aj pri vyčerpanom evaluation limite; ďalšia ponuka nevzniká bez jeho uzavretia.

Kratšie response window znižuje čakanie ďalšieho vodiča, ale zhoršuje reálnu šancu odpovedať. Viac pokusov zvyšuje ETA náklady; dlhší search timeout predlžuje čakanie zákazníka. Produkčné hodnoty vyžadujú schválenie pilotom, nie odvodenie z localhost benchmarku.

## Persistentný ETA budget

V25 má singleton quota lock a presne 120 recyklovaných slotov. V kĺzavých 60 sekundách sa spoločne medzi všetkými JVM počíta počet HTTP attempts a súčet matrix elements. Každý attempt vrátane retry rezervuje 1 request a N elements pred sieťou; prvý attempt geografického roundu navyše 1 round. Na Bookingu ostávajú monotónne eta_rounds/eta_requests/eta_elements. Odmietnuté rezervácie nič nespotrebujú; rezervácia po ktorej proces spadne sa nerefunduje. Reštart neobnovuje platné jednotky.

Limity používajú existujúce AD02 `calls-per-minute` (default 60, max 120), `elements-per-minute` (default/max 120), `max-rounds` (default/max 3), `booking-elements` (default/max 60). Rounds sú trvalé cez celý workflow, nie nový bezplatný balík pri každom retry. Lokálne AD02 concurrency, circuit breaker a GoogleCallBudget zostávajú ďalšími konzervatívnymi hranicami.

DB limiter garantuje iba spravované AD03 ETA attempts. Pricing Compute Routes requesty a unmanaged interné AD02 evaluation používajú pôvodný per-process limiter. Matrix elements nie sú Compute Routes requests. Spoločný Google Cloud project preto stále vyžaduje externé project quota caps, zachovanie Pricing rezervy a kontrolovaný rollout; AD03 netvrdí globálnu distribuovanú garanciu celej Google kvóty.

## Foreground web GPS

Jediný owner v DriverWorkspace zdieľa súhlas a aktuálne vozidlo medzi `/vodic` a `/vodic/ponuky`. Dashboard už nemá druhý GPS owner ani duplicitné čítanie aktívneho vozidla. Mimo týchto ciest sa eligibility/súhlas vypne. Account/session generation, hidden-tab pause, OFFLINE/logout, single-flight a 5s throttle ostávajú v AD01 hooku. Súhlas ani GPS sa nezapisujú do browser storage. Návrat z aktívnej jazdy vyžaduje nový vedomý súhlas.

Testový browser používa výslovný syntetický Geolocation shim. Nejde o fyzický GPS smoke. Foreground web pri zhasnutej obrazovke negarantuje príjem ani odpoveď vodiča; Android I20–I22 a notifikácie/background delivery zostávajú osobitné rozhodnutia.
