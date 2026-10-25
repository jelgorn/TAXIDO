# TAXIDO 1.0 – Backend stabilization audit, etapa 3S.1

Dátum: **24. 10. 2026**, Europe/Bratislava. Auditovaný root: `C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0`. Nezávislá kontrola pracovnej kópie; nejde o certifikáciu produkcie. Java, SQL migrácie, testy, klienti ani závislosti sa nemenili. Nevznikol Git commit.

## 1. Executive summary

**NO-GO pre verejný pilot so skutočnými zákazníkmi.** Izolované vývojové skúšky majú dobrý základ. Hlavné dôvody NO-GO sú neuzavreté prevádzkové a produktové brány, chýbajúci Git checkpoint a nižšie doložené oblasti stabilizácie; nie preukázaný vzdialený únik účtov alebo dvojité prijatie jazdy.

**Nálezy: P0 = 0, P1 = 0, P2 = 8, P3 = 2.** Závažnosť vyjadruje doložený dopad. Priame SQL s runtime credentials sa nepovažuje za schopnosť bežného HTTP zákazníka; preto medzery obrany databázy nie sú označené ako vzdialené P0/P1 zraniteľnosti. Otvorené produktové rozhodnutia sú samostatne v sekcii 12 a nie sú pripočítané ako chyby implementácie.

Najdôležitejšie zistenia:

1. Reprodukovaný PostgreSQL deadlock quote/retire tariff pre účet CUSTOMER + ADMIN (F01, SQLSTATE `40P01`). Transakcia sa rollbackne, nevzniká dôkaz nesprávnej ceny.
2. Booking má jedného aplikačného vlastníka, ale DB sama nebráni reaktivácii CANCELLED/EXPIRED a ASSIGNED bez rezervácie (F02). Priame runtime SQL bolo overené aj s okamžitou validáciou deferred constraints.
3. Runtime môže znovuotvoriť historické Fleet členstvo a prepísať čas ACCEPTED ponuky napriek zachovanému auditu/rezervácii (F03).
4. Najmä staršie Identity granty sú širšie než aktuálny runtime potrebuje; ten istý DB účet môže aj priamo prideliť ADMIN bez grant auditu (F04). HTTP escalation cesta sa nepreukázala.
5. Git root je správny a izolovaný, ale branch `main` nemá žiadny commit; celá aplikácia je untracked (F08).

Pozitívne: živé serverové session/role kontroly, bezpečný predvolený cookie režim a CSRF, explicitné DTO, oddelené migration/runtime účty, immutable cenové snapshoty, partial UNIQUE kapacity a transakčný deferred FK graf COMPLETE/ABORT. Nebol nájdený zákaznícky ani vodičský endpoint na ľubovoľný zápis stavu, ceny, prideleného vodiča alebo rezervácie.

Konečný výsledok opakovaného Maven verify a lifecycle JVM je zaznamenaný v sekcii 10. Úspešný build sám nemení NO-GO pre produkčný pilot.

## 2. Rozsah auditu

Preštudované východiská: `docs/migration/target-architecture.md`, `domain-modules.md`, `implementation-roadmap.md`; implementačné dokumenty Identity, Customers, Drivers/Vehicles, Driver Onboarding, Fleet, Pricing, Routing, Bookings, Booking State Machine, Dispatch Offers/Acceptance, Ride Arrival/Start/Completion/Recovery. Tvrdenia boli porovnávané s aktuálnou implementáciou, nie prebraté ako výsledok testu.

Staticky skontrolované: `backend/pom.xml`, všetkých V1–V17, bootstrap rolí, hlavná a testová konfigurácia, Compose, JPA agregáty/repositories, aplikačné služby, bezpečnostné filtre a REST kontrakty. Hĺbkovo sledované zápisy: registrácia/verify/login/refresh/reset, quote/booking create/cancel/expiry, ponuka/decline/reconcile/accept, arrive/start/complete/abort, suspension, assignment a Fleet scope/affiliation zmeny.

Dynamické overenie: existujúci kompletný Maven suite a samostatná dočasná PostgreSQL 17.11 inštancia bez publikovaného portu. V nej sa aplikovali nezmenené V1–V17 a použili výlučne označené syntetické fixtures. Auditné SQL používalo `SET ROLE taxido_app`, teda aj podmienky triggerov podľa `current_user`. Negatívne SQL sondy boli rollbacknuté; deadlock experiment mal vlastné transakcie. Pomocné súbory/logy sú iba v ignorovanom `backend/target/`. Dočasná inštancia bola po overení odstránená.

Legacy TAXIDO sa v tomto audite neotváral ani nespúšťal. Nevstupovalo sa do produkčnej DB, lokálneho trvalého Compose volume, SMTP relay, reálneho OSRM ani platieb. Android/React nie sú predmetom auditu. Skutočná prevádzka, browser cez HTTPS proxy, produkčné secrets a dodávateľská zraniteľnosť všetkých tranzitívnych závislostí sú **NEOVERENÉ**.

Označenia: **overené dynamicky** = výsledok tohto behu/SQL sondy; **overené staticky** = konkrétna cesta v aktuálnom kóde; **riziko** = podložený mechanizmus bez nameraného prevádzkového dopadu; **NEOVERENÉ** = chýbajúci runtime dôkaz. S/M/L označuje relatívnu náročnosť budúcej opravy vrátane regresie, nie časový záväzok.

## 3. Overený technický stav

| Oblasť | Skutočný stav |
|---|---|
| Build | Jeden Maven modul `eu.taxido:taxido-backend:0.1.0-SNAPSHOT`; parent Spring Boot **4.1.2**, Java **21** v `backend/pom.xml`. Použitý lokálny JDK 21.0.10 a Maven 3.9.12. |
| DB | PostgreSQL **17.11-alpine** v Compose a Testcontainers; 17 verzovaných migrácií. SQL katalóg po ich aplikovaní: 33 aplikačných/technických tabuliek, 309 constraints a 2 vlastné triggery; Flyway history sa do týchto počtov sondy nezapočítava. |
| Persistence | JPA Customers/Drivers/Vehicles/metadata; konkrétne JDBC repositories pre Identity/Fleet/Pricing/Bookings/Dispatch a audity. Jeden datasource a spoločný Spring transaction manager. `open-in-view=false`, `ddl-auto=validate`. |
| Migrácie | Runtime Flyway vypnutý. Explicitný Maven profil `migration`, migration účet `taxido_migration`; runtime účet `taxido_app`. Žiadny clean pri štarte/verify. |
| Doručovanie | Trvalé Identity delivery riadky, bounded retry; Mailpit lokálne bez relay. Delivery scheduler default false. |
| API | MVC, validované vstupy, odmietnutie neznámych JSON polí, doménové DTO; server bind 127.0.0.1, default 8081. |
| Rozsah jázd | CASH, okamžitá jazda, základné execution fakty uložené v Bookings. Samostatný modul/tabuľka Ride, cash settlement, faktúra a tracking neexistujú. |
| Automatický dispatch | `DispatchService.offer` je dôveryhodný interný vstup; automatický matcher/fan-out ani HTTP výber kandidáta nie sú implementované. |
| Konfigurácia | OSRM, search policy/expiration worker, ponuky/reconciliation worker default vypnuté; coverage šablóna je zámerne prázdna. |

Rozpory a časové rozdiely dokumentácie:

- Architektonický návrh opisuje Bookings → Dispatch; aktuálny acyklický kód má **Dispatch → Bookings.application**. Stav a SQL zápisy Booking stále vlastní Bookings; koordinačnú transakciu prijatia/vykonania vlastní Dispatch. Ide o zmenu umiestnenia koordinátora, nie dva state machines.
- Pôvodná roadmap má text „žiadna etapa nebola implementovaná“ a staré riziko nadradeného Git rootu. Je to historický návrh; aktuálny backend existuje a Git root je už samostatný. Chýbajúci commit však pretrváva.
- `TariffService` class comment tvrdí, že neexistuje tariff editor HTTP endpoint; `pricing/api/TariffAdministrationController` už poskytuje draft/activate/retire. Nie je to dôkaz chýbajúcej authorization: controller i služba vyžadujú ADMIN.
- Staré implementačné etapy hovoria o budúcich Booking/accept/release tokoch. Novšie etapy ich doplnili. „Kompletný základný lifecycle“ znamená execution prechody, nie úplné Payments/Rides/billing MVP z roadmap.

## 4. Architektonické nálezy

Systém zodpovedá **modulárnemu monolitu podľa package hraníc**: jeden proces/build/DB, moduly vlastnia svoje zápisy. Aktuálne importy medzi business modulmi tvoria DAG:

```text
Dispatch -> Bookings, Drivers, Vehicles, Fleet, Identity.application
Bookings -> Customers, Pricing, Identity.application
Drivers -> Fleet, Vehicles, Identity.application
Customers / Fleet / Pricing / Vehicles -> Identity.application
```

V tomto zápise všetky cieľové moduly znamenajú ich `application` vrstvu. Composition root `configuration.SecurityConfiguration` oprávnene skladá Identity filter/repository; ide o technickú výnimku, nie cudzie business SQL. `FleetResources` je port vo Fleet.application implementovaný `drivers/application/DriverFleetResources`, bez spätného importu Drivers do Fleet.

`bookings/domain/BookingStateMachine` a `bookings/application/BookingService` sú jediná aplikačná autorita pre Booking status. `dispatch/repository/DispatchRepository` zapisuje vlastné Offers/Capacity, nie `taxido.booking`; koordinátor volá Bookings.application. `ModuleBoundaryTest` kontroluje aj SQL text mimo vlastníckeho repository. V auditovaných controlleroch sa nevykonáva JDBC/JPA ani business prechod; HTTP/DTO/CSRF práca patrí ich vrstve. JPA entity nie sú priamo vystavené. Fleet domain records sú explicitné ne-JPA hodnoty.

Nie sú dôkazy o potrebe mikroservisov, generických repository abstrakcií alebo prepisu persistence. Hybrid JDBC/JPA je zvládnutý spoločnou transakciou, explicitným `flush` a `EntityManager.refresh(...PESSIMISTIC_WRITE)` na Driver/Vehicle po čakaní. Testy injektujú chyby po reálnych zápisoch a kontrolujú rollback oboch technológií.

Obmedzenia: package konvencia nie je kompilátorová izolácia samostatných modulov. 13 textových architektonických testov chráni aktuálne importy/SQL; nejde o úplný bytecode graph ani formálny dôkaz všetkých budúcich závislostí. Veľké služby sú konkrétne use cases, bez preukázanej potreby preventívneho refaktoringu. Doložený architektonický dlh je hlavne neobmedzená história/N+1 (F05) a konzervatívny Fleet gate (F09).

