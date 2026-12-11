> TAXIDO-GOPAY-03: New bookings are CARD-only; CASH is rejected by the application and V36. Durable GoPay v3 create/status/bind/capture/void/restricted refund and client recovery are implemented. Transport, worker and checkout defaults remain OFF pending real Sandbox verification and approved public HTTPS callbacks; the owner confirmed Sandbox v3/preauthorization/capture/void capability on 2026-11-14. Historical CASH/DEMO reads and exact receipt replay remain; earlier CASH/demo examples below describe old checkpoints. See the [current lifecycle/API](../docs/architecture/web-payment-intent-lifecycle.md), [Sandbox runner/runbook](../docs/operations/gopay-sandbox.md) and [verification](../docs/STATUS.md#gopay03). No production activation or new synthetic earnings/payouts.


# TAXIDO 1.0 – backend

Current committed architecture: [backend reference](../docs/architecture/backend.md), [V1–V42/PostGIS runbook](#postgis-only),
[CARD-only lifecycle](../docs/architecture/web-payment-intent-lifecycle.md) and [revision-scoped verification](../docs/STATUS.md#cleanup-15).
The numbered stage descriptions below are historical. They do not reactivate CASH, manual dispatch or ADMIN abort/recovery.
The V40 GoPay A/B tools are bounded historical artifacts, not current V41 payment-runtime readiness.

Samostatný Maven projekt `eu.taxido:taxido-backend`, Java 21 a Spring Boot **4.1.2**.
Obsahuje technický základ a Identity modul: zákaznícke účty, overenie e-mailu, mobilné bearer sessions
a webové cookie sessions s CSRF ochranou, rotáciou refresh credentials a obnovou hesla.
I02.1 pridáva voliteľné serverové Google OIDC, explicitné prepojenie metód a Google-only účty bez hesla.
Verzionované core migrácie končia V42; stav nasadenej DB treba overiť samostatne. Aktívne spustenie a upgrade opisuje [PostGIS runbook](#postgis-only).
AUTH-UX-01: pred obnovou hesla nastavte externý `TAXIDO_PASSWORD_RESET_PUBLIC_ORIGIN` na schválený
bare HTTPS origin (bez koncovej lomky); bez neho je reset jednotne 503. Reset mail obsahuje
`/nove-heslo#token=…`, nie technický token na ručné vloženie. SMTP/Mailpit a delivery flag zostávajú
konfigurovateľné. V42 pridáva credential-bound opravu pending e-mailu a perzistentný reset resend cooldown.
[Kontrakt, konfigurácia a App Links](../docs/product/android-customer-authentication.md), [gates](../docs/STATUS.md#auth-ux-01).

Manuálne dispatch a admin recovery kontrakty nižšie dokumentujú historické etapy.
I15 pridáva [bezpečné fulfillment detaily](../docs/product/booking-fulfillment-details.md):
`GET /api/v1/bookings/{bookingId}/assignment` pre vlastníka CUSTOMER a
`GET /api/v1/drivers/me/active-booking/customer-contact` pre priradeného schváleného DRIVER.
Len aktívne prijaté jazdy s ACTIVE rezerváciou a potvrdenými receipts; pôvodné vozidlo a immutable
Booking kontakt, no-store/read-only snapshot, bez migrácie. Po complete/abort fulfillment prístup končí.
I14 pridáva [bezpečný ADMIN offer command](../docs/product/admin-dispatch-offer-command.md):
`POST /api/v1/admin/dispatch/offers` s iba bookingId/driverId, živou ADMIN authorization,
revalidáciou pod lockmi, 201 create/200 pair replay a minimálnym receiptom bez customer PII.
V23 pridáva skutočný ADMIN creation actor; SYSTEM/DRIVER história ostáva zachovaná.
Create nerezervuje kapacitu; jediný DRIVER accept ju rezervuje a priradí jazdu. UI zostáva I16/I17.
I13 pridáva [ADMIN dispatch read model](../docs/product/admin-dispatch-read-model.md):
`GET /api/v1/admin/dispatch/queue` a `GET /api/v1/admin/dispatch/queue/{bookingId}/candidates`,
minimálne DTO, keyset limit 1–50, živý ADMIN, no-store a read-only eligibility/capacity snapshot.
Samotný I13 read model je bez migrácie, nových grantov alebo rezervácie; nadväzuje naň I14 command, web operátor je I16.
I12 pridáva [Driver self-service presence API](../docs/product/driver-presence-api.md):
`PATCH /api/v1/drivers/me/presence` s povinným JSON boolean `online`, vlastnou živou DRIVER
session, cookie CSRF/Bearer pravidlami, auditom a no-op idempotenciou. OFFLINE zachováva
prijatú jazdu aj rezervovanú kapacitu; online nevyžaduje vozidlo, Dispatch eligibility ho naďalej vyžaduje.
ADMIN `setOnline` zostáva privilegovaný. Bez novej migrácie a bez driver UI (I17).
I03 nahrádza verify token šesťmiestnym HMAC kódom, pridáva resend a reálne webové formuláre.
Pred registráciou nastavte externý `TAXIDO_VERIFICATION_HMAC_SECRET` a lokálne SMTP delivery podľa
[web-registration.md](../docs/product/web-registration.md); bez kľúča verejné registračné operácie vracajú bezpečné 503.
Architektúra, V21 runtime grants, externé env premenné, Google Console a výsledky testov:
[google-authentication.md](../docs/product/google-authentication.md). Bez konfigurácie Google ostáva vypnutý a heslový login funguje ďalej.
Customers modul pridáva vlastný profil, kontaktné údaje a jazykovú preferenciu.
Drivers/Vehicles pridávajú vodičské stavy, vozidlá a historické administratívne priradenia.
Fleet pridáva organizácie, scoped manager oprávnenia a históriu prevádzkovej príslušnosti.
Pricing pridáva verziované tarify a nemenné cenové ponuky s kontrolovaným routing rozhraním.
Bookings pridáva atomické vytvorenie okamžitej CASH objednávky z quote, nemenné snapshoty,
jednorazové použitie quote, idempotency a čítanie vlastnej objednávky.
Etapa 3B.2 pridáva customer storno zo SEARCHING, serverový search deadline a vypínateľnú dávkovú expiráciu.
Dispatch pridáva adresné ponuky, driver polling/decline/reconciliation a atómové prijatie s rezerváciou
Driver/Vehicle, Booking ASSIGNED a auditmi. Etapa 3D.1 pridáva manuálny arrival/ARRIVED a čítanie
vlastnej aktívnej objednávky. Etapa 3D.2 pridáva manuálny START/IN_PROGRESS so serverovým started_at.
Dokončenie a atómový release implementuje 3D.3; 3D.4 pridáva globálny ADMIN recovery/ABORTED.
V historickej etape 3D.4 platby ani GPS ešte neboli implementované. Dnes backend obsahuje
CARD-only GoPay lifecycle s obmedzeným refundom a dispatch/ride GPS; aktivácia a overenie
majú samostatné hranice v [platobnom kontrakte](../docs/architecture/web-payment-intent-lifecycle.md),
[matici schopností](../docs/FEATURE_MATRIX.md) a [STATUS](../docs/STATUS.md).
Legacy `../TAXIDO` sa nepoužíva pri builde ani za behu.

Kontrolované syntetické demo od čistej DB: [návod a Windows launcher](../docs/demo/README.md).
[Demo readiness report](../docs/migration/backend-demo-readiness.md) rozlišuje HTTP workflow,
interný Dispatch/online krok a samostatné pilotné brány.

Historický report etapy 1: [verification.md](verification.md). Aktuálne rozhodnutia a výsledky
etáp 2A–2A.3: [identity-implementation.md](../docs/migration/identity-implementation.md).
Etapa 2B.1: [customers-implementation.md](../docs/migration/customers-implementation.md).
Etapa 2B.2A: [drivers-vehicles-implementation.md](../docs/migration/drivers-vehicles-implementation.md).
Etapa 2B.2B: [driver-onboarding-implementation.md](../docs/migration/driver-onboarding-implementation.md).
Etapa 2B.2C: [fleet-implementation.md](../docs/migration/fleet-implementation.md).
Etapa 3A: [pricing-implementation.md](../docs/migration/pricing-implementation.md).
Etapa 3A.1: [routing-implementation.md](../docs/migration/routing-implementation.md).
Etapa 3B.1: [bookings-implementation.md](../docs/migration/bookings-implementation.md).
Etapa 3B.2: [booking-state-machine.md](../docs/migration/booking-state-machine.md).
Etapa 3C.1: [dispatch-offers-implementation.md](../docs/migration/dispatch-offers-implementation.md).
Etapa 3C.2: [dispatch-acceptance-implementation.md](../docs/migration/dispatch-acceptance-implementation.md).
Etapa 3D.1: [ride-arrival-implementation.md](../docs/migration/ride-arrival-implementation.md).
Etapa 3D.2: [ride-start-implementation.md](../docs/migration/ride-start-implementation.md).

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
aktuálna presná matica je v [F04 reporte](../docs/migration/stabilization-f04-fix.md). Nový bootstrap pridáva dve NOLOGIN group roly.
V4 pridáva iba stĺpcové UPDATE(password_hash) pre credentials a konkrétne DML pre reset/notice tabuľky.
Zmena account_id credentials ani UPDATE role tým nie sú povolené.
V5 pre customer_profile povoľuje SELECT/INSERT a UPDATE iba profilových polí/updated_at,
bez DELETE a bez UPDATE id/account_id/created_at. Vlastníkom tabuľky zostáva migration účet.
V6 pre Drivers/Vehicles/Assignment pridáva SELECT/INSERT a iba potrebné column UPDATE pre stav/audit
alebo uzatvorenie assignmentu. Žiadne runtime DELETE, DDL ani prepisovanie identity/histórie priradenia.
V7 pridáva REJECTED a tri trvalé auditné tabuľky s runtime SELECT/INSERT, bez UPDATE/DELETE.
V8 pridáva Fleet, membership a driver/vehicle affiliations: SELECT/INSERT, iba konkrétne stavové/end UPDATE.
Fleet audit má iba SELECT/INSERT. Žiadny runtime DELETE, DDL ani prístup k Flyway histórii.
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

## Identity: registrácia → overenie → login → me → logout

| Endpoint | Prístup / výsledok |
|---|---|
| POST `/api/v1/auth/register` | Verejný JSON email/password; vždy rovnaké 202 pri prípustnej novej/duplicitnej registrácii |
| POST `/api/v1/auth/verify-email` | Verejný JSON email/code, code je string `[0-9]{6}`; 204 bez session alebo všeobecné 400 |
| POST `/api/v1/auth/verification/resend` | Verejný JSON email; neutrálne 202, spoločný register/resend budget a cooldown |
| POST `/api/v1/auth/login` | Verejný JSON email/password; 200 s access aj refresh credential alebo všeobecné 401 |
| POST `/api/v1/auth/logout` | Platný Authorization Bearer alebo samostatný JSON refreshToken; 204, revokuje príslušnú family |
| GET `/api/v1/auth/me` | Platný Authorization Bearer; vlastné accountId/email/roles |

Všetky auth odpovede sú `Cache-Control: no-store`. Chyby majú JSON `status`, `code`, `message`;
400 nevalidné dáta, 401 autentifikácia, 403 autorizácia, 429 limit pokusov, 503 nedostupná Identity DB.
Registrácia neprijíma role; neznáme JSON polia sú odmietnuté. Email sa oreže a normalizuje na lowercase,
v tejto verzii sú podporované ASCII e-mailové adresy. Heslo má 12–128 znakov a neorezáva sa.
Spring Security PasswordEncoder používa solené PBKDF2-HMAC-SHA256 s verzovaným prefixom.

Lokálny príklad v rovnakom PowerShell okne ako vyššie; heslo je náhodné a zostáva iba v pamäti:

```powershell
$taxidoEmail = "local-$([Guid]::NewGuid().ToString('N'))@example.test"
$taxidoAccountPassword = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
$taxidoBase = "http://127.0.0.1:$($taxidoConfig.TAXIDO_HTTP_PORT)"
$taxidoRegistration = @{ email = $taxidoEmail; password = $taxidoAccountPassword } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri "$taxidoBase/api/v1/auth/register" -ContentType 'application/json' -Body $taxidoRegistration
```

Otvorte [lokálny Mailpit](http://127.0.0.1:18025). Scheduler si prevezme trvalý delivery job z DB
a odošle šesťmiestny kód do tohto sinku, ak je nakonfigurovaný HMAC key a zapnuté delivery. Nepoužíva sa produkčné SMTP ani externé doručenie.
Kód skopírujte z textu správy; registrácia ho nikdy nevracia v API odpovedi ani v logu:

```powershell
$taxidoVerificationCode = Read-Host 'Šesťmiestny kód z Mailpit' -MaskInput
$taxidoVerification = @{ email = $taxidoEmail; code = $taxidoVerificationCode } | ConvertTo-Json
$taxidoVerified = Invoke-WebRequest -Method Post -Uri "$taxidoBase/api/v1/auth/verify-email" -ContentType 'application/json' -Body $taxidoVerification
$taxidoVerified.StatusCode # 204
$taxidoSession = Invoke-RestMethod -Method Post -Uri "$taxidoBase/api/v1/auth/login" -ContentType 'application/json' -Body $taxidoRegistration
$taxidoHeaders = @{ Authorization = "Bearer $($taxidoSession.accessToken)" }
Invoke-RestMethod -Uri "$taxidoBase/api/v1/auth/me" -Headers $taxidoHeaders
$taxidoLogout = Invoke-WebRequest -Method Post -Uri "$taxidoBase/api/v1/auth/logout" -Headers $taxidoHeaders
$taxidoLogout.StatusCode # 204; ďalšie použitie tejto session vráti 401
Remove-Variable taxidoSession, taxidoHeaders, taxidoVerificationCode, taxidoVerification, taxidoRegistration, taxidoAccountPassword
```

Neoverený alebo deaktivovaný účet sa neprihlási. Sessions sú náhodné 256-bitové opaque tokeny,
v DB je iba SHA-256 hash, serverová expirácia po **15 minútach** a revoked_at.
Platnosť access session sa neposúva; obnovu rieši samostatný refresh credential uvedený nižšie.
Logout zneplatní konkrétnu family, deaktivácia účtu zneplatní použitie všetkých jeho sessions.
Roly a stav účtu sa kontrolujú pri každej požiadavke, neprijímajú sa od klienta.

Overovací kód má presne 10 minút od serverového vydania, jedno použitie a najviac 5 chybných pokusov v hodinovom okne.
Register/resend nikdy nemení heslo pending účtu a nevynuluje failed/send pokusy v tomto okne. Cooldown je 60 s;
najviac 3 SMTP pokusy vrátane retry za okno. Nový claim rotuje kód, ACK nepredlžuje TTL a starý ACK nezruší novú queue.
Register aj resend zdieľajú 3 požiadavky/e-mail/hodinu a 20/IP/15 minút. Verify má 5/e-mail/hodinu a 60/IP/15 minút;
login zostáva 5/e-mail a 30/IP/15 minút. Počítajú sa aj úspešné pokusy. Staré email/token DTO už nie je podporované.
Limity sú v PostgreSQL a nezmiznú reštartom. 429 obsahuje konzervatívne `Retry-After: 3600`.
Klientske X-Forwarded-For sa ignoruje; trusted proxy a produkčné limity ešte vyžadujú návrh a meranie.

CUSTOMER nemá prístup k `/api/v1/admin/**` ani `/api/v1/driver/**`; Spring Security vyžaduje ADMIN,
resp. DRIVER. Tieto doménové controllery ešte neexistujú. Ostatné neimplementované API je denyAll.
## Web: cookie session a CSRF

| Endpoint | Prístup / výsledok |
|---|---|
| GET `/api/v1/web/auth/csrf` | Verejný; natívna CSRF cookie a JSON `headerName`, `cookieName` |
| POST `/api/v1/web/auth/login` | JSON email/password a CSRF header; 204 bez tela, HttpOnly session cookie |
| GET `/api/v1/web/auth/me` | Session cookie; rovnaké accountId/email/roles ako mobilné me |
| POST `/api/v1/web/auth/logout` | Session alebo refresh cookie a CSRF header; 204, DB revokácia a zmazanie oboch auth cookies aj CSRF |

Účty, PBKDF2, limity loginu, roly, 15-minútová expirácia a revokácia sú spoločné s mobilom.
Web login neposiela raw session v JSON. V DB zostáva iba hash. Každý login vytvorí novú session;
predošlá samostatná family ostáva platná do vlastnej expirácie/revokácie. Access nemá sliding expiry.

Východisková produkčná session cookie `__Host-TAXIDO_SESSION` má vždy HttpOnly, Secure,
SameSite=Lax, Path=/, bez Domain (host-only). Max-Age sa zaokrúhli nadol podľa zostávajúcej serverovej platnosti.
CSRF cookie `__Host-XSRF-TOKEN` má rovnaký Secure/Path/SameSite/host-only rozsah, ale nie HttpOnly,
aby ju JavaScript mohol poslať v `X-XSRF-TOKEN`. Session cookie JavaScript nikdy nečíta.
Produkcia potrebuje HTTPS; Secure sa neodvodzuje od klientom dodanej forwarded hlavičky.

Len profil `local` explicitne zapína `taxido.identity.web.development-http=true`.
Toto nastavenie vyžaduje bind 127.0.0.1 alebo ::1 a iba aktívne profily local, prípadne local+test;
s ďalším profilom (napr. prod/staging), bez local alebo s verejným bindom aplikácia odmietne štart.
Lokálne HTTP cookies majú odlišné názvy `TAXIDO_DEV_SESSION`, `TAXIDO_DEV_XSRF_TOKEN` a Secure=false;
HttpOnly session zostáva zapnuté. Produkcia development session cookie neprijíma.

Spring Security 7 `csrf.spa()` a `CookieCsrfTokenRepository` spravujú tokeny a porovnanie cookie/header.
Pred loginom klient vykoná GET csrf, prečíta iba CSRF cookie a jej hodnotu pošle v hlavičke.
Po úspešnom login aj logout natívne Spring stratégie vymažú starú CSRF cookie; klient preto opäť
vykoná GET csrf a načíta nový token pred ďalšou mutáciou. Chýbajúci/neplatný token vráti 403 CSRF_INVALID.
Platné prihlasovacie údaje bez CSRF nestačia. Expirovanú/revokovanú session GET csrf vymaže,
aby klient mohol začať nový login; chránené me ju odmietne 401. REST API nemá HTML redirect.

Transport je jednoznačný: `/api/v1/auth/**` prijíma iba Bearer, `/api/v1/web/auth/**` iba cookie.
Budúce spoločné API vyberie cookie chain pri prítomnosti rezervovanej session cookie, inak bearer chain.
Authorization + session alebo refresh cookie (aj neplatná), ako aj duplicitné cookies jedného auth typu
znamenajú 400 AMBIGUOUS_CREDENTIALS. Jedna access a jedna refresh cookie spolu sú normálny webový flow.
Cookie nemožno preniesť na mobilnú cestu kvôli CSRF výnimke; Bearer nemožno použiť na webovej ceste.
Samotná CSRF cookie nie je prihlasovací údaj. Doménové oprávnenia sa nemenia ani neduplikujú.

Pre React/TypeScript/Vite použite same-origin HTTPS v produkcii a lokálny Vite proxy pre `/api`.
Backend neotvára credentialed CORS; cross-origin preflight nepovolí ľubovoľný origin.
Používajte konzistentný hostname a proxy, ktorá zachová cookies bez pridania Domain.
Príklad budúceho klienta (iba dokumentácia, žiadna frontend implementácia):

```typescript
async function csrfHeaders(): Promise<Record<string, string>> {
  const response = await fetch('/api/v1/web/auth/csrf', { credentials: 'same-origin' });
  if (!response.ok) throw new Error('CSRF initialization failed');
  const { headerName, cookieName } = await response.json();
  const entry = document.cookie.split('; ').find(c => c.startsWith(cookieName + '='));
  if (!entry) throw new Error('CSRF cookie missing');
  return { [headerName]: decodeURIComponent(entry.slice(cookieName.length + 1)) };
}
const response = await fetch('/api/v1/web/auth/login', {
  method: 'POST', credentials: 'same-origin',
  headers: { 'Content-Type': 'application/json', ...await csrfHeaders() },
  body: JSON.stringify({ email, password }), // hodnoty z budúceho formulára
});
if (!response.ok) throw new Error('Login failed');
await csrfHeaders(); // nová generácia po login; rovnako po úspešnom logout
```

Pre logout/mutácie pošlite aktuálny CSRF header; pre me stačí automatická session cookie.
Session token sa nevkladá do URL, JavaScript úložiska ani Authorization hlavičky webového klienta.

## Refresh sessions (etapa 2A.2)

Login atómovo založí access session a novú refresh family pre MOBILE alebo WEB. Access TTL zostáva
15 minút. Refresh token má predvolene 7 dní, každá family pevný absolútny limit 30 dní od loginu:

```yaml
taxido:
  identity:
    refresh:
      token-ttl: P7D
      absolute-ttl: P30D
```

Obe Duration sú konfigurovateľné; token TTL musí byť kladné a najviac absolútny limit, inak štart zlyhá.
Rotovaný refresh expiruje v min(now + token-ttl, pôvodný absolútny koniec). Rotácia absolútny koniec nemení.
Ide o limit obnovovania: posledná access session má stále 15 minút a môže presiahnuť tento koniec.
Absolútny limit sa zachytí pri založení family; zmena konfigurácie nemení jej uložený absolútny koniec.
Token TTL z aktuálnej konfigurácie sa použije pri vydaní každej novej generácie.

| Endpoint | Vstup a výstup |
|---|---|
| POST `/api/v1/auth/refresh` | application/json `{ "refreshToken": "…" }`, bez Authorization aj auth cookies; 200 s accessToken, tokenType=Bearer, expiresAt, refreshToken, refreshExpiresAt |
| POST `/api/v1/web/auth/refresh` | HttpOnly refresh cookie a platný X-XSRF-TOKEN; 204 bez tela, rotované access aj refresh cookies |

Mobilný login si zachováva pôvodné response polia a pridáva refreshToken/refreshExpiresAt.
Mobil ukladá oba credentials iba do OS chráneného úložiska; žiadny token do URL/logu.
Webový `__Host-TAXIDO_REFRESH` má HttpOnly=true, Secure=true, SameSite=Lax, Path=/ a bez Domain;
dev názov je `TAXIDO_DEV_REFRESH` s rovnakým lokálnym guardom ako access cookie. __Host vyžaduje koreňovú
cestu, preto sa refresh cookie posiela aj na ostatné same-origin cesty; oprávnenie na API nikdy neposkytuje.
Max-Age oboch auth cookies sa zaokrúhli nadol podľa príslušnej serverovej expirácie.
Raw refresh sa nikdy nevracia vo webovom JSON. Refresh cookie bez access cookie nevytvorí prihlásenú identitu.

Aj po vypršaní access cookie funguje GET csrf; vymaže neplatnú access cookie a ponechá refresh.
Web refresh nevyžaduje platný access, ale vždy vyžaduje natívny SPA CSRF cookie/header pár.
Po úspešnom refresh server zmaže starý CSRF token rovnako ako po login; React znovu zavolá GET csrf.
Na mutácie posiela nový header, na me iba automatické cookies. CORS zostáva zatvorený.
Pri konečnom 401 klient ukončí pokusy o refresh a zobrazí nový login; klient musí serializovať refresh
aj medzi kartami a počas logoutu neplánovať ďalšie obnovenie. Žiadna Android/React implementácia tu nevznikla.

Každý úspešný refresh spotrebuje predošlý token, revokuje doterajšie access sessions tejto family a vydá
presne jedného následníka. V DB sú iba SHA-256 verifiery náhodných 256-bitových tokenov, nie plaintext.
Spotrebované verifiery sa uchovávajú do absolútneho konca family + 7 dní; až potom sa family zmaže kaskádou.
Nečistia sa individuálne po krátkej token expirácii, aby zostala možná detekcia replay.

**Prísna replay politika:** známy spotrebovaný token zneplatní celú svoju family vrátane access sessions.
Dve paralelné použitia môžu dať jedno 200 a jedno 401; druhé revokuje aj práve vydaného následníka.
Rovnaký výsledok má retry po strate úspešnej HTTP odpovede. Server nedokáže určiť útočníka;
klient potrebuje nový login, server neposiela starého následníka ani tolerančné okno.
Iné zariadenia/families sa neodhlasujú. Neznámy token dá generické 401 bez revokácie cudzej family.
Refresh 401 má INVALID_REFRESH; neplatné DTO 400, chýbajúci/neplatný web CSRF 403, limit 429 a DB chyba 503.
Refresh má vlastný trvalý limit 60 pokusov/priamy IP/15 minút, zdieľaný mobilom a webom.

Logout s platným access tokenom naďalej funguje. Pri expirovanom/revokovanom access použije mobil
JSON refreshToken na existujúcom logout endpoint bez Authorization; kombinácia oboch sa odmietne 400.
Web využije refresh cookie, stále s CSRF. Na samotnú revokáciu je použiteľný aj známy starší spotrebovaný
refresh verifier; nikdy tým nemožno vydať nové credentials. Toto umožňuje bezpečný logout počas rotácie.
Ak logout dokončí prvý, refresh je 401; ak refresh dokončí prvý, následný logout revokuje aj jeho výsledok.
Už autorizovanú rozbehnutú doménovú požiadavku nemožno spätne zrušiť. Účet aj aktuálne roly sa stále
vyhodnocujú na serveri; disabled účet pri refresh pokuse revokuje príslušnú family.
Interná `RefreshSessionService.revokeAllForAccount(UUID)` zabezpečuje globálnu revokáciu pri resete
hesla. Samostatný verejný endpoint na globálne odhlásenie nie je vystavený.

V3 pridáva `identity_refresh_family`, `identity_refresh_credential` a nullable family_id do existujúcej
access session (pre-V3 access-only sessions ostanú použiteľné do expirácie). Composite FK zabraňuje
prepojeniu access session na family iného účtu, UNIQUE hash a 32-byte CHECK chránia verifiery,
partial UNIQUE index zaručuje jeden nespotrebovaný refresh na family. Operácie zamykajú účet, potom family;
po zámku opäť čítajú consumed stav a replay revokáciu commitnú pred 401. Runtime má iba explicitné DML:
family SELECT/INSERT/UPDATE/DELETE, credentials SELECT/INSERT/UPDATE; DELETE credentials iba cez kaskádu.
DDL zostáva výhradne migration účtu. V1/V2/V3 sa neupravujú; pred runtime štartom aplikujte aj V4 samostatne.

Pred nasadením zostáva browser HTTPS/proxy test, výber produkčných TTL podľa rizika a monitoring replay.
Ukradnutý ešte nepoužitý refresh token umožní prvú rotáciu; detekcia nastane až pri opakovanom použití.
Prísna politika zámerne dovolí držiteľovi starého verifiera vynútiť odhlásenie tej istej family.
Inšpirácia: [RFC 9700, refresh rotation/replay](https://www.rfc-editor.org/rfc/rfc9700.html#section-4.14.2);
nejde o implementáciu OAuth providera.

## Obnova zabudnutého hesla (etapa 2A.3)

| Endpoint | Vstup / výsledok |
|---|---|
| POST `/api/v1/auth/password-reset/request` | JSON email; generické 202 pre existujúci, neexistujúci, pending aj disabled účet |
| POST `/api/v1/auth/password-reset/confirm` | JSON token, newPassword; 204 bez tela, bez novej session |
| POST `/api/v1/web/auth/password-reset/request` | Rovnaké DTO/202, vždy platný SPA CSRF cookie/header |
| POST `/api/v1/web/auth/password-reset/confirm` | Rovnaké DTO/204 a CSRF; vymaže access/refresh/CSRF cookies prehliadača |

Oba transporty volajú spoločnú PasswordResetService. Request potrebuje normalizovaný ASCII email ako
registrácia. Confirm potrebuje iba token a nové heslo, neprijíma accountId/role. Pole newPassword má rovnaké
@NotBlank a 12–128 znakov ako registračné password, bez trimovania; aktuálne heslo sa odmietne.
Používa sa existujúci verzovaný PBKDF2 PasswordEncoder. Klient pre potvrdenie vypĺňa nové heslo dvakrát
vo vlastnom budúcom UI; API má jedno nové heslo. Žiadny React/Kotlin formulár zatiaľ nevznikol.

Reset je anonymný; mobil posiela JSON bez cookie a Authorization nepotrebuje. Web vždy najprv GET csrf
a X-XSRF-TOKEN, aj pred anonymným request/confirm. Expirovaný/revokovaný access cookie neblokuje tieto
webové recovery cesty: filter ho vymaže a pokračuje k CSRF. Authorization + auth cookie ostáva 400,
cookie na mobilnej ceste 401 a chýbajúci/nesprávny web CSRF 403. Citlivé odpovede majú no-store.
Po úspechu web obnoví CSRF cez GET csrf a používateľ sa znovu prihlási; automatický login neexistuje.
Po mobile resete musí klient odstrániť svoje uložené credentials. Server revokuje všetky zariadenia.

Oprávnený je iba ACTIVE účet s overeným e-mailom (ACTIVE má DB constraint na email_verified_at).
Neoverené ani disabled účty nemajú recovery bypass. Platná požiadavka vždy dostane rovnaký text:
`If account recovery is available, a password reset email will be sent.` Limity 429 a chyby vstupu 400
sú nezávislé od existencie účtu. SMTP sa nikdy nevolá z requestu. Pre všetky platné adresy sa vykoná rovnaká
dummy PBKDF2 práca, bez rýchleho návratu pre neexistujúci účet. Toto tlmí časové rozdiely; nie je to
formálny dôkaz konštantného času DB dotazov. Pred produkciou treba zmerať latencie aj distribuované útoky.

Token vzniká cez existujúci SecureRandom (256 bitov), v DB je iba 32-byte SHA-256 verifier s účelom
PASSWORD_RESET. Konfigurácia `taxido.identity.password-reset.token-ttl: PT15M` určuje kladnú Duration
od requestu, default 15 minút. Je jedna current challenge na účet. Opakovaný request počas platnosti
nemení token, expiráciu, pokusy ani doručovanie; zabraňuje tak zneplatňovaniu tokenu útočníkom a záplave mailov.
Po expirácii alebo spotrebovaní možno v rámci limitov vytvoriť novú výzvu s novým ID. Po resete sa spotrebujú
všetky nepoužité challenges účtu (aktuálny model povoľuje iba jednu). Opakovaný confirm je generické 400 INVALID_RESET.
Neplatný, expirovaný token, disabled účet, vyčerpaná výzva a totožné heslo majú rovnakú bezpečnú chybu.

Limity sú trvalé v PostgreSQL a zdieľané mobilom/webom:

| Operácia | Kľúč a limit |
|---|---|
| Request | 3/normalizovaný email/hodinu a 20/priamy IP/15 minút |
| Confirm | 10/verifier/15 minút a 30/priamy IP/15 minút |
| Známy token + totožné heslo | Najviac 5 chybných potvrdení na challenge; následne treba novú výzvu po expirácii |

Aj neexistujúce adresy dostávajú rovnaké request buckets. Po IP limite nevznikajú ďalšie email/token buckets.
Náhodné nesprávne tokeny bez identifikovateľného účtu obmedzuje IP limiter; 256-bitová entropia bráni hádaniu.
Request ani vyčerpanie challenge nemení ACTIVE stav ani nezablokuje bežný login. Retry-After zostáva
konzervatívne 3600. X-Forwarded-For sa nepovažuje za dôveryhodný zdroj IP.

E-maily využívajú existujúci IdentityEmailDispatcher, JavaMailSender a lokálny Mailpit, rovnaký delivery-enabled
prepínač. Trvalý job v challenge sa claimne a commitne pred SMTP. Worker až pri doručovaní generuje raw token,
pred SMTP uloží iba hash a nový retry termín. Najviac 3 pokusy, po minúte, bez predĺženia pôvodnej expirácie.
Retry rotuje token: pri nejasnom SMTP výsledku platí najnovší mail. Opakovaná HTTP požiadavka nežiada ďalší resend.
Token je iba v texte na manuálne vloženie; nevytvára sa URL z Host hlavičky ani z iného zdroja.
Nikdy sa neukladá do DB plaintextu, bežných API odpovedí, logov či webového úložiska.

Úspešný confirm je jedna transakcia: zmena PBKDF2 hashu, spotrebovanie výzvy, revokácia všetkých access
sessions aj refresh families cez existujúci mechanizmus a vloženie notice jobu. Súčasťou revokácie sú aj
staré pre-V3 access-only sessions. Chyba ktorejkoľvek DB operácie rollbackne celý reset.
Login/reset/refresh zamykajú najprv ten istý účet. Login číta password hash až v samostatnom SQL príkaze
po získaní account locku, aby READ COMMITTED snapshot nezachoval staré credentials pri čakaní na reset.
Ak login/refresh dokončí prvý, reset jeho výsledok revokuje; ak reset dokončí prvý, starý login/refresh zlyhá.
Už autorizovanú rozbehnutú požiadavku nemožno spätne zrušiť. Nový login s novým heslom je samozrejme dovolený.

Bezpečnostné oznámenie ide na registrovaný e-mail bez nového hesla/tokenov, až po potvrdenej transakcii.
Má samostatný trvalý notice job, najviac 3 SMTP pokusy s minútovým retry. Jeho doručenie nemôže rollbacknúť
už zmenené heslo. Pád po SMTP pred DB potvrdením môže spôsobiť duplicitný mail; exactly-once sa nesľubuje.
Resetové výzvy sa čistia deň po expirácii, notice joby po 7 dňoch. Vyčerpané/neodoslané joby vyžadujú
pred produkciou monitoring a prevádzkové riešenie. Generické audit logy neobsahujú tokeny, heslá ani email;
notice job je zároveň account-bound záznam o čase úspešnej zmeny počas svojej retencie.

V4 pridáva len `identity_password_reset` a `identity_password_reset_notice`, CHECK/UNIQUE/FK/indexy,
scope limity a stĺpcové UPDATE(password_hash). DDL vykoná iba migration účet. Automatický runtime Flyway
aj SQL init zostávajú vypnuté, Hibernate stále validate. Existujúci Compose volume sa automaticky nemení.

Lokálny manuálny flow po aplikovaní migrácií a štarte local profilu, s už overeným testovacím `$taxidoEmail`
a lokálnym `$taxidoBase` z príkladu vyššie:

```powershell
Invoke-RestMethod -Method Post -Uri "$taxidoBase/api/v1/auth/password-reset/request" -ContentType 'application/json' -Body (@{ email=$taxidoEmail } | ConvertTo-Json)
# Token prečítajte iba v lokálnom Mailpite http://127.0.0.1:18025; API ho nevracia.
$taxidoResetToken = Read-Host 'Jednorazový reset token z Mailpitu'
$taxidoNewPassword = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
$taxidoResetBody = @{ token=$taxidoResetToken; newPassword=$taxidoNewPassword } | ConvertTo-Json
$taxidoResetResult = Invoke-WebRequest -Method Post -Uri "$taxidoBase/api/v1/auth/password-reset/confirm" -ContentType 'application/json' -Body $taxidoResetBody
$taxidoResetResult.StatusCode # 204; všetky predošlé sessions účtu sú neplatné
$taxidoRecoveredLogin = @{ email=$taxidoEmail; password=$taxidoNewPassword } | ConvertTo-Json
$taxidoRecoveredSession = Invoke-RestMethod -Method Post -Uri "$taxidoBase/api/v1/auth/login" -ContentType 'application/json' -Body $taxidoRecoveredLogin
$taxidoRecoveredHeaders = @{ Authorization="Bearer $($taxidoRecoveredSession.accessToken)" }
Invoke-RestMethod -Uri "$taxidoBase/api/v1/auth/me" -Headers $taxidoRecoveredHeaders
Invoke-WebRequest -Method Post -Uri "$taxidoBase/api/v1/auth/logout" -Headers $taxidoRecoveredHeaders | Select-Object StatusCode
Remove-Variable taxidoResetToken,taxidoNewPassword,taxidoResetBody,taxidoRecoveredLogin,taxidoRecoveredSession,taxidoRecoveredHeaders
```

Bezpečnostné rozhodnutia nadväzujú na [OWASP Forgot Password](https://cheatsheetseries.owasp.org/cheatsheets/Forgot_Password_Cheat_Sheet.html).
Pred produkciou zostávajú SMTP/TLS deliverability, monitoring jobov, trusted proxy/rate limity, ochrana
prístupu k e-mailovej schránke a reálny browser HTTPS test. Reset hesla sám nevyrieši kompromitovanú schránku.

## Customers: vlastný zákaznícky profil (etapa 2B.1)

Po overení e-mailu a login profil založte explicitne; GET ani registrácia ho nevytvárajú.
Customer profil má samostatné UUID, jeden UNIQUE accountId, meno, priezvisko, telefón, jazyk a serverové časy.
E-mail, credentials, roly a sessions vlastní iba Identity. Billing, marketing, GPS, doklady a legacy dátový import
nie sú súčasťou tejto etapy. Phone syntax nie je potvrdenie vlastníctva telefónu.

| Endpoint | Kontrakt |
|---|---|
| GET `/api/v1/customers/me` | Vlastný profil 200, pri neexistujúcom 404 bez zápisu |
| POST `/api/v1/customers/me` | JSON firstName, lastName, phoneNumber, voliteľný preferredLanguage; vytvorenie 201 + Location, existujúci 200 bez prepisovania |
| PATCH `/api/v1/customers/me` | Podmnožina tých istých štyroch profilových polí; 200 |

Meno/priezvisko sú povinné, najviac 100 znakov, bez control znakov; okrajové medzery sa orežú.
Telefón má medzinárodný tvar `+` a 7–15 číslic, prvá nenulová. Žiadny automatický prevod národných formátov.
Jazyk je sk alebo en, POST default en; ide iba o uloženie preferencie. PATCH chýbajúce pole zachová,
explicitné null odmietne 400. Prázdny/nezmenený PATCH nemení updatedAt. Opakovaný POST nikdy nie je update.
Odpoveď je DTO s customerId, accountId, kontaktmi, preferredLanguage a createdAt/updatedAt, bez auth údajov.

Prístup vyžaduje platnú session, ACTIVE/verified účet a rolu CUSTOMER. ADMIN/DRIVER bez CUSTOMER nemajú bypass.
Account ID pochádza iba zo serverového principalu; accountId/customerId/email/roles/časy v body sú unknown
properties a odmietnu sa 400. Query accountId nemôže vybrať cudzí profil. Admin/cudzie-ID API neexistuje.
Profilové mutácie nemenia heslá, roly ani sessions. Chyby zachovávajú JSON status/code/message:
400 validation, 401 session, 403 role/CSRF, 404 CUSTOMER_NOT_FOUND, 415 media type, 503 CUSTOMERS_UNAVAILABLE.
Citlivé odpovede majú no-store, logy neobsahujú kontakty ani credentials.

Používajú sa spoločné endpointy pre Bearer a cookie klienta. Platný mobilný Bearer nepotrebuje CSRF.
Web POST/PATCH vždy potrebuje aktuálny X-XSRF-TOKEN po GET `/api/v1/web/auth/csrf`, GET profilu iba auth cookie.
Zmiešané Bearer/auth cookies sa naďalej odmietajú 400, nepribudla Customer CSRF výnimka ani otvorený CORS.

Lokálny príklad po samostatnom migrate/validate V1–V5, s už overeným účtom CUSTOMER.
Port 8081 upravte podľa vlastného lokálneho .env; credential prompt použite iba pre tento testovací účet:

```powershell
$taxidoProfileBase = 'http://127.0.0.1:8081'
$taxidoProfileCredential = Get-Credential -Message 'Lokálny overený CUSTOMER účet'
$taxidoProfileLogin = @{ email=$taxidoProfileCredential.UserName; password=$taxidoProfileCredential.GetNetworkCredential().Password } | ConvertTo-Json
$taxidoProfileSession = Invoke-RestMethod -Method Post -Uri "$taxidoProfileBase/api/v1/auth/login" -ContentType 'application/json' -Body $taxidoProfileLogin
$taxidoProfileHeaders = @{ Authorization="Bearer $($taxidoProfileSession.accessToken)" }
$taxidoProfileBody = @{ firstName='Marek'; lastName='Novák'; phoneNumber='+421900123456'; preferredLanguage='sk' } | ConvertTo-Json
# Ukážkové údaje patria iba izolovanému lokálnemu testovaciemu účtu.
Invoke-RestMethod -Method Post -Uri "$taxidoProfileBase/api/v1/customers/me" -Headers $taxidoProfileHeaders -ContentType 'application/json' -Body $taxidoProfileBody
Invoke-RestMethod -Uri "$taxidoProfileBase/api/v1/customers/me" -Headers $taxidoProfileHeaders
Invoke-RestMethod -Method Patch -Uri "$taxidoProfileBase/api/v1/customers/me" -Headers $taxidoProfileHeaders -ContentType 'application/json' -Body (@{ preferredLanguage='en' } | ConvertTo-Json)
Invoke-WebRequest -Method Post -Uri "$taxidoProfileBase/api/v1/auth/logout" -Headers $taxidoProfileHeaders | Select-Object StatusCode
Remove-Variable taxidoProfileBody,taxidoProfileCredential,taxidoProfileLogin,taxidoProfileSession,taxidoProfileHeaders
```

V5 customer_profile má UUID PK, UNIQUE/FK account_id ON DELETE RESTRICT a CHECK pre kontakty/jazyk/časy.
Runtime má SELECT/INSERT a UPDATE iba profilových polí/updated_at; nemá DELETE ani zmenu id/account_id/created_at.
Customers je JPA agregát, Identity JDBC sa používa iba cez verejnú application hranicu IdentityAccountAccess.
Zápisy zamykajú account pred načítaním profilu; súbežný POST vytvorí jediný profil a PATCH rôznych polí
zachová obe zmeny. Rovnaké pole má posledný serializovaný zápis, zatiaľ bez ETag/stale formulár detekcie.

CustomerService má interné `exists(accountId)`, `isActive(accountId)` a `requireActiveCustomer(accountId)`
pre budúce Bookings, bez prístupu k repository. Posledná operácia vracia detached BookingCustomerDetails;
budúca objednávka musí hodnoty uložiť do historického snapshotu. Ide o interné read rozhranie,
nie verejné API na ľubovoľné account ID. Od 3B.1 ho používa Booking modul.
Podrobnosti, legacy podklady a otvorené rozhodnutia: [Customers implementácia](../docs/migration/customers-implementation.md).

## Drivers a Vehicles (etapa 2B.2A)

| Read-only endpoint | Kontrakt |
|---|---|
| GET `/api/v1/drivers/me` | Vlastný Driver profil; bez profilu 404 DRIVER_NOT_FOUND, GET ho nevytvorí |
| GET `/api/v1/drivers/me/vehicles` | Iba vlastná história administratívnych priradení s Vehicle DTO; bez väzieb prázdny zoznam |
| GET `/api/v1/drivers/me/active-vehicle` | Aktuálne administratívne priradené vozidlo; bez väzby 404 ACTIVE_VEHICLE_NOT_FOUND |

Oba transporty používajú rovnaké cesty. Vyžaduje sa platná Bearer/cookie session a DRIVER rola;
ADMIN/CUSTOMER bez DRIVER nemajú implicitný prístup. AccountId pochádza zo serverového principalu,
cudzie query ID nevyberá profil. Odpovede sú DTO/no-store bez emailov, credentials alebo údajov iného vodiča.
Cookie/Bearer mix zostáva 400; CSRF a CORS sa nemenia. Administrácia je na samostatných ADMIN-only cestách nižšie.

Driver má samostatný UUID a UNIQUE/FK Account, approval PENDING/APPROVED/REJECTED/SUSPENDED, online flag a audit/časy.
Identity naďalej vlastní stav účtu, roly, email a všetky credentials. Driver default je PENDING/offline;
schválenie ho automaticky neprepne online. Suspend ho prepne offline. Driver kontakt/doklady
zostávajú otvorené; Fleet príslušnosť je samostatný modul a legacy osobné či finančné údaje sa nekopírovali.

Vehicle má UUID, UNIQUE normalizovanú EČV, značku/model, passengerCapacity 1–8 (bez vodiča), kategóriu
ECONOMY/BUSINESS/FIRST_CLASS/XX7, approval a nezávislý active flag. Default je PENDING/inactive.
EČV sa stripuje, zbaví ASCII medzier/pomlčiek, overí na 5–10 ASCII písmen/číslic a prevedie na uppercase.
Značka/model sú neprázdne, max 100 znakov a bez control znakov. Ide o MVP syntax/katalóg,
nie overenie dokladov, globálny register EČV alebo implementovanú cenotvorbu.

Používateľ potvrdil **jedno otvorené administratívne priradenie na oboch stranách**. V6 má partial UNIQUE
driver_id aj vehicle_id WHERE ended_at IS NULL. Ukončenie nastaví ended_by/at a zachová riadok; ďalšie
priradenie vytvorí nový UUID aj pre rovnakú dvojicu. Historické driver/vehicle/assigned_by/at sa neprepisujú.
Zápisy bežia v transakcii s poradím account → driver → vehicle → assignment a čítaním aktuálneho stavu
po pessimistic locku. Pre priradenie sú potrební schválený aktívny DRIVER účet a schválené aktívne vozidlo;
driver môže byť offline. Konflikt existujúceho aktívneho priradenia dá interný 409, nie implicitné presunutie vozidla.
V 2B.2C sa pred row lockmi navyše získava spoločný krátky Fleet context advisory lock. Priradiť možno
iba zdroje rovnakej aktívnej flotily alebo dvoch samostatných zdrojov. Zmenu príslušnosti blokuje otvorený assignment.

Interné use cases DriverService.create/approve/suspend/setOnline/assignVehicle/endAssignment a
VehicleService.create/approve/suspend/setActive vyžadujú živý ADMIN principal + autoritu a aktuálnu
ADMIN rolu/platnú session v DB. Nestačí poslať actor ID alebo deklarovať rolu. Interné create stále vyžaduje
DRIVER rolu; nový onboard ju udelí overenému aktívnemu účtu spolu s vytvorením profilu v jednej transakcii.
Ani ADMIN + DRIVER nesmie schváliť vlastný Driver profil. HTTP controllery používajú tieto use cases.
Testoví admini a vodiči vznikajú iba v izolovaných Testcontainers fixtures, nie ako aplikačný seed.

DriverService.eligibility(driverId) a VehicleService.eligibility(vehicleId) sú verejné aplikačné read rozhrania
pre budúce Dispatch/Bookings, bez prístupu k cudziemu repository. Overia existenciu, Identity spôsobilosť,
approval/online, aktuálne priradenie a approval/active vozidla. Basic eligible driver znamená všetky uvedené
podmienky, nie kontrolu dokladov alebo voľnú jazdnú kapacitu. Čítanie nič nerezervuje; budúci Dispatch musí
konečné predpoklady znovu overiť a kapacitu rezervovať vo vlastnom use case. Online ≠ voľný vodič.
Active-vehicle endpoint preto môže vrátiť priradené, ale aktuálne suspendované vozidlo s príslušným stavom.
Driver eligibility navyše kontroluje povolený Fleet kontext; deaktivácia flotily ho okamžite zneplatní.

Pôvodná Driver/Vehicle administrácia zostáva globálna ADMIN-only. Fleet má samostatný scoped model nižšie;
právne ownership, doklady a retencia auditov sú otvorené rozhodnutia. Schválenie nie je úplná produkčná kontrola zákonnej spôsobilosti.
Táto Drivers etapa nevytvárala Booking ani Dispatch. Podrobný model a výsledky:
[Drivers/Vehicles implementácia](../docs/migration/drivers-vehicles-implementation.md).

## Onboarding a administrácia (etapa 2B.2B)

Všetky nasledujúce cesty vyžadujú aktuálnu ADMIN rolu a živú session. Bearer aj web cookie transport
používajú rovnaké pravidlá; cookie POST vždy vyžaduje aktuálny CSRF cookie/header z `/api/v1/web/auth/csrf`.
Nevznikla CSRF výnimka, verejný role endpoint ani automatický admin seed.

| Metóda a cesta | Vstup / výsledok |
|---|---|
| POST `/api/v1/admin/drivers` | `{"accountId":"UUID"}`; existujúci ACTIVE/verified účet → DRIVER + PENDING/offline profil, 201 |
| GET `/api/v1/admin/drivers/{id}` | Základný stav, 200 |
| POST `/api/v1/admin/drivers/{id}/approve` | Bez tela; iný ADMIN schváli/obnoví, 200; online zostane false po suspend |
| POST `/api/v1/admin/drivers/{id}/reject` | `{"reason":"dôvod"}`; REJECTED/offline, 200; APPROVED treba suspendovať |
| POST `/api/v1/admin/drivers/{id}/suspend` | `{"reason":"dôvod"}`; SUSPENDED/offline, 200 |
| GET `/api/v1/admin/drivers/{id}/audit` | Trvalá história vrátane aktéra, dôvodov a prechodov, 200 |
| POST `/api/v1/admin/drivers/{id}/vehicle-assignments` | `{"vehicleId":"UUID"}`; oprávnené výlučné priradenie, 201 |
| POST `/api/v1/admin/drivers/{id}/vehicle-assignments/current/end` | Bez tela; ukončí väzbu bez zmazania histórie, 204 |
| POST `/api/v1/admin/vehicles` | `registrationNumber`, `brand`, `model`, `passengerCapacity`, `category`; PENDING/inactive, 201 |
| GET `/api/v1/admin/vehicles/{id}` | Základný stav, 200 |
| POST `/api/v1/admin/vehicles/{id}/approve` | Bez tela; schválenie, 200; nemení nezávislý active flag |
| POST `/api/v1/admin/vehicles/{id}/reject` | `{"reason":"dôvod"}`; zamietnutie, 200; APPROVED treba suspendovať |
| POST `/api/v1/admin/vehicles/{id}/suspend` | `{"reason":"dôvod"}`; pozastavenie, 200 |
| POST `/api/v1/admin/vehicles/{id}/activity` | `{"active":true}`; prevádzkový flag oddelený od approval, 200 |
| GET `/api/v1/admin/vehicles/{id}/audit` | Trvalá história rozhodnutí/aktivity, 200 |

Dôvod je povinný, stripovaný, 1–500 znakov bez control znakov. Nezadávajte tajomstvá ani nadbytočné osobné údaje.
Audit sa vkladá v tej istej transakcii ako zmena; zlyhanie ktoréhokoľvek zápisu rollbackne celú operáciu.
Opakovanie už dosiahnutého approval stavu nevytvára falošnú zmenu ani neprepisuje pôvodný dôvod.
Online zostáva interná privilegovaná operácia, nevznikol driver self-service write endpoint.

Prvý lokálny ADMIN sa vytvorí jednorazovým konzolovým nástrojom nad **už overeným existujúcim účtom**.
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
Podrobnosti a otvorené rozhodnutia: [Onboarding implementácia](../docs/migration/driver-onboarding-implementation.md).

## Fleet Management a scoped autorizácia (etapa 2B.2C)

Fleet vzniká inactive. ADMIN ju aktivuje, pridelí MANAGER členstvo existujúcemu overenému aktívnemu účtu
a zaradí Driver/Vehicle profily. Nevzniká globálna FLEET_MANAGER rola; aktuálny scoped grant sa kontroluje
v DB pri každej požiadavke. Zmena UUID nesprístupní cudziu flotilu ani jej členov, zdroje a audit (404).
Samotné MEMBER členstvo ani Driver príslušnosť neposkytujú manažérske oprávnenia.

| Operácia | ADMIN | MANAGER konkrétnej aktívnej flotily |
|---|---|---|
| Vytvorenie/aktivita Fleet, pridelenie/odobranie MANAGER | Áno | Nie |
| Zoznam/zobrazenie, členovia, vodiči, vozidlá a audit | Všetky flotily | Iba vlastné aktívne flotily |
| Pridanie/ukončenie obyčajného MEMBER členstva | Áno | Iba vlastná flotila |
| Nové zaradenie vodiča/vozidla | Áno, ak nemá aktívnu príslušnosť ani otvorený assignment | Nie; nemôže si prisvojiť cudzí/samostatný zdroj |
| Ukončenie príslušnosti vodiča/vozidla | Áno, bez otvoreného assignmentu | Vlastná flotila, bez otvoreného assignmentu |
| Driver/Vehicle approval, DRIVER globálna rola | Existujúce admin use cases | Nie |

Pre ADMIN zápisy je prefix `/api/v1/admin/fleets`; čítanie a scoped operácie používajú `/api/v1/fleets`.

| Metóda a cesta | Telo / úspech |
|---|---|
| POST `/api/v1/admin/fleets` | `{"name":"Názov flotily"}`; inactive Fleet, 201 + Location |
| POST `/api/v1/admin/fleets/{id}/activity` | `{"active":true}` alebo `{"active":false,"reason":"dôvod"}`; 200 |
| POST `/api/v1/admin/fleets/{id}/managers` | `{"accountId":"UUID"}`; grant alebo idempotentný no-op, 200 |
| POST `/api/v1/admin/fleets/{id}/managers/{accountId}/revoke` | `{"reason":"dôvod"}`; 204 |
| POST `/api/v1/admin/fleets/{id}/drivers` | `{"driverId":"UUID"}`; nová affiliation, 201 |
| POST `/api/v1/admin/fleets/{id}/vehicles` | `{"vehicleId":"UUID"}`; nová affiliation, 201 |
| GET `/api/v1/fleets` | Len oprávnené Fleet záznamy; 200, stránkované |
| GET `/api/v1/fleets/{id}` | Scope overený Fleet, 200 |
| GET `/api/v1/fleets/{id}/members` | Aktuálni členovia; `history=true` pridá ukončených, 200, stránkované |
| POST `/api/v1/fleets/{id}/members` | `{"accountId":"UUID"}`; vždy len MEMBER, 201 |
| POST `/api/v1/fleets/{id}/members/{membershipId}/end` | `{"reason":"dôvod"}`; 204; MANAGER smie ukončiť iba ADMIN |
| GET `/api/v1/fleets/{id}/drivers` | Aktuálne driver affiliations + minimálne Driver DTO; `history=true`, stránkované |
| GET `/api/v1/fleets/{id}/vehicles` | Aktuálne vehicle affiliations + minimálne Vehicle DTO; `history=true`, stránkované |
| POST `/api/v1/fleets/{id}/drivers/{affiliationId}/end` | `{"reason":"dôvod"}`; 204 |
| POST `/api/v1/fleets/{id}/vehicles/{affiliationId}/end` | `{"reason":"dôvod"}`; 204 |
| GET `/api/v1/fleets/{id}/audit` | Trvalá história zmien, 200, stránkované |

Listy prijímajú `page=0..10000`, `size=1..100` (default 0/20), vracajú `{items,page,size,hasNext}`.
Radenie je serverový čas + UUID; filter oprávnení je pred stránkovaním. Historické affiliations vracajú
ID a časy, bez aktuálnych Driver/Vehicle detailov po skončení väzby. Názov má 1–160 znakov,
povinné dôvody 1–500 znakov; texty sú stripované a bez control znakov. Neznáme polia sú 400.
Odpovede majú no-store. Neprístupný/chýbajúci Fleet objekt je 404, neplatný stav 409,
session 401, nedostatočná globálna rola/CSRF 403, validácia 400, DB výpadok 503 FLEET_UNAVAILABLE.
Bearer aj cookie používajú pôvodné sessions; cookie POST vyžaduje CSRF a zmiešané credentials sú 400.

Každý vodič aj vozidlo má najviac jednu aktívnu prevádzkovú príslušnosť, samostatní majú žiadnu.
História zostáva zachovaná. Nejde o právne vlastníctvo a membership nikdy automaticky neschváli profil.
Presun vyžaduje najprv ukončiť DriverVehicleAssignment a starú affiliation, potom vytvoriť novú.
Spoločný Fleet context lock serializuje tieto zápisy; po čakaní sa oprávnenie znovu overuje.
Deaktivácia Fleet blokuje manager API a Driver eligibility, ale nemaže členov ani assignmenty;
ADMIN môže inactive Fleet naďalej spravovať. Reaktivácia obnoví jej pôvodné scoped grants a kontext.

Audit obsahuje fleet/target ID, operáciu, before/after stav, aktéra, čas a povinný dôvod; commitne sa
spolu so zmenou. V8 tabuľky majú FK RESTRICT, partial UNIQUE aktívnych väzieb a obmedzené column UPDATE.
Fleet závisí iba od Identity.application; DriverFleetResources implementuje jeho úzky read port cez
vlastné repositories a Vehicles.application. FleetPolicy dodáva interný OperationalContext pre budúci Dispatch;
nič nerezervuje a nenahrádza Driver/Vehicle approval ani finálne overenie kapacity.
Podrobnosti vrátane zámkov, práv, testov a otvorených bodov: [Fleet implementácia](../docs/migration/fleet-implementation.md).

## Pricing Engine a Price Quotes (etapa 3A)

Pricing používa potvrdenú dosiahnuteľnú vetvu legacy pricing API:
`rawNet = max(distanceMeters / 1000 × rateNet, minimumNet)`;
`net = HALF_UP(rawNet, 2)`, `gross = HALF_UP(rawNet × (1 + vatPercent/100), 2)`, `vat = gross − net`.
DPH sa počíta z nezaokrúhleného rawNet. Všetky finančné operácie sú BigDecimal, mena MVP je EUR.
Nástupné, fixed fee, minútová zložka a príplatky sú **nula**, rovnako ako v tejto aktívnej vetve.
Nenulové entry/fixed/minute parametre sa odmietajú; nezapínajú sa dynamické ceny, promo ani paušály.
Outside km sadzba sa aplikuje na celú trasu pri odlišných serverom overených obciach alebo vzdialenosti ≥20 km.
Tarifná priorita: schválená platná regionálna verzia pre presnú kategóriu, potom explicitný globálny default
rovnakej kategórie. Žiadny fallback na inú kategóriu, cudzí driver/fleet cenník alebo vymyslenú sadzbu.

**Nie je vytvorená žiadna pilotná/produkčná tarifa a reálny Google Routes endpoint nie je aktivovaný.**
I06 pridáva Google Routes + webové quotes; default `TAXIDO_ROUTING_PROVIDER=DISABLED` vracia
503 ROUTING_UNAVAILABLE bez falošnej ceny. Google ani explicitný OSRM nemajú automatický fallback.
Testy používajú izolované tarify a lokálne HTTP stuby. Pred reálnym používaním treba schváliť
sadzby/pokrytie a nakonfigurovať samostatný obmedzený serverový Google Routes key.

| Endpoint | Kontrakt |
|---|---|
| POST `/api/v1/quotes` | CUSTOMER + živá session; pickup/dropoff, serviceType TAXI a vehicleCategory; 201 + Location |
| GET `/api/v1/quotes/{id}` | Iba vlastný snapshot; cudzí/chýbajúci quote má rovnakú 404; expirovaný snapshot zostáva čitateľný |

Príklad podporovaného requestu (súradnice sú vstup trasy, nie testovacia sadzba):

```json
{
  "pickup": {"latitude": 48.1486, "longitude": 17.1077},
  "dropoff": {"latitude": 48.1700, "longitude": 17.1500},
  "serviceType": "TAXI",
  "vehicleCategory": "ECONOMY"
}
```

Kategórie sú ECONOMY/BUSINESS/FIRST_CLASS/XX7. Latitude ±90, longitude ±180, max 7 desatinných miest.
Od 3A.1 možno pridať `stops: [{"latitude":...,"longitude":...}]` s najviac 8 usporiadanými bodmi;
susedné body musia byť odlišné. Bez stops musia byť odlišné aj pickup/dropoff. Trasa so zastávkami
sa ukladá do snapshotu a porovnáva pri Booking validácii. ScheduledAt a driver/fleet ceny zostávajú nepodporované.
Klient nesmie poslať cenu, sadzby, tariffVersionId, vzdialenosť, trvanie, región, vlastníka či promo polia;
neznáme polia sa odmietajú ako 400. ADMIN/DRIVER bez CUSTOMER roly nemajú bypass.
Cookie POST vyžaduje CSRF, Bearer používa pôvodnú overenú session; mixed credentials sú 400.
Odpovede majú no-store. Chyby: 400 vstup, 401 session, 403 rola/CSRF, 404 vlastníctvo,
409 TARIFF_UNAVAILABLE/QUOTE_EXPIRED/QUOTE_MISMATCH, 422 ROUTE_NOT_FOUND podľa adaptéra,
503 ROUTING_UNAVAILABLE/ROUTING_INVALID/PRICING_UNAVAILABLE. Bez aktívnej platnej tarify nevznikne cena.

Snapshot obsahuje quoteId, ownerAccountId, overenú trasu (body, presné metre/sekundy, región/obce/provider),
celú použitú TariffVersion, currency, PriceBreakdown, createdAt/expiresAt. Po retire alebo zmene tarify sa
GET ani platná staršia ponuka neprepočítava. `TAXIDO_QUOTE_TTL` má default PT5M, musí byť >0, ≤P1D
a s najviac mikrosekundovou presnosťou. Quote expirácia je striktne `now < expiresAt`.

TariffService poskytuje interné ADMIN-only createDraft/activate/retire. Parametre každej verzie sú nemenné;
úprava sadzby znamená novú versionNumber/UUID. Jedna ACTIVE verzia na región/službu/kategóriu/menu,
platnosť `[validFrom, validUntil)`. Pred aktiváciou ďalšej verzie rovnakého scope sa stará explicitne retire.
História aktérov a časov zostáva v tarifnom riadku. Od 3A.1 existujú tri minimálne ADMIN endpointy nižšie;
rozsiahly editor, UI ani automatický seed nevznikli.
Routing beží mimo DB transakcie; potom sa znovu overí session/Account a tarifa sa načíta pod FOR SHARE
v krátkej quote transakcii. FK/CHECK chránia owner, tariff a zhodu relačných finančných polí so JSONB snapshotom.

Pre Booking existuje QuoteService.validateForBooking a lockAndValidateForBooking s porovnaním
trasy/služby/kategórie/ceny/meny, vlastníctva a expirácie. Druhá metóda vyžaduje transakciu volajúceho
a drží transaction advisory lock quote. **Pricing nevytvára rezerváciu ani spotrebu.** Od 3B.1 používa
Booking úzke QuoteService.lockForBookingCreation rozhranie, v rovnakej transakcii kontroluje použitie
a vynucuje FK + UNIQUE booking.quote_id. Quote nemá used príznak ani UPDATE oprávnenie.
Rozdiely web/API legacy a staticky odvodené regresie sú v [Pricing reporte](../docs/migration/pricing-implementation.md).

## Google Routes a explicitný výber routingu (I06)

Aktuálny postup, validácia odpovede, bezpečnostné/EHP hranice, web a testy:
[google-routes-pricing.md](../docs/product/google-routes-pricing.md) a
[spoločný Routes + Matrix DEMO preset](../docs/demo/README.md#google-routing-02).

`TAXIDO_ROUTING_PROVIDER` povoľuje iba **DISABLED** (default), **GOOGLE** alebo **OSRM**.
V bežnej konfigurácii vzniká jediný RoutingProvider. OSRM je explicitný režim izolovaného vývoja a testov;
chyba Google nikdy neaktivuje OSRM, Haversine ani syntetickú cenu. PriceCalculator, schválené
tarifné verzie, krátka quote transakcia a historické immutable snapshoty zostávajú zachované.

Ak Docker Desktop na Windows zlyhá pri repackage `.jar.original` na bind mounte, použite
[zdokumentovaný verify s dočasným Linux target volume](../docs/product/google-routes-pricing.md).
Rovnaký checkout a všetky testy zostávajú; výstupný adresár sa izoluje bez zmeny POM alebo skip flagov.

| Premenná | Default / pravidlo |
|---|---|
| TAXIDO_GOOGLE_ROUTES_API_KEY | Prázdny; povinný pri GOOGLE. Samostatný serverový key s Routes API a IP/egress restrictions; nikdy nie browser/OAuth key |
| TAXIDO_GOOGLE_ROUTES_ENDPOINT | `https://routes.googleapis.com/directions/v2:computeRoutes`; produkčne povolená iba táto presná HTTPS URL |
| TAXIDO_GOOGLE_ROUTES_COVERAGE_FILE | Schválený serverový PilotCoverage JSON; prázdna template neumožní aktiváciu |
| TAXIDO_GOOGLE_ROUTES_ISOLATED_TEST | false; true iba v izolovanej kombinácii profilov s `test` alebo `routes-stub` a presným loopback stub endpointom |
| TAXIDO_GOOGLE_ROUTES_CONNECT_TIMEOUT | PT1S; 50 ms–5 s |
| TAXIDO_GOOGLE_ROUTES_RESPONSE_TIMEOUT | PT3S; aspoň connect timeout, najviac 10 s, celé telo |
| TAXIDO_GOOGLE_ROUTES_RETRIES | 1; rozsah 0–1, iba transport/timeout alebo 502/503/504, 50 ms pauza; nikdy 429/4xx/invalid response |
| TAXIDO_GOOGLE_ROUTES_MAX_RESPONSE_BYTES | 262144; rozsah 1024–1048576, kontrolovaný aj pri streamovaní |
| TAXIDO_GOOGLE_ROUTES_MAX_CONCURRENT | 4; rozsah 1–16, bez čakacej fronty |
| TAXIDO_GOOGLE_ROUTES_REQUESTS_PER_MINUTE | 60; rozsah 1–600 pokusov vrátane retry, jeden proces |
| TAXIDO_GOOGLE_ROUTES_MAX_SNAP_METERS | 100; rozsah 1–1000, navyše existujúca 2 m tolerancia numerickej snap kontroly |

V Google Cloud povoľte **Routes API**, billing a serverový key obmedzený na toto API a schválené
verejné egress IP servera. Nastavte kvóty/budget alerts; alert nie je tvrdý výdavkový limit.
Skutočný key ani coverage/tarify necommitujte a nepridávajte ich do `web/public/map-config.json`.
Redirect/proxy fallback a vypnutie TLS overenia nie sú povolené. Stub režim povoľuje iba
`http://127.0.0.1:<port>/directions/v2:computeRoutes`, bez query/userinfo/fragment.

## OSRM a príprava pilotných taríf (kompatibilita etapy 3A.1)

[Izolovaný OSRM preflight kandidáta](../docs/operations/sandbox-candidate.md#izolovaná-kontrola-osrm) overuje samostatný loopback endpoint. Micrometer timer `taxido.pricing.routing.duration` eviduje počet dokončení a latenciu OSRM Route s pevnými tagmi `provider=osrm` a `outcome` (vrátane `OK`, `ROUTING_TIMEOUT` a ostatných aplikačných kódov). Po obnove služby sa ďalší úspešný request zobrazí ako `OK`. Tagy neobsahujú súradnice ani údaje o požiadavke.

OsrmRoutingProvider používa skutočný HTTP klient, pevný profil driving, lon/lat poradie, cestné metre
a sekundy bez prevodu na zaokrúhlené minúty. Zachová všetky stops v poradí. Overuje code/routes/legs,
waypoint poradie, snapping, metriky, Content-Type a veľkosť odpovede. Presmerovania ani HTTP proxy
nepoužíva; verejný demo server ani DNS hostname nie sú povolené. Bez geometrického fare fallbacku.

| Premenná | Default / pravidlo |
|---|---|
| TAXIDO_OSRM_ENABLED | Historické nastavenie zachované pre kompatibilitu; samo už routing nezapína. Použite `TAXIDO_ROUTING_PROVIDER=OSRM` |
| TAXIDO_OSRM_BASE_URL | Prázdna; origin `http[s]://<schválená interná IPv4>:<port>`, bez path/query/userinfo/fragment |
| TAXIDO_OSRM_ALLOWED_ADDRESSES | Prázdny allowlist IPv4, oddelený čiarkami; musí obsahovať endpoint IP |
| TAXIDO_OSRM_ALLOW_LOOPBACK | false; true iba pre explicitný lokálny mock/dev OSRM na 127.0.0.1 |
| TAXIDO_OSRM_COVERAGE_FILE | Schválený serverový JSON súbor pokrytia; žiadna klientská geografia |
| TAXIDO_OSRM_CONNECT_TIMEOUT | PT1S; 50 ms–5 s |
| TAXIDO_OSRM_RESPONSE_TIMEOUT | PT3S; aspoň connect timeout, najviac 10 s; zahŕňa celé telo |
| TAXIDO_OSRM_RETRIES | 1; povolené 0–1 retry pre transport/timeout alebo 502/503/504 |
| TAXIDO_OSRM_MAX_RESPONSE_BYTES | 262144; najviac 1048576, kontrola počas čítania |
| TAXIDO_OSRM_MAX_CONCURRENT | 4; rozsah 1–16, bez čakacej fronty |
| TAXIDO_OSRM_REQUESTS_PER_MINUTE | 60; rozsah 1–600 HTTP pokusov vrátane retry na jeden proces |
| TAXIDO_OSRM_MAX_SNAP_METERS | 100; rozsah 1–1000, kontrola waypoint distance aj geometrickej odchýlky |

SSRF guard povoľuje iba explicitne allowlistované RFC1918 IPv4. Metadata/link-local, verejné IP,
alternatívne IP zápisy a DNS sú odmietnuté pri štarte. Operátor musí allowlistovať iba vlastnú OSRM
inštanciu a obmedziť sieťový egress. Pri HTTPS musí certifikát overiteľne pokrývať IP; TLS overenie sa nevypína.
Pri vypnutom adaptéri endpoint ani pokrytie netreba; aplikácia vracia bezpečné 503.

OSRM nevracia tarifnú obec/región. PilotCoverage preto používa schválené konzervatívne obdĺžnikové
bunky **vnútri** overených obcí. [Prázdna šablóna](config/pilot-coverage.template.json) neobsahuje reálne dáta
a nedá sa použiť na aktiváciu. Súbor má `approvalReference` a 1–128 `cells`; každá obsahuje regionCode,
municipalityCode, minLatitude/maxLatitude/minLongitude/maxLongitude. Bunky sa nesmú prekrývať.
Všetky vstupné aj snapped body musia byť vo vnútri schváleného pokrytia a zhodnej klasifikácie.
Hraničný/neznámy bod sa odmietne ako 422 ROUTING_OUTSIDE_COVERAGE. Nejde o úplný register hraníc obcí.
Konzervatívne pokrytie treba pripraviť a nezávisle overiť; žiadne pilotné oblasti sa nevymýšľajú.

Pilotné sadzby zadáva overený ADMIN cez Bearer alebo cookie + CSRF:

PRICING-01 dodáva [konfigurovateľné interné demo sadzby a offline DRAFT postup](../docs/architecture/pilot-pricing.md).
Žiadny startup/Flyway seed ani automatická aktivácia nevzniká. Schválený regionálny kód a coverage
Bratislavy zatiaľ chýbajú; testovacie bunky ich nenahrádzajú. Produkčné anonymné pricing zostáva vypnuté.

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

HTTP request → routing → Pricing → PostgreSQL → GET scenár je testovaný s loopback OSRM mockom,
nie verejným internetom. Cenové rozpory web/API a otázka zastávky mimo obce pri rovnakých koncových
obciach zostávajú produktové rozhodnutia; PriceCalculator sa nemenil. Podrobnosti a bezpečné uvedenie
do prevádzky: [Routing report](../docs/migration/routing-implementation.md).

## Bookings (etapy 3B.1–3B.2)

Po samostatnom migrate/validate V1–V15 môže aktívny CUSTOMER s existujúcim platným profilom
vytvoriť okamžitú TAXI objednávku z vlastného neexpirovaného quote. CASH je iba dočasný vývojový
rozsah, nie produkčne schválená platobná politika. Reálny routing, coverage ani pilotné tarify sa neaktivujú.

| Endpoint | Výsledok |
|---|---|
| POST `/api/v1/bookings` | JSON quoteId/paymentMethod=CASH + Idempotency-Key, 201 + Location |
| GET `/api/v1/bookings/{id}` | Vlastná objednávka CUSTOMER, 200; cudzia/neexistujúca 404 |
| POST `/api/v1/bookings/{id}/cancel` | Vlastný SEARCHING → CANCELLED, 200; CANCELLED opakovanie bez nového auditu, iný stav 409 |

Príklad s existujúcim vlastným `$quoteId` a platným Bearer tokenom `$accessToken`:

```powershell
$bookingKey = [Guid]::NewGuid().ToString()
$bookingBody = @{ quoteId = $quoteId; paymentMethod = 'CASH' } | ConvertTo-Json -Compress
Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:8081/api/v1/bookings' `
    -Headers @{ Authorization = "Bearer $accessToken"; 'Idempotency-Key' = $bookingKey } `
    -ContentType 'application/json' -Body $bookingBody
```

Pri retry zachovajte `$bookingKey` aj `$bookingBody`. Povolený je jeden kľúč so 16–128 znakmi
`[A-Za-z0-9_-]`. Identický Account/operácia/kľúč/request vracia pôvodný 201 výsledok, aj po expirácii quote;
odlišný request s tým istým kľúčom vráti 409 IDEMPOTENCY_CONFLICT. Nový kľúč neobíde trvalý UNIQUE quote_id.
Raw kľúč sa neukladá ani neloguje; evidencia obsahuje SHA-256 kľúča a kanonického requestu.
Retencia je zatiaľ bez limitu, bez cleanup jobu/DELETE. Prípadné budúce TTL technických výsledkov
nesmie odstrániť trvalú poistku proti opätovnému použitiu quote.

Jediná transakcia zamkne živý Customer Account, vyrieši replay, načíta kontakty, cez Pricing.application
zamkne a overí quote a vloží Booking, všetky stops, CREATE audit a pôvodnú odpoveď pre idempotency.
DB UNIQUE je posledná poistka; zlyhanie rollbackne všetko a quote sa nespotrebuje.
Kontaktný aj úplný cenový/routing snapshot sú nemenné, neskoršie zmeny profilu/tarify ich neprepíšu.
Klient nemôže poslať cenu, tarifu, Customer/Driver/Vehicle ID, trasu ani stav; neznáme polia sa odmietajú.
Bearer/cookie/CSRF zostávajú zachované, bez Booking výnimky a bez ADMIN/DRIVER bypassu.

SEARCHING znamená čakanie na pridelenie cez Dispatch. Neznamená nájdeného vodiča, vozidlo, jazdu ani platbu.
BookingService.dispatchContext je interný read-only podklad: stav, kategória, usporiadané body trasy
a nullable searchDeadline a readiness aktívneho CUSTOMER s neuplynutým deadline.
Nemá verejný HTTP endpoint ani mutáciu stavu.
Bookings od 3C.2 vlastní aj autorizovaný SEARCHING → ASSIGNED prechod a audit; acceptance koordinuje Dispatch.
Podrobné DTO, chyby, schéma, transakčné kompromisy a legacy rozhodnutia:
[Bookings report](../docs/migration/bookings-implementation.md).

Storno prijíma prázdne telo alebo `{}`, bez cieľového stavu/identity/voľného dôvodu. Nevyžaduje nový
Idempotency-Key; opakovanie konkrétneho storna je no-op pod Booking row lockom. Zachová cenu,
kontakty, trasu a quote väzbu, neúčtuje fee a zapisuje CUSTOMER_CANCELLED audit. Creation replay
vracia pôvodný SEARCHING výsledok aj po storne/expirácii; aktuálny stav poskytuje GET.

Search politika aj scheduled worker sú **predvolene vypnuté**, produkčný timeout nie je potvrdený.
`TAXIDO_BOOKING_SEARCH_ENABLED=true` vyžaduje explicitné `TAXIDO_BOOKING_SEARCH_TIMEOUT` (ISO Duration,
kladné, mikrosekundy, technicky najviac P1D). Nový Booking dostane created_at + timeout, nezávisle od quote expiry.
Historické NULL deadliny sa nedopĺňajú, uložené deadliny sa spätne neprepočítavajú.
`TAXIDO_BOOKING_EXPIRATION_WORKER_ENABLED=true` navyše zapne plánovaný worker a vyžaduje enabled politiku.
Technické nastavenia: `TAXIDO_BOOKING_EXPIRATION_BATCH_SIZE` default 100 (1–500),
`TAXIDO_BOOKING_EXPIRATION_POLL_DELAY` default PT30S. Žiadny .env ani produkčné zapnutie sa nevykonalo.

Interné BookingService.expireDueBatch používa injektovaný Clock, SEARCHING s deadline<=now a
FOR UPDATE SKIP LOCKED, jednu ohraničenú transakciu bez externých volaní. Cancel zamyká Account → Booking;
worker iba Booking. Zmena statusu a audit sú atómové, pri chybe sa rollbackne celá dávka.
V súbehu cancel/expire vyhrá jeden prechod. SEARCHING možno zrušiť aj po deadline, kým worker nevyhral.
SEARCHING → ASSIGNED vykonáva autorizovaný acceptance flow 3C.2; zákaznícke storno po ASSIGNED sa odmieta. Úplná matica a práva:
[Booking State Machine](../docs/migration/booking-state-machine.md).

## Dispatch Offers (etapa 3C.1)

Pôvodný kontrakt 3C.1. Aktuálnu tvorbu ponúk a lehoty vlastní [PostGIS runbook](#postgis-only).

Ponuky vytvára iba interná DispatchService.offer(bookingId,driverId) z dôveryhodného kandidáta.
Nevzniká matching, automatický fan-out ani verejné CUSTOMER určenie vodiča. Pred tvorbou zamyká
Fleet shared context → zoradené Accounts FOR NO KEY UPDATE → Booking → Driver → Vehicle; znovu overí SEARCHING/readiness,
search deadline, aktívny DRIVER Account, APPROVED/online profil, presný aktívny assignment,
aktívne APPROVED vozidlo s rovnakou kategóriou a konzistentnú aktívnu Fleet alebo obe zdroje nezávislé.
Online neznamená voľnú kapacitu. Ponuka nemení Booking ani nerezervuje vodiča/vozidlo.

Trvalý UNIQUE booking/driver zabraňuje duplicitám aj po DECLINED/EXPIRED/REVOKED.
Re-offer nie je podporovaný; oprávnený technický retry vráti existujúce ID bez nového auditu/predĺženia TTL.
Offer a audit sa zapíšu v jednej transakcii. Acceptance 3C.2 je opísané nižšie.

| Driver endpoint | Správanie |
|---|---|
| GET `/api/v1/drivers/me/offers?page=0&size=20` | Vlastná história, created_at DESC/id DESC, page 0–10000, size 1–100, items/page/size/hasNext |
| GET `/api/v1/drivers/me/offers/{offerId}` | Vlastná ponuka, cudzia/neexistujúca zhodné 404 |
| POST `/api/v1/drivers/me/offers/{offerId}/accept` | Prázdne telo alebo `{}`, atómové ACCEPTED/ASSIGNED/ACTIVE kapacita + audity, 200; retry bez nových zápisov |
| POST `/api/v1/drivers/me/offers/{offerId}/decline` | Prázdne telo alebo `{}`, platný OFFERED → DECLINED; opakovanie DECLINED bez auditu |

Driver ID pochádza zo živej session. Bearer/cookie/CSRF aj zákaz zmiešaných transportov zostávajú zachované.
Aktuálne neplatná alebo EXPIRED/REVOKED ponuka dostane pri decline 409. Status/identity/reason vstupy sa odmietajú.
DTO neobsahuje zákaznícke kontakty, cenu, odmenu ani províziu. Trasa je iba približný preview
pickup/via/dropoff zaokrúhlený na 0.01 stupňa, nie navigačná trasa alebo poloha vodiča.

`status` je uložená história; `effectiveStatus`, `actionable` a `unavailabilityReason` odrážajú aktuálnu
platnosť podľa TTL, Bookingu, Driver/Vehicle/Fleet kontextu a kapacity. Po commite storna alebo pridelenia GET už neprezentuje
ponuku ako platnú, aj keď čaká na reconciliation. GET nič nezapisuje a čítacia projekcia nerezervuje kapacitu.
Interné reconcileBatch neskôr zapíše EXPIRED alebo REVOKED s auditom, bez spätnej závislosti Bookings na Dispatch.
Používa limitovanú dávku a FOR UPDATE SKIP LOCKED; TTL due majú prioritu, ostatné rotujú podľa last_checked_at.
Worker drží iba Offer zámky, cudzie moduly číta bez zámkov; neobsahuje externé HTTP a pri chybe rollbackne celú dávku.

**Default vytváranie aj worker sú vypnuté**, produkčný TTL sa nevymýšľa:
`TAXIDO_DISPATCH_OFFERS_ENABLED=true` vyžaduje explicitný `TAXIDO_DISPATCH_OFFER_TTL` (kladný ISO Duration,
mikrosekundy, technicky najviac P1D). `TAXIDO_DISPATCH_WORKER_ENABLED=true` zapne iba cleanup/reconciliation,
aj pri vypnutom vytváraní. Technické defaulty: `TAXIDO_DISPATCH_BATCH_SIZE=100` (1–500),
`TAXIDO_DISPATCH_POLL_DELAY=PT30S`. Platnosť ponuky sa nevydáva za quote expiry ani search deadline;
uplynutý search deadline ju zneplatní aj pred vlastným TTL. Žiadny .env ani produkčné rozosielanie sa nezapínalo.
Detailný model, audit/constraints, poradie zámkov a transakčný acceptance kontrakt:
[Dispatch Offers](../docs/migration/dispatch-offers-implementation.md).

## Atomic Driver Acceptance (etapa 3C.2)

`POST /api/v1/drivers/me/offers/{offerId}/accept` vyžaduje živú DRIVER session a vlastnú ponuku.
Úspech 200/no-store: bookingId, acceptedOfferId, status=ASSIGNED, driverId, vehicleId, confirmedAt.
Klient neposiela identitu, stav ani cenu. Bearer/cookie/CSRF zostávajú zachované, bez ADMIN override.
Retry tej istej ACCEPTED ponuky vráti pôvodný výsledok bez novej rezervácie alebo auditu.

Jedna READ_COMMITTED transakcia: Fleet shared context → odlišné zoradené Accounts FOR NO KEY UPDATE
→ Booking FOR UPDATE → Driver/Vehicle s refresh → všetky Booking Offers podľa UUID ASC
→ ACTIVE rezervácia → ACCEPTED/audit → Bookings.assignDriver/ASSIGNED/audit
→ ostatné OFFERED na REVOKED/BOOKING_ASSIGNED + audit → commit.
Cancellation zostáva Account → Booking, expiration worker iba Booking SKIP LOCKED a reconciliation
iba Offer SKIP LOCKED. Žiadne externé HTTP pod zámkami. Nezávislé acceptance sa globálne neserializujú;
Fleet/assignment writer používa existujúci výlučný gate. Account lock neblokuje FK audit KEY SHARE.

V13 vytvára dispatch_capacity_reservation so skutočnými FK a tromi partial UNIQUE indexmi pre ACTIVE
Booking/Driver/Vehicle. Composite deferred FK vyžaduje zhodnú ACCEPTED ponuku pri commite.
Booking audit viaže rezerváciu a DRIVER aktéra cez FK; status vlastní iba Bookings. Chyba rezervácie
alebo ktoréhokoľvek auditu rollbackne aj Booking, Offer a konkurentov. Historické snapshoty sa nemenia.
Runtime má na kapacite iba SELECT/INSERT. Uvoľnenie po dokončení/ukončení vyžaduje budúci autorizovaný
Booking lifecycle a novú úzku migráciu práv; offline/session expiry/spotrebovanie ponuky kapacitu neuvoľní.

Presný API/DB kontrakt, eligibility, idempotencia, riadené súbehy a otvorené riziká:
[Atomic Driver Acceptance](../docs/migration/dispatch-acceptance-implementation.md).
Pred runtime použitím vykonať samostatný migrate/validate V1–V13. Produkčný TTL/timeout ani zapnutie sa nemenili.

## Driver Arrival a aktívny Booking (etapa 3D.1)

| Endpoint | Výsledok |
|---|---|
| POST `/api/v1/drivers/me/bookings/{bookingId}/arrive` | Vlastná prijatá ASSIGNED objednávka → ARRIVED, serverový arrivedAt a jeden Booking audit; retry bez nových zápisov |
| GET `/api/v1/drivers/me/active-booking` | Vlastná objednávka z ACTIVE rezervácie, podporované ASSIGNED/ARRIVED/IN_PROGRESS stavy |

Obe API vyžadujú živý DRIVER účet/session a používajú Bearer alebo web cookie; cookie POST vyžaduje CSRF.
POST prijíma prázdne telo alebo `{}` a odmieta klientsky Driver/Vehicle/status/čas/reservation ID.
Odpoveď 200/no-store: bookingId, status, arrivedAt, startedAt, driverId, vehicleId a pôvodné stops v poradí
PICKUP/VIA/DROPOFF. ASSIGNED má arrivedAt=null. Bez Customer/Account/Quote/Reservation/audit/credential údajov.
Cudzia objednávka a chýbajúca aktívna rezervácia vracajú pri POST rovnaké 404; GET bez jazdy 404 ACTIVE_BOOKING_NOT_FOUND.
Neskorší stav nedostane zavádzajúci úspech ARRIVED, ale 409.

Dispatch koordinuje jednu READ_COMMITTED transakciu: účet vodiča FOR NO KEY UPDATE → Booking FOR UPDATE
→ Driver + refresh → revalidácia ACTIVE rezervácie → Bookings.arrive/status+arrived_at+audit → commit.
BookingService vlastní status, čas aj audit; Dispatch repository nemení Booking. Netreba Fleet/Vehicle/Offer zámky,
pretože pôvodná prijatá rezervácia zostáva immutable a ACTIVE; arrival neprerozdeľuje zdroje.
GET používa read-only REPEATABLE_READ snapshot. V14 pridáva iba arrived_at, časové CHECK,
ARRIVE/DRIVER_ARRIVED audit a UPDATE(arrived_at); bez nového indexu alebo release práva.

SUSPENDED/PENDING/REJECTED Driver nemôže vykonať POST ani retry. Pri platnej DRIVER roli/session stále
môže čítať vlastné pridelenie. Offline/administratívne zmeny assignmentu alebo vozidla neprepíšu prijaté
Driver/Vehicle ID a kapacitu neuvoľnia; role/account/session revokácia zastaví obe API.
ARRIVED je manuálne potvrdenie vodiča bez GPS/geofencing dôkazu. Od 3D.2 nadväzuje manuálny START/IN_PROGRESS.
Nevzniká COMPLETED, čakací poplatok, notifikácia, platba ani automatický timeout/release.

Podrobný kontrakt, idempotencia, bezpečnosť a súbehy: [Driver Arrival](../docs/migration/ride-arrival-implementation.md).
Pred runtime použitím samostatne aplikujte migrate/validate V1–V14; produkčná DB ani trvalý Compose volume sa nemenili.

## Start Ride (etapa 3D.2)

`POST /api/v1/drivers/me/bookings/{bookingId}/start`, DRIVER, prázdne telo alebo `{}`.
Overí vlastnú ACTIVE rezerváciu, živý účet/session/DRIVER rolu a APPROVED profil, pôvodný ASSIGN audit,
ARRIVED/arrived_at a zhodný ARRIVE audit. Bookings vykoná jediný nový prechod ARRIVED → IN_PROGRESS,
serverový started_at>=arrived_at a jeden DRIVER_STARTED_RIDE audit v tej istej transakcii.
Úspech 200/no-store používa DriverBookingView: bookingId, status, arrivedAt, startedAt, driverId, vehicleId a stops.
GET `/api/v1/drivers/me/active-booking` teraz podporuje aj IN_PROGRESS a oba časy.
Klient neurčuje identitu, status, časy, rezerváciu, cenu ani payment status; neznáme polia sú 400.
Bearer/cookie/CSRF, zákaz zmiešaných transportov a ownership zostávajú zachované, bez ADMIN override.

START aj arrival používajú Account FOR NO KEY UPDATE → Booking FOR UPDATE → Driver + refresh,
READ_COMMITTED a jednu spoločnú JDBC/JPA transakciu. Netreba dodatočný Fleet/Vehicle/Offer zámok.
Rezervované vozidlo pochádza výhradne z pôvodnej rezervácie/ACCEPTED ponuky; zmena administratívneho
assignmentu ho neprepíše. Kapacita zostáva ACTIVE, Offer ACCEPTED, assignment a arrived_at bez zmeny START.
V15 pridáva started_at, časové/stavové CHECK, audit a UPDATE(started_at), bez release práva alebo nového indexu.

Retry v IN_PROGRESS vráti pôvodný výsledok bez nového času/auditu/rezervácie. ARRIVE po START a START po
neskoršom terminálnom stave vracajú 409 bez regresie. SUSPENDED/PENDING/REJECTED profil má POST vrátane retry
odmietnutý; GET vlastnej jazdy zostáva pri živej DRIVER identite dostupný. Role/account/session strata zastaví aj GET.
Žiadne automatické recovery/ABORTED, uvoľnenie po offline/session expiry alebo GPS dôkaz štartu.
PriceQuote, price/customer/route snapshot, quote väzba a CASH payment_method zostávajú nemenné;
nevzniká konečné vyúčtovanie, platba, čakací poplatok ani meter.

Kontrakt a riadené súbehy: [Start Ride](../docs/migration/ride-start-implementation.md).
Pred runtime použitím samostatne aplikujte migrate/validate V1–V15. Produkcia a trvalý Compose volume sa nemenili.

## GitHub Actions Backend CI (3S.4)

[Agregovaná CI](../.github/workflows/ci.yml) vyberá reusable [Backend CI](../.github/workflows/backend-ci.yml)
pri zmenách backendu, infra a spoločných súborov v PR do `main`, ako aj pri úplnom manuálnom dispatchi.
Stabilný názov jobu je `Backend verify (Java 21)`. Novší beh rovnakého PR alebo manuálneho refu zruší
predchádzajúci rozbehnutý beh. [Git workflow a výber kontrol](../docs/development/workflow.md).

Jeden GitHub-hosted `ubuntu-24.04` job má limit 45 minút. Po checkout bez uložených Git credentials
nastaví Temurin JDK 21 a Maven dependency cache podľa `backend/pom.xml`. Overí dostupnosť Docker
servera aj jeho Linux režim, otestuje CI a staging preflight a z adresára `backend/` vykoná:

```bash
./mvnw --batch-mode --no-transfer-progress verify
```

Wrapper určuje Maven 3.9.12. Nepoužívajú sa test filtre, skip flags, vylúčenie concurrency/security
sád, automatické opakovanie ani `continue-on-error`. Nenulový návrat Maven verify nechá job červený;
neskoršie uloženie reportov ho nezmení na zelený. Python 3 na Ubuntu runneri kontroluje pomocné
skripty samostatne od Java integračných testov. Po úspechu job overí balené migrácie V1–V56,
publikuje JAR, `SHA256SUMS` a provenance s testovaným checkoutom na 14 dní.

Testcontainers si vytvorí PostgreSQL/PostGIS, pripraví DB roly a migrácie V1–V56 a spustí
existujúce HTTP, concurrency, security a demo scenáre. `taxido_migration` ostáva oddelený od
runtime `taxido_app`; ADMIN provisioning testy používajú vlastný izolovaný principal. Testy sa pri
nedostupnom Docker engine nepreskakujú. CI nespúšťa Compose ani nečíta lokálny `.env`, nevyžaduje
GitHub DB/SMTP secrets a e-mailové testy smerujú iba do dočasného Mailpit. Routing je lokálny mock.
Ryuk a Spring kontexty vykonávajú cleanup; job beží na jednorazovom hosted runneri.

Použité oficiálne actions sú pripnuté na celé commit SHA, nie pohyblivé tagy. Verzie a SHA boli
overené cez GitHub API oficiálnych repozitárov 25. 10. 2026:

| Action | Overená verzia | Commit SHA |
|---|---|---|
| [actions/checkout](https://github.com/actions/checkout/releases/tag/v7.0.1) | v7.0.1 | `3d3c42e5aac5ba805825da76410c181273ba90b1` |
| [actions/setup-java](https://github.com/actions/setup-java/releases/tag/v6.1.0) | v6.1.0 | `b843ebf9b913146b38da2eaa7aeddf76074ae1ad` |
| [actions/upload-artifact](https://github.com/actions/upload-artifact/releases/tag/v7.0.2) | v7.0.2 | `cf430e030ddbb5b0abf93d22962f4752f3646cd9` |

Všetky tri deklarujú runtime Node 24; používame aktuálny GitHub-hosted runner. Jediné explicitné
`GITHUB_TOKEN` oprávnenie je `contents: read`; ostatné nie sú udelené. Workflow nežiada repo secrets,
write/checks/deploy/OIDC oprávnenia, nepoužíva `pull_request_target` ani produkčné prostredie.
Upload artefaktov používa runtime mechanizmus action bez pridania `actions: write`.
Pri aktualizácii action overte nový release a jeho SHA; samotné pinovanie nenahrádza review zmien.

### Reporty pri zlyhaní

Úplné lokálne výsledky Maven sú v `backend/target/surefire-reports/`. Surové XML obsahujú JVM
properties, stdout/stderr a pri chybách môžu obsahovať citlivé hodnoty z diagnostiky. CI ich preto
nekopíruje priamo do artefaktov. [.github/scripts/sanitize_surefire.py](../.github/scripts/sanitize_surefire.py)
vytvorí nové XML iba z povolených polí: názov sady/triedy, metóda a poradové číslo prípadu, počty,
čas a stav failure/error/skipped. Vynechá parametre, properties, message/type atribúty výnimiek,
stack traces, stdout/stderr aj ľubovoľné ďalšie XML polia. Chybné XML odmietne bez uploadu raw súboru.

Pri zlyhaní Maven kroku sa do sekcie **Actions → run → Artifacts** uloží len
`backend/target/ci-reports/` pod názvom `backend-surefire-<run_id>-<run_attempt>`, s retenciou 7 dní.
Ak Maven zlyhal pred testami, artefakt obsahuje len vysvetlenie, že Surefire XML nevznikli. Predčasná
chyba checkout/JDK/Docker nemá Surefire reporty. Pri zrušení alebo tvrdom job timeoute sa dokončenie
uploadu negarantuje. Výstup pri zlyhaní obsahuje len sanitizovaný priečinok reportov.
Sanitizácia obmedzuje únik z reportov. Maven/GitHub job log je samostatný kanál a pri
nových testoch treba ďalej dodržiavať zákaz logovania tajomstiev.

### Lokálna reprodukcia a hranice overenia

V čistom checkout s JDK 21 a bežiacim Linux Docker enginom spustite z `backend/` rovnaký wrapper
príkaz vyššie. Na Windows použite `.\mvnw.cmd -B -ntp verify` a podľa potreby existujúci JDK
socket-directory workaround nižšie. Nepridávajte produkčné credentials ani nenahrádzajte runtime
datasource migration účtom. Pri červenom CI skontrolujte prvý zlyhaný krok a sanitizovanú sadu/metódu,
potom lokálne čítajte úplný report v `target/surefire-reports/`. Celý verify zostáva rozhodujúci;
cielený recheck nie je náhradou celého CI behu.

Kontrolu sanitizéra možno z `backend/` zopakovať bez DB:

```bash
python3 -B -m unittest discover -s ../.github/scripts -p 'test_*.py'
python3 -B ../.github/scripts/sanitize_surefire.py target/surefire-reports target/ci-reports
```

Stav pri príprave 3S.4: workflow prešiel lokálnym **actionlint 1.7.12** (bez externého ShellCheck/Pyflakes),
tri sanitizačné testy prešli a sanitizér zachoval počty aj všetkých 1 354 prípadov z 32 existujúcich
Surefire sád. Simulovaný wrapper s návratom 42 pod Bash `-e -o pipefail` potvrdil zastavenie kroku;
nejde o nový Maven testovací beh. Skorší úplný lokálny verify z 25. 10.
2026 prešiel 1 354/1 354; pri tejto CI konfiguračnej zmene sa celý Maven verify neopakoval.
Toto je lokálne overenie pred publikovaním workflow; výsledok prvého skutočného GitHub Actions behu
sa zaznamená v PR súvisiacom s [Issue #2](https://github.com/jelgorn/TAXIDO/issues/2).
Lokálny Windows test s Linux Docker enginom nenahrádza Linux GitHub-hosted beh. V PR z
`ci/backend-validation` do `main` treba vyhodnotiť skutočný Actions výsledok vrátane 1 354 testov,
runtime ACL a cleanupu. Až po úspešnom vzdialenom behu možno tento job označiť za overený alebo
nastaviť ako required check.

CI zatiaľ neoveruje React/Android klientov, reálny routing/coverage/tarify, platby, externé SMTP/SMS,
produkčný TLS/proxy, produkčné credentials/DB, zálohy/restore, záťaž/soak alebo deployment. JAR sa
zostaví cez verify, ale samostatný packaged-JAR smoke sa v tomto workflow nespúšťa. Dostupnosť runnerov,
Actions povolenia/minúty súkromného repozitára, cold dependency/image downloads a dostatočnosť
30-minútového timeoutu treba potvrdiť prvým vzdialeným behom. Nepribúda automatický deployment,
Kubernetes, aplikačná infraštruktúra ani všeobecný bezpečnostný/SAST/dependency audit.

## Automatizované testy a build

```powershell
.\mvnw.cmd -B -ntp verify
```

Testy vyžadujú Docker a pri nedostupnom engine zámerne zlyhajú; žiadny H2 ani automatické preskočenie.
Testcontainers vytvorí nové PostgreSQL a Mailpit kontajnery na náhodných portoch, použije rovnaký bootstrap rolí ako Compose,
náhodné jednorazové heslá a samostatný migration účet. Aplikácia potom štartuje s runtime účtom
a reálnym HTTP serverom na náhodnom porte. Nepotrebuje lokálny `.env` ani bežiaci Compose projekt.

Testy pokrývajú kontext, V1 až V20, opakovanie, úspešnú checksum validáciu aj odmietnutie upraveného SQL,
runtime CRUD, odmietnuté CREATE/ALTER/DROP/TEMP/TRUNCATE, izoláciu Flyway histórie/roly a HTTP pravidlá.
Identity testy navyše pokrývajú registráciu, verifikáciu/replay/expiry, PBKDF2, bearer sessions/revokáciu,
RBAC, rate limiting, súbehy, ochranu logov a bounded retry pri zlyhaní SMTP. Žiadny test neodosiela externé e-maily.
Webové testy pridávajú reálny HTTP cookie flow, CSRF pred loginom/po login/logout, expiry/revokáciu,
zmiešané transporty, spoločný testovací POST s RBAC, cookie atribúty a odmietnutie nebezpečnej konfigurácie.
HTTP test klient posiela Secure cookies explicitne; reálny prehliadač s TLS/proxy bude treba overiť pri nasadení.
Etapa 2A.2: **136 testov, 0 failures/errors/skipped, BUILD SUCCESS**; 100 pôvodných + 36 nových.
Nové kontroly zahŕňajú reálny HTTP refresh pre oba transporty, súbehy a replay, expirácie/revokáciu,
logout po access expirácii, retenciu verifierov, V2→V3 upgrade/validate a runtime oprávnenia.
V etape 2A.2 Bootstrap očakával verziu 3 a checksum fixture obsahovala V3; aktuálne očakáva V20.
Aktuálny build log je `target/refresh-verify.log`; lokálny Compose volume sa v tejto etape nemenil.
Etapa 2A.3: **178 testov, 0 failures/errors/skipped, BUILD SUCCESS**; pôvodných 136 + 39 reset HTTP/SMTP
scenárov + 3 kontroly TTL konfigurácie. Testované sú aj skutočné DB lock waits reset/login/refresh,
atomický rollback pri chybe revokácie a bounded SMTP retry. Aktuálny log: `target/password-reset-verify.log`.
V4 upgrade a column UPDATE grant sú zohľadnené v migračných/oprávňovacích regresiách; scenáre sa neodstraňovali.
Etapa 2B.1: **231 testov, 0 failures/errors/skipped, BUILD SUCCESS**; zachovaných 178 + 51 Customer
integračných scenárov + 2 kontroly hraníc modulov. Overený je aj V4→V5 upgrade, profilové constraints/práva,
súbežný create/PATCH, Bearer/cookie/CSRF a JPA/JDBC rollback. Aktuálny log je `target/customers-verify.log`.
Migrácie V1–V4 a pôvodné architektonické dokumenty sa nemenili. Pred použitím lokálneho Compose DB
vykonajte explicitný migration príkaz uvedený vyššie; jeho volume sa automaticky nemenil.
Etapa 2B.2A: **281 testov, 0 failures/errors/skipped, BUILD SUCCESS**; zachovaných 231 + 48 Drivers/Vehicles
integračných scenárov + 2 nové module-boundary kontroly. Overený V5→V6 upgrade, dual partial UNIQUE,
história, ADMIN/session kontroly, self-approval zákaz, vlastné Bearer/cookie API, concurrent assignment/suspension,
JPA cache refresh a runtime column práva. Aktuálny log: `target/drivers-vehicles-verify.log`.
V1–V5 ostali nezmenené; lokálny Compose DB sa automaticky nemigroval. Docker startup bol obnovený
odložením chybného dočasného run priečinka, bez resetovania nastavení alebo volumes; podrobnosti v novom reporte.
Etapa 2B.2B: **324 testov, 0 failures/errors/skipped, BUILD SUCCESS**; zachovaných všetkých 281 + 43 nových
onboarding/admin scenárov. Overený V6→V7 upgrade, atomický role/profile/audit rollback, súbehy,
schvaľovanie/história, vozidlá/väzby, Bearer/cookie/CSRF, append-only runtime práva a lokálny ADMIN bootstrap.
Aktuálny log: `target/onboarding-verify.log`. Zabalený bootstrap navyše bezpečne odmietol nepotvrdený CLI štart.
V1–V6 a pôvodné architektonické dokumenty zostali nezmenené. Trvalý Compose volume sa nemenil:
pred jeho použitím treba explicitný migrate/validate V1–V7. Žiadny reálny účet sa automaticky nepovýšil.
Etapa 2B.2C: **380 testov, 0 failures/errors/skipped, BUILD SUCCESS**; zachovaných 324 + 54 Fleet
integračných scenárov + 2 nové module-boundary kontroly. Overený V7→V8 upgrade, fleet/nested IDOR,
okamžitá revokácia aj po čakaní na zámok, súbeh affiliation/assignment, história bez úniku presunutých
údajov, audit rollback, scoped oprávnenia, samostatné zdroje, approval pravidlá a Bearer/cookie/CSRF.
Aktuálny log: `target/fleet-verify.log`. V1–V7 zostali nezmenené; trvalý Compose volume sa automaticky
nemigroval. Pred runtime použitím vykonať explicitný migrate/validate V1–V8. Legacy a frontend zostali nezmenené.
Etapa 3A: **462 testov, 0 failures/errors/skipped, BUILD SUCCESS**; zachovaných všetkých 380 + 62 Pricing
integračných, 12 calculator, 6 configuration a 2 module-boundary scenáre. Overený V8→V9 upgrade,
staticky odvodené legacy km/minimum/DPH regresie, BigDecimal/HALF_UP, immutable quote/verzie,
region/category priorita, expiry/vlastníctvo, routing failure a transaction hranica, súbehy a runtime práva.
Aktuálny log: `target/pricing-verify.log`. V1–V8 zostali nezmenené. Trvalý Compose volume sa nemenil;
pred použitím vykonať explicitný migrate/validate V1–V9. Žiadna pilotná tarifa ani reálny routing sa neaktivovali.
Etapa 3A.1: **518 testov, 0 failures/errors/skipped, BUILD SUCCESS**; zachovaných 462 + 36 OSRM
mock scenárov + 20 HTTP/PostgreSQL integračných scenárov. Overený multi-stop HTTP quote flow,
timeout vrátane tela, retry/size/concurrency/rate limity, SSRF/redirect ochrana, chybný JSON/metriky,
NoRoute/NoSegment, ADMIN tarifná publikácia/konflikty, starý snapshot, expiry/IDOR a cookie/CSRF.
Aktuálny log: `target/routing-verify.log`. PriceCalculator a V1–V9 sa nemenili, nová migrácia nevznikla.
Reálny endpoint, coverage ani pilotná tarifa sa neaktivovali; mock/test tarify zostali len v izolovaných testoch.
Etapa 3B.1: **569 testov, 0 failures/errors/skipped, BUILD SUCCESS**; zachovaných 518 + 49 Booking
integračných scenárov + 2 nové module-boundary kontroly. Overené quote → Booking cez lokálny OSRM mock,
immutable snapshoty/poradie stops, Customer/RBAC/IDOR, CASH/input kontrola, idempotency/replay/súbehy,
rollback každej časti zápisu, strata HTTP odpovede po commite, Bearer/cookie/CSRF,
V9→V10 upgrade/validate/opakovanie, DB UNIQUE/FK/CHECK a append-only runtime práva.
Build 2026-10-24: `target/bookings-verify.log`, úspešné zabalenie JAR; V1–V9 a pôvodné architektonické
dokumenty majú nezmenené SHA-256. Migračné očakávania starších testov/checksum fixture boli aktualizované
na V10, pôvodné scenáre zostali zachované. Legacy, web, Android a trvalý Compose volume sa nemenili.
Pred runtime použitím treba samostatný migrate/validate V1–V10. Bez produkčnej migrácie a Git commitu.
Etapa 3B.2: **626 testov, 0 failures/errors/skipped, BUILD SUCCESS**; zachovaných všetkých 569.
Pridaných 43 Booking state integračných scenárov, 13 konfigurácia/matica a 1 architektonická kontrola SQL hranice.
Overené CANCEL/EXPIRE, opakovania, deadline nezávislý od quote expiry, CUSTOMER/ownership/cookie/CSRF,
skutočné súbehy, SKIP LOCKED a dávky, rollback stavu/auditu vrátane celého batchu, immutable snapshoty,
creation replay po storne, V10→V11 s historickým Bookingom, úzke UPDATE práva a append-only audit.
Build 2026-10-24: `target/booking-state-verify.log`, úspešne zabalený Spring Boot JAR.
V1–V10 aj tri pôvodné architektonické dokumenty zostali nezmenené; staršie migračné testy/checksum fixture
očakávajú V11 bez odstránenia pôvodných scenárov. Produkčný timeout nie je zvolený a politika/worker sú vypnuté.
Legacy, React, Android, trvalý Compose volume a produkcia sa nemenili; bez Git commitu.
Pred runtime použitím vykonať samostatný migrate/validate V1–V11.
Etapa 3C.1: **710 testov, 0 failures/errors/skipped, BUILD SUCCESS**; zachovaných všetkých 626.
Pridaných 70 Dispatch integračných scenárov, 12 konfiguračných kontrol a 2 kontroly hraníc modulov.
Overené adresné ponuky/eligibility cez reálne approval flows, driver HTTP/RBAC/IDOR/stránky/preview,
Bearer/cookie/CSRF, decline/retry, TTL/search deadline/storno a reconciliation,
súbehy creation/decline/worker/administratívnych zmien, SKIP LOCKED, ohraničené spracovanie,
rollback Offer aj auditu vrátane celej dávky, V11→V12, constraints a úzke runtime oprávnenia.
Build 2026-10-24: `target/dispatch-verify.log`, úspešne zabalený Spring Boot JAR.
Kontrolované všetky 21 pôvodné testovacie sady; ich počty neklesli. Migračné očakávania/checksum fixture
sa aktualizovali na V12, V1–V11 a tri pôvodné architektonické dokumenty majú nezmenené SHA-256.
Dispatch enabled/worker-enabled zostali false, TTL bez produkčnej hodnoty. Bez rozosielania ponúk,
acceptance, rezervácie kapacity, produkčnej migrácie alebo Git commitu. Legacy, React a Android sa nemenili.
Pred runtime použitím vykonať samostatný migrate/validate V1–V12.
Etapa 3C.2: **777 testov, 0 failures/errors/skipped, BUILD SUCCESS** (24. 10. 2026, 12:13 CEST).
Zachovaných všetkých 710 pôvodných scenárov v 23 pôvodných sadách; počet testov každej sady zostal zhodný.
Pridaných 67 acceptance integračných scenárov. Overené atómové OFFERED → ACCEPTED a SEARCHING → ASSIGNED,
kapacita Driver/Vehicle, audity/rollback vrátane konkurentov, idempotentný retry po strate TCP odpovede,
RBAC/Bearer/cookie/CSRF, aktuálna eligibility aj riadené súbehy s admin/Fleet/assignment zmenami.
Tri UNIQUE konflikty používajú skutočné paralelné PostgreSQL transakcie a pozorované lock waits;
nezávislé prijatia prešli spoločnou bariérou bez globálnej serializácie. Overený V12 → V13 upgrade s históriou,
deferred FK pri commite, runtime SELECT/INSERT práva rezervácií a architektonické hranice.
SHA-256 všetkých V1–V12 zostali zhodné s východiskovým stavom. Staré migračné/checksum očakávania sú na V13;
state matrix a zákaz ADMIN override odrážajú nový rozsah bez odstránenia pôvodných scenárov.
Log: `target/dispatch-acceptance-verify.log`, porovnanie sád/hashov: `target/dispatch-acceptance-verification.json`.
Spring Boot JAR bol úspešne zabalený. Konfigurácia TTL/worker/timeout zapnutia sa nemenila.
Legacy, React, Android, produkcia a trvalý Compose volume zostali nedotknuté; bez Git commitu.
Pred runtime použitím vykonať samostatný migrate/validate V1–V13. Ďalší Ride Execution/release lifecycle sa neimplementoval.
Etapa 3D.1: **823 testov, 0 failures/errors/skipped, BUILD SUCCESS** (24. 10. 2026, 12:33 CEST).
Zachovaných všetkých 777 pôvodných scenárov v 24 sadách s rovnakým počtom v každej sade + 46 nových arrival scenárov.
Overené serverové arrived_at a ASSIGNED → ARRIVED, jeden audit/retry vrátane straty TCP odpovede,
ACTIVE rezervácia bez zmeny, immutable snapshoty/assignment, driver active-booking read model,
RBAC/ownership/Bearer/cookie/CSRF, audit rollback a obidva riadené súbehy suspension/arrival.
V13 → V14 upgrade zachoval historický ASSIGNED Booking, acceptance audit, Offer a kapacitu; runtime práva
aj architektonické hranice prešli. SHA-256 V1–V13 zostali zhodné s východiskom.
Log: `target/ride-arrival-verify.log`, porovnanie pôvodných sád/hashov: `target/ride-arrival-verification.json`.
Spring Boot JAR bol zabalený. Bez produkčnej migrácie, Git commitu, zmien legacy/React/Android alebo trvalého Compose volume.
Ďalší START RIDE lifecycle/3D.2 sa neimplementoval; arrival kapacitu neuvoľňuje.
Etapa 3D.2: **875 testov, 0 failures/errors/skipped, BUILD SUCCESS** (24. 10. 2026, 13:08 CEST).
Zachovaných 823 pôvodných scenárov v 25 sadách s rovnakým počtom v každej sade + 52 nových START scenárov.
Overené ARRIVED → IN_PROGRESS, serverový started_at>=arrived_at, zachovanie arrival/kapacity/snapshotov/CASH,
START audit a rollback, response-loss retry, active-booking IN_PROGRESS, RBAC/ownership/Bearer/cookie/CSRF.
Riadené súbehy: dvojitý START, oba poradia START/ARRIVE, suspension a administratívnej výmeny vozidla,
ďalšia acceptance a vehicle partial UNIQUE počas START. V14→V15 zachoval historické ARRIVED a ACTIVE rezerváciu.
SHA-256 V1–V14 nezmenené; runtime práva a modulové hranice prešli. Spring Boot JAR bol zabalený.
Log: `target/ride-start-verify.log`; porovnanie sád/hashov: `target/ride-start-verification.json`.
Po všetkých testoch Surefire zaznamenal 30-sekundový timeout pri shutdown JVM a fork ukončil;
dump ukazuje Spring shutdown hook čakajúci v HikariPool.shutdown. Testy aj Maven skončili úspešne,
cleanup cached testovacích kontextov/poolov zostáva samostatná infraštruktúrna poznámka, podrobnosti v START reporte.
Bez Git commitu, produkčnej migrácie, zmien legacy/React/Android a trvalého Compose volume.
COMPLETED/ABORTED, release kapacity, platby a GPS sa neimplementovali; ďalšia 3D.3 sa automaticky nezačala.
Reporty sú v `target/surefire-reports/`, JAR v `target/`.

## Complete Ride a atómový release (3D.3)

`POST /api/v1/drivers/me/bookings/{bookingId}/complete`, DRIVER Bearer alebo cookie + CSRF,
prázdne `{}` alebo chýbajúce telo. Vlastná IN_PROGRESS jazda, APPROVED profil a úplná prijatá história.
Odpoveď: bookingId, COMPLETED, arrivedAt, startedAt, completedAt, pôvodné driverId/vehicleId, completed=true;
Cache-Control no-store. Identita, časy, cena ani platba sa neposielajú od klienta.

Dispatch koordinuje jednu READ_COMMITTED transakciu; Bookings vlastní prechod/čas/audit,
Dispatch pôvodnú reservation ACTIVE → RELEASED, released_at=completed_at a RIDE_COMPLETED audit.
Poradie: Account FOR NO KEY UPDATE → Booking FOR UPDATE → Driver + refresh → pôvodné rezervované
Vehicle + refresh → Reservation FOR UPDATE → audity. Commit uvoľní kapacitu pre ďalší oprávnený accept.
V16 deferred FK zabránia čiastočnému completion/release alebo chýbajúcim auditom; runtime nemá DDL,
DELETE, audit UPDATE ani všeobecné ID/snapshot UPDATE práva. Reservation história sa zachová.

Retry načíta pôvodnú RELEASED rezerváciu a overí úplnú receipt, neprepisuje časy/audity a neuvoľní
novú jazdu. Suspension/strata identity bráni aj retry; recovery sa nepridáva. Aktívne čítanie vodiča
po COMPLETE vráti 404 alebo ďalšiu ACTIVE jazdu. Customer Booking GET ukazuje tri časy v jednom snapshote.
Creation replay ostáva pôvodný SEARCHING výsledok. **COMPLETED != PAID**: quote, cena, trasa,
kontakty a CASH zostávajú nezmenené, nevzniká potvrdenie platby alebo taxameter.

Pred runtime použitím samostatne aplikujte migrate/validate V1–V16. Historické neúplné COMPLETED/RELEASED
sa nebackfillujú vymyslenými časmi/dôvodmi a API ich neuzná ako úspešný retry.
Podrobný kontrakt, constraints, súbehy, rollbacky a otvorené recovery riziká:
[Complete Ride implementácia](../docs/migration/ride-completion-implementation.md).

Surefire/Hikari problém bol pred 3D.3 reprodukovaný na pôvodných 875 testoch a opravený pomocou
DirtiesContext AFTER_CLASS: Spring pool sa zatvorí pred class-scoped Testcontainer DB.
Diagnostický verify: 875/0 failures/0 errors/0 skipped, 17/17 poolov riadne zatvorených,
bez zvýšenia timeoutov, skipovania testov alebo vynúteného JVM shutdown.
Logy: `target/completion-shutdown-reproduction.log`, `target/completion-shutdown-fixed-verify.log`.
Konečný completion verify (24. 10. 2026, 16:21 CEST): **BUILD SUCCESS, 966 testov,
0 failures/errors/skipped**, exit 0 a úspešný JAR repackage. Zachovaných všetkých 875 pôvodných scenárov
v 26 sadách s rovnakými počtami + 91 nových completion scenárov; riadené súbehy a rollbacky prešli.
SHA-256 V1–V15 nezmenené. Všetkých 18/18 Hikari poolov sa riadne zavrelo, bez forced JVM exit,
zostávajúcich Maven/fork procesov alebo dočasných PostgreSQL/Ryuk kontajnerov.
Log: `target/ride-completion-verify.log`; dôkazy: `target/ride-completion-verification.json`,
`target/ride-completion-process-check.json`. Bez Git commitu alebo produkčnej migrácie.

## Administrative Ride Recovery (3D.4)

Pôvodný kontrakt 3D.4. Od V35 sú oba HTTP endpointy odstránené a existujúce dáta ABORTED zostávajú čitateľné.

Pilotná politika: globálny ADMIN môže ukončiť nedokončenú službu z ASSIGNED, ARRIVED alebo IN_PROGRESS
ako ABORTED. Pred produkciou potvrdiť rozšírený význam oproti pôvodnému domain-modules návrhu.
SEARCHING zostáva CANCELLED/EXPIRED, COMPLETED je nemenné a ABORTED sa nereaktivuje.

| Endpoint | Kontrakt |
|---|---|
| GET `/api/v1/admin/bookings/{bookingId}` | ADMIN-only minimálny snapshot aktívnej pridelenenej jazdy a kapacity, bez note/kontaktov/ceny |
| POST `/api/v1/admin/bookings/{bookingId}/abort` | ADMIN, povinný Idempotency-Key, JSON reasonCode a voliteľná note do 500 znakov |

Reason codes: DRIVER_UNAVAILABLE, VEHICLE_BREAKDOWN, SAFETY_INCIDENT, OPERATIONAL_FAILURE, OTHER.
Note nesmie byť prázdna, s okrajovými medzerami alebo riadiacimi znakmi. Žiadne client actor/status/time/price polia.
Odpoveď 200: bookingId, previousStatus, ABORTED, abortedAt, capacityReleased=true, decisionId; no-store.
Existujúci Bearer alebo cookie + CSRF, živá ADMIN session/účet/rola. Fleet Manager, DRIVER ani CUSTOMER
nemajú override. Recovery funguje aj pri suspension/disabled/role/session strate pôvodného vodiča.

Jedna READ_COMMITTED transakcia; Bookings vlastní stav/čas/rozhodnutie, Dispatch pôvodnú rezerváciu
ACTIVE → RELEASED s released_at=aborted_at a RIDE_ABORTED release auditom odkazujúcim na decisionId.
Accounts ADMIN/Driver distinct+sorted FOR NO KEY UPDATE → Booking FOR UPDATE → Driver + refresh
→ pôvodné Vehicle + refresh → Reservation FOR UPDATE → audity. Žiadne neskoré Accounts/Fleet/Offer locks.
Commit je linearizačný bod; ďalší accept smie využiť kapacitu až po commite a pri aktuálnej eligibility.

Idempotency-Key má existujúci formát 16–128 ASCII písmen/číslic/_/-. Append-only rozhodovací audit
zároveň uchováva ADMIN-scoped key/request SHA-256. Rovnaký kľúč a obsah vrátia pôvodný výsledok,
iný Booking/reason/note dostane 409 IDEMPOTENCY_CONFLICT. Iný ADMIN ani nový odlišný príkaz po ABORTED
nevytvoria druhé rozhodnutie/release. Retry overuje celú historickú RELEASED receipt, nedotkne sa novej jazdy.
V17 deferred FK vyžadujú kompletný doklad pri commite; chyba release/auditu rollbackne aj kľúč.
Nekonzistentné dáta sa odmietajú RECOVERY_STATE_INCONSISTENT a vyžadujú samostatné vyšetrovanie.

Customer GET ukazuje abortedAt a pôvodné časy bez internej poznámky/reason. Driver active-booking
ABORTED nevracia. Snapshoty, quote, tarifa, trasa a CASH sa nemenia. **ABORTED != COMPLETED != PAID**;
žiadny automatický refund, poplatok, odmena ani vyúčtovanie. Driver/Vehicle/Fleet sa neaktivujú.
Pred runtime štartom samostatne migrate/validate V1–V20; produkčná migrácia sa automaticky nevykonala.

[Podrobný recovery kontrakt a výsledky](../docs/migration/ride-recovery-implementation.md).
Cielený PostgreSQL/HTTP beh: 129 nových recovery scenárov bez failures/errors/skipped.
Plný verify 24. 10. 2026, 17:23 CEST: **BUILD SUCCESS, 1 095 testov,
0 failures/errors/skipped**, exit 0 a úspešný JAR repackage. Zachovaných všetkých **966 pôvodných
scenárov v 27 sadách** s rovnakými počtami + **129 recovery scenárov**. Oba celé lifecycle,
riadené súbehy, rollbacky a nové read API prešli. SHA-256 V1–V16 nezmenené.
Všetkých **19/19 Hikari poolov** sa riadne zatvorilo; bez forced JVM shutdown a zvyšných Maven/fork
procesov alebo dočasných PostgreSQL/Ryuk kontajnerov. Nové testové owner spojenie sa explicitne zatvára.
Log: `target/ride-recovery-verify.log`; dôkazy: `target/ride-recovery-verification.json`,
`target/ride-recovery-process-check.json`. Bez Git commitu, produkčnej migrácie alebo zmien legacy/React/Android.

## I08 — Customer Booking Discovery API

`GET /api/v1/bookings?scope=ACTIVE&limit=20&cursor=<nextCursor>` poskytuje jediný CUSTOMER owner-scoped list. `scope` je ACTIVE (default: SEARCHING/ASSIGNED/ARRIVED/IN_PROGRESS) alebo HISTORY (COMPLETED/CANCELLED/EXPIRED/ABORTED). WAITING_PAYMENT je vylúčený. Limit default 20, rozsah 1–50; cursor je voliteľný na prvej stránke, striktne validovaný opaque URL-safe token. Neznáme/duplicitné parametre sú 400 INVALID_REQUEST.

Envelope `{items,nextCursor}` obsahuje iba bookingId, quoteId, status, createdAt, paymentMethod, vehicleCategory, currency, grossTotal; posledná stránka má explicitný nextCursor null. Bez kontaktov, GPS, quote JSON, audit/billing a driver údajov. SQL vždy filtruje aktuálny overený ownerAccountId a číta iba limit + 1 riadkov podľa created_at DESC/id DESC. Používa existujúci booking_owner_created_idx, bez novej migrácie. Read-only browsing nemení stav ani nevyvoláva expiráciu.

Cookie aj Bearer používajú existujúce živé identity pravidlá; DRIVER/ADMIN bez CUSTOMER prístup nemajú. GET nepridáva CSRF výnimku a všetky odpovede majú no-store. [Presný kontrakt, konzistencia stránok, indexový plán a testy](../docs/product/customer-booking-list-api.md). I09 UI sa v tejto etape nepridáva.

Nové `BookingListQueryTest` a `BookingListIntegrationTest` používajú PostgreSQL Testcontainers a skutočný Spring HTTP vrátane A/B cookie loginov/Bearer. Syntetické historické fixtures prejdú migráciami bez vypínania invariantov. Routing je DISABLED, pracovná DB a platené Google sa nepoužívajú. Cielená sada: `sh mvnw -B -ntp -Dtest=BookingListQueryTest,BookingListIntegrationTest test`; úplná validačná sada: `sh mvnw -B -ntp verify` bez skip flagov.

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
[F04 report](../docs/migration/stabilization-f04-fix.md).
V20 overené 24. 10. 2026, 23:46 CEST: **BUILD SUCCESS, 1 353 testov, 0 failures/errors/skipped**
(1 263 pôvodných + 90 nových), 19/19 Hikari shutdownov, bez BindException alebo zvyšných testovacích zdrojov.

Pre upgrade V18 kópie na V19 zostáva [F03 read-only preflight SQL](../docs/migration/stabilization-f03-preflight.sql).
V19 zmrazí uzavreté intervaly a terminálne Offers bez zmeny prvého close, retry alebo grantov.
Podrobnosti: [F03 report](../docs/migration/stabilization-f03-fix.md).
Úplný F03 verify 24. 10. 2026, 22:59 CEST: **BUILD SUCCESS, 1 263 testov, 0 failures/errors/skipped**
(1 166 pôvodných + 97 nových SQL scenárov). 19/19 Hikari shutdownov; bez BindException v tomto behu.
Pre starší upgrade na V18 zostáva [F02 preflight SQL](../docs/migration/stabilization-f02-preflight.sql).
STOP_MIGRATION znamená vyšetriť nekonzistentnú históriu; legacy NULL upozornenia sa automaticky
neopravujú. V18 pridáva deferred Booking/kapacita/audit kontroly a odmieta terminálnu reaktiváciu,
bez zmeny obchodných stavov, payment flow alebo V1–V17. Podrobnosti a výsledky overenia:
[F02 report](../docs/migration/stabilization-f02-fix.md).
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
Výsledky a rozsah overenia vlastní [STATUS](../docs/STATUS.md#postgis-only).


## Serverový Google usage budget

`taxido.google.usage.paid-calls-enabled` má default `false`. Provider-OFF nepotrebuje
Google kľúče ani finančné limity. FINOPS-01C pridáva PostgreSQL account admission pre Google
owned quote cez V49. Kľúče `taxido.google.usage.owned-quote.max-requests` a
`taxido.google.usage.owned-quote.window` majú predvolené hodnoty 5 a PT60S.
Izolovaný loopback stub má vlastný testovací režim. Živé lokálne DEMO vyžaduje profil `local`,
bind `127.0.0.1`, `TAXIDO_LOCAL_GOOGLE_DEMO=confirm-local-google-demo` a schválený rozpočet.
Operátor po overení oprávnenia potvrdí jediný účel v `TAXIDO_LOCAL_GOOGLE_APPROVED_SCOPE`.
`matrix-transient` povoľuje krátkodobé Matrix ETA a `routes-transient` dočasné výpočty Routes.
Pri chýbajúcej alebo nesprávnej hodnote ostáva poskytovateľ vypnutý. Živé V2 quote sú blokované.
Staging a production ostávajú OFF. [Lokálny postup a aktivačné brány](../docs/demo/README.md#google-routing-01) ·
[Free-tier profil a diagnostika](../docs/product/d2-staging-architecture.md#google-free-tier)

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
[Transakcie](../docs/architecture/backend.md) · [Overenie](../docs/STATUS.md#finops-02)
