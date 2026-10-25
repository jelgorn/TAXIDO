# Backend demo readiness — etapa 3S.3

25. 10. 2026. Rozsah: kontrolované syntetické lokálne API demo, nie schválenie taxislužby pre produkciu.

## Inventár pred implementáciou

Prečítané: backend README, target-architecture, backend-stabilization-audit a samostatné F01–F04 reporty;
kontrakty overené v Java službách/controllers, Compose, bootstrap SQL a integračných testoch.
Git root TAXIDO1.0 nemá HEAD ani prvý commit. F08 zostáva otvorené; predimplementačný SHA-256 manifest
je `backend/target/demo-before-manifest.json`. Žiadny automatický commit, tag ani remote operácia.

| Prekážka | Skutočný stav | Najmenší postup |
|---|---|---|
| Čistá DB / V20 | Compose bootstrap vytvára app/migration a dve NOLOGIN skupiny; V20 sa nespúšťa runtime účtom | Čistý Testcontainers PostgreSQL + skutočný bootstrap + samostatný Flyway |
| Prvý ADMIN | Nie je HTTP endpoint; LocalAdminBootstrap vyžaduje verified účet, *_local DB a oddelený login | Skutočný offline provisioner; po použití NOLOGIN |
| Identity | Register/verify/login existujú; token sa vracia iba SMTP doručením | Skutočný Mailpit, žiadny SQL account seed |
| Driver online | Iba privilegované DriverService.setOnline; HTTP write neexistuje | Izolovaná interná akcia s autentifikovaným ADMIN principalom |
| Dispatch ponuka | Iba DispatchService.offer; matcher ani verejný offer-create endpoint neexistujú | Izolovaný interný use case, žiadny priamy business SQL zápis |
| Routing / tarifa | OSRM je defaultne vypnutý, platná tarifa nevzniká automaticky | Existujúci loopback OsrmMock + syntetická tarifa cez ADMIN API |
| Onboarding/Fleet | Reálne HTTP create/approve/activity/affiliation/assignment kontrakty existujú | Pripraviť platné väzby pred interným online/offer krokom |
| Lifecycle | Acceptance/arrival/start/complete a oddelený ADMIN abort existujú | Spojiť do jedného HTTP scenára od registrácie |
| Doterajšie testy | Lifecycle sady používajú SQL identity/session fixtures | Nový test bez seedovania business tabuliek a bez Mockito |
| Prostredie pri začiatku | Docker engine nedostupný; Desktop log uvádza stale userAnalyticsOtlpHttp.sock | Zaznamenať skutočný výsledok obnovy a testov |

Rozhodnutie pred implementáciou: len testovací harness, Windows launcher a dokumentácia. Bez novej
produkčnej konfigurácie, REST endpointov, migrácií alebo matcheru. Manuálna jazda proti samostatnému
JAR má stále interné online/offer brány; automatizovaný harness ich priznáva a vykonáva cez služby.

## Presná architektúra a reprodukovateľnosť

[Vykonateľný návod](../demo/README.md) a `backend/demo/Run-Demo.ps1` používajú existujúci wrapper,
JDK 21, PostgreSQL 17.11 a Mailpit 1.32.0. Nový `BackendDemoIntegrationTest` spúšťa celý reálny
Spring HTTP server s pôvodným SecurityFilterChain a datasource taxido_app. Testový runtime profil
je test; konfigurácia, OSRM mock a demo orkestrácia sú iba v test sources, mimo Spring Boot JAR.
Nie je pridaný demo REST endpoint, produkčný profil ani produkčná migrácia.

DB image bootstrap pripraví prázdnu schému a správne V20 skupiny. Flyway má vlastné migration
pripojenie, aplikuje V1–V20, validate a druhý migrate s nulou zmien. Hibernate iba validuje schému.
Do app datasource sa nepoužije taxido_migration ani provisioner. Lokálny prvý ADMIN sa vytvorí nad
účtom registrovaným/overeným cez HTTP pomocou existujúceho LocalAdminBootstrap a samostatného loginu
člena taxido_admin_provisioner. Druhý bootstrap je odmietnutý; po grante sa login prepne na NOLOGIN.
Runtime nemá prístup k funkcii bootstrap_initial_admin ani INSERT do role tabuľky.