## 5. Security findings

| Kontrola | Dôkaz a záver |
|---|---|
| Registrácia/verify | `identity/application/IdentityService.register/verifyEmail`, `IdentityRepository.insertAccount/lockChallenge/verifyAccount`: registrácia iba CUSTOMER, duplicitný účet neprepíše credentials; account → challenge, jednorazové consume a aktivácia v jednej TX. Expiry a failed attempts serverové. |
| Hash hesiel | `identity/infrastructure/IdentityConfiguration.passwordEncoder`: delegating PBKDF2 SpringSecurity v5_8. Bez plaintext hesla v DB; work factor treba zmerať na cieľovom stroji. Neoveroval sa import legacy hashov. |
| Tokeny | `TokenSecrets`: SecureRandom 32 bajtov, token verifier SHA-256; krátke opaque access sessions, bez klientského account ID ako autority. SHA-256 sa nepoužíva namiesto password KDF. |
| Login/fixation | `IdentityService.login`: account lock, overenie password/ACTIVE, nový náhodný access a refresh family. STATeless servlet security, bez reuse JSESSIONID. Neznámy účet vykoná dummy password work. |
| Refresh/replay | `RefreshSessionService.rotate`, `RefreshSessionRepository`: Account → Family, reread credential po čakaní, consume, access revocation a nový pár v jednej TX. Replay family revokuje a až po commite vráti 401. Partial UNIQUE one-current je druhá poistka. MOBILE/WEB family transport kontrolovaný pri rotácii. |
| Logout | `IdentityController.logout`, `WebIdentityController.logout`, `RefreshSessionService.logout/logoutWithRefresh`: family revocation cez access alebo refresh verifier. Žiadny logout GET. Súbeh refresh/logout testovaný. |
| Reset/global revocation | `PasswordResetService.confirm`: Account → reset; nové heslo, consume, notice a `revokeAllForAccount` v jednej TX. Nesprávne pokusy/rovnaké heslo nemenia credentials; po úspechu staré sessions nefungujú. Interná globálna revokácia nemá všeobecný verejný HTTP bypass. |
| Rate limit | `IdentityRateLimiter` a atómový DB UPSERT: IP/email/reset token buckets prežijú reštart; odmietnuté pokusy sa commitnú. Router má iba globálny limit na proces, F06. Edge/request-size/distribuovaná obrana nie je tým vyriešená. |
| Aktuálne roly | `OpaqueTokenAuthenticationFilter` načíta session/account a roly pri každom requeste; privilegované application guardy navyše kontrolujú live session/roly. Už vykonávajúci sa request nie je spätne odvolateľný. |
| Prvý ADMIN | `LocalAdminBootstrap.bootstrap`: offline lokálny nástroj s explicitným flagom, loopback DB a menom *_local; existujúci verified účet, advisory lock, odmietnutie druhého ADMIN, grant audit v jednej TX. Produkčný provisioning/recovery je otvorená brána, runtime granty F04. |
| Cookies | `WebCookiePolicy`: Secure/HttpOnly/host-only/Path=/, SameSite=Lax, __Host názvy; JS číta iba CSRF cookie. Dev HTTP vyžaduje local/(test), loopback a samostatné dev názvy; nesprávne kombinácie zlyhajú pri štarte. |
| CSRF/transport | Dva security chains, natívny `csrf.spa()` a CookieCsrfTokenRepository; cookie mutácie nemajú doménovú výnimku. Bearer výnimka až po úspešnej autentifikácii. Bearer + rezervovaná auth cookie/duplicitné auth cookies sa odmietajú. Web auth odmieta Authorization, mobilný auth odmieta cookies. |
| Access token transport | Access verifier sám nemá family transport predicate v `IdentityRepository.authenticate`; kto už vlastní raw access secret, vie ho preniesť iným klientom. To nie je nájdený CSRF bypass: browser nemá raw HttpOnly secret a automaticky nepridáva Authorization. Refresh transport je kontrolovaný osobitne. |
| CORS/hlavičky | Nie je wildcard credentialed CORS ani vlastný otvorený CorsConfigurationSource. Spring Security default headers ostávajú zapnuté; auth/doménové citlivé odpovede používajú no-store, generické chyby bez SQL. Skutočný HSTS/HTTPS/cookie browser výsledok za proxy NEOVERENÝ. |
| Proxy | `server.forward-headers-strategy=none`: request hlavička X-Forwarded-For nemení rate-limit identitu. Bez schválenej proxy konfigurácie všetci klienti môžu zdieľať proxy IP bucket; nie je overené verejné nasadenie. |

Authorization bola sledovaná od URL cez session po SQL scope:

- Customers controller odovzdáva serverový principal; Booking/Quote lookup má owner_account_id; cudzie a neexistujúce ID vracajú 404.
- `DispatchService.currentDriver`, `DispatchRepository.own/ownReservation` viažu ponuku a execution na aktuálneho vodiča. Accept body neobsahuje driver/vehicle/status/price. COMPLETE replay používa pôvodnú rezerváciu, nie nový aktívny slot.
- Fleet MANAGER je scoped otvorené členstvo v active Fleet; MEMBER ani globálny DRIVER nemá manager právo. Nested lookup zahŕňa aj fleet_id. ADMIN-only nové affiliations bránia prisvojeniu cudzieho resource len znalosťou UUID. Po revoke nasledujúci request zlyhá; zapisujúci scope sa po context locku kontroluje znova.
- Historické Fleet affiliation DTO neposkytuje dnešný detail presunutého zdroja. Vodičská história vozidiel vracia dnešné základné údaje pôvodne priradených vozidiel podľa zdokumentovaného kontraktu; rozsah tejto histórie treba ponechať explicitný pri budúcom rozšírení citlivých detailov.
- Recovery je iba live globálny ADMIN, nie Fleet manager. Pôvodný suspended/disabled/bez DRIVER roly vodič ostáva resource, nie autorizačný aktér. Pôvodné ID, acceptance, arrival/start dôkazy, reservation a release receipt sa revalidujú; pri poškodení sa odmieta automatická oprava.

Nebol preukázaný nested IDOR, privilege escalation alebo klientom určovaná cena cez aktuálne HTTP API. DML medzery F02–F04 vyžadujú priamy DB writer/credentials alebo budúcu chybu služby; nie sú označené ako overená vzdialená exploit cesta.

## 6. PostgreSQL integrita

| Migrácie | Konečný význam a kontrola |
|---|---|
| V1 | Metadata; runtime CRUD je dnes širší než používanie v aplikácii, F04. |
| V2–V4 | Account/credentials/role/session, verification/limits, refresh family/credential, reset/notice. FK a hash/expiry CHECK, normalized-email UNIQUE, current refresh partial UNIQUE. Staršie table-wide UPDATE granty F04. |
| V5–V8 | Immutable identity väzby profilov, schvaľovanie, dva partial UNIQUE otvoreného driver/vehicle assignmentu, append-only grant/admin audity; Fleet scope intervaly/partial UNIQUE/history indexy a column grants. Uzavreté intervaly nemajú DB monotonic guard, F03. |
| V9 | Immutable tariff parametre a celé quotes bez runtime UPDATE/DELETE. Jedna ACTIVE tarifa na scope, unikátna verzia, JSON/rada scalar consistency, mena/sumy/expirácia CHECK. |
| V10–V11 | Trvalý UNIQUE quote_id; customer/account composite FK; immutable kontakt/cena/route/idempotency; stop position/unique pickup/dropoff; SELECT/INSERT audity; jeden SEARCHING audit exit. Samotné UPDATE status nevyžaduje audit, F02. |
| V12–V13 | Offer historické assignment FK, booking/driver UNIQUE, accepted-booking partial UNIQUE; ACTIVE reservation partial UNIQUE pre booking/driver/vehicle. Deferred FK viaže rezerváciu na rovnaký ACCEPTED offer/booking/driver/vehicle. Audit actor/resource kompozitné FK. |
| V14–V15 | Arrival/start timestamps a známe poradie času/statusu, unikátny ARRIVE/START audit. Aplikačná služba musí zabezpečiť existenciu konkrétneho receipt a aktívnej kapacity. |
| V16–V17 | Completion/abort timestamps, immutable potvrdené lifecycle fakty, release trigger ACTIVE → RELEASED, nemenné reservation ID/created_at, generated pointers a deferred FK graf na presný release, booking status/čas, driver alebo ADMIN rozhodnutie. |

**Append-only znamená runtime SELECT/INSERT bez UPDATE/DELETE auditov**, nie externý nezmeniteľný ledger. Migration vlastník vie meniť tabuľky/trigger a historický obsah; vyžaduje prevádzkovú kontrolu a audit prístupu. Aj runtime INSERT môže pridať falošný audit, pokiaľ splní FK/CHECK; DB neoveruje live session ani dnešnú rolu aktéra. F03 rozlišuje append-only audit od stále mutable terminálnych polí zdrojového riadka.

Nemennosť cenových snapshotov je runtime grantmi silná: quote/booking price, owner/contact/stops/creation idempotency nemajú UPDATE/DELETE grant. Kontrola JSON zodpovedá relačným stĺpcom toho istého riadka. **Nevynucuje však byte-for-byte zhodu vloženého booking snapshotu s pricing_quote.snapshot**, úplnosť stopov, quote owner väzbu cez composite FK ani výpočet sumy tarifným algoritmom. Štandardný BookingService tieto vstupy kopíruje autoritatívne; ľubovoľný priamy INSERT musí byť samostatne kontrolovaný.

Runtime nemá schema CREATE/DDL/TRUNCATE/trigger control, Flyway history ani SET ROLE migration; bootstrap odoberá PUBLIC práva vrátane DB TEMP. Migration nie je superuser, ale vlastní aplikačnú schému a jej objekty. V16 odoberá PUBLIC EXECUTE trigger funkcií; triggery sa vykonávajú pri DML. Produkčné reálne ACL mimo tejto konfigurácie sú NEOVERENÉ.

Migračné scenáre:

1. **Prázdna DB:** BootstrapIntegrationTest migruje všetkých 17 verzií samostatným účtom, runtime štartuje následne. Auditná vlastná izolovaná DB tiež aplikovala nezmenené V1–V17 bez DDL chyby.
2. **V16 → V17:** `RideRecoveryIntegrationTest.configure` najprv target 16, potom presne jednu migráciu; `v16ToV17PreservesExistingFactsIncludingCompletedReleaseReceipts` má varianty historických fáz vrátane COMPLETE/release. Nie je to test objemu/skutočných produkčných dát.
3. **Opakovanie:** `BootstrapIntegrationTest.repeatMigrationIsSafeAndChecksumValidationPasses` kontroluje nulové nové migrácie/validáciu; checksum zmena je negatívne testovaná. Opakovaný runtime štart nemení schému, pretože Flyway je vypnutý. To zároveň znamená, že release musí vynútiť samostatné migrate/validate pred runtime.

