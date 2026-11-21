# TAXIDO — DISPATCH-GPS-DB-VERIFY-02

| Pole | Hodnota |
|---|---|
| type | EVIDENCE |
| status | HISTORICAL |
| owner | Backend/DB maintainer |
| scope | Reálne PostgreSQL/PostGIS overenie A-01 a plný backend verify; pôvodný blokovaný preflight zachovaný |
| sources | [Pôvodný review](postgis-correctness-review-02.md), [Oprava A-01](dispatch-gps-fix-01.md), [DispatchService](../../backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java), [integračný test](../../backend/src/test/java/eu/taxido/backend/DispatchAcceptanceIntegrationTest.java) |
| checked_at | 2026-11-08 |
| checked_ref | c2c4ccda76cf21177135a0f0d7379deb33a449d5 + existujúci dirty WIP vrátane A-01; obnovený testovaný stav identifikovaný v sekcii 8 |

Historický dôkaz uvedeného checkpointu a jeho pôvodnej revízie; nejde o aktuálny Git stav ani nový testovací beh. Aktuálnu konsolidáciu a gates vlastní [STATUS](../STATUS.md#cleanup-15).

**Aktuálny verdikt: DB_VERIFIED_PASS.** Obnovené overenie 2026-11-08 prešlo vrátane plného Maven verify: **1 893 PASS, 0 failures, 0 errors, 1 skipped**. Podrobnosti a vyriešená environmentálna chyba sú v sekcii 8. Sekcie 1–7 zachovávajú výsledok pôvodného blokovaného pokusu; ich NOT_RUN/DB_BLOCKED sa nevzťahujú na obnovený beh.

## 1. Verdikt a baseline

**DB_BLOCKED.** Docker CLI funguje, Docker Engine nie je dostupný. Podľa výslovného zadania sa databázové overovanie zastavilo pri preflighte. Žiadna integračná ani Maven verify suite sa nespustila. PostgreSQL verification gap A-01 zostáva otvorený.

Vetva `dev`, HEAD `c2c4ccda76cf21177135a0f0d7379deb33a449d5`; staging prázdny. PR head/base nezisťované; žiadny PR merge checkout sa netestoval. Vstupný status: 129 modifikovaných, 16 odstránených a 38 untracked položiek (Git môže adresáre agregovať).

Pred kontrolou bol vytvorený obsahový inventár 3 296 tracked a neignorovaných untracked položiek vrátane `MISSING` pre pôvodné deletions: `backend/target/dispatch-gps-db-verify-02/baseline-files.json`. SHA-256 manifestu: `B443D0DADE860DE33AA5C545424B12CAAD4EC4AD6DB61D37A400539861E40379`. Vstupný status je v rovnakom adresári ako `baseline-status.txt`.

Aktuálny SHA-256 `DispatchService.java` je `B67F4E2C44468F018729BB8E336DF1B0440EDBCCB73AE6D47AA10E63BA04AB67`; `DispatchAcceptanceIntegrationTest.java` má `F30DD0925D250DE944F062066D8124DD2B15A931C77BF5490BC1763E329CA39B`. Zhodujú sa s reportom opravy. Ide o identitu staticky preskúmaných zdrojov, nie o nový dôkaz ich vykonania v DB.

## 2. Docker preflight

Vykonané read-only príkazy: `Get-Command docker` a `docker version --format '{{json .}}'`.

- CLI: `C:\Program Files\Docker\Docker\resources\bin\docker.exe`, verzia 29.9.2, klient Windows/amd64, context `desktop-linux`.
- Výsledok druhého príkazu: **exit 1, Server=null**.
- Presná chyba:

```text
failed to connect to the docker API at npipe:////./pipe/dockerDesktopLinuxEngine; check if the path is correct and if the daemon is running: open //./pipe/dockerDesktopLinuxEngine: The system cannot find the file specified.
```

Log: `backend/target/dispatch-gps-db-verify-02/docker-preflight.log`. Linux container execution, Testcontainers kompatibilita a inventár serverových resources sa nemohli overiť. Context `desktop-linux` sám osebe nedokazuje dostupný Linux engine. Docker Desktop sa nespúšťal, neresetoval ani nekonfiguroval; nebol skúšaný alternatívny daemon alebo persistent datasource.

## 3. Statická kontrola izolácie

`DispatchAcceptanceIntegrationTest` vytvára vlastný `@Container PostgisTestContainer`, nie pripojenie k pomenovanej existujúcej DB. Datasource aj Flyway URL pochádzajú z `POSTGRES.getJdbcUrl()`, heslá sú náhodné pre fixture a runtime používa `taxido_app`; migrácie vlastní `taxido_migration`. Názov DB `taxido_dispatch_test` nie je jediným podkladom izolácie: podstatné je vytváranie kontajnera, jeho vlastné credentials a dynamické datasource bindingy. V preskúmanom fixture nie je bind chráneného demo volume ani explicitné zapnutie reuse.

`PostgisTestContainer` používa pinned `postgis/postgis:17-3.6@sha256:1ac10b2551ba84ae05db8e7da477afcd0a3fede99bcb7705da2ee157390cb095` a bootstrap SQL kopíruje do vytvoreného kontajnera. JUnit `@Container` vlastní lifecycle acceptance fixture. Ďalšie preskúmané integračné suites používajú rovnaký factory alebo `FullRideTestEnvironment`, ktorý vytvára vlastný kontajner s náhodným suffixom, dynamickým JDBC URL a vlastným štartom/ukončením. Ich runtime izolácia sa v tomto behu nepreukazovala, pretože sa nič neštartovalo.

Preskúmané `backend/pom.xml` nemá produkčný migration goal naviazaný na verify; Flyway Maven konfigurácia je v explicitnom profile `migration`. Acceptance fixture vypína automatického externého ETA providera a používa lokálny OSRM mock. Samotný tento obmedzený statický preflight nie je kompletným schválením bezpečnosti celej full suite alebo aktuálneho environmentu. Pred budúcim full verify treba dokončiť kontrolu všetkých efektívnych testových konfigurácií a provider overrides. Žiadny taký beh nebol teraz autorizovaný náhradou chránenou demo DB.

## 4. Aktuálna oprava a transakčné poradie

Staticky potvrdené v `DispatchService.accept()`:

1. `READ_COMMITTED` transakcia, Fleet → zoradené Accounts → Booking → Driver → Vehicle.
2. Riadok 248 volá `hasMatchableLocation(driver,true)`; Location `FOR UPDATE` sa získava pred Offer zámkami.
3. Riadok 254 získava zoradené Offer `FOR UPDATE` zámky.
4. Následne sa obnoví čas ponuky a kontrolujú sa status, deadline, Booking readiness, identita a occupancy.
5. Riadok 261 volá `hasMatchableLocation(driver,false)` pred reservation INSERT a pred Offer/Booking transitions. Stale výsledok vyhadzuje pôvodný `CANDIDATE_NOT_ELIGIBLE`.
6. ACCEPTED replay vetva zostáva pred novou kontrolou a číta pôvodný receipt.

`DriverLocationService.java:45–49` znovu načíta vzorku rovnakého driver ID a až potom odčíta `Clock.instant()`. `lock=false` používa obyčajný SELECT bez `FOR UPDATE`; pôvodný Location lock zostáva v transakcii. Accuracy, future skew aj striktne `now < expiresAt` zostávajú zachované. Nevidno nové získavanie skoršieho row locku po Offers.

Offer čas naďalej pochádza z PostgreSQL `clock_timestamp()` (`AutomaticDispatchRepository.java:20`); V32 zachováva presných 15 sekúnd a deferred commit-time response guard. **GPS záruka opravy je pri finálnej aplikačnej validácii, nie až pri commit-e.** Vyššie sú zdrojové závery; v tomto behu nepreukazujú runtime rollback, lock ordering, replay ani DB constraint enforcement.

## 5. A-01 scenáre a pripravené assertions

Udržiavaný test `gpsFreshnessIsRevalidatedAfterRealOfferLockWait` na riadku 142 obsahuje tri parametre -1/0/+1 ms voči GPS expiry. Používa skutočný HTTP ACCEPT, Spring službu, runtime JDBC spojenie držiace Offer `FOR UPDATE` a `pg_blocking_pids` synchronizáciu. Test obnovuje reálnu implementáciu offer hodín namiesto fixture stubu. Riadený JVM Clock posúva iba GPS policy čas; DB deadline sa kontroluje cez `clock_timestamp()<expires_at` pred uvoľnením locku aj po HTTP odpovedi.

| Scenár | Požadované DB/HTTP assertions v zdroji | Nový výsledok |
|---|---|---|
| Fresh, -1 ms | HTTP 200; ASSIGNED; jedna matching ACTIVE reservation; offer/booking audity; rovnaký replay po GPS expiry | NOT_RUN |
| Equality, 0 ms | HTTP 409/CANDIDATE_NOT_ELIGIBLE; SEARCHING; nulová reservation; OFFERED; žiadny ACCEPTED/ASSIGN audit | NOT_RUN |
| Stale, +1 ms | Rovnaké odmietnutie a nulové assignment side effects | NOT_RUN |

Žiadne lock wait, commit/rollback alebo výsledné DB riadky sa v tejto úlohe nepozorovali. Opakované isolated executions: **0**; timing stabilita zostáva neoverená.

## 6. Cielený a plný gate — presné počty

| Gate | Stav | Vykonané test cases |
|---|---|---:|
| A-01, tri parametrizované scenáre a opakovania | NOT_RUN — Docker preflight zlyhal | 0 |
| DispatchAcceptanceIntegrationTest | NOT_RUN | 0 |
| DriverLocationIntegrationTest | NOT_RUN | 0 |
| AutomaticOrchestrationIntegrationTest | NOT_RUN | 0 |
| BookingStateIntegrationTest | NOT_RUN | 0 |
| RideCompletionIntegrationTest | NOT_RUN | 0 |
| AutomaticDispatchMultiJvmIntegrationTest | NOT_RUN | 0 |
| `mvnw.cmd --batch-mode --no-transfer-progress verify` | NOT_RUN — cielený gate neprešiel preflightom | 0 |

**Nové vykonané testy: 0; PASS 0, failures 0, test errors 0, JUnit skipped 0.** NOT_RUN neznamená PASS ani JUnit skipped. Jediné vykonané zlyhanie je infraštruktúrny preflight (exit 1), nie failing aplikácia/test. Maven BUILD SUCCESS/FAILURE a trvanie suite: N/A, Maven sa nespustil. Nebola nová kompilácia ani JVM náhrada za DB overenie.

Predošlých 66 PASS a historických 1 881 backend PASS zostávajú výsledkami svojich pôvodných behov. K dnešnému počtu sa nepripočítavajú a nemožno s nimi vyhlásiť uzavretie DB gate alebo porovnať nový full-suite počet. Nebol preukázaný nový produkčný/testový defect; nedostupný engine je environmentálny blocker.

## 7. Bezpečnosť, inventár a ďalší krok

Nevznikol žiadny Testcontainers resource: nebol spustený Maven, Java test runner ani container create/start. Nebolo DB spojenie alebo SQL, Compose down, prune, odstránenie volume, reset, deploy, commit, push ani zmena stagingu. Chránené `taxido_demo_local`, `taxido-persistent-demo-data`, `TAXIDO_API_37`, Android/Web WIP, Google integrácie a ScandiTrack neboli týmto postupom použité alebo menené. Ich live integrita nebola meraná: pri nedostupnom engine nemožno nezávisle potvrdiť obsah perzistentného volume. Potvrdzuje sa neprítomnosť zásahu tejto úlohy, nie nový audit dát.

Jediný nový neignorovaný súbor je `docs/architecture/dispatch-gps-db-verify-02.md`. Nové ignorované artefakty sú výhradne v `backend/target/dispatch-gps-db-verify-02/`: `baseline-files.json`, `baseline-status.txt`, `docker-preflight.log`, `diff-check.log`. Žiadny produkčný/testový zdroj, migrácia, pricing alebo existujúci report sa nemenil. Záverečná kontrola porovnáva všetkých 3 296 pôvodných položiek s manifestom a `git diff --check`; staging zostáva prázdny.

**Documentation impact:** nový výslovne vyžiadaný EVIDENCE report; bez zmeny autority, produktovej recovery politiky alebo deklarácie readiness. Zostáva vykonať tri DB scenáre opakovane, celý požadovaný cielený gate a až po jeho úspechu full Maven verify, keď bude dostupný funkčný Linux Docker Engine a potvrdená isolated infraštruktúra.

## 8. Obnovené overenie po sprístupnení Dockeru

### Baseline, izolácia a nástroje

Obnovený beh: 2026-11-08, Europe/Bratislava, vetva `dev`, skutočný testovaný HEAD `c2c4ccda76cf21177135a0f0d7379deb33a449d5` **s dirty WIP**. PR head/base N/A, bez PR merge checkoutu. Vstupný stav 129 modifikovaných, 16 odstránených a 39 untracked položiek; prázdny staging. Produkčné a testové zdroje sa počas overenia nemenili.

Manifest všetkých 3 297 pôvodných tracked/neignorovaných položiek je `backend/target/dispatch-gps-db-resume-02/baseline.json`, SHA-256 `83140C68A79FDCE2AF97B73FD01D1C5021662140278713DDAF4E1835C0EAE368`. Obsah DispatchService a acceptance testu naďalej zodpovedá SHA-256 uvedeným v sekcii 1 a reporte opravy. Testovalo sa štandardným Maven classpath aktuálneho checkoutu, bez pridania tried zo starých ignored probe adresárov.

Preflight `docker version --format 'Client={{.Client.Version}} Server={{.Server.Version}} OS={{.Server.Os}}'` vrátil Client/Server **29.9.2**, OS **linux**. `docker info --format 'OSType={{.OSType}}'` potvrdil linux. `docker ps -a` uspel. Nasledujúce úspešné štarty a behy potvrdzujú aj reálnu kompatibilitu Testcontainers, nie iba CLI dostupnosť.

Testy vytvárali nové kontajnery cez existujúci PostgisTestContainer s pinned PostGIS 17/3.6 image a vlastným bootstrapom. Acceptance používa vlastný `taxido_dispatch_test`, náhodné credentials, dynamický mapped port a JDBC URL z práve vytvoreného kontajnera. Runtime a blocking connection používajú `taxido_app`, Flyway `taxido_migration`. Multi-JVM peers používajú rovnakú novú isolated DB svojho fixture; nové Mailpit/provider fixtures zostávajú syntetické. Žiadny `withReuse`, bind persistent demo volume alebo pripojenie k existujúcemu DB kontajneru sa nepridávali. `D1LoopbackContainers` upravuje iba create príkazy nových kontajnerov. Ryuk upratuje resources svojich testových sessions.

Pri full verify má BackendDemoIntegrationTest DB s rovnakým textovým názvom `taxido_demo_local`, ale **v inom, novom disposable kontajneri** s náhodnými credentials a dynamickým portom. Zdroj bol skontrolovaný pred spustením: nevzťahuje sa na chránenú persistent DB/volume. Podobne provisioning fixture vytvára vlastný PostGIS a Mailpit. Flyway Maven profil nie je naviazaný na verify; testy používajú svoje datasource a lokálne provider overrides. Nespúšťal sa persistent demo launcher, Compose ani live provider gate.

### Prvý pokus a environmentálna korekcia

Prvý príkaz bez doplnkového JVM nastavenia skončil pred DB scenármi: `ExceptionInInitializerError` v `OsrmMock`, následne `IOException: Unable to establish loopback connection`, príčina `SocketException: Invalid argument: connect` v JDK UnixDomainSockets/PipeImpl. Maven vykázal **1 suite-initialization error, 0 failures, 0 skipped, BUILD FAILURE**, 2.986 s; nie tri vykonané GPS scenáre. Evidencia: `gps-1.log`, `gps-1.xml`.

Lokálny JDK 21 `lib/src.zip`, trieda `UnixDomainSocketsUtil`, potvrdil procesový override `jdk.net.unixdomain.tmpdir`. S krátkou ASCII cestou **C:/Windows/Temp** startup aj všetky ďalšie behy prešli. Presná hlbšia príčina natívnej chyby defaultnej cesty sa samostatne nedokazovala. Nešlo o eligibility/DB assertion failure a neurobila sa produkčná oprava, zmena assertions, predĺženie TTL, lock timeoutu ani retry politika testov.

### Reálne A-01 DB scenáre — dva samostatné behy

Z `backend/`, dvakrát v samostatnom Maven/JVM/container lifecycle:

```powershell
.\mvnw.cmd --batch-mode --no-transfer-progress '-DargLine=-Djdk.net.unixdomain.tmpdir=C:/Windows/Temp' '-Dtest=DispatchAcceptanceIntegrationTest#gpsFreshnessIsRevalidatedAfterRealOfferLockWait' test
```

| Beh | Tests | PASS | Failures | Errors | Skipped | Maven trvanie |
|---|---:|---:|---:|---:|---:|---|
| gps-2 | 3 | 3 | 0 | 0 | 0 | 27.483 s |
| gps-3 | 3 | 3 | 0 | 0 | 0 | 27.499 s |

Oba BUILD SUCCESS, exit 0. Zachované `gps-2.log/xml` a `gps-3.log/xml` v resume adresári. A-01 bol následne vykonaný aj v targeted a full gate: celkom **4 úspešné vykonania každého z troch parametrov, 12/12 PASS**. V tomto ohraničenom rozsahu sa timing nestabilita neprejavila; nejde o neobmedzený stress test.

Konkrétna vykonaná transakčná evidencia vychádza z úspešných assertions udržiavaného testu:

- Reálny Spring HTTP ACCEPT vstúpil do produkčnej transakcie. Samostatné runtime JDBC spojenie držalo Offer `FOR UPDATE`; `pg_blocking_pids` potvrdilo reálne čakanie ACCEPT pred zmenou GPS Clock. Blocking transakcia sa ukončila rollbackom a uvoľnila lock.
- GPS Clock sa riadene posunul na expiry -1/0/+1 ms. Offer hodiny boli v teste obnovené na reálny `clock_timestamp()` a assertions pred uvoľnením aj po odpovedi potvrdili stále platný 15-sekundový offer deadline. Odmietnutie tak nebolo spôsobené expiry ponuky.
- **-1 ms:** HTTP 200, Booking ASSIGNED, presne jedna matching ACTIVE reservation, ACCEPTED offer a príslušné audity/identifikátory. Ďalší ACCEPT po GPS expiry vrátil rovnaký response receipt bez ďalšej rezervácie alebo assignmentu.
- **0 a +1 ms:** HTTP 409/CANDIDATE_NOT_ELIGIBLE, Booking SEARCHING, 0 reservation, Offer stále OFFERED, jediný pôvodný offer creation audit, žiadny ACCEPTED audit a žiadny Booking ASSIGN audit. Nezostal commitnutý čiastočný assignment.
- Nová kontrola naďalej prichádza po Offers a používa neblokujúci SELECT pôvodnej uzamknutej polohy. Platnosť GPS sa garantuje pri finálnej aplikačnej validácii, **nie až pri commit-e**. Nedotknutý V32 commit-time offer guard sa vykonal aj v orchestrátorovej suite.

### Cielený PostgreSQL gate

Procesové nastavenie zdedili aj child JVMs; nejde o globálnu konfiguráciu stroja:

```powershell
$env:JAVA_TOOL_OPTIONS=($env:JAVA_TOOL_OPTIONS+' -Djdk.net.unixdomain.tmpdir=C:/Windows/Temp').Trim()
.\mvnw.cmd --batch-mode --no-transfer-progress '-Dtest=DispatchAcceptanceIntegrationTest,DriverLocationIntegrationTest,AutomaticOrchestrationIntegrationTest,BookingStateIntegrationTest,RideCompletionIntegrationTest,AutomaticDispatchMultiJvmIntegrationTest' test
```

| Suite | PASS | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| DispatchAcceptanceIntegrationTest | 76 | 0 | 0 | 0 |
| DriverLocationIntegrationTest | 38 | 0 | 0 | 0 |
| AutomaticOrchestrationIntegrationTest | 14 | 0 | 0 | 0 |
| BookingStateIntegrationTest | 43 | 0 | 0 | 0 |
| RideCompletionIntegrationTest | 93 | 0 | 0 | 0 |
| AutomaticDispatchMultiJvmIntegrationTest | 4 | 0 | 0 | 0 |
| **Spolu** | **268** | **0** | **0** | **0** |

BUILD SUCCESS, exit 0, **05:25 min**. `targeted.log` a šesť XML v `targeted-reports/` zachovávajú výsledky pred ich opätovným vykonaním vo full suite. Pokryté sú existujúce acceptance atomicity/rollback/retry/resource uniqueness a lock-order scenáre, GPS policy, search terminal transitions, completion release/history, reálny offer commit deadline, multi-JVM crash/pending-offer recovery a fencing. Assertions sa nemenili.

### Full backend verify

Až po úspechu targeted gate, s rovnakým procesovým JAVA_TOOL_OPTIONS:

```powershell
.\mvnw.cmd --batch-mode --no-transfer-progress verify
```

**BUILD SUCCESS, exit 0; 1 894 test cases: 1 893 PASS, 0 failures, 0 errors, 1 skipped. Trvanie 18:07 min; dokončené 2026-11-08 04:10:51 Europe/Bratislava.** Prešiel aj JAR packaging/repackage. `verify.log`, XML v `verify-reports/` a `verify-results.json` zachovávajú skutočné výsledky; JSON bol zostavený iba pre suites uvedené ako Running v tomto behu, aby sa nezapočítali staré XML.

Jediný skipped test je `GeographicDatabaseBenchmarkTest.compareDiscoveryAndAcceptedGpsWrites`: existujúci opt-in vyžaduje `TAXIDO_GEO_BENCHMARK`, ktorý nie je nastavený. Nebol novo vypnutý a nie je potrebným A-01 correctness gate. Historický baseline 1 881 PASS sa nepočíta ako nový beh: dnešných **1 893 PASS je o 12 viac**, čo zodpovedá 9 novým JVM prípadom a 3 DB parametrom. Full gate zahŕňal pricing, Flyway/upgrade a modulové kontroly aj syntetické CASH/CARD lifecycle, bez deklarácie produkčnej pripravenosti.

Úvodný environmentálny suite error zostáva zaznamenaný oddelene; úspešné finálne gate počty ho nezamlčujú ani neklasifikujú ako nevyriešený aplikačný defect.

### Bezpečnosť, zdrojový diff a inventár obnovenia

Pred/po snapshoty všetkých pôvodných kontajnerov porovnali ID, name, status, StartedAt, RestartCount a Mounts: **0 rozdielov**. Žiadny pôvodný volume ani network nezmizol. To zahŕňa supabase IKEA, portfolio, asp_net_bakalarka, buildx aj pôvodné TAXIDO demo kontajnery; demo Postgres zostal v pôvodnom zastavenom stave. Protected volume nebol pripojený k testom. DB obsah sa priamo nečítal ani nehashoval; deklaruje sa neprítomnosť zásahu a nezmenené resource metadata, nie nový audit interných dát.

Logy zaznamenali **97 nových testových container ID**; pri záverečnej kontrole nezostal žiadny z týchto kontajnerov. Cleanup vykonali iba vlastné Testcontainers lifecycle/Ryuk sessions. Nebol ručný stop/rm/restart/prune/Compose down ani zásah do existujúcich resources. Emulator, Google integrácie a ScandiTrack sa nemenili.

Jedinou úmyselnou neignorovanou zmenou obnovenia je aktualizácia tohto reportu. Manifest sa porovnáva s pôvodnými 3 297 položkami; produkčný kód, testy, migrácie, pricing, Android/Web WIP aj pôvodné deletions zostávajú zachované. Staging prázdny; bez commit/push/deploy. `git diff --check` je súčasťou záverečnej kontroly.

Nové lokálne ignorované výstupy sú pod `backend/target/dispatch-gps-db-resume-02/`: vstupný manifest/status, containers/volumes/networks before/after snapshoty, created-container-ids, tri GPS log/XML páry vrátane prvého pokusu (gps-1, gps-2, gps-3), targeted log a šesť XML, verify log/XML/JSON a diff-check log. Štandardné Maven classes/resources/surefire/JAR výstupy boli regenerované. Raw XML/logy zostávajú lokálne; tento report nepublikuje credentials, session tokens alebo PII.

**Documentation impact:** aktualizovaná existujúca EVIDENCE cesta, pôvodná blokovaná evidencia zachovaná. A-01 PostgreSQL verification gap je uzavretý v uvedenom lokálnom rozsahu. Zostáva opt-in benchmark, live/device/deployment/release gates a oddelená recovery politika; tento výsledok ich neaktivuje ani nenahrádza.