Každý beh má nový PostgreSQL kontajner a DB taxido_demo_local; nepoužíva lokálne .env ani trvalý
Compose volume. Všetky publikované porty nových demo DB/Mailpit služieb sú 127.0.0.1, overené testom.
Tomcat/OSRM sú loopback, runtime HTTP port je náhodný. Účty sú *@example.test, kontaktné čísla
sú syntetické s +999 prefixom; nikdy sa neposielajú externému poskytovateľovi. Heslá/session/mail
tokeny sú náhodné a len v pamäti. Loguje sa iba metóda, cesta a status, nie tajomstvá ani payload.

Fixtures používajú aktuálny serverový UTC čas; tarifa platí od now-60 s do now+1 h. Quote TTL je
5 minút, search timeout 10 minút, offer TTL 2 minúty. Nie sú tu zmrazené historické dátumy ani umelé
posuny lifecycle timestampov. PostgreSQL mikrosekundová presnosť ostáva pôvodná.

## HTTP workflow a interné kroky

Všetky účty vznikajú cez register → skutočné SMTP do Mailpit → verify-email → login → auth/me.
Neoverený login je 401; po overení sa kontroluje accountId/email a iba CUSTOMER. Admin následne cez
HTTP vytvorí/approved vodiča a vozidlo, aktivuje vozidlo/Fleet, vytvorí obe affiliations a assignment.
Druhý onboardovaný vodič overuje cudzie offer/complete zákazy. Customer profil vzniká cez HTTP.

Výlučne interné/dôveryhodné kroky:

1. Deterministický IdentityEmailDispatcher.deliverNext tick; skutočný SMTP sender a Mailpit HTTP read.
   Produkčný scheduler sa neobchádza SQL tokenom, ale jeho časovanie tento test neoveruje.
2. Offline LocalAdminBootstrap a infraštruktúrne vytvorenie/NOLOGIN dedikovaného DB loginu.
3. DriverService.setOnline s principalom skutočne získaným overením existujúcej ADMIN session cez
   IdentityRepository.authenticate; rovnaká služba opäť kontroluje live ADMIN a vytvára audit.
4. DispatchService.offer s konkrétnym bookingId/driverId. Žiadna SecurityContext náhrada pre customer
   alebo driver HTTP, žiadny SQL Booking/Offer/Reservation seed.

Tarifa vzniká cez ADMIN pricing API. Všetky route body sú v označenej syntetickej bunke DEMO_CITY,
existujúci loopback OsrmMock vracia dva legs po 1 000 m a 60 s. DEMO tarifa 1 EUR/km net + testovacia
DPH 23 % dá 2,46 EUR gross. Toto nie je reálna trasa, coverage ani tvrdenie o skutočnej taxi cene.

HTTP Quote → Booking dá SEARCHING/CASH, korektný owner/quote a 3 stops. Identický Idempotency-Key
vracia pôvodný snapshot. Neznáme cenové pole je odmietnuté a customer nemá price-update endpoint.
Interný offer kontroluje Fleet gate, account/driver eligibility, category, assignment, Booking stav
a TTL; retry vráti tú istú ponuku. Ponuka ešte nerezervuje kapacitu. Až HTTP accept vykoná opätovnú
kontrolu a atomické ACCEPTED/ASSIGNED + ACTIVE reservation + audity. Test kontroluje konkrétny
Driver/Vehicle, presne jednu rezerváciu a retry bez duplicity.

HTTP arrive → start ponechávajú ACTIVE kapacitu a vytvoria serverové arrivedAt/startedAt. Complete
vytvorí completedAt a RELEASED/RIDE_COMPLETED s rovnakým release časom/audit aktérom; retry je stabilný.
Kontroluje sa read-only booking_lifecycle_violation, audity CREATE/ASSIGN/ARRIVE/START/COMPLETE,
nemenné booking/quote snapshoty, CASH a nezmenená cena. Active Booking API po completion vracia 404.
Ďalšia objednávka prijatá rovnakým vodičom/vozidlom dokazuje opätovnú dostupnosť po potvrdenom commite.
Retry starého COMPLETE ponechá novú rezerváciu ACTIVE.