V17 pridáva a prepočítava generated columns/indexy, mení FK a CHECK a nahrádza trigger funkcie. ALTER TABLE/indexovanie môže blokovať aplikáciu; žiadne production-size meranie lockov nie je k dispozícii. Pred pilotom vykonať preflight na kópii reálnych dát: neplatné staré audit/release kombinácie, NULL historické lifecycle timestamps, orphan/duplicitné referencie. Migrácia nevymýšľa dôvod/čas starého ABORTED a nelieči taký záznam. Reprodukované upgrade fixtures potvrdzujú kompatibilné príklady, nie ľubovoľne poškodenú databázu.

PostgreSQL transakčné DDL znižuje riziko čiastočne aplikovaného SQL pri chybe. Neexistujú undo migrácie ani overený rollback binárky po V17. Po commitnutých jazdách/financiách nemožno za bezpečný návrat považovať len starý JAR alebo obnovu starého snapshotu. Preferovať doprednú opravu a overený backup/restore/reconciliation postup.

## 7. Lock hierarchy a concurrency

Skratky: A = identity_account, B = booking, D = driver_profile, V = vehicle, O = dispatch_offer, R = dispatch_capacity_reservation, Q = quote advisory lock, T = tariff. U = FOR UPDATE, N = FOR NO KEY UPDATE, S = FOR SHARE; PW = JPA PESSIMISTIC_WRITE + refresh. Všetky explicitné advisory zámky sú transaction scoped. Bežné SELECT majú MVCC snapshot; INSERT/UPDATE získavajú aj štandardné tabuľkové/unikátne/FK zámky.

### Jednotná tabuľka zámkov

| Operácia / konkrétna služba | Riadky a poradie zámkov | Izolácia | Rozhodovací a linearizačný bod | Konflikty |
|---|---|---|---|---|
| Quote create / QuoteService.create | HTTP mimo TX (`NEVER`); potom owner A U → vybraná T S → quote INSERT/FK | RC default | validácia tarify pod S, vloženie quote; viditeľný výsledok commit | reset/login/account writer, tariff retire; F01 |
| Booking create / BookingService.create | owner A U → Q exclusive advisory `msb XOR lsb` → Booking/stops/audit/idempotency INSERT | explicit RC | UNIQUE quote_id a scope/key; výsledok commit všetkých zápisov | create toho istého účtu/key/quote, profil/reset |
| Cancel / BookingService.cancel | owner A U → vlastný B U → podmienený status UPDATE + audit/FK | explicit RC | SEARCHING → CANCELLED; commit | accept, expire, rovnaký owner, retry |
| Booking expire / expireDueBatch | due B U SKIP LOCKED, podľa deadline/id, bounded batch → UPDATE + SYSTEM audit | explicit RC | podmienený exit zo SEARCHING; commit celej dávky | cancel/accept, ďalší worker |
| Offer create / DispatchService.offer | Fleet shared advisory → distinct owner/driver A N v Java UUID poradí → B U → D PW → V PW → Offer INSERT/audit | explicit RC | recheck deadline po D/V; UNIQUE booking/driver; commit | eligibility, Fleet/assignment writers, cancel/expire/accept |
| Decline / DispatchService.decline | Fleet shared → sorted A N → B U → pri aktívnej ponuke D PW/V PW → vlastný O U → UPDATE/audit | explicit RC | podmienený OFFERED exit; commit; DECLINED replay bez nového zápisu | accept, worker, eligibility/assignment |
| Offer expire/revoke / reconcileBatch | bounded kandidáti; O U SKIP LOCKED podľa PG UUID id; cudzie čítania bez row/context lockov → vlastné UPDATE/audit | explicit RC | podmienený OFFERED exit; commit dávky | accept/decline/reconcile; F10 |
| Acceptance / DispatchService.accept | Fleet shared → sorted owner/driver A N → B U → D PW → V PW → všetky Booking O U podľa PG UUID → R INSERT/indexy → Offer/Booking/audity | explicit RC | recheck TTL/deadline/eligibility + kapacita pod rodičovskými zámkami; commit vrátane deferred FK | iný accept, cancel/expire, suspension, Fleet/assignment, release |
| Arrival / DispatchService.arrive | driver A N → B U → D PW → nezamykajúci re-read vlastnej ACTIVE R → Booking/audit; FK key share v poslednej fáze | explicit RC | podmienené ASSIGNED → ARRIVED; commit | start/abort/suspend, retry; bez Fleet/V/O |
| Start / DispatchService.startRide | driver A N → B U → D PW → vlastná ACTIVE R read → Bookings.startRide/audit | explicit RC | ARRIVED + zhodný ARRIVE receipt → IN_PROGRESS; commit | arrive retry/abort/suspend, start retry |
| Complete / DispatchService.completeRide | driver A N → B U → D PW → pôvodné rezervované V PW → vlastná R U → Booking/release/audity/deferred FK | explicit RC | IN_PROGRESS + matching receipts → COMPLETE/release; commit | abort/suspension, nové accept na D/V, retry; bez Fleet/O |
| ADMIN ABORT / DispatchService.abortRide | distinct admin/driver A N zoradené rovnakým Java UUID porovnaním → B U → D PW (aj suspended) → pôvodné V PW → konkrétna R U → decision/release/audity | explicit RC | conditional aktívna fáza + ADMIN/key/hash, commit deferred grafu | complete/start/arrival, nový accept na D/V, iný abort/reset/role writer |
| Driver approve/reject/suspend/online / DriverService.lock | target A U → D PW → flush → admin audit + implicit actor FK KEY SHARE | RC default | mutácia pod D po identity locku; commit | accept/arrive/start/complete/abort, identity; admin actor FK treba zahrnúť do analýzy |
| Assign/end vehicle / DriverService.assignVehicle/endAssignment | Fleet exclusive advisory → target A U → D PW → V PW → assignment INSERT/UPDATE + admin audit | RC default | active assignment check + dva partial UNIQUE; commit | všetky Fleet writers/Dispatch shared readers, suspension, vehicle admin |
| Vehicle approve/reject/suspend/active / VehicleService | V PW → flush → admin audit + actor FK KEY SHARE | RC default | mutácia pod V; commit | accept/complete/abort/assignment; N account locks sú kompatibilné s actor FK |
| Fleet activity/membership/affiliation / FleetService | exclusive context → živý scope; grant/addMember navyše target A U → konkrétne Fleet/member/affiliation DML → actor/resource FK key share/audit | RC default na zapisujúcich metódach | revalidácia po gate, podmienené intervalové zápisy; commit | všetky Fleet context writers a Dispatch shared, identity/assignment |
| Fleet reads | bez row locku; scope a detaily v jednom snapshote | explicit RR na triede | snapshot prvého statementu; nejde o rezerváciu | revoke môže platiť až pre nové čítanie |
| Login/verify/reset/refresh/logout | A U → challenge/reset alebo family U → credential/session zmeny, vždy account pred family | RC default | zámok + aktuálna časová kontrola, commit consume/revocation | rovnaký account, doménové A locks, cleanup |
| Email claim | challenge/reset/notice U SKIP LOCKED → rotácia hash/claim commit → SMTP → krátke potvrdenie | RC default | claim commit; externé doručenie nie je exactly-once | verify/reset/cleanup; žiadne SMTP pod DB lockom |

Z `@Transactional` a SQL sa overilo poradie a deklarovaný JPA lock mode. **Konkrétny vygenerovaný SQL suffix PW pri každom ORM dotaze nebol zachytený samostatným SQL trace**; netvrdí sa bez dôkazu FOR UPDATE namiesto možného FOR NO KEY UPDATE konkrétneho Hibernate dialektu. Concurrency testy overujú reálne blocking pids a výsledný stav. RC/RR znamená READ COMMITTED/REPEATABLE READ; produkčný externý override izolácie je NEOVERENÝ.

### Záver k hierarchii

**Lifecycle podgraf používa konzistentné poradie:** Fleet gate ak potrebný → zoradené A N → B → D → V → zoradené O → R/audit. Operácie vynechávajú nepotrebné skoršie zámky a nevracajú sa na ne; opätovné zamknutie už držaného B v Bookings nepridáva novú hranu. Uvoľnenie kapacity zamyká pôvodné rezervované V, čím sa nekonfliktne serializuje s prijatím inej jazdy aj po administratívnom presune vozidla.

