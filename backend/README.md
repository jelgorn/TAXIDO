# TAXIDO 1.0 – backend

Spring Boot 4.1.2 modulárny monolit na Java 21 s PostgreSQL/PostGIS. Architektúru, moduly a API hranice
opisuje [backend architektúra](../docs/architecture/backend.md), dáta [dátový model](../docs/architecture/data-model.md),
stav a gates [STATUS](../docs/STATUS.md). Schému a oprávnenia určujú migrácie v
`src/main/resources/db/migration/`; existujúce migrácie sa neprepisujú.

Rýchly lokálny štart celého stacku je `dev.ps1` v koreni, izolované demo `demo/Run-Demo.ps1`
([návod](../docs/demo/README.md)).

## Požiadavky

- JDK 21 (`JAVA_HOME` musí smerovať na JDK, nie JRE).
- Docker Desktop s Linux containers, spustený engine a Docker Compose v2.
- Windows PowerShell; príklady generovania hesiel nižšie vyžadujú PowerShell 7.
- Internet pri prvom stiahnutí Maven/závislostí a Docker image.

Maven nemusí byť globálne nainštalovaný. Wrapper 3.3.4 stiahne Maven **3.9.12** z Maven Central.
Compose a Testcontainers používajú PostgreSQL **17.11** s **PostGIS 3.6.4**, pripnuté digestom.
Lokálny e-mailový sink je **Mailpit 1.32.0**, bez SMTP forwarding/relay konfigurácie.
Verzie Spring/Hibernate/Flyway/JDBC/JUnit/Testcontainers spravuje Boot parent; neprepisovať ich jednotlivo.
Boot 4 používa `spring-boot-starter-webmvc` a `spring-boot-starter-flyway`;
[oficiálna dokumentácia buildov a starterov](https://docs.spring.io/spring-boot/reference/using/build-systems.html).

Všetky nasledujúce príkazy spúšťajte z backendu vlastného checkoutu; `<repo>` nahraďte jeho skutočnou cestou:

```powershell
Set-Location -LiteralPath '<repo>\backend'
java -version
.\mvnw.cmd --version
docker version
docker compose version
```

## Lokálna konfigurácia bez tajomstiev v Gite

`.env.example` obsahuje iba príklad a prázdne heslá. `.env` je ignorovaný Gitom.
Vytvorte ho raz s tromi odlišnými náhodnými lokálnymi heslami; príkaz existujúci súbor neprepíše:

```powershell
if (Test-Path -LiteralPath .env) { throw '.env už existuje; zachovajte jeho hodnoty.' }
$taxidoEnv = Get-Content -LiteralPath .env.example -Raw
foreach ($key in @('TAXIDO_DB_ADMIN_PASSWORD', 'TAXIDO_DB_MIGRATION_PASSWORD', 'TAXIDO_DB_APP_PASSWORD')) {
    $randomPassword = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
    $taxidoEnv = $taxidoEnv.Replace("$key=", "$key=$randomPassword")
}
[IO.File]::WriteAllText((Join-Path (Get-Location).Path '.env'), $taxidoEnv, [Text.UTF8Encoding]::new($false))
Remove-Variable taxidoEnv, randomPassword
```

Lokálne predvolené hodnoty: DB `taxido_local`, port **55432**, HTTP **8081**.
DB port aj HTTP bindujú iba `127.0.0.1`. Compose má projekt `taxido10-local`
a vlastný volume `taxido10-local-postgres-data`; nepoužíva volumes iných projektov.
Pri kolízii zmeňte `TAXIDO_DB_PORT` alebo `TAXIDO_HTTP_PORT` v `.env`.
Heslá neukladajte do príkazových argumentov ani do commitov.
Mailpit SMTP binduje `127.0.0.1:11025`, web UI `127.0.0.1:18025`;
voliteľné premenné `TAXIDO_SMTP_PORT` a `TAXIDO_MAILPIT_HTTP_PORT` sú v novej šablóne.
Existujúci `.env` netreba prepisovať: pri chýbajúcich Mailpit portoch sa použijú tieto defaulty.

Compose načíta `.env`; Java a Maven ho automaticky nečítajú. V aktuálnom PowerShell okne načítajte hodnoty
do lokálnej mapy (príklad používa jednoduchý neúvodzovkovaný formát z `.env.example`):

```powershell
$taxidoConfig = ConvertFrom-StringData (Get-Content -LiteralPath .env -Raw)
$env:TAXIDO_DB_NAME = $taxidoConfig.TAXIDO_DB_NAME
$env:TAXIDO_DB_PORT = $taxidoConfig.TAXIDO_DB_PORT
```

## Spustenie PostgreSQL a bootstrap DB rolí

```powershell
docker compose --env-file .env config --quiet
docker compose --env-file .env up -d --wait
docker compose --env-file .env ps
```

Na prázdnom volume oficiálny image spustí `docker/postgres/00-bootstrap.sh` a jeho `bootstrap.sql`.
SQL načíta heslá z prostredia cez psql `\getenv`, nevkladá ich do zdrojov. Bootstrap vytvorí:

| Účet | Použitie a oprávnenia |
|---|---|
| `taxido_bootstrap` | Lokálny vlastník DB/superuser pre inicializáciu image. Nepoužíva ho backend ani Flyway |
| `taxido_migration` | Vlastník schémy/tabuliek, DDL pre Flyway; SET členstvo izolovaného function ownera s INHERIT FALSE. Bez superuser/CREATEROLE |
| `taxido_app` | CONNECT/USAGE, metadata SELECT, konkrétne column INSERT/UPDATE/cleanup; roly iba cez dve úzke funkcie. Bez ADMIN provisioning |
| `taxido_role_writer` | NOLOGIN vlastník troch V20 funkcií; len obmedzené Account read/lock, role SELECT/INSERT a grant-audit INSERT. Runtime/provisioning nie sú členmi |
| `taxido_admin_provisioner` | NOLOGIN privilege group pre oddelený operátor login; iba EXECUTE first-local-ADMIN funkcie, bez priameho role/audit DML |

PUBLIC nemá DB CREATE/TEMP ani práva k schéme public. Aplikačný účet nie je vlastníkom tabuliek,
nemá DDL, TRUNCATE ani prístup k `flyway_schema_history`. Každá ďalšia migrácia musí udeliť iba
konkrétne potrebné runtime práva; nie sú nastavené plošné default grants na nové tabuľky.
V2 povoľuje iba SELECT/INSERT pre credentials a account_role, SELECT/INSERT/UPDATE pre account
a CRUD pre sessions, challenges a rate limits vrátane ich retenčného jobu. Role registrácie je serverová
konštanta CUSTOMER. V20 odoberá priame role/grant-audit INSERT, table-wide Identity UPDATE a metadata DML;
aktuálna presná matica je v F04 reporte. Nový bootstrap pridáva dve NOLOGIN group roly.
V4 pridáva iba stĺpcové UPDATE(password_hash) pre credentials a konkrétne DML pre reset/notice tabuľky.
Zmena account_id credentials ani UPDATE role tým nie sú povolené.
V5 pre customer_profile povoľuje SELECT/INSERT a UPDATE iba profilových polí/updated_at,
bez DELETE a bez UPDATE id/account_id/created_at. Vlastníkom tabuľky zostáva migration účet.
V6 pre Drivers/Vehicles/Assignment pridáva SELECT/INSERT a iba potrebné column UPDATE pre stav/audit
alebo uzatvorenie assignmentu. Žiadne runtime DELETE, DDL ani prepisovanie identity/histórie priradenia.
V7 pridáva REJECTED a tri trvalé auditné tabuľky s runtime SELECT/INSERT, bez UPDATE/DELETE.
V8 pridáva Fleet, membership a driver/vehicle affiliations: SELECT/INSERT, iba konkrétne stavové/end UPDATE.
Fleet modul je odstránený, tieto tabuľky aplikácia už nepoužíva. Fleet audit má iba SELECT/INSERT. Žiadny runtime DELETE, DDL ani prístup k Flyway histórii.
V9 pridáva Pricing: quotes SELECT/INSERT bez UPDATE/DELETE; tarifné parametre sú nemenné,
runtime môže aktualizovať iba lifecycle a actor/timestamps aktivácie/retirement.
V10 pridáva Booking/stops/creation audit/idempotency: iba SELECT/INSERT, bez UPDATE/DELETE.
Snapshoty a história sú nemenné; Pricing quote sa pri spotrebe neaktualizuje.
V11 pridáva iba UPDATE(status) na Booking, nullable search_deadline bez historického backfillu
a CUSTOMER/SYSTEM klasifikáciu append-only auditu. Ostatné Booking stĺpce zostávajú bez UPDATE.
V12 pridáva DispatchOffer/audit, runtime SELECT/INSERT a iba status/response/closure/reason/last-check UPDATE na Offer.
V13 pridáva rezervácie iba so SELECT/INSERT a rozširuje ACCEPTED/ASSIGNED audit; nevzniká runtime release právo.
V14 pridáva arrived_at a ARRIVE/DRIVER_ARRIVED audit, iba UPDATE(arrived_at); kapacitné práva sa nemenia.
V15 pridáva started_at, časové CHECK, START/DRIVER_STARTED_RIDE audit a iba UPDATE(started_at).
V16 pridáva completed_at, capacity release, release_reason a audit, commit-time FK a úzke stĺpcové UPDATE práva. V1–V15 sa nemenia.
V17 pridáva aborted_at, ADMIN ABORT rozhodnutie s idempotency hashmi, RIDE_ABORTED a rozšírený release graf; nový grant iba UPDATE(aborted_at). V1–V16 sa nemenia.
Identita, assignment, route preview a TTL sú nemenné; audit má iba SELECT/INSERT, bez mazania histórie.

Inicializačné skripty image bežia **iba na prázdnom volume**. Zmena hesiel v `.env` pri existujúcom
volume nemení DB roly. Nepoužívajte zmazanie volume ako bežný spôsob opravy hesla. Pri chybe inicializácie
skontrolujte `docker compose --env-file .env logs postgres`; neprepisujte roly v databázach iných projektov.

## Samostatné Flyway migrácie

Maven profil `migration` konfiguruje iba explicitné Flyway plugin goals. Nie je to Spring profil,
nespustí webový server a nepripája migrácie k `verify` ani k bežnému štartu aplikácie.
URL tohto lokálneho profilu je vždy `127.0.0.1`, z DB portu a názvu načítaných vyššie.

```powershell
$env:TAXIDO_DB_MIGRATION_PASSWORD = $taxidoConfig.TAXIDO_DB_MIGRATION_PASSWORD
try {
    .\mvnw.cmd -B -ntp -Pmigration flyway:migrate flyway:validate
    if ($LASTEXITCODE -ne 0) { throw 'Migrácia alebo validácia zlyhala.' }
} finally {
    Remove-Item Env:TAXIDO_DB_MIGRATION_PASSWORD -ErrorAction SilentlyContinue
}
```

V1 vytvorí iba `taxido.application_metadata` a riadok `bootstrap.version=1`.
V2 pridá šesť Identity tabuliek. V3 pridá refresh family/credentials a väzbu access session na family.
V4 pridá password-reset challenge a trvalý job bezpečnostného oznámenia.
V5 pridá Customer profil. V1–V4 zostali nezmenené; rovnaký príkaz aktualizuje existujúcu staršiu lokálnu DB.
V6 pridá Driver, Vehicle a históriu priradení; V7 pridá onboarding/administration audit a REJECTED.
V8 pridá organizácie, scoped členstvá, príslušnosť vodičov/vozidiel a audit. V1–V7 zostali zachované.
V9 pridá immutable tarifné verzie a quote snapshoty. V1–V8 zostali zachované.
V10 pridá Booking, stops, creation audit a technickú idempotency evidenciu. V1–V9 zostali zachované.
V11 pridá search deadline, audit prechodov CANCEL/EXPIRE a úzke status UPDATE právo. V1–V10 sa nemenia.
V12 pridá adresné Dispatch ponuky a audit. V13 pridá kapacitnú rezerváciu a acceptance/audit constraints.
V14 pridá serverový arrival čas a audit. V15 pridá started_at a START audit.
V16 pridá completed_at a transakčne previazaný kapacitný release/audity.
V17 pridá administratívny ABORTED a rozhodnutie/release/idempotency. V1–V16 zostali zachované.
V18 pridá Booking lifecycle guard a deferred kontroly kapacitných/auditných receipts; V1–V17 sa nemenia.
V19 pridá immutable closure guardy pre assignment, tri Fleet intervaly a terminálne Offers; V1–V18 sa nemenia.
V20 zúži runtime práva a oddelí ADMIN provisioning; V1–V19 sa nemenia.
Pred runtime štartom aplikujte
celý potrebný migration reťazec samostatne; automatický runtime Flyway sa nezapína.
Flyway vytvorí aj svoju technickú históriu. Opakovaný príkaz migrovania nič nepridá;
kontroluje sa checksum. Aplikované SQL neupravujte, pridávajte ďalšie verzie.
`clean` je vypnutý, automatický baseline sa nepoužíva.

## Spustenie backendu runtime účtom

Backend potrebuje iba aplikačné heslo. Admin ani migračné heslo sa do jeho prostredia neposielajú:

```powershell
$env:TAXIDO_DB_APP_PASSWORD = $taxidoConfig.TAXIDO_DB_APP_PASSWORD
$env:TAXIDO_HTTP_PORT = $taxidoConfig.TAXIDO_HTTP_PORT
$env:TAXIDO_SMTP_PORT = if ($taxidoConfig.TAXIDO_SMTP_PORT) { $taxidoConfig.TAXIDO_SMTP_PORT } else { '11025' }
Remove-Item Env:TAXIDO_DB_ADMIN_PASSWORD, Env:TAXIDO_DB_MIGRATION_PASSWORD -ErrorAction SilentlyContinue
.\mvnw.cmd spring-boot:run '-Dspring-boot.run.profiles=local'
```

Alternatívne po úspešnom `verify`:

```powershell
java -jar target/taxido-backend-0.1.0-SNAPSHOT.jar --spring.profiles.active=local
```

`application.yaml` má `flyway.enabled=false`, SQL init vypnutý a Hibernate `ddl-auto=validate`.
Technická JPA entita umožní overiť, že V1 tabuľka existuje; nevystavuje API ani repository.
Pri chýbajúcej V1 tabuľke štart zlyhá, runtime nič nevytvára. V2 až V4 sú nevyhnutné pre Identity;
Identity JDBC model nemá duplicitné JPA entity. Customers je JPA agregát a jeho V5 schému validuje aj Hibernate;
všetky migrácie/validate vykonajte pred spustením backendu. Runtime žiadnu tabuľku nevytvára.
Rovnako sa validujú nové JPA agregáty Drivers/Vehicles z V6; starší Compose DB volume treba aktualizovať
explicitným migrate/validate krokom, nie runtime automatickým vytváraním tabuliek.
Základný profil nemá default DB URL: bez `local` treba explicitné `TAXIDO_DB_URL` a aplikačné heslo.
Žiadny profil nemá legacy ani produkčné adresy.

V inom PowerShell okne overte HTTP, podľa zvoleného portu:

```powershell
Invoke-RestMethod -Uri 'http://127.0.0.1:8081/actuator/health'
curl.exe -i 'http://127.0.0.1:8081/api/v1/bookings'
curl.exe -i 'http://127.0.0.1:8081/actuator/env'
```

Health vracia iba `{"status":"UP"}`. Neexistujúce doménové API aj interné management cesty
vracajú anonymnému GET **401**, bez login redirectu. Management vystavuje len health.
Form login, HTTP Basic a vstavaný Spring logout sú vypnuté, predvolený používateľ je vypnutý.
Security filter nepoužíva HttpSession; vlastné serverové sessions sú v PostgreSQL.
CSRF výnimku majú explicitné mobilné register/verify-email/verification/resend/login/logout/refresh a password-reset/request/confirm cesty
a požiadavky s úspešne overeným Bearer tokenom.
Cookie transport má samostatný security chain bez týchto výnimiek. Samotná Authorization hlavička
CSRF nevypína; kombinácia session cookie a Authorization sa odmieta pred vykonaním operácie.


## Prvý ADMIN

Pred V20 na existujúcej V19 DB explicitne pripravte NOLOGIN roly ako bootstrap owner (nové volume ich už má):

```powershell
docker compose --env-file .env exec -T postgres psql -X -v ON_ERROR_STOP=1 -U taxido_bootstrap `
    -d $($taxidoConfig.TAXIDO_DB_NAME) "--set=db_name=$($taxidoConfig.TAXIDO_DB_NAME)" -f /opt/taxido/prepare-v20-roles.sql
```

Pri staršom bežiacom kontajneri najprv cez aktuálny Compose sprístupnite nový read-only mount skriptu;
volume zachovajte. Potom samostatne migrate/validate V1–V20. Príprava skupín nevytvára operátor login ani ADMIN.
V samostatnom interaktívnom psql ako bootstrap owner vytvorte dedikovaný lokálny LOGIN a nastavte heslo
cez maskovaný prompt (nepíšte heslo do SQL histórie alebo repozitára):

```sql
CREATE ROLE taxido_local_provisioner LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
GRANT taxido_admin_provisioner TO taxido_local_provisioner WITH ADMIN FALSE;
\password taxido_local_provisioner
```

Zaregistrujte účet a overte email cez lokálny Mailpit. Po úspešnom verify spustite nástroj z oddeleného
operátorského PowerShell okna. Nepoužívajte app/migration heslo a neposúvajte provisioning credentials
do backend procesu. Bezpečná šablóna je `admin-bootstrap.env.example`; skutočný `.admin-bootstrap.env` je ignorovaný Gitom.

```powershell
$env:TAXIDO_DB_NAME = $taxidoConfig.TAXIDO_DB_NAME
$env:TAXIDO_DB_PORT = $taxidoConfig.TAXIDO_DB_PORT
$env:TAXIDO_ADMIN_PROVISIONING_USERNAME = 'taxido_local_provisioner'
$taxidoProvisionSecret = Read-Host 'Heslo dedikovaného provisioning loginu' -AsSecureString
$env:TAXIDO_ADMIN_PROVISIONING_PASSWORD = [System.Net.NetworkCredential]::new('', $taxidoProvisionSecret).Password
$env:TAXIDO_LOCAL_ADMIN_EMAIL = Read-Host 'Email existujúceho overeného lokálneho účtu'
$env:TAXIDO_LOCAL_ADMIN_BOOTSTRAP = 'confirm-local-initial-admin'
try {
    java '-Dloader.main=eu.taxido.backend.identity.infrastructure.LocalAdminBootstrap' `
        -cp target/taxido-backend-0.1.0-SNAPSHOT.jar org.springframework.boot.loader.launch.PropertiesLauncher
    if ($LASTEXITCODE -ne 0) { throw 'Bootstrap odmietnutý; skontrolujte lokálne predpoklady.' }
} finally {
    Remove-Item Env:TAXIDO_ADMIN_PROVISIONING_USERNAME, Env:TAXIDO_ADMIN_PROVISIONING_PASSWORD, Env:TAXIDO_LOCAL_ADMIN_EMAIL, Env:TAXIDO_LOCAL_ADMIN_BOOTSTRAP -ErrorAction SilentlyContinue
    $taxidoProvisionSecret.Dispose()
}
```

Nástroj sa pripája výhradne na `127.0.0.1`, vyžaduje DB názov končiaci `_local`, platný port a explicitný
potvrdzovací flag. Ak je nastavené `TAXIDO_DB_URL`, odmietne sa; používajte samostatné lokálne prostredie.
Ak už existuje akákoľvek ADMIN rola, odmietne ďalšie povýšenie. PostgreSQL advisory lock serializuje aj dva
paralelné bootstrapy. Vznikne ADMIN role grant a audit LOCAL_BOOTSTRAP v jednej transakcii, bez nového
účtu/hesla, HTTP servera alebo Spring kontextu. ADMIN sa prihlasuje štandardným existujúcim loginom;
server číta aktuálne roly z DB pri overovaní session.
V20 rovnaké obmedzenia vynucuje aj DB funkcia podľa skutočného session_user a EXECUTE ACL. Runtime
credentials nestačia; ani provisioning login nemá priamy role INSERT alebo writer/migration členstvo.
Ide o lokálny operátorský nástroj; produkčný IAM provisioning/recovery zostáva samostatnou bránou.
Podrobnosti a otvorené rozhodnutia: Onboarding implementácia.


## Príprava lokálnej tarifnej sady

Google Routes používa celoštátnu sadu s nulovým `region_code`. PilotCoverage slúži historickému
regionálnemu generátoru. Overený ADMIN vytvorí a aktivuje štyri existujúce vývojové sadzby cez
Bearer alebo cookie a CSRF. Startup a Flyway konfiguráciu taríf nemenia.
[Offline DRAFT postup](../docs/architecture/pilot-pricing.md#celoštátna-sada-pre-lokálny-vývoj).

| Endpoint | Výsledok |
|---|---|
| POST `/api/v1/admin/pricing/tariffs` | Nový immutable DRAFT; 201 |
| POST `/api/v1/admin/pricing/tariffs/{id}/activate` | DRAFT → ACTIVE, 200; scope konflikt 409 |
| POST `/api/v1/admin/pricing/tariffs/{id}/retire` | ACTIVE → RETIRED, 200 |

Draft JSON: `versionNumber`, voliteľný `regionCode` (NULL = global default), `serviceType` TAXI,
`vehicleCategory`, `currency` EUR, `perKmNet`, `outsidePerKmNet`, `minimumNet`, `vatPercent`,
`validFrom`/`validUntil` ako ISO Instant. Žiadne reálne hodnoty sa automaticky nevkladajú.
Fee/minute/actor/status polia sa nesmú poslať; použije sa nezmenený V9 algoritmus a serverový aktér.
Pred aktiváciou treba schváliť cenové hodnoty/DPH a zhodu regionCode s pokrytím. Stará ACTIVE verzia
sa pred novou v rovnakom scope explicitne retire. Aktivácia nikdy neprepočítava staré quotes.
V9 uchováva created/activated/retired aktérov a časy; v etape 3A.1 nová migrácia nevznikla a V1–V9 zostali nezmenené.

HTTP request → routing → Pricing → PostgreSQL → GET scenár je testovaný s loopback GoogleRoutesMock,
nie verejným internetom. Cenové rozpory web/API a otázka zastávky mimo obce pri rovnakých koncových
obciach zostávajú produktové rozhodnutia; PriceCalculator sa nemenil. Podrobnosti a bezpečné uvedenie
do prevádzky: Routing report.


## Testy

```powershell
.\mvnw.cmd -B -ntp verify
```

Integračné testy používajú Testcontainers (Docker Desktop, Linux engine) a syntetických providerov;
nevolajú živé platené služby. CI opisuje [workflow](../docs/development/workflow.md).

## Windows: chyba Java NIO loopback socketu

Ak Tomcat alebo JDK HttpClient pri štarte hlási `Unable to establish loopback connection` /
`UnixDomainSockets.connect0: Invalid argument`, overte dočasný adresár JVM. V tomto pracovnom prostredí
pomohlo nasmerovať JDK socket súbory do existujúceho krátkeho adresára projektu:

```powershell
New-Item -ItemType Directory -Path target/nio -Force | Out-Null
$taxidoFs = New-Object -ComObject Scripting.FileSystemObject
$taxidoShortPath = $taxidoFs.GetFolder((Get-Location).Path).ShortPath
$env:JAVA_TOOL_OPTIONS = "-Djdk.net.unixdomain.tmpdir=$taxidoShortPath\target\nio"
.\mvnw.cmd -B -ntp verify
```

Rovnaké nastavenie platí pre nasledujúci lokálny štart `java -jar` / `spring-boot:run` v tomto okne.
Použite krátku zapisovateľnú cestu bez medzier; neprepisujte existujúce vlastné JAVA_TOOL_OPTIONS,
ak v nich máte potrebné iné prepínače. Ide o nastavenie aktuálneho procesu, nie globálnu zmenu JVM/OS.
Po skončení nového PowerShell okna nezostáva aktívne. Pozri [JDK 21 networking properties](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/net/doc-files/net-properties.html).

## Zastavenie a bežné chyby

Aktuálny DB kontrakt po stabilizácii F04 je **V20**. Práva a nový explicitný provisioning postup:
F04 report.
V20 overené 24. 10. 2026, 23:46 CEST: **BUILD SUCCESS, 1 353 testov, 0 failures/errors/skipped**
(1 263 pôvodných + 90 nových), 19/19 Hikari shutdownov, bez BindException alebo zvyšných testovacích zdrojov.

Pre upgrade V18 kópie na V19 zostáva [F03 read-only preflight SQL](../docs/migration/stabilization-f03-preflight.sql).
V19 zmrazí uzavreté intervaly a terminálne Offers bez zmeny prvého close, retry alebo grantov.
Podrobnosti: F03 report.
Úplný F03 verify 24. 10. 2026, 22:59 CEST: **BUILD SUCCESS, 1 263 testov, 0 failures/errors/skipped**
(1 166 pôvodných + 97 nových SQL scenárov). 19/19 Hikari shutdownov; bez BindException v tomto behu.
Pre starší upgrade na V18 zostáva [F02 preflight SQL](../docs/migration/stabilization-f02-preflight.sql).
STOP_MIGRATION znamená vyšetriť nekonzistentnú históriu; legacy NULL upozornenia sa automaticky
neopravujú. V18 pridáva deferred Booking/kapacita/audit kontroly a odmieta terminálnu reaktiváciu,
bez zmeny obchodných stavov, payment flow alebo V1–V17. Podrobnosti a výsledky overenia:
F02 report.
Úplný verify 24. 10. 2026, 22:01 CEST: **BUILD SUCCESS, 1 166 testov, 0 failures/errors/skipped**,
1 116 pôvodných + 50 nových SQL prípadov. 19/19 Hikari poolov uzavretých, bez zvyšných kontajnerov
alebo backend testovacích procesov. Predchádzajúci neúspešný beh s TCP BindException je uvedený v reporte.

Backend zastavte Ctrl+C v okne, kde beží. Lokálnu DB zastavte so zachovaním dát:

```powershell
docker compose --env-file .env stop
# Alebo odstráňte iba kontajner a sieť tohto projektu, volume zostane:
docker compose --env-file .env down
```

Nepoužívajte globálne Docker prune ani `down --volumes`, ak chcete uchovať lokálne dáta.
Testcontainers odstráni svoje dočasné kontajnery automaticky. Lokálny Compose volume ostáva aj po `down`.

- **Docker pipe/engine nedostupný:** spustite Docker Desktop, Linux engine a znovu `docker version`.
- **Port obsadený:** zmeňte príslušný port v `.env`, znovu načítajte mapu a premenné; Compose znovu vytvorí lokálny kontajner cez `up -d --wait`.
- **Chýbajúca premenná/heslo:** vyplňte `.env`; Compose má pri prázdnych heslách zámerne chybu. Java súbor `.env` sama nečíta.
- **Schema validation missing table:** najprv vykonajte migrácie migration účtom; nezapínajte Hibernate update/create.
- **Password authentication failed po zmene .env:** existujúci volume drží pôvodné roly a heslá; obnovte správne lokálne hodnoty alebo cielene riešte lokálnu rotáciu.
- **Flyway checksum mismatch:** obnovte pôvodné aplikované SQL a pridajte novú migráciu. Nerobte automatický repair histórie.
- **Neplatný Java release:** nastavte JAVA_HOME na JDK 21 a overte `.\mvnw.cmd --version`.
- **Prvý build pomalý:** wrapper, Maven a Testcontainers sťahujú závislosti/images; ďalší beh použije cache.

Zdrojové `.sh` a `mvnw` majú LF cez koreňový `.gitattributes`; Windows wrapper používa CRLF.
Žiadny príkaz v tomto README nevyžaduje legacy DB, produkčné API ani bankové/SMTP služby.

<a id="taxido-db-geo-01"></a>
<a id="postgis-only"></a>
## PostGIS a automatický dispatch

PostgreSQL 17 s PostGIS v schéme `taxido_geo` je povinný. Compose a Testcontainers používajú
rovnaký PostGIS image pripnutý digestom. Bootstrap owner provisionuje extension a roly.
Flyway beží explicitne ako `taxido_migration`. Spring sa pripája ako `taxido_app` a pri
chýbajúcej extension, tabuľke zón alebo platnom GiST indexe odmietne štart.

### Čisté lokálne prostredie

V lokálnom `.env` nastavte tri odlišné heslá a `TAXIDO_POSTGIS_DB_VOLUME` na nové, vyhradené
PostGIS volume. `compose.spatial.yaml` je jednorazová alternatíva s tmpfs a oddeleným projektom.
Pre ňu nastavte `TAXIDO_DB_NAME=taxido_spatial_isolated` a `TAXIDO_DB_PORT=55433` pre Maven.
Port musí byť voľný. Voliteľnú hodnotu `TAXIDO_SPATIAL_DB_PORT` zosúlaďte s JDBC portom.

```powershell
docker compose --env-file .env up -d --wait
.\mvnw.cmd -Pmigration flyway:migrate
.\mvnw.cmd -Pmigration flyway:validate
```

Maven číta DB premenné z prostredia procesu. Pred Flyway načítajte lokálnu konfiguráciu podľa
postupu vyššie a overte host, port, DB meno a rolu. Aktuálny staging kandidát cieli na V60.
V34/V35 nižšie opisujú historický PostGIS/dispatch upgrade, nie koniec dnešnej migračnej postupnosti.
Automatický worker a prevádzkové zóny majú default OFF. Reconciliation, expirácia a recovery
zostávajú súčasťou automatického workflow. Ponuka má presne 15 sekúnd podľa databázového času.

### Upgrade a rollback

Pre staging postupuj podľa [runbooku #66](../docs/operations/staging-database.md) s inventárom,
overenou obnovou a oddelenou schema údržbou. Kroky V34/V35 nižšie opisujú historický PostGIS prechod.

1. Zastavte zápisy a zaznamenajte core a prípadné optional Flyway histórie. Pred zásahom vytvorte
   chránený `pg_dump -Fc` a zálohu rolí. Overte obnovu na oddelenej DB vrátane počtov, histórie,
   vlastníctva, posledných GPS vzoriek, bookingov a auditov.
2. Pri prechode z Alpine použite logickú obnovu do nového PostGIS PGDATA. Originálne volume
   uchovajte na návrat k predošlému aplikačnému artefaktu. Bootstrap owner provisionuje PostGIS
   v cieľovej databáze pred V34. Overte prístup roly migration a oddelené runtime prihlasovanie.
3. Overte core a prítomné optional checksumy. Pre už aplikovanú spatial históriu použite iba
   `-Pmigration -Dtaxido.migration.location=db/spatial -Dtaxido.migration.table=flyway_spatial_schema_history flyway:validate`.
   Obdobne overte prítomnú H3 históriu pomocou `db/h3` a `flyway_h3_schema_history`. Historické
   migrácie ostávajú v repozitári na validáciu. Cieľom aktuálneho migrate je výlučne core history.
4. V33 zostáva historickým krokom. V34 vytvorí alebo preberie existujúci spatial model a odstráni
   H3 odvodenia. V35 zakáže nové manuálne ponuky a takeover pre runtime a odoberie zápis
   `aborted_at`. Historické záznamy zostávajú čitateľné. Použite údržbové okno pre DDL a index.
5. Zopakujte `flyway:validate` a `flyway:migrate` na overenej kópii. Druhý migrate má aplikovať
   nula migrácií. Skontrolujte PostGIS/GiST, oprávnenia, nemennosť dát a syntetické lifecycle testy.
   Riadený cutover vyžaduje samostatné schválenie. Demo launcher vyžaduje explicitný
   `TAXIDO_DEMO_POSTGIS_VOLUME` a DB pripravenú podľa požiadaviek konkrétneho launcheru;
   historická V35 DB sama nepotvrdzuje kompatibilitu s aktuálnym artefaktom.

Pri zlyhaní ponechajte zápisy pozastavené a najprv overte stav histórie. Rollback používa
kompatibilný predošlý artefakt a overenú databázu pred cutoverom. Zápisy po cutovere vyžadujú
samostatný plán obnovy. Žiadna aplikačná fallback stratégia ani spätné prepisovanie checksumov
nie sú podporované.

### Zóny a overenie

`TAXIDO_DISPATCH_ZONES_ENABLED=false` je predvolené. CUSTOMER a DRIVER hranice majú nezávislé
schválenie. Import cez `docker/postgres/import-operating-zone.sql` vytvára iba neaktívny DRAFT.
Syntetický návrh Bratislavy sa automaticky neimportuje. Nový rozsah vyžaduje schválený polygón,
`approval_reference`, aktívny riadok a výslovné zapnutie flagu.

```powershell
.\mvnw.cmd -B -ntp verify
$env:TAXIDO_GEO_BENCHMARK='yes'
.\mvnw.cmd -B -ntp '-Dtest=GeographicDatabaseBenchmarkTest' test
Remove-Item Env:TAXIDO_GEO_BENCHMARK
```

Benchmark používa izolovanú DB a syntetické údaje. Zapisuje `target/postgis-only-benchmark.json`.
Výsledky a rozsah overenia vlastní [STATUS](../docs/STATUS.md).


## Serverový Google usage budget

`taxido.google.usage.paid-calls-enabled` má default `false`. Provider-OFF nepotrebuje
Google kľúče ani finančné limity. FINOPS-01C pridáva PostgreSQL account admission pre Google
owned quote cez V49. Kľúče `taxido.google.usage.owned-quote.max-requests` a
`taxido.google.usage.owned-quote.window` majú predvolené hodnoty 5 a PT60S.
Izolované testy používajú loopback fixtures. `dev.ps1` spúšťa profil `local` na `127.0.0.1` a
povoľuje Routes a Matrix súčasne. Lokálny výpočet a dispatch používajú Google Cloud kvóty ako
primárnu ochranu spotreby. Vynechávajú databázový Google usage ledger, zdieľané kvóty a account
admission pre quote. Pred Matrix volaním stále platí kontrola aktuálneho stavu jazdy,
claim ownera, generácie a lease. Nasledujúci databázový kontrakt platí pre hosted usage policy.
[Lokálny postup](../docs/demo/README.md#lokálne-taxido-demo-s-google-api-a-gopay-sandbox)

Všetky repliky jedného logického rozpočtu potrebujú rovnakú zapisovateľnú PostgreSQL a
`taxido.google.usage.billing-scope`. Konfigurácia pre Routes obsahuje denný a mesačný limit
a dennú a mesačnú owned rezervu pod `taxido.google.usage.routes`. Matrix stropy elementov
sú pod `taxido.google.usage.matrix`. V produkčnej konfigurácii úložisko nepredpisuje žiadne
finančné hodnoty. PostgreSQL uloží politiku pri prvom úspešnom commite obdobia. Zmena limitov
v otvorenom období vyžaduje riadený postup zachovávajúci spotrebu. V50 povolí iba scope
pripnutý v DB a odmietne zmenu pripnutého scope.

Commitnutú rezerváciu po timeoute, neistom commite alebo páde automaticky nevraciame.
Rezervácie používajú UTC deň a pacifický mesiac. Po commite pred HTTP sa znovu kontroluje
aktuálny pacifický mesiac a pri Matrixe aj claim lease a deadline. Schválená retencia
je 90 uzavretých dní a 13 uzavretých mesiacov. Automatické mazanie od V48 nie je zavedené.
[Transakcie](../docs/architecture/backend.md) · [Overenie](../docs/STATUS.md)