Druhá jazda prejde po START, ADMIN ju suspenduje; vodičský COMPLETE vráti 409. ADMIN ABORT vyžaduje
Idempotency-Key (bez neho 400); customer dostane 403. Úspech je ABORTED + RELEASED/RIDE_ABORTED,
ADMIN audit obsahuje 32-byte key/request hashes a retry nevytvára druhý receipt. Zmena requestu s tým
istým kľúčom dá 409. Pôvodný accepted Offer a CREATE/ASSIGN/ARRIVE/START receipts ostávajú identické,
vodič SUSPENDED a konečný počet ACTIVE reservations je nula. Suspendovaný vodič nedostane novú ponuku.
Žiadny krok nezapisuje platbu PAID, vyúčtovanie, kompenzáciu ani refund.

## Bezpečnostné dôkazy a obmedzenia

Nový test overuje iného customer/driver, neprípustný price PATCH, neexistujúci reservation-release
endpoint, zákaz priameho runtime ADMIN INSERT a bootstrap EXECUTE, cookie CSRF bez tokenu, odmietnutie
cookie+bearer kombinácie, session logout a následný odmietnutý ADMIN ABORT retry. Kontroluje aj absenciu
debugOffer/forceAssign/bypassEligibility na bežiacom pôvodnom API. Existujúce RuntimeLeastPrivilege,
onboarding, web a lifecycle sady dopĺňajú presné ACL, odmietnutie non-local/bootstrap kontraktov,
live role revocation, Fleet mismatch, occupancy constraints a súbehy; jeden nový E2E ich nenahrádza.

Správne tvrdenie: runtime principal nevie vytvoriť ADMIN. Nie tvrdenie o odolnosti celého systému pri
úplnej kompromitácii aplikačného procesu. Dôveryhodný test JVM drží infra credentials pre svoj vlastný
dočasný kontajner oddelene od app datasource; nejde o procesnú izoláciu pred nepriateľským test kódom.
Pre trvalý backend patria migrácie/provisioning do oddelených shellov/procesov podľa návodu.

## Chýbajúce funkcie podľa cieľa

| Oblasť | A: izolované lokálne API demo | B: interný pilot | C: externý pilot | D: škálovanie |
|---|---|---|---|---|
| GPS tracking | Netreba pre manuálny lifecycle | Rozhodnúť prevádzkovú potrebu a operátorský dohľad | Autorizovaný tracking/privacy podľa UX a prevádzky | Ingest, distribúcia, retention, záťaž |
| Automatický matching | Explicitný interný kandidát stačí | Definovať manuálny dispečing alebo matcher a recovery | Prevádzkovateľný výber, fallback, férovosť | Distribuované prideľovanie podľa merania |
| Driver online | Interný auditovaný setOnline | Bezpečný operátorský/driver kontrakt a aktuálnosť | Spoľahlivý online/offline UX a odpojenia | Presence/distribuované heartbeat podľa potreby |
| Routing/coverage | Syntetický OSRM mock | Overený provider, schválená oblasť a outage postup | Reálna dostupnosť, kvóty a UX mimo coverage | Routing fairness F06, kapacita/cache podľa merania |
| Tarify | Označená DEMO aritmetika | Schválené reálne tarifné pravidlá | Produktové/cenové a právne schválenie | Lifecycle/regionálna správa podľa potreby |
| Platby | Len CASH, bez PAID | Definovať cash evidenciu/rekonciliáciu | Schválený cash alebo payment provider podľa produktu | Provider events/rekonciliácia/idempotency |
| Dokladová spôsobilosť | Syntetický approve nepreukazuje dokumenty | Reálna kontrola vodičov/vozidiel a expirácie | Prevádzkové a právne overenie pred skutočnými jazdami | Automatizácia expiry/review |
| SMS/email | Mailpit, bez SMS | Doručovanie, retry a vlastníctvo incidentov | Dôveryhodné overenie/recovery a produkčný provider | Backlog/delivery kapacita |
| Workers | Deterministický tick; search/offer workers vypnuté | Scheduler, backlog, stuck rides, F10 testy | Alarmy, recovery a prevádzkové deadline | Viac workerov/fairness podľa záťaže |
| Monitoring | Log + assertions + health | Korelácia, metriky a alarmy F07 | Incident vlastníci/on-call, chránené metriky | SLO, kapacitné plánovanie |
| HTTPS/proxy | Len loopback HTTP | Pri vzdialenom prístupe TLS a trusted proxy politika | TLS, cookie/proxy/edge hardening | Edge a distribúcia podľa nasadenia |
| Backup/restore | DB je jednorazová | Overený restore, retencia a prevádzkový vlastník | RPO/RTO a prístupová politika | Pravidelné restore cvičenia/HA |
| React/Android | JDK HTTP scenár stačí | Zmluvné testy klienta a auth/lifecycle UX | Pripravené skutočné aplikácie podľa pilotu | Kompatibilita API/verzie klientov |