**Celosystémovú hierarchiu nemožno vyhlásiť za bezcyklickú:** F01 je konkrétny protipríklad cez Pricing a implicitný FK account lock. Dispatch používa A N zámerne; FK KEY SHARE ho neblokuje. Staršie A U v Quote tento rozdiel nemá. Kompatibilita režimov a význam implicitných zámkov sú podložené [PostgreSQL 17 Explicit Locking](https://www.postgresql.org/docs/17/explicit-locking.html). RC obnovuje snapshot na statement, zatiaľ čo RR drží snapshot transakcie; pre re-read po čakaní pozri [PostgreSQL 17 Transaction Isolation](https://www.postgresql.org/docs/17/transaction-iso.html).

F01 bol reprodukovaný dvomi skutočnými psql spojeniami nad nezmenenou schémou:

```sql
-- A: tá istá sekvencia account/tariff ako QuoteService.create
BEGIN;
SET ROLE taxido_app;
SELECT id FROM taxido.identity_account WHERE id = :same_customer_admin FOR UPDATE;
-- B nižšie medzitým vykoná UPDATE a čaká na FK account KEY SHARE.
SELECT id FROM taxido.pricing_tariff_version WHERE id = :active_tariff FOR SHARE;
COMMIT;

-- B: PricingRepository.retire, retired_by FK -> účet A
BEGIN;
SET ROLE taxido_app;
UPDATE taxido.pricing_tariff_version
SET status='RETIRED', retired_by=:same_customer_admin, retired_at=:later_time
WHERE id=:active_tariff;
COMMIT;
```

Fixture má jednu platnú ACTIVE tarifu vytvorenú/aktivovanú týmto ADMIN a účet má aj CUSTOMER rolu. A sa po account locku pozastaví, B začne retire; potom A pokračuje. Výsledok: A exit 3, B exit 0, **40P01 deadlock detected**, wait cyklus transaction 950 ↔ 951 v auditnej inštancii. Skripty používajú časové oneskorenie iba na vytvorenie reprodukčného interleavingu; budúci regresný test má použiť bariéry/pg_blocking_pids. HTTP deadlock reprodukcia sa samostatne nespúšťala; obe SQL hrany sú priamo z produkčných repository metód. Odporúčanie F01 rieši poradie/lock mode, nie náhodný retry.

Pre ostatné kritické cesty existujú testy oboch poradí: dvaja vodiči/jeden Booking, jeden vodič/dva Bookingy, vozidlo po admin reassignment, cancel/expire/decline proti accept, suspension proti action, nové accept proti complete/abort a krížené ADMIN/Driver účty pri recovery. Používajú samostatné spojenia, latches a `pg_blocking_pids`; nejde iba o dva sequential requesty. Neboli zistené lost updates, write skew alebo dvojitá aktívna kapacita v týchto cestách. Absencia chyby v týchto scenároch nie je dôkaz všetkých interleavings ani benchmark.

FK/unique locks patria do hierarchie aj bez explicitného SELECT FOR UPDATE. Budúce batch operácie musia zoradiť všetky známe resource ID pred prvým resource lockom. Advisory kľúče Fleet `812442901376`, Tariff `912774382015`, lokálny ADMIN `728104891214` a quote hash používajú spoločný bigint priestor; náhodná hash kolízia môže znížiť priechodnosť, nepreukázala sa ako integritná chyba. Quote UUID vytvára server, nejde o klientsky výber advisory kľúča.

## 8. Booking/Dispatch invarianty

| # | Invariant | DB poistka | Aplikačná poistka a stav |
|---|---|---|---|
| 1 | Quote najviac raz | booking.quote_id UNIQUE/FK, bez runtime DELETE | owner/expiry/quote advisory lock; overené parallel create |
| 2 | Rovnaký key nevytvorí druhý Booking | PK owner/operation/key_hash, UNIQUE booking_id | A lock, request hash, uložený pôvodný response; overené concurrent/retry po strate odpovede |
| 3 | Booking najviac jedna ACTIVE R | partial UNIQUE booking WHERE ACTIVE | B lock a accepted booking UNIQUE; overené konkurenčným SQL |
| 4 | Driver najviac jedna ACTIVE R | partial UNIQUE driver WHERE ACTIVE | A/D locks, occupied check; overené dve objednávky |
| 5 | Vehicle najviac jedna ACTIVE R | partial UNIQUE vehicle WHERE ACTIVE | V lock + occupied check; overené reuse aj po admin assignment zmene |
| 6 | ASSIGNED má zhodnú R | R → ACCEPTED Offer composite deferred FK; opačný status → R záväzok chýba | accept robí R/Offer/Booking/audity atómovo; **DB samotná negarantuje**, F02 |
| 7 | ARRIVED zachováva R | timestamp CHECK; žiadny implicitný DB release | lockAssignedBooking + arrival receipt, bez release zápisu; mimo flow treba overiť existenciu R |
| 8 | IN_PROGRESS zachováva R | start/arrival časové CHECK | vlastná ACTIVE R + zhodný ARRIVE audit; status → active R nie je úplný DB invariant |
| 9 | COMPLETED uvoľní R | nový runtime completed_at vyžaduje COMPLETE audit → RELEASED R s rovnakým časom/dôvodom → release audit → COMPLETED Booking | complete validuje celý accepted/arrival/start reťazec; retry pôvodnej R, nie novej; V16 legacy NULL výnimky sa nepovažujú za receipt |
| 10 | ABORTED uvoľní R | nový runtime aborted_at → ABORT decision → matching released R → ADMIN release audit → ABORTED Booking/čas | live ADMIN, aktívna fáza, idempotency hash a pôvodná kapacita; V17 explicitne nepovažuje starý NULL aborted_at za úspech |
| 11 | CANCELLED/EXPIRED nepridelia jazdu | jeden SEARCHING audit exit, accepted booking UNIQUE | rovnaký B lock a readiness recheck; mimo flow nie je úplný status machine trigger, F02 |
| 12 | Failure bez čiastočného auditu | ACID, deferred FK kontroly pri commite | jedna Spring TX; fault injection po reálnych zápisoch aj druhej položke batch; overené |
| 13 | Prijaté ponuky zachované | runtime bez DELETE, reservation FK fixuje ACCEPTED/context | accept replay z historickej R; čas ACCEPTED ponuky je stále SQL mutable, F03 |
| 14 | Retry nemení pôvodný čas | UNIQUE booking/operation; V16/V17 immutable lifecycle/reservation guards | create response snapshot, accepted receipt, ARRIVED/START no-op, COMPLETE/ABORT presný historický receipt; overené |
| 15 | Terminálne stavy nereaktivovať | timestampované COMPLETED/ABORTED immutable; **CANCELLED/EXPIRED nie**, F02 | BookingStateMachine a podmienené SQL nepovoľujú spätné hrany; HTTP invariant overený |

Priame/runtime alebo privilegované SQL mimo štandardného flow môže:

- reaktivovať CANCELLED/EXPIRED alebo vytvoriť ASSIGNED bez kapacity/auditu; nastaviť IN_PROGRESS s časmi bez správnych arrival/start receipts; lokálne CHECK nie sú celý automat;
- vložiť accepted Offer/ACTIVE R bez opačnej povinnosti Booking ASSIGNED a bez completa historického auditu; partial UNIQUE a context FK naďalej platia;
- vložiť Booking s lokálne konzistentným, ale od zdrojového quote odlišným snapshotom/owner väzbou, neúplné stops alebo ďalšie VIA záznamy, pokiaľ prejdú lokálne UNIQUE/CHECK;
- vložiť falošnú povolenú auditnú udalosť alebo rolu bez auditov, prepísať closure times terminálnych Offers/Fleet/assignment intervalov (F03/F04), obísť Fleet advisory/eligibility protokol;
- cez migration vlastníka vytvoriť historický NULL-timestamp terminal stav, odstrániť/meniť constraints a audit. Takýto účet sa nesmie používať v aplikácii ani na bežné manuálne opravy.

To neznamená, že current HTTP flow tieto stavy vytvára. Nový writer/import/admin SQL nástroj však nesmie vychádzať iba z „DB prijala INSERT, takže doména je konzistentná“. Recovery odmieta poškodené receipts a automaticky ich nedopĺňa; pri poškodení môže zostať ACTIVE slot na manuálne vyšetrovanie.

## 9. Pricing/Routing

`pricing/domain/PriceCalculator.calculate`: BigDecimal, metre → km cez `movePointLeft(3)`, výber inside/outside sadzby, `rawNet=max(rawDistance, minimum)`. `net=HALF_UP(rawNet,2)`, `gross=HALF_UP(rawNet*(1+vat/100),2)`, `vat=gross-net`. DPH sa aplikuje **pred zaokrúhlením net**, nie až na rounded net. Entry/fixed/minute/surcharges sú explicitne nulové a nenulové unsupported parametre sa odmietajú. Hranica 20 km je inclusive; municipality rozdiel tiež aktivuje outside. Testy kontrolujú half-cent hrany, minimum/DPH a deterministickosť.

Tarifné parametre sú versioned a runtime immutable, ACTIVE scope unikátny; region/category fallback na explicitný global default. `PricingRepository.activeTariff` drží FOR SHARE počas uloženia quote. Retire/activate je oddelený ADMIN use case, nie spätne prepočítaná cena existujúceho quote. Chýbajúca/future/expired tarifa nedá náhradnú cenu.

Routing autorita je serverový adaptér, nie klientské km/min/price. `QuoteService.create` zakazuje caller TX počas HTTP a po návrate znova overí live účet. `RouteRequest.Point` a HTTP Bean Validation obmedzujú rozsah/precision, najviac 8 via, odlišné susedné body. Booking prenáša uložené body aj poradie. `OsrmRoutingProvider` používa driving, lon/lat, presný počet legs/waypoints a kontrolu metrík/súčtov/snappingu.

SSRF: base URL je serverová konfigurácia s presne allowlistovanou privátnou numerickou IPv4 a explicitným portom; bez userinfo/path/query/fragment, redirectov, systémového proxy či hostname/DNS rebinding cesty. Loopback iba explicitne. Dovolená privátna IP nie je všeobecný dôkaz bezpečnosti celej siete; produkčný origin/egress je prevádzková brána. Klient URL neposiela.

`OsrmSettings` validuje connect/response timeouty, najviac 1 retry, body/concurrency/rate/snap limit. Request a future majú response timeout, unfinished future/body sa rušia, permit sa uvoľní vo finally. Retry iba transport/timeouts a 502/503/504; 429, redirect a invalid JSON nemajú slepý retry. Body sa limituje pri čítaní bajtov; HTTP client je AutoCloseable. NoRoute/NoSegment → 422, provider/invalid → 503, vlastný limit → 429. Žiadny haversine fallback ceny.

Coverage sú **schválené konzervatívne obdĺžnikové bunky**, nie presné hranice všetkých obcí. Validuje sa každý vstupný/snapped bod a jednoznačné bunky; neoveruje sa celá road geometria, ktorá sa nevyžaduje (`overview=false`). Municipality tarifná logika používa pickup/dropoff; via alebo cestná trasa môže prekročiť obec a vrátiť sa. Pravidlo pre tento prípad je produktovo **NEPOTVRDENÉ**, nie preukázaná odchýlka od schválenej tarify.

Nepotvrdené pravidlá: reálne inside/outside sadzby, DPH politika, regionálna priorita a Bratislava override, via/round trips, promo/paušály, driver/fleet ceny, waiting/no-show/storno, final fare a ABORTED vyrovnanie. Vlastný OSRM dataset/coverage/služba nie sú overené. Z tohto auditu nevyplýva úplná cenová parita s legacy: nebolo spustené legacy PHP ani porovnané sanitizované produkčné quotes. Staršie staticky odvodené regresie sa nepovažujú za nový end-to-end dôkaz parity.

## 10. Test coverage

### Overenie buildu v tomto audite

| Beh / čas dokončenia CEST | Výsledok | Testy / failures / errors / skipped | Dôkaz |
|---|---|---|---|
| 1. `mvnw.cmd verify`, 17:31:27 | **BUILD FAILURE**, exit 1, 57.639 s | 537 / 0 / 453 / 0 | `backend/target/audit-maven-verify.log`; JDK NIO loopback `Invalid argument`, Tomcat/HttpClient context startup failures. Parameterizované scenáre sa pri zlyhanom contexte nerozvinuli na celých 1 095. |
| 2. `mvnw.cmd -B -ntp verify`, 17:40:30 | **BUILD FAILURE**, exit 1, 7 min 51 s | **1 095 / 0 / 1 / 0** | `backend/target/audit-maven-verify-nio.log`, kompletné XML zachované v `target/audit-full-suite-reports/`, súhrn `target/audit-full-suite-results.json`. Použitý existujúci README JDK socket-directory workaround, bez zmeny projektu. |
| 3. `mvnw.cmd -B -ntp -Dtest=DriverArrivalIntegrationTest verify`, 17:46:56 | **BUILD SUCCESS**, exit 0, 43.056 s | **46 / 0 / 0 / 0** | `backend/target/audit-arrival-recheck.log`; rovnaký socket workaround, nezmenené zdroje. Toto je úzky recheck, nie úspešný nový plný suite. |

Jediná chyba druhého behu: parameter `[1]` testu `DriverArrivalIntegrationTest.liveAccountRoleAndSessionAreRequiredForArrivalAndActiveRead(String)` zlyhal už vo `fixture:124 -> seed:358`, pred testovanou authorization akciou. Root exception: JDBC `The connection attempt failed` → **`java.net.BindException: Address already in use: getsockopt`**. Fixture používa nepoolovaný `DriverManagerDataSource` pre migration zápisy; každé samostatné JDBC volanie môže vytvoriť spojenie. Vyčerpanie/churn Windows portov je možná príčina, ale **celková systémová príčina NEOVERENÁ**; táto výnimka sama nedokazuje leak ani chybu authorization. Bez úpravy kódu všetkých 46 arrival scenárov pri rechecku prešlo. Pôvodné tvrdenie o poslednom čistom plnom 1 095/0/0/0 sa v tomto audite **nepodarilo reprodukovať v jednom úspešnom plnom behu**.

Lifecycle druhého behu: **19 Hikari Start completed / 19 Shutdown initiated / 19 Shutdown completed**, bez JVM kill alebo 60-sekundového Surefire shutdown timeoutu; Maven vrátil exit 1 riadne po testovej chybe. Následne procesy Maven/fork JVM skončili a nezostali ich Java procesy. Recheck zatvoril svoj pool a skončil exit 0. Nové `.dump/.dumpstream` z týchto behov nevznikli; staré dumpy v target sú zo skorších implementačných diagnostík a nepočítajú sa ako nové chyby.

Po oboch dokončených behoch nezostali ich kontajnery s labelom `org.testcontainers=true`; kontrola prebehla aj po rechecku. Vlastná auditná DB bola odstránená samostatne, iné lokálne kontajnery/volumes sa nemenili. Tento výsledok dokladá lifecycle konkrétnych behov, nie dlhodobú produkčnú leak-free prevádzku.

### Kvalita a reálny rozsah

Repozitár obsahuje 28 testovacích tried: **19 PostgreSQL/HTTP integračných** s RANDOM_PORT a Testcontainers, **9 bez DB** (calculator, OSRM HTTP adaptér, konfigurácie/cookies, module boundaries). Žiadny z implementovaných business modulov nie je odkázaný iba na unit testy. Routing transport sa testuje s lokálnym skutočným HTTP mockom, nie s reálnym OSRM datasetom. Prvé Pricing testy majú test-only RoutingProvider; novšie RoutingQuote/Booking/execution testy používajú OSRM HTTP mock. Payments/Tracking samostatne neexistujú, nejde o moduly s dokázaným coverage.

Tabuľka je zo zachovaného **plného druhého behu**, nie zo zmesi XML po úzkom rechecku. „F/E/S“ = failures/errors/skipped. PG/HTTP integračné triedy v tabuľke naozaj štartujú server aj PostgreSQL; unit/config a OSRM-only triedy sú nižšie oddelené.

| Trieda | Počet | F/E/S | Typ / kritické pokrytie |
|---|---:|---|---|
| BootstrapIntegrationTest | 22 | 0/0/0 | PG/HTTP, migrácie/ACL/health/deny |
| IdentityIntegrationTest | 39 | 0/0/0 | PG/HTTP, register/verify/login/limity/role |
| WebAuthenticationIntegrationTest | 30 | 0/0/0 | PG/HTTP, cookies/CSRF/transport |
| RefreshSessionIntegrationTest | 31 | 0/0/0 | PG/HTTP, rotation/replay/logout/súbehy |
| PasswordResetIntegrationTest | 39 | 0/0/0 | PG/HTTP, reset/revokácia/rollback/mail |
| CustomerIntegrationTest | 51 | 0/0/0 | PG/HTTP, owner/validácia/JPA-JDBC rollback |
| DriversVehiclesIntegrationTest | 48 | 0/0/0 | PG/HTTP, eligibility/assignment/locks |
| DriverOnboardingIntegrationTest | 43 | 0/0/0 | PG/HTTP, admin/role/self-approval/rollback |
| FleetIntegrationTest | 54 | 0/0/0 | PG/HTTP, scoped/nested IDOR/role revoke/locks |
| PricingIntegrationTest | 62 | 0/0/0 | PG/HTTP, verzovanie/snapshot/rounding, test provider |
| RoutingQuoteIntegrationTest | 20 | 0/0/0 | PG/HTTP + OSRM mock, tarifná administrácia/quote |
| BookingCreationIntegrationTest | 49 | 0/0/0 | PG/HTTP, quote use/key/owner/stops/rollback |
| BookingStateIntegrationTest | 43 | 0/0/0 | PG/HTTP, cancel/expiry/súbehy/audity |
| DispatchOffersIntegrationTest | 70 | 0/0/0 | PG/HTTP, ponuky/decline/reconcile/eligibility |
| DispatchAcceptanceIntegrationTest | 67 | 0/0/0 | PG/HTTP, kapacitné UNIQUE/FK/riadkový súbeh |
| DriverArrivalIntegrationTest | 46 | **0/1/0** | PG/HTTP, arrival/ownership/suspension; fixture error, samostatný recheck 46/0/0/0 |
| RideStartIntegrationTest | 52 | 0/0/0 | PG/HTTP, start receipts/retry/locks |
| RideCompletionIntegrationTest | 91 | 0/0/0 | PG/HTTP, completion/release/deferred FK/rollback |
| RideRecoveryIntegrationTest | 129 | 0/0/0 | PG/HTTP, ADMIN/ABORT/upgrade/krížené účty |
| PriceCalculatorTest | 12 | 0/0/0 | unit business rounding/minimum/DPH |
| OsrmRoutingTest | 36 | 0/0/0 | lokálny HTTP, SSRF/timeout/body/limity/parsing |
| ModuleBoundaryTest | 13 | 0/0/0 | statická source import/SQL hranica |
| BookingStateConfigurationTest | 13 | 0/0/0 | konfigurácia/povolené prechody |
| DispatchConfigurationTest | 12 | 0/0/0 | default/TTL/worker konfigurácia |
| PricingConfigurationTest | 6 | 0/0/0 | TTL/fail-closed default |
| PasswordResetConfigurationTest | 3 | 0/0/0 | reset TTL |
| RefreshSessionConfigurationTest | 4 | 0/0/0 | refresh/absolute TTL |
| WebCookiePolicyTest | 10 | 0/0/0 | dev/profile/bind/cookie guard |
| **Spolu** | **1 095** | **0/1/0** | 986 PG/HTTP variantov a 109 ostatných; 1 fixture error |

Preskúmané hodnotné scenáre: registry/login/session revocation, cookie/CSRF a zmes transportov, negative ownership/nested Fleet IDOR, live role odobratie aj po reálnom lock wait, same-key/different-request, quote consume, socket strata odpovede, partial UNIQUE na oddelených spojeniach, deferred constraint failure pri commite, fault injection **po reálnom zápise** a rollback, V16 → V17 s existujúcimi complete/release receipts. Recovery obsahuje krížené ADMIN/Driver páry a ADMIN=Driver, neplatné historické fakty a presné odmietnutie bez opravy.

Limity coverage: počet 1 095 zahŕňa parameterizované varianty, nie 1 095 samostatných testovacích metód. Nie je nastavený coverage agent, takže percentá riadkov/vetiev nie sú doložené. Concurrency testy sa často riadia spy hookom a latches, používajú však reálny PostgreSQL a produkčné transakčné služby/SQL; nie je to záťažový ani vyčerpávajúci model-checking test. Pool 2 zvyšuje citlivosť na leak a umožňuje dva DB writery, ale nevypovedá o produkčnej kapacite.

Produkčné cesty, ktoré suite plne nepokrýva: browser cookie správanie cez TLS/proxy, skutočné routovanie/dataset/coverage, SMTP relay, release migration pipeline/real ACL, reálny výpadok DB a reštart počas commit uncertainty, dlhodobý objem/retencia a bootstrap produkčného ADMIN. Scheduled workery sú vo väčšine business testov vyvolávané interne/deterministicky; nejde o dôkaz časovania a backlogu viacerých produkčných replík. Negatívne konfiguračné context failures a fault-injection ERROR logy sú očakávané, pokiaľ výsledné testy prejdú.

### Desať najdôležitejších chýbajúcich scenárov

1. **Quote vs retire tej istej tarify, owner=ADMIN actor:** skutočné služby, dve spojenia, riadené FK wait; žiadny 40P01 a korektný výsledok. Aktuálnu medzeru dokazuje F01.
2. **Runtime úplný status guard:** CANCELLED/EXPIRED → SEARCHING, ASSIGNED bez R, ARRIVED/IN_PROGRESS bez matching receipts; commit-time odmietnutie po navrhnutej oprave F02. Existujúce testy sa sústreďujú na application flow a terminal COMPLETE/ABORT.
3. **Uzavretá história mimo flow:** runtime reopen Fleet/assignment intervalov a zmena ACCEPTED closure times nesmie prejsť; pôvodný receipt má zostať použiteľný (F03).
4. **Least privilege po novej migrácii:** runtime nesmie meniť email/immutable session/family údaje, vykonávať metadata DML bez potreby ani prideľovať ADMIN mimo osobitného provisioning kontraktu; bežný register/refresh/reset naďalej funguje (F04).
5. **Skutočný browser + HTTPS reverse proxy:** Secure/__Host cookies, XSRF cookie/header/login-refresh-logout, odmietnutie cross-origin, HSTS/host/scheme a dôveryhodná klientská IP; spoofnuté Forwarded nesmú obísť hranicu.
6. **DB restart/odpojenie pri uncertainty commitu:** klient nedostane úspech pred commitom, retry s rovnakým kľúčom nájde presný výsledok, R/audity nie sú čiastočné, pool sa zotaví bez trvalého vyčerpania. Mockito SQL exception toto úplne nenahrádza.
7. **Dva worker procesy s uzamknutou prvou candidate dávkou:** voľné splatné Offers za LIMIT musia dostať prácu podľa určenej politiky; žiadna starvation ani duplicitné audity (F10). Súčasný SKIP LOCKED test nestačí na naplnenie ďalšej dávky.
8. **Férový routing budget medzi účtami:** jeden oprávnený účet vyčerpá svoju kvótu, druhému zostáva služba dostupná; retry/provider 429 správne spotrebúvajú budget (F06). Dnes existuje iba globálny procesný limit.
9. **Veľká história a query budget:** ownVehicles a admin audit bounded výsledok/pamäť a ohraničený počet dotazov; Fleet detail/list aj pri veľkej histórii, EXPLAIN na schválenom objeme (F05/F09). Bez vymysleného latency threshold.
10. **Release/restore nácvik:** kópia dát po V16 → V17 → opakovaný štart → backup/restore, zachované receipts/indexy/role, bezpečné rollback/reconciliation rozhodnutie a oznámenie zastaveného mail/expiry/reconcile workera. Syntetický migration test nie je tento nácvik.

## 11. Reliability/performance

**Preukázané vlastnosti:** jeden Hikari datasource, test pool 2, read-only transakcie na čítaniach, explicitné krátke write TX, žiadne OSRM/SMTP pod business row locks. Login naopak robí password work **pod Account U a s DB connection** (`IdentityService.login`); chráni súbeh resetu, ale zvyšuje držanie spojenia. CPU/lock dopad na cieľovom hardvéri nie je nameraný. Nie je dôvod bez merania meniť KDF alebo rozbiť jeho bezpečnostné poradie.

Dokázaný N+1/unbounded tvar: `DriverService.ownVehicles` načíta všetky assignmenty a pre každý volá VehicleService.get; `DriverAuditRepository.history` a `VehicleAuditRepository.history` nemajú LIMIT. Fleet stránky a Offers majú limit max 100 a SQL scope pred stránkovaním; Fleet resource detail a Offer validity robia ďalšie per-row čítania. Tieto bounded N+1 sú optimalizačné riziko, nie nameraný incident. Offset page max 10 000 stále môže znamenať drahé veľké offsety.

Indexy zodpovedajú kľúčovým owner/driver históriám, quote/idempotency lookupom, due Booking a pending Offers, kapacita má vlastné partial UNIQUE. Nie všetky výbery znamenajú lacný index scan: `DispatchRepository.lockBatch` prioritizuje výraz `(expires_at<=?)` a všetky eligible Offers; bez EXPLAIN s reprezentatívnym objemom sa cena sortu nedá vyčísliť. Nepreukázali sa chýbajúce kritické indexy spôsobujúce konkrétny produkčný timeout.

Fleet shared context **neserializuje navzájom nezávislé acceptance**: existujúci test privedie dve do reservation bariéry naraz. Exclusive membership/affiliation/assignment writer však zablokuje shared accept/offer/decline naprieč všetkými flotilami, a môže pritom čakať na Account/Vehicle. To je F09, štrukturálne overený contention dosah bez benchmarkového záveru. Arrival/start/complete/abort gate zámerne vynechávajú.

Background: durable Identity jobs claim/commit pred SMTP, max 3 pokusy; mail nemusí byť exactly-once, retry rotuje token. Booking/Offer worker dávky sú bounded a idempotentné; pri zlyhaní celej TX sa audit aj stav vrátia. Offer worker má obmedzenie kandidátskeho LIMIT pred SKIP LOCKED (F10). Dlhý SMTP pokus blokuje scheduler thread, nie DB lock; default scheduler konfigurácia nemá oddelený executor pre každú úlohu. Pod skutočným backlogom treba overiť oneskorenie všetkých scheduled úloh.

Žiadny automatický DB deadlock retry ani explicitné aplikačné `lock_timeout`/`statement_timeout`/transaction timeout nastavenie sa v zdrojoch nenašlo. Hikari acquire timeout nenahrádza deadline už bežiaceho zamknutého SQL. Produkčný DB-level timeout je NEOVERENÝ. Zaviesť prevádzkový časový budget podľa SLO a bounded retry iba pre presne idempotentné use cases po odstránení cyklov; nekryť F01 náhodným retry.

Chyby DB v authentication filtri a modulových handleroch vracajú generické 503; integrity konflikty 409. Chybové odpovede neobsahujú SQL/PII. Výpadok pri commite môže klientovi zanechať neurčitý výsledok; tvorba/abort a prirodzené command replay receipts tento stav riešia po obnovení DB. Automatický reštart/recovery po reálnom DB výpadku nie je týmto auditom preukázaný.

Thread lifecycle: aplikačný OsrmRoutingProvider je AutoCloseable, žiadny vlastný permanentný executor sa v business službách nenašiel. 19 integračných tried používa AFTER_CLASS DirtiesContext; testovacie OSRM mocks a explicitné executory majú close/try-with-resources. Konečné počty pool shutdown a procesný výsledok sú v sekcii 10. Dlhodobý leak po mnohých runtime reštartoch a soak test je NEOVERENÝ.

## 12. Production readiness gaps

Nasledujúce brány **nie sú vydávané za nové implementačné P0/P1 chyby**. Pred externým pilotom musia mať vlastníka a dôkaz uzavretia:

| Brána | Čo konkrétne chýba |
|---|---|
| Produkt a ceny | Schválené pilotné tarify/DPH/coverage/outside/stops, CASH rozsah, storno/no-show a konečné vyúčtovanie. Žiadny automatický produkčný seed. |
| OSRM | Vlastná inštancia/dataset, overené pilotné bunky, reálne trasy a kvalita/snapping/regiony, dostupnosť a schválené timeouty/budgety. Prázdna coverage šablóna nestačí. |
| Dispatch/search | Potvrdený search timeout a offer TTL, zapnutie príslušných workerov, určený dôveryhodný spôsob vytvárania ponúk/kandidátov. Aktuálny backend nemá kompletný automatický matching. |
| ABORTED | Finančná politika čiastočnej/neuskutočnenej jazdy, hotovosť/refund/kompenzácia a doklad. Terajší ABORT iba ukončí execution a uvoľní kapacitu; nezaznamenáva úhradu ani nenahrádza COMPLETE. |
| Doklady/spôsobilosť | Licencie, oprávnenia, STK/EK/poistenie/expirácie a administratívny proces. APPROVED nie je úplná produkčná compliance kontrola. |
| HTTPS/proxy | Reálny manifest TLS/reverse proxy, loopback/network topology, trust Forwarded hranica, host/scheme, HSTS/cookies a klientská IP s browser testom. Žiadne verejné nasadenie sa týmto auditom nepotvrdilo. |
| Secrets | Mimo Git správa DB/migration/SMTP/provider tajomstiev, odlišné environmenty, rotácia, restricted migration credentials a audit administratívneho prístupu. Lokálna ignorovaná .env nie je produkčný vault/proces. |
| ADMIN | Produkčný prvý ADMIN a recovery po strate prístupu, identifikácia operátora, schválená kontrola privilegovaných operácií. Lokálny bootstrap je zámerne odmietavý k ne-lokálnej DB. |
| Release/migrácie | Schválená verzia artefaktu/commit, explicitný validate/migrate, backup a preflight V16 dát, servisné okno/lock budget, rollback/reconciliation runbook. Runtime JPA validate nepokrýva každý JDBC-only constraint. |
| Monitoring | Upozornenia na mail failures/backlog/exhausted jobs, expired offers/SEARCHING, reserved-but-stuck rides, 409/503/40P01, DB/pool/lock latencie; chránený prístup k metrikám a incident vlastník (F07). |
| Mail | Reálny SMTP transport/TLS/auth, sender/doména/doručiteľnosť a retry operácia. Kód má `no-reply@taxido.local`, lokálny Mailpit a mail health disabled; nesmie sa prezentovať ako produkčné doručovanie. |
| Backup/restore | RPO/RTO, pravidelná záloha mimo DB volume, šifrovanie/prístup, skutočný nácvik obnovy a zachovanie audit/role/receipts. V infra nie je vykonateľný produkčný runbook/dôkaz restore. |
| PII/retencia | Meno/telefón v Booking a idempotency response, trasy v quotes/snapshotoch, audit voľný text. Chýba potvrdená retenčná/anonymizačná politika a jej realizácia so zachovaním FK/finančnej histórie; právne lehoty sa tu neurčujú. |
| Kohorta/klienti | Funkčný zákaznícky/vodičský klient pre daný pilot, oddelenie kapacity od legacy writerov a cutover postup. Existujúci backend nie je dôkaz vykonaného klientského/legacy cutover. |

Health exposure je konzervatívny: iba minimálny `/actuator/health`, bez details/components, mail indicator vypnutý, probes vypnuté. To obmedzuje informačný únik, ale samo neoveruje funkčnosť mailu, workerov, routingu ani schopnosť obslúžiť pilotnú jazdu. Nepoužiť green health ako jedinú release bránu.

## 13. Git/reproducibility

`git rev-parse --show-toplevel` = `C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0`; branch **main**, **No commits yet**. `git log -1` nemá HEAD a `git ls-files` je prázdne. Tým pádom teraz **neexistujú sledované secrets ani sledované build artefakty**, ale ani verzovaný checkpoint žiadneho implementovaného modulu. Nejde o dôkaz bezpečne skontrolovaného budúceho commitu.

`.gitignore` ignoruje `.env`, `.env.*` okrem `.env.example`, logy, `**/target/`, IDE a OS súbory. `git check-ignore` potvrdil `backend/.env` a auditné logy v target. Lokálna `.env` existuje a považuje sa za citlivú; hodnoty sa nečítali do reportu ani nevypísali. Súbor `.env.example` je vzor. Obmedzený scan neignorovaných súborov na private-key/OpenAI/AWS/GitHub token formáty nenašiel kandidáta. Toto nie je úplný secret scanner ani dôkaz, že budúci staging nemá iný typ tajomstva. Testovacie password reťazce sú syntetické fixtures, nie produkčný secret dôkaz.

Bezpečný odporúčaný checkpoint postup (v tomto audite **nevykonaný**): potvrdiť správny root; skontrolovať `.gitignore` a prípadné lokálne config súbory; pridať explicitný allowlist zdrojov/wrapper/config vzorov/dokumentácie; preskúmať `git diff --cached --stat`, `git diff --cached --check` a staged secret scan; overiť, že `.env`, target, kľúče a cudzie projekty nie sú staged; až potom používateľom riadený počiatočný commit, overený build a bezpečný remote backup. Nepoužívať slepé `git add .` cez nadradený adresár.

Kontrola nemennosti: pred auditnými sondami sa vytvoril SHA-256 manifest **210 existujúcich súborov** mimo `.git` a `target` (vrátane ignorovanej lokálnej konfigurácie; obsah tajomstiev sa nevypisoval). Záverečné porovnanie preukázalo **0 zmenených alebo odstránených pôvodných súborov**. Jediný nový súbor mimo ignorovaného target je `docs/migration/backend-stabilization-audit.md`. Keďže index bol a zostal prázdny, formulácia „nový sledovaný súbor“ znamená jediný nový súbor určený na budúce sledovanie, nie vykonané `git add`. Bez commitu a bez stagingu. JAR/logy/reporty testov a pomocné SQL v target sú bežné ignorované výstupy overenia.

## 14. Zoznam P0/P1/P2/P3

Žiadny potvrdený P0 ani P1. Každý nález nižšie uvádza scope a dôkaz; závažnosť sa nezvyšuje iba preto, že oblasť vyžaduje pozornosť pred pilotom.

### F01 – P2 – Pricing/Identity: cyklus account/tariff/FK

- **Cesta/metódy:** `backend/src/main/java/eu/taxido/backend/pricing/application/QuoteService.java:create`, `pricing/repository/PricingRepository.java:activeTariff` (24–28), `retire` (44–45); `identity/application/IdentityAccountAccess.java:lockActiveCustomer`, `identity/repository/IdentityRepository.java:lockAccount(UUID)` (83–85); `backend/src/main/resources/db/migration/V9__create_pricing.sql:retired_by FK`.
- **Dôkaz/scenár:** A Quote drží svoj Account FOR UPDATE a čaká na T FOR SHARE; B retire tej istej T nastavuje retired_by na ten istý CUSTOMER+ADMIN účet a implicitný FK KEY SHARE čaká na A. SQL sonda nad aktuálnymi V1–V17 skončila `40P01`, A=3/B=0. Log `backend/target/audit-deadlock-A.err`, skripty `audit-deadlock-A.sql/B.sql`; minimálny reprodukčný postup je v sekcii 7.
- **Dopad:** rollback quote/503 alebo rollback retire; predvídateľná strata dostupnosti konkrétnej požiadavky, bez doloženej nesprávnej ceny/čiastočného commitu. Vyžaduje účet s oboma rolami a súbeh administrácie.
- **Odporúčanie / náročnosť:** zjednotiť account/tariff lock protokol vrátane FK; posúdiť N account lock pre Quote pri zachovaní konfliktu s identity writermi, alebo skorý správne zoradený actor account lock pri publikovaní tarify. Nepridávať iba slepý retry. **M**.
- **Chýbajúci regresný test:** reálne QuoteService.create vs TariffService.retire s owner=actor, bariéry + pg_blocking_pids, oba poradia a zachovaná platná tarifa/quote sémantika.

### F02 – P2 – Bookings/DB: neúplný databázový status/receipt invariant

- **Cesta/metódy:** `backend/src/main/resources/db/migration/V11__booking_state_transitions.sql:7`, `V13__atomic_dispatch_acceptance.sql:reservation FK/indexy`, `V14__booking_driver_arrival.sql`, `V15__booking_ride_start.sql`, `V17__administrative_ride_recovery.sql:guard_booking_completion`; `bookings/application/BookingService.java:transition/assignDriver/arrive/startRide`.
- **Dôkaz/scenár:** runtime `UPDATE booking SET status='CANCELLED'; UPDATE ... SET status='SEARCHING'`, analogicky EXPIRED; následné ASSIGNED pri 0 R prejde aj `SET CONSTRAINTS ALL IMMEDIATE`. Overené v `backend/target/audit-invariants.log`. Trigger chráni timestampované COMPLETE/ABORT, nie tieto hrany; unikátny audit zabráni duplicitnému vloženiu auditu, ale nevyžaduje audit pre samotný status UPDATE.
- **Dopad:** nový writer alebo manuálne SQL môže vytvoriť stav, ktorý application recovery odmietne a ktorý nemusí mať kapacitný doklad. Bežné HTTP cesty sa tak nesprávajú. Ďalšie aplikačné invarianty mimo DB sú vypísané v sekcii 8.
- **Odporúčanie / náročnosť:** schváliť rozsah DB defense-in-depth a pridať novú doprednú migráciu s monotónnymi prechodmi/receipt väzbami tam, kde majú byť DB kontraktom; explicitne zachovať a diagnostikovať staré prípustné NULL historické fakty. Neupravovať V1–V17. **M až L**.
- **Chýbajúci regresný test:** priame runtime commit pokusy pre všetky nepovolené hrany vrátane cancel/expire reactivation a assignment/arrival/start bez presných receipts; legitímne staré upgrade fixtures stále prejdú.

### F03 – P2 – Fleet/Drivers/Dispatch: closure história je stále mutable

- **Cesta/metódy:** `backend/src/main/resources/db/migration/V6__create_drivers_vehicles.sql:54`, `V8__create_fleet.sql:66`, `V12__create_dispatch_offers.sql:50` a V13 lifecycle CHECK; `fleet/repository/FleetRepository.java:endMember/endAffiliation`, `drivers/domain/DriverVehicleAssignment.java:end`, `dispatch/repository/DispatchRepository.java:acceptedReceipt`.
- **Dôkaz/scenár:** uzavretý MANAGER interval runtime znovuotvorí nastavením ended_by/ended_at NULL. ACCEPTED offer runtime posunie responded_at aj closed_at o sekundu v rámci TTL, pričom R.created_at a accepted audit ostanú pôvodné; deferred constraints prejdú. `backend/target/audit-history.log`: reopened=1, accepted-time-rewritten=1. Assignment/Fleet affiliation majú analogický column UPDATE + paired/null CHECK; dynamicky bola skúšaná membership a Offer vetva.
- **Dopad:** priamy writer môže obnoviť scoped oprávnenie alebo zneplatniť accepted receipt a zablokovať complete/recovery; append-only audit ostane v rozpore so zdrojovým closure faktom. Aktuálne služby používajú podmienené ukončenie a takéto rewrites nerobia.
- **Odporúčanie / náročnosť:** novou migráciou chrániť jednosmerné uzavretie intervalov a terminálne Offer response/closure fakty; zmenu scope vyjadrovať novým intervalom. Preveriť kompatibilitu s last_checked_at a historickými fixtures. **M**.
- **Chýbajúci regresný test:** runtime reopen/retime každého typu uzavretého intervalu a retime ACCEPTED ponuky musí zlyhať; prijatá jazda zostane dokončiteľná a nové legitímne členstvo/assignment funguje.

### F04 – P2 – Identity/infra: runtime DML prekračuje potrebný kontrakt

- **Cesta/metódy:** `backend/src/main/resources/db/migration/V1__create_application_metadata.sql:9`, `V2__create_identity.sql:64–67`, `V3__create_refresh_sessions.sql:38–39`, `V4__create_password_reset.sql:31–33`; `identity/infrastructure/LocalAdminBootstrap.java:bootstrap`, `IdentityRepository.verifyAccount/cleanup`, `RefreshSessionRepository.consume/revoke`.
- **Dôkaz/scenár:** Identity account má celé UPDATE vrátane email_normalized, hoci aktuálny kód aktualizuje iba state/email_verified_at. Session/family/refresh credential majú table-wide UPDATE aj immutable identity/verifier/expiry polia. Metadata má CRUD bez aktuálneho business writeru. `SET ROLE taxido_app; UPDATE identity_account SET email_normalized=...` prešlo; runtime INSERT ADMIN na existujúci fixture účet nepotrebuje grant audit. Overené v `audit-history.log`, grant katalóg v `audit-invariants.log`.
- **Dopad:** zväčšený dosah kompromitovaných runtime credentials alebo budúcej SQL chyby; lokálny ADMIN provisioning zdieľa runtime privilégium. Nenájdený HTTP endpoint, ktorý by tieto voľné hodnoty prijímal.
- **Odporúčanie / náročnosť:** inventarizovať skutočné UPDATE stĺpce a zúžiť ich novou migráciou; metadata na SELECT, ak nie je preukázaný writer. Oddeliť produkčný ADMIN provisioning od runtime a explicitne riešiť legitimný CUSTOMER/DRIVER role grant kontrakt. DELETE na expirovateľných session/job tabuľkách má cleanup dôvod a nemá sa slepo zrušiť. **M**.
- **Chýbajúci regresný test:** kompletná allow/deny matica stĺpcových práv pod app účtom, zákaz mimo-kontraktového ADMIN grantu a zachované register/verify/login/refresh/reset/cleanup/explicit provisioning scenáre.

### F05 – P2 – Drivers/Vehicles: neobmedzené histórie a N+1

- **Cesta/metódy:** `backend/src/main/java/eu/taxido/backend/drivers/application/DriverService.java:ownVehicles/administrationHistory`, `drivers/repository/DriverVehicleAssignmentRepository.java:findByDriverIdOrderByAssignedAtAscIdAsc`, `DriverAuditRepository.java:history`, `vehicles/repository/VehicleAuditRepository.java:history`; príslušné GET `/me/vehicles` a admin `/audit` controllery.
- **Dôkaz/scenár:** prvá metóda načíta celé List assignmentov a streamom pre každý volá vehicles.get; obidve audit history SQL majú ORDER BY bez LIMIT. Po N historických priradeniach vznikne potenciálne 1+N vehicle načítaní (JPA first-level cache môže znížiť opakovania rovnakého ID), výsledok sa nijako nestránkuje.
- **Dopad:** rastúci response/pamäť/query čas a obsadenie connection pri rastúcej histórii. Ide o preukázaný neobmedzený tvar, nie nameraný produkčný timeout alebo benchmark.
- **Odporúčanie / náročnosť:** zaviesť bounded stránkovanie podľa existujúceho Fleet/Offer kontraktu a batch načítanie detailov jednej stránky cez owning application hranicu. **M**.
- **Chýbajúci regresný test:** veľká syntetická história, deterministické stránky bez úniku cudzieho driver ID a ohraničený query budget pre jednu stránku.

### F06 – P2 – Pricing/Routing: jeden účet môže spotrebovať spoločný budget

- **Cesta/metódy:** `backend/src/main/java/eu/taxido/backend/pricing/infrastructure/OsrmRoutingProvider.java:route/budget`, `OsrmSettings.java`, `pricing/application/QuoteService.java:create`.
- **Dôkaz/scenár:** semaphore a attempts counter sú jediná in-memory inštancia bez account kľúča; QuoteService pred volaním nemá per-account kvótu. Oprávnený CUSTOMER môže vyčerpať globálnych default 60 upstream pokusov/minútu alebo držať všetky 4 permits; iný CUSTOMER následne dostane vlastný 429/BUSY. Testy preverujú globálny limit, nie oddelenie účtov. Skutočný záťažový útok sa nespúšťal.
- **Dopad:** neférové odmietanie ostatných používateľov pri jedinom aktívnom/škodlivom účte. Limity chránia upstream, negarantujú dostupnosť každej identity. Pri viacerých replikách budget navyše nie je globálny pre celý deployment.
- **Odporúčanie / náročnosť:** schváliť pilotný per-account/edge limit a vynútiť ho pred outbound HTTP pri zachovaní celkového budgetu; explicitne zvoliť single-instance/distribuovaný kontrakt. **M**.
- **Chýbajúci regresný test:** dva účty, prvý vyčerpá vlastnú kvótu bez vytlačenia druhého; retry spotreba, release permits po timeoutoch a správanie podľa replikačnej politiky.

### F07 – P2 – Operations: chýbajú business/job alarmy a korelácia

- **Cesta/metódy:** `backend/src/main/resources/application.yaml:management`, `identity/infrastructure/IdentityEmailDispatcher.java:dispatchScheduled/deliver*`, `bookings/infrastructure/BookingExpirationWorker.java:expire`, `dispatch/infrastructure/DispatchReconciliationWorker.java:reconcile`; modulové exception handlers.
- **Dôkaz/scenár:** expose iba health, mail health false, probes false; nie sú vlastné business MeterRegistry/counter/timer/backlog ani correlation-ID/MDC komponenty. Po vyčerpaní send_attempts job prestane byť claimovateľný; pre tento stav neexistuje uložený alert/monitor v projekte. Základné framework metriky prípadne existujú interne, nenahrádzajú domain alarmy.
- **Dopad:** green health môže sprevádzať nedoručenú verifikáciu, zastavený reconciliation/expiry tok alebo zablokovanú jazdu; generické logy sťažujú bezpečné prepojenie request/audit/incident. Produkčný externý monitoring je NEOVERENÝ.
- **Odporúčanie / náročnosť:** súkromné operátorské metriky a alerty pre mailbox/backlog/exhaustion, due ponuky/search, rezervácie, pool/DB locky/503/40P01; bezpečný request correlation bez secret/PII payloadu, pomenovaný incident vlastník. **M**.
- **Chýbajúci regresný test:** zastaviť worker/doručovanie alebo vyčerpať pokusy a overiť alarm napriek dostupnému health; korelácia chyby bez PII/tokenov v logoch.

### F08 – P2 – Git: neexistuje reprodukovateľný checkpoint

- **Cesta/metóda:** `C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/.git`; nejde o Java metódu. Dôkaz: `git status --short --branch`, `git log -1`, `git ls-files`.
- **Dôkaz/scenár:** main nemá commit; všetky zdroje sú untracked. Po strate pracovnej kópie alebo neúmyselnej zmene nie je návrat k tomuto overenému stavu. Existujúce historické reporty nemajú commit ID, na ktorý by sa dali pripnúť.
- **Dopad:** slabá reprodukovateľnosť, review/release/rollback a záloha zdrojov. Nie je dokázané neúmyselné sledovanie secrets, pretože sa nesleduje nič.
- **Odporúčanie / náročnosť:** používateľom riadený initial checkpoint po staged secret/ignore review, potom build/tag/remote backup; konkrétny bezpečný postup v sekcii 13. Audit nesmie sám commitnúť. **S**.
- **Chýbajúci regresný check:** čistý checkout označeného commitu, kontrola ignore/staged secrets a kompletný verify s dokumentovaným lokálnym prostredím.

### F09 – P3 – Fleet/Dispatch: globálny shared/exclusive gate má široký dosah

- **Cesta/metódy:** `backend/src/main/java/eu/taxido/backend/fleet/repository/FleetRepository.java:lockContext/lockDispatchContext` (24–25), `FleetService` mutácie, `DriverService.assignVehicle/endAssignment`, `DispatchService.lockContext`.
- **Dôkaz/scenár:** všetky používajú advisory bigint 812442901376; exclusive zmena jednej Fleet čaká/blokuje shared acceptance inej Fleet. Nezávislé acceptance si shared lock navzájom neblokujú, čo výslovne overuje `independentAcceptancesReachReservationTogetherWithoutGlobalDispatchSerialization`.
- **Dopad:** potenciálny globálny convoy pri pomalej organizačnej zmene, nie preukázané prekročenie SLA. Konzervatívny protokol je zámerná ochrana kontextu.
- **Odporúčanie / náročnosť:** najprv merať čakacie časy a trvanie critical sections; jemnejšie resource/Fleet kľúče navrhnúť iba pri preukázanej potrebe, vrátane presunov medzi Fleet a jednotného poradia. **L** pre zmenu protokolu.
- **Chýbajúci regresný test:** reprezentatívny mixed-load acceptance + membership/assignment presun, nulové invariantné regresie, schválené latency/throughput ciele; dnes bez benchmarkového čísla.

### F10 – P3 – Dispatch worker: LIMIT pred SKIP LOCKED môže vynechať voľnú prácu

- **Cesta/metóda:** `backend/src/main/java/eu/taxido/backend/dispatch/repository/DispatchRepository.java:lockBatch` (28–31).
- **Dôkaz/scenár:** vnútorný SELECT vyberie prvých N OFFERED bez row locku; vonkajší SELECT má `id IN (...) ORDER BY id FOR UPDATE SKIP LOCKED`. Ak worker A drží všetkých N vybraných riadkov, B ich preskočí, ale nedoplňuje kandidátov N+1 ďalej. Tvar SQL je overený staticky; tento konkrétny viac-worker backlog scenár nebol dynamicky meraný.
- **Dopad:** prázdne/neplné dávky a oneskorenie reconciliation pri contention, aj keď zostáva iná voľná práca. Aktuálne read/actionability kontroly naďalej bránia prijatiu expirovanej ponuky; nejde o preukázané dvojité acceptance.
- **Odporúčanie / náročnosť:** po potvrdení worker deployment modelu upraviť bounded claiming tak, aby vedel naplniť dávku pri locked kandidátoch a zachoval globálne Offer ID poradie s acceptance; najprv regresný test, potom EXPLAIN. **M**.
- **Chýbajúci regresný test:** dve worker spojenia, prvá priority dávka zamknutá, ďalšia splatná voľná; preukázať postup bez starvation a bez nového deadlocku s accept.

## 15. Odporúčaný plán opráv

1. **Zachytiť checkpoint F08** po explicitnej kontrole secrets/staging. Pred zmenou kódu pripojiť tento audit a konkrétny výstup verify k verzii zdrojov.
2. **Odstrániť F01** a doplniť riadenú regresiu quote/tariff/FK. Znovu preveriť shared account lock protokol proti resetu/role/session zmenám, potom úzky suite a Maven verify.
3. **Schváliť DB hranicu F02–F04**: nové dopredné migrácie, status/receipt a terminálna história, presné runtime stĺpce a osobitný ADMIN provisioning. Preflight V16/V17 historických dát a commit-time negatívne regresie; nemeniť už aplikované V1–V17.
4. **Uzavrieť dostupnosť F05–F07**: bounded history/query budget, routing fairness podľa pilotnej politiky, observability/job alarmy a prevádzkové deadline limity.
5. **Splniť sekciu 12**: tarify/OSRM/coverage/TTL, doklady a ABORT financie, TLS/proxy/mail/secrets/ADMIN, backup/restore/release/cutover nácvik. Priradiť vlastníkov a akceptačné dôkazy; nedopĺňať fiktívne produkčné hodnoty.
6. **F09/F10 podľa merania a deploymentu**: worker contention test a reprezentatívna záťaž pred jemnejšou lock architektúrou. Nezavádzať plošný refaktoring bez výsledku merania.

Tento plán je odporúčanie. V etape 3S.1 sa žiadna oprava ani nový regresný test do zdrojov neimplementovali.

## 16. Zostávajúce neoverené oblasti

- Produkčné dáta/ACL/DB nastavenia a existujúci V16 obsah; production-size DDL čas/locky a skutočný restore/cutover.
- Presný SQL trace ORM lock suffixu každej JPA metódy, všetky možné interleavings, dlhodobý multi-instance soak a kvantitatívna kapacita/SLO.
- Reálny browser/TLS/proxy/XFF/HSTS/cookie transport a správanie ingress limitov.
- Reálny OSRM dataset/geografia/route correctness, schválené sadzby a celková cenová parita s legacy.
- SMTP produkcia/doručiteľnosť, monitorovanie mimo repozitára, incident response, zálohy a secrets rotácia.
- Reálna strata DB spojenia/reštart pri commite a zotavenie poolu, hoci SQL-error rollback a retry receipts sú testované.
- Čistý kompletný Maven verify v jednom úspešnom behu: druhý plný beh má jeden fixture BindException, hoci následný arrival recheck 46/0/0/0 prešiel. Presná systémová príčina BindException/Windows portov nie je potvrdená; nepoolované testové connection churn potrebuje diagnostiku, ak sa chyba zopakuje.
- Úplná dependency CVE/supply-chain kontrola vrátane tranzitívnych komponentov a image provenance; build verzie sú overené, zraniteľnostná databáza kompletne auditovaná nebola.
- Zákonná a produktová správnosť dokladov/retencie/DPH/ABORTED financií, klientský a legacy kohortný cutover. Tieto otázky sa neodvodzujú zo samotného počtu testov.

## 17. Go/No-Go hodnotenie pre pilot

**NO-GO pre externý pilot v aktuálnom stave.** Nie je preukázaný P0/P1 exploit, ale chýba reprodukovateľný checkpoint, zostáva doložený pricing deadlock a vyššie uvedené medzery stabilizácie; navyše nie sú potvrdené a odskúšané tarify/OSRM/coverage, dokladové/ABORT pravidlá ani produkčná HTTPS/proxy/mail/backup/ADMIN/release prevádzka.

**GO iba pre izolované vývojové overovanie** so syntetickými dátami, lokálnym mail sinkom a testovacím routingom. O prechode na pilot rozhodnú konkrétne uzatvorené brány, schválený scope, reprodukovateľný čistý build a nácvik celého toku na cieľovom prostredí. Existujúcich 1 095 scenárov je hodnotný regresný základ; aktuálny plný beh 1 095/0 failures/1 error/0 skipped a úspešný úzky recheck nezastupujú čistý plný verify ani prevádzkové dôkazy.

Audit sa týmto končí. Implementácia zostala nezmenená; pokračovanie opravami alebo ďalšími modulmi nie je súčasťou tejto etapy.