Historické F05–F10 ostávajú oddelené: bounded history/N+1, routing fairness, observability, chýbajúci
Git checkpoint, globálny Fleet gate a worker LIMIT/SKIP LOCKED. Nie všetko je blocker izolovaného dema;
priorita pre pilot závisí od konkrétneho deploymentu a schváleného rozsahu.

## Výsledky a otvorené brány

Nový E2E cez Windows launcher: **1/1, BUILD SUCCESS**, 25. 10. 2026 13:52:11 +01:00, Maven 31,686 s.
Žiadne benchmarkové tvrdenie. Dva prvé vývojové behy zlyhali v novom harness kóde (auditný SELECT
potreboval JOIN cez offer_id; kontrola portov nesprávne iterovala aj nepublikované image ports).
Opravené bez zmeny backend správania. Logy sú v ignorovanom target, vrátane prvých zlyhaní.

Pri úvodnom štarte Docker Desktop engine neexistoval; log hlásil zlyhanie odstraňovania starého
userAnalyticsOtlpHttp.sock. Automatická approval kontrola odmietla odstránenie socketu bez podrobnejšieho
dôvodu; súbor nebol odstránený. Riadny Docker Desktop stop/start obnovil engine 28.0.1 a testy potom bežali.
Historická Windows BindException z F02 sa nevyhlasuje za opravenú. Použitý existujúci procesový JDK
socket-directory workaround z README; žiadna zmena OS nastavení ani predĺženie testových timeoutov.

Cielené sady: **468 testov, 0 failures/errors/skipped, BUILD SUCCESS**, 3:50 min,
25. 10. 2026 13:56:07 +01:00. Bootstrap 22, Acceptance 67, Onboarding 43, Complete 91,
Recovery 129, RuntimeLeastPrivilege 86 a WebAuthentication 30. Hikari 6/6, BindException 0.

Úplný `./mvnw.cmd -B -ntp verify`: **BUILD SUCCESS, exit 0, 1 354 testov v 32 sadách,
0 failures/errors/skipped**, 9:34 min, 25. 10. 2026 14:05:53 +01:00. Všetkých 31 pôvodných sád /
1 353 testov má rovnaký počet prípadov; prírastok je 1 nový E2E test. Všetky XML sú z tohto behu,
žiadne stale výsledky. Hikari **20/20**, BindException **0**, forced shutdown **0**, nové Surefire
dump/dumpstream **0**. Prešli JAR a Spring Boot repackage. Čas buildu nie je performance benchmark.

Výsledný JAR overený 14:06:33 +01:00 na ďalšej novej DB taxido_jar_demo_local s oddeleným Flyway
migrate/validate V1–V20. Externý pomocný main cez PropertiesLauncher načítal výlučne produkčné triedy
a dependencies z JAR, spustil rovnaký SpringApplication.run(TaxidoApplication.class), vykonal skutočné
HTTP health 200 / anonymné auth/me 401 / actuator/env 401 a potom close kontextu. Datasource SQL
potvrdil current_user=taxido_app. Riadny Tomcat/Hikari shutdown 1/1. Toto je packaged-context smoke,
nie druhé kompletné lifecycle demo cez java -jar. JAR má 20 migrácií a 0 BackendDemo/OsrmMock/helper
tried. Testovacie príslušenstvo sa teda nedá zapnúť normálnym Spring profilom v produkčnom artefakte.

Po oboch behoch a JAR smoke: 0 Testcontainers kontajnerov vrátane Ryuk, 0 vlastných jar-smoke
kontajnerov a 0 zvyšných Maven/Surefire/backend Java procesov; cudzie kontajnery sa neodstraňovali.
Toto overuje krátky kontrolovaný beh a cleanup, nie dlhodobú PostgreSQL stabilitu/soak alebo produkčné SLO.

Predimplementačný manifest obsahuje 227 existujúcich súborov. Z pôvodných súborov sa mení iba
backend/README.md (odkaz na demo); 193 chránených pôvodných súborov má 0 SHA-256 zmien. Produkčná
Java, V1–V20, Compose/bootstrap, build, všetky pôvodné testy a historické F01–F04 reporty sú zachované.
Nové sú len E2E test, Run-Demo.ps1 a dva demo dokumenty. Limitovaný scan nových súborov na private-key /
OpenAI / GitHub / AWS secret vzory nenašiel kandidátov; nie je to tvrdenie o úplnom secret audite projektu.

Strojové dôkazy v ignorovanom backend/target: demo-before-manifest.json, demo-baseline-test-counts.json,
demo-run.log, demo-targeted.log, demo-targeted-summary.json, demo-verify.log, demo-verify-results.json,
demo-verify-summary.json, demo-protected-summary.json, demo-jar-migration.log, demo-jar-smoke.log,
demo-jar-summary.json a finálny manifest/cleanup. Pomocný JAR smoke runner je iba v target.
Launcher navyše prešiel PowerShell parserom a odmietol zdedenú DB URL pred akýmkoľvek Docker/Maven krokom.

Konečné rozhodnutie: **GO pre izolované lokálne API demo cez zdokumentovaný harness**, overené od
čistej DB aj úplným verify. Ide o reprodukovateľný postup v tejto pracovnej kópii; nie o release checkpoint.
**NO-GO pre samostatné plne manuálne HTTP-only demo JAR**: online a offer nemajú operátorský HTTP
kontrakt a nie je dodaný standalone routing mock proces. Uprednostnený existujúci test harness
nevystavuje nový offline produkčný nástroj ani verejný bypass. F08 ostáva otvorené reprodukčné riziko:
táto pracovná kópia a SHA-256 manifest nie sú verzionovaný release checkpoint.

## Záverečné odpovede

| # | Otázka | Výsledok |
|---|---|---|
| 1 | Backend pripravený na kontrolované lokálne API demo? | Áno, cez izolovaný harness; nie produkčná pripravenosť |
| 2 | Spustenie od čistej DB? | Áno, nový PostgreSQL/bootstrap/V1–V20; druhá čistá DB aj pre JAR smoke |
| 3 | Identity a ADMIN provisioning? | Skutočné HTTP + SMTP, oddelený first-ADMIN provisioner, následný NOLOGIN |
| 4 | Pricing/routing? | Áno, označené syntetické OSRM dáta a tarifa, žiadna reálna cenová ponuka |
| 5 | Booking? | SEARCHING, immutable quote/snapshot, ownership a idempotency overené |
| 6 | Bezpečný DispatchOffer? | Výlučne existujúci DispatchService.offer v izolovanom harness; bez SQL seed/bypass |
| 7 | Acceptance → Arrival → Start → Complete? | Áno cez skutočné HTTP, vrátane receipts/retry/timestamps |
| 8 | ADMIN ABORT? | Áno po suspendovaní IN_PROGRESS vodiča, s kľúčom/auditom; bez COMPLETE náhrady |
| 9 | Uvoľnenie/opätovné použitie kapacity? | Áno, rovnaký Driver/Vehicle prijal druhú jazdu; old COMPLETE retry ju neuvoľnil |
| 10 | Reprodukovateľný návod? | docs/demo/README.md + backend/demo/Run-Demo.ps1, vykonaný úspešne |
| 11 | Stále interné kroky? | DB/Flyway infra, offline ADMIN, delivery tick, driver online a offer |
| 12 | Testy a verify? | 1 354 = 1 353 pôvodných + 1 E2E, celý verify úspešný; 468 cielených navyše |
| 13 | Git? | main bez HEAD; F08 otvorené, manifest zachovaný, bez staging/commit/tag/remote |
| 14 | Demo blockery? | Pre harness žiadny aktívny funkčný blocker; standalone manuálny online/offer/mock a F08 sú otvorené |
| 15 | Produkčné riziká? | Samostatné pilotné brány a F05–F10 podľa A–D matice vyššie; bez produkčného schválenia |
| 16 | GO/NO-GO? | GO lokálny izolovaný harness; NO-GO standalone HTTP-only workflow a produkcia |

Práca sa po tomto reporte končí. GPS, matching engine, platby, React, Android ani legacy TAXIDO sa nemenia.
