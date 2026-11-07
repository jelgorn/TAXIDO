# Kontrolované lokálne backend demo

| Pole | Hodnota |
|---|---|
| type | RUNBOOK |
| status | CURRENT |
| owner | Maintainer repozitára |
| scope | Perzistentné lokálne demo, disposable DEMO-01 a pôvodný samostatný API runner |
| sources | [Perzistentný launcher](../../backend/demo/Run-LocalDemo.ps1), [HTTPS launcher](../../ops/staging/Run-NextHttpsGate.ps1), [Android runner](../../mobile/driver-android/scripts/run_integration_gate.py), [overenie](../STATUS.md#local-demo-db-01) |
| checked_at | 2026-11-07 |
| checked_ref | b556706804b5f051df3d169260288ef7f8383267 + WIP LOCAL-DEMO-DB-01 |

## Perzistentné lokálne demo

TAXIDO-LOCAL-DEMO-DB-01 používa samostatný Compose projekt `taxido-persistent-demo`, PostgreSQL
17.11 na `127.0.0.1:55433`, databázu `taxido_demo_local` a volume `taxido-persistent-demo-data`.
Spring, Next, lokálny HTTPS proxy a Driver APK používajú rovnaké porty ako DEMO-01 nižšie.
Spúšťajte vždy iba jeden z týchto režimov. Predpoklady Java, Docker, Node, nginx a AVD sú spoločné.
Perzistentný režim potrebuje aj voľné loopback porty 55433, 11026 a 18026.
Pri prvom START sa v súkromnom adresári uloží Docker kontext, jeho lokálny endpoint a identita
enginu. STOP používa uložený kontext aj po zmene predvoleného kontextu. Pri zmene identity
uloženého enginu launcher skončí chybou.

Oba režimy používajú výhradne `TAXIDO_API_37`, profil Pixel 10 a image API 37 `default/x86_64`.
Ak šablóna chýba a image je nainštalovaný, vytvorte ju raz:

```powershell
'no' | & "$env:ANDROID_HOME/cmdline-tools/latest/bin/avdmanager.bat" create avd `
  -n TAXIDO_API_37 -k 'system-images;android-37.0;default;x86_64' -d pixel_10
```

Runner pred inštaláciou APK overuje názov cez ADB aj API 37. Interaktívne perzistentné Local Demo
zachováva userdata, nastavenia a Keystore v chránenom `C:/Temp/taxido-persistent-demo/android-TAXIDO_API_37`.
Prihlásenie sa obnovuje podľa bežných pravidiel platnosti relácie. Automatizované overenie aj disposable
DEMO-01 používajú čisté userdata pre každý beh. STOP zachováva perzistentné userdata aj definíciu AVD.

Prvý štart z koreňa repozitára v samostatnom PowerShell 7 termináli:

```powershell
$env:TAXIDO_GATE_AVD = 'TAXIDO_API_37'
./backend/demo/Run-LocalDemo.ps1 -Action Start -CommissionRate '0.12345678' `
  -Node '<cesta k Node 24 node.exe>' -Nginx '<cesta k nginx.exe>'
```

Príklad sadzby je výslovne syntetická politika `DEMO01_SYNTHETIC` v tejto DB. Po prvom štarte
ju launcher číta z chráneného konfiguračného súboru. Pri ďalšom štarte môžete `-CommissionRate` vynechať.
Otvorte `https://127.0.0.1:8443` a prihláste sa v zobrazenom Driver emulátore. Pre lokálnu TLS
výnimku použite `cert.pem` z vypísaného adresára behu podľa postupu DEMO-01 nižšie.

| Účet | Syntetický login |
|---|---|
| Customer | `one@next-auth.example.test` |
| Driver s vozidlom | `driver@next-auth.example.test` |
| Druhý schválený Driver bez priradeného vozidla | `driver-two@next-auth.example.test` |
| ADMIN | `pricing-admin@next-auth.example.test` |

Spoločné lokálne heslo nájdete v `C:/Temp/taxido-persistent-demo/accounts.json` v poli `password`.
Databázové credentials sú v `database.env` v rovnakom ACL chránenom adresári mimo repozitára.
Spring aplikuje a overí Flyway V1–V31. Prvý štart registruje účty cez Auth API, overí ich cez lokálny
Mailpit a použije `LocalAdminBootstrap` pre prvého ADMINa. Driver, vozidlo, fleet, priradenie a tarify
vznikajú cez existujúce autorizované use cases. Ďalší štart použije existujúce záznamy a rovnaké účty.
Jazdu a explicitné DEMO zúčtovanie vykonajte podľa postupu nižšie. GPS, routing a Matrix sú syntetické.
Prihlásenie používa štandardné identity limity. Existujúci účet sa pri štarte znovu neprihlasuje.
Adresár behu obsahuje chránené logy a pracovnú kópiu webu. Časový limit interaktívneho runnera je 110 minút.

Z druhého terminálu počas manuálneho behu:

```powershell
./backend/demo/Run-LocalDemo.ps1 -Action Inspect
./backend/demo/Run-LocalDemo.ps1 -Action Stop
```

`Inspect` otvorí `psql` s runtime rolou a predvolenými read-only transakciami. Príklady dotazov
sú `SELECT id,status,payment_method FROM taxido.booking;` a
`SELECT booking_id,driver_earning,currency FROM taxido.driver_earning;`. Ukončite `\q`.
STOP ukončí aplikácie a zastaví Compose. Dáta ostávajú na named volume.

RESET vykonajte iba po zastavení. Odstráni celú históriu tohto lokálneho demo volume a ponechá
chránené konfiguračné súbory. Na nasledujúcom štarte vznikne prázdna DB a nové demo záznamy.

```powershell
./backend/demo/Run-LocalDemo.ps1 -Action Reset -ResetConfirmation 'DELETE taxido-persistent-demo-data'
```

`-VerifyFullJourney` je voliteľná automatizovaná kontrola pre nepoužitú perzistentnú DB.
Používa existujúce CASH a CARD browser/APK scenáre a zanechá vytvorené jazdy na volume.
Pri bežnom štarte používajte príkaz bez tohto prepínača.

## DEMO-01: Customer Web a Driver APK v jednom prostredí

Launcher používa existujúci HTTPS gate, reálny Next.js production build, jeden Spring na
`127.0.0.1:18160` a jednu jednorazovú PostgreSQL 17.11 databázu s Flyway V31.
nginx na `https://127.0.0.1:8443` smeruje do Nextu na porte 3002. Driver debug APK volá
`http://127.0.0.1:18130` v emulátore. Runner mapuje tento port cez `adb reverse` na hostiteľský
Spring 18160. `localhost` emulátora je odlišný od hostiteľského localhostu. Docker port DB
je dostupný iba z hostiteľského loopbacku a APK sa k nemu nepripája.

Potrebujete Windows PowerShell 7, JDK 21, Docker s Linux kontajnermi, Python 3, ADB a existujúcu
šablónu `TAXIDO_API_37`. Ďalej potrebujete
Node 24.15+ (<25), nainštalované závislosti z web lockfile, nginx, OpenSSL a Chrome pre automatický
beh. Nastavte `ANDROID_HOME`, ak SDK nepoužíva existujúcu lokálnu cestu runnera.
V Driver `local.properties` nastavte `taxido.debug.baseUrl=http://127.0.0.1:18130`.
Testované APK nesmie obsahovať aktívne Navigation/Firebase konfigurácie. Nechajte voľné porty
3002, 8088, 8443, 18160, 18161 a serial zvoleného emulátora.

Z koreňa repozitára spustite v samostatnom termináli:

```powershell
$env:TAXIDO_GATE_AVD = 'TAXIDO_API_37'
$demoDirectory = 'C:/Temp/taxido-demo01-manual-1' # nový ASCII adresár mimo repozitára
./ops/staging/Run-NextHttpsGate.ps1 -ConfirmIsolated -FullDemo -Interactive `
  -CommissionRate '0.12345678' -PrivateDirectory $demoDirectory `
  -Node '<cesta k Node 24 node.exe>' -Nginx '<cesta k nginx.exe>'
```

Sadzba v príklade je výslovne syntetický podiel provízie pre izolovaný beh. Launcher použije
nemennú verziu `DEMO01_SYNTHETIC` v novej DB. Bez `-Interactive` spustí dva automatizované
Playwright/APK scenáre a overí ich na tej istej inštancii. V oboch režimoch sa build webu pripravuje
v chránenom adresári z aktuálnych zdrojových súborov. Launcher nevytvára trvalý DB volume.

Keď launcher oznámi pripravený web, otvorte `https://127.0.0.1:8443` a viditeľný emulátor.
nginx používa krátkodobý self-signed certifikát. Overte lokálnu adresu a certifikát z
`cert.pem` pred udelením výnimky pre túto lokálnu stránku v samostatnom testovacom profile.
Globálne kontroly TLS ostávajú zapnuté.

| Účet | Syntetický login |
|---|---|
| Customer | `one@next-auth.example.test` |
| Driver | `driver@next-auth.example.test` |
| Druhý Driver | `driver-two@next-auth.example.test` |
| ADMIN | `pricing-admin@next-auth.example.test` |

Jednorazové heslo je v chránenom `ready.json` pod zvoleným adresárom. Otvorte ho lokálne v editore
a neposielajte do logov. Prvý Driver začína OFFLINE so schváleným vozidlom. Customer prvý raz doplní
syntetický profil. Druhý Driver ostane OFFLINE.

1. Na webe zadajte súradnice vyzdvihnutia `48.1, 17.1` a cieľa `48.2, 17.2`.
   Vyberte Comfort, overte a odsúhlaste serverovú cenu. Vyberte CASH alebo CARD (DEMO) a vytvorte objednávku.
2. V APK sa prihláste ako Driver. Prejdite online, povoľte polohu a potvrďte spustenie zdieľania.
   Runner dodáva syntetickú GPS polohu pri vyzdvihnutí. Počkajte na SYSTEM ponuku z AD03, otvorte ju a prijmite.
3. V APK potvrďte príchod, začatie a dokončenie. Web zobrazí stav jazdy a históriu.
   V APK cez menu **Zárobky** overte evidovanú sumu pred zúčtovaním.
4. Ako ADMIN vykonajte explicitné zúčtovanie pre UUID z adresy detailu jazdy:

```powershell
$demoDirectory = 'C:/Temp/taxido-demo01-manual-1' # ten istý adresár ako pri štarte
$fixture = Get-Content -LiteralPath (Join-Path $demoDirectory 'ready.json') -Raw | ConvertFrom-Json
$booking = [guid](Read-Host 'Booking UUID z detailu jazdy')
$origin = 'http://127.0.0.1:18160'
try {
    $session = Invoke-RestMethod "$origin/api/v1/auth/login" -Method Post -ContentType 'application/json' `
        -Body (@{email='pricing-admin@next-auth.example.test'; password=$fixture.password} | ConvertTo-Json)
    $headers = @{Authorization="Bearer $($session.accessToken)"; 'Idempotency-Key'=[guid]::NewGuid().ToString()}
    Invoke-RestMethod "$origin/api/v1/admin/demo-payments/$booking/settle" -Method Post `
        -ContentType 'application/json' -Headers $headers -Body '{}' | Select-Object status
} finally {
    Remove-Variable fixture, session, headers -ErrorAction SilentlyContinue
}
```

5. Obnovte stav platby na webe aj zárobky v APK. `DEMO_SUCCEEDED` potvrdzuje simulovaný výsledok.
   COMPLETE samotný platbu nepotvrdzuje. CASH nepreukazuje inkaso hotovosti platformou.

Pre ďalšiu jazdu vytvorte novú objednávku a obnovte zdieľanie polohy, ak bolo vypnuté. Čistý reset
znamená bezpečne zastaviť beh a zvoliť nový chránený adresár. V druhom termináli zastavte demo:

```powershell
New-Item -ItemType File -Path (Join-Path 'C:/Temp/taxido-demo01-manual-1' 'stop-demo')
```

Počkajte na `DEMO01_SHARED_STACK_STOPPED`. Launcher ukončí svoj emulátor a proxy, odstráni adb reverse
a overí ukončenie svojho Spring procesu a odstránenie jednorazového PostgreSQL kontajnera. Chránené
logy a dôkazy ostávajú lokálne. Nedotýkajte sa cudzích kontajnerov ani existujúcich AVD dát.

Ak ponuka nepríde, skontrolujte online stav, povolenie polohy, zdieľanie a súradnice. Ak HTTPS alebo
APK preflight zlyhá, skontrolujte lokálny certifikát, debug loopback, prázdne provider kľúče a voľné porty.
Po uplynutí vyhľadávania vytvorte novú objednávku. Routing a Matrix sú syntetické a platby ostávajú DEMO.
Výsledky automatického overenia vlastní [STATUS](../STATUS.md#demo01).

## Pôvodný API demo runner

Používajte len syntetické dáta. Toto je API demonštrácia existujúcich use cases, nie produkčný
taxi dispečing. Rozhodnutie a dôkazy sú v [readiness reporte](../migration/backend-demo-readiness.md).

## Odporúčaný reprodukovateľný beh

Predpoklady: Windows PowerShell 7, JDK 21, Docker Desktop v Linux režime, dostupné Maven dependencies
a images `postgres:17.11-alpine`, `axllent/mailpit:v1.32.0`. Maven poskytuje existujúci wrapper.
Spustite **nové lokálne PowerShell okno**, bez produkčného Spring nastavenia a privilegovaných credentials:

```powershell
Set-Location -LiteralPath 'C:\Users\Sebastián Šatan\source\repos\TAXIDO1.0\backend'
java -version
docker info --format '{{.ServerVersion}}'
.\demo\Run-Demo.ps1
```

Launcher je spustiteľný manuálny vstup do celého automatizovaného scenára. Ekvivalentný prenositeľný
HTTP scenár je Java test `BackendDemoIntegrationTest`, používajúci JDK HttpClient a reálny TCP server;
Postman nie je potrebný. `DEMO HTTP method path -> status` ukazuje priebeh bez credentials a telies.
Heslá aj bearer tokeny vznikajú náhodne v pamäti a neukladajú sa do zdrojov, kolekcie ani logu.
Launcher nečíta `.env`, neprijíma cieľovú URL a zmeny JAVA_TOOL_OPTIONS obnoví vo finally.

Pri úspechu čakajte `DEMO PASS`, **1 test, 0 failures/errors/skipped, BUILD SUCCESS**.
Log: `backend/target/demo-run.log`; detail: Surefire XML. Samotný vytlačený medzikrok nie je dôkaz
úspechu celého testu. Pri chybe sa beh nesmie označiť za GO.

Každý beh vytvorí prázdnu izolovanú DB `taxido_demo_local`, nové credentials a nové účty. Nepoužíva
trvalý Compose volume. PostgreSQL a SMTP/Mailpit porty sa publikujú len na `127.0.0.1` s náhodnými
portmi; test kontroluje binding. Tomcat a OSRM mock počúvajú na loopback. Testcontainers/Ryuk spravujú
kontajnery; Spring kontext, Hikari, HTTP klienti, mock executor a coverage súbor sa zatvárajú.
Nemažte cudzie kontajnery ani trvalé volumes. Po havárii JVM skontrolujte iba session labely daného behu.

## Architektúra a presné poradie

| Krok | Transport / principal | Výsledok |
|---|---|---|
| DB bootstrap | PostgreSQL image init ako test_bootstrap | taxido_migration, taxido_app, taxido_role_writer NOLOGIN a taxido_admin_provisioner NOLOGIN |
| Flyway | Samostatné migration TCP spojenie | V1–V20, validate, opakovaný migrate bez zmien |
| Backend | Spring/Tomcat, datasource taxido_app | Hibernate validate, runtime Flyway a SQL init vypnuté |
| Registrácia piatich účtov | HTTP register / login / verify-email / auth/me | Neoverený login 401; po verify login 200, iba CUSTOMER |
| Doručenie tokenu | **Interný IdentityEmailDispatcher.deliverNext** → skutočné SMTP → Mailpit HTTP read | Deterministický supported testovací delivery tick; scheduler sa tu netestuje |
| Prvý ADMIN | **Offline LocalAdminBootstrap**, oddelený taxido_demo_provisioner TCP login | Verified účet + LOCAL_BOOTSTRAP audit; druhý bootstrap odmietnutý; provisioner potom NOLOGIN |
| Customer profil | HTTP CUSTOMER | Syntetický kontakt, nikdy reálne telefónne číslo alebo osobné dáta |
| Driver onboarding | HTTP ADMIN | Create z existujúceho účtu → DRIVER rola → approve |
| Vozidlo | HTTP ADMIN | Create → approve → activity true |
| Fleet | HTTP ADMIN | Create → activity true → driver affiliation → vehicle affiliation |
| Assignment | HTTP ADMIN | Platné vehicle-assignments po Fleet väzbách |
| Online | **Interný DriverService.setOnline**, reálne autentifikovaný aktuálny ADMIN principal | Existujúca autorizácia a audit; bez SQL update alebo nového endpointu |
| Tarifa | HTTP ADMIN | Vytvorenie a aktivácia regionCode DEMO |
| Quote a Booking | HTTP CUSTOMER | Nemenná ponuka, SEARCHING, CASH, ownership, retry |
| Offer | **Interný DispatchService.offer(bookingId, driverId)** | Reálne eligibility/Fleet/assignment/state kontroly, transakcia a audit |
| Prijatie a lifecycle | HTTP DRIVER | ASSIGNED → ARRIVED → IN_PROGRESS → COMPLETED |
| Druhá jazda | HTTP CUSTOMER + interný offer + HTTP DRIVER | Rovnaký Driver/Vehicle znovu rezervované po COMPLETE commite |
| Recovery | HTTP ADMIN suspend; HTTP DRIVER complete odmietnuté; HTTP ADMIN abort | ABORTED + RIDE_ABORTED release; vodič zostáva SUSPENDED |
| Security a teardown | HTTP / runtime ACL SELECT a očakávaný zakázaný INSERT | Vlastníctvo, CSRF, session logout, runtime nevie vytvoriť ADMIN; cleanup |

Všetky business fixtures vznikajú cez existujúce use cases. Bootstrap DDL pripravuje iba dedikovaný
DB login; SQL čítania overujú výsledky a runtime zakázaný role INSERT musí zlyhať. Žiadny Booking,
Reservation, účet, session či cena sa nesíduje priamym SQL.

Interný offer nie je matcher a **nerobí capacity reservation**. Kapacitu rezervuje až atomický HTTP
accept s opätovným eligibility/assignment/state/occupancy overením. Opakovaný offer pre rovnakú dvojicu
vracia pôvodnú ponuku. Harness nemení pravidlá týchto služieb.

## HTTP kontrakty a syntetické requesty

Premenné `$base`, `$customerHeaders`, `$driverHeaders`, `$adminHeaders` reprezentujú loopback adresu
a sessions získané skutočným loginom. Pre kontrolu jednotlivých requestov proti samostatnému lokálnemu
backendu možno použiť nasledovný PowerShell ekvivalent. Tieto ukážky nenahrádzajú interné kroky.

```powershell
# V novom lokálnom procese; URL si nastavte podľa .env, nikdy externý host.
$base = 'http://127.0.0.1:8081'
$demoPassword = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
$demoEmail = "demo-$([guid]::NewGuid().ToString('N'))@example.test"
$credentials = @{ email=$demoEmail; password=$demoPassword } | ConvertTo-Json
Invoke-WebRequest -Method Post -Uri "$base/api/v1/auth/register" -ContentType application/json -Body $credentials
# Mailpit je lokálny sink, štandardne http://127.0.0.1:18025; kód nevypisujte do logu.
# I03 vyžaduje externý HMAC key a zapnuté delivery podľa docs/product/web-registration.md.
$verificationCode = Read-Host 'Šesťmiestny kód z lokálneho Mailpit' -MaskInput
Invoke-WebRequest -Method Post -Uri "$base/api/v1/auth/verify-email" -ContentType application/json `
    -Body (@{email=$demoEmail;code=$verificationCode} | ConvertTo-Json)
$session = Invoke-RestMethod -Method Post -Uri "$base/api/v1/auth/login" -ContentType application/json -Body $credentials
$customerHeaders = @{Authorization="Bearer $($session.accessToken)"}
Invoke-RestMethod -Uri "$base/api/v1/auth/me" -Headers $customerHeaders
Invoke-RestMethod -Method Post -Uri "$base/api/v1/customers/me" -Headers $customerHeaders -ContentType application/json `
    -Body (@{firstName='Synthetic';lastName='Demo';phoneNumber='+999123456789'} | ConvertTo-Json)
```

Po príprave ADMIN, vodiča, vozidla, Fleet a tarify v poradí vyššie:

| Metóda / cesta | JSON / hlavička | Očakávanie |
|---|---|---|
| POST /api/v1/admin/drivers | accountId | 201; driverId |
| POST /api/v1/admin/drivers/{id}/approve | Bez tela | 200 |
| POST /api/v1/admin/vehicles | registrationNumber DEMO001, brand Synthetic, model Demo, passengerCapacity 4, category ECONOMY | 201; vehicleId |
| POST /api/v1/admin/vehicles/{id}/approve | Bez tela | 200 |
| POST /api/v1/admin/vehicles/{id}/activity | active true | 200 |
| POST /api/v1/admin/fleets | name SYNTHETIC DEMO ONLY | 201; fleetId |
| POST /api/v1/admin/fleets/{id}/activity | active true | 200 |
| POST /api/v1/admin/fleets/{id}/drivers | driverId | 201 |
| POST /api/v1/admin/fleets/{id}/vehicles | vehicleId | 201 |
| POST /api/v1/admin/drivers/{id}/vehicle-assignments | vehicleId | 201 |
| POST /api/v1/admin/pricing/tariffs | Pozri nižšie | 201; id |
| POST /api/v1/admin/pricing/tariffs/{id}/activate | Bez tela | 200 |
| POST /api/v1/quotes | pickup, dropoff, stops, serviceType TAXI, vehicleCategory ECONOMY | 201; quoteId |
| POST /api/v1/bookings | quoteId, paymentMethod CASH; nový Idempotency-Key | 201; bookingId, SEARCHING; identický retry 201 s rovnakým snapshotom |
| GET /api/v1/bookings/{id} | CUSTOMER session | 200 vlastník; iný CUSTOMER 404 |
| GET /api/v1/drivers/me/offers | DRIVER session | 200; adresné ponuky |
| POST /api/v1/drivers/me/offers/{offerId}/accept | prázdny JSON | 200 ASSIGNED; retry bez druhej rezervácie |
| GET /api/v1/drivers/me/active-booking | DRIVER session | 200 počas aktívnej jazdy, 404 po COMPLETE |
| POST /api/v1/drivers/me/bookings/{id}/arrive | prázdny JSON | 200 ARRIVED, arrivedAt, ACTIVE kapacita |
| POST /api/v1/drivers/me/bookings/{id}/start | prázdny JSON | 200 IN_PROGRESS, startedAt, ACTIVE kapacita |
| POST /api/v1/drivers/me/bookings/{id}/complete | prázdny JSON | 200 COMPLETED, completedAt, RELEASED/RIDE_COMPLETED |
| POST /api/v1/admin/drivers/{id}/suspend | reason Synthetic demo recovery | 200 SUSPENDED/offline |
| POST /api/v1/admin/bookings/{id}/abort | reasonCode DRIVER_UNAVAILABLE, note SYNTHETIC DEMO ONLY; Idempotency-Key | 200 ABORTED; RELEASED/RIDE_ABORTED; retry bez duplicity |

Syntetická tarifa: versionNumber 1, regionCode DEMO, serviceType TAXI, vehicleCategory ECONOMY,
currency EUR, perKmNet 1, outsidePerKmNet 1, minimumNet 0, vatPercent 23, validFrom aktuálny UTC čas
mínus minúta, validUntil plus hodina. Žiadne fixné historické dátumy. Quote TTL je 5 minút,
Booking search timeout 10 minút a offer TTL 2 minúty; vykonajte requesty v ich platnosti.

```powershell
$quoteBody = @{pickup=@{latitude=48.1;longitude=17.1};dropoff=@{latitude=48.3;longitude=17.3};
    stops=@(@{latitude=48.2;longitude=17.2});serviceType='TAXI';vehicleCategory='ECONOMY'} | ConvertTo-Json -Depth 5
$quote = Invoke-RestMethod -Method Post -Uri "$base/api/v1/quotes" -Headers $customerHeaders -ContentType application/json -Body $quoteBody
$createHeaders = @{Authorization=$customerHeaders.Authorization;'Idempotency-Key'=[guid]::NewGuid().ToString()}
$bookingBody = @{quoteId=$quote.quoteId;paymentMethod='CASH'} | ConvertTo-Json
$booking = Invoke-RestMethod -Method Post -Uri "$base/api/v1/bookings" -Headers $createHeaders -ContentType application/json -Body $bookingBody
```

**Demo trasa je vymyslená:** OsrmMock vráti 1 000 m / 60 s na každý leg, spolu 2 000 m / 120 s pre
pickup → via → dropoff. Konzervatívna syntetická bunka má otvorený rozsah latitude (48,49), longitude
(17,18), region DEMO a municipality DEMO_CITY. Cena 2,46 EUR je iba výsledok testovacej aritmetiky,
nepredstavuje skutočnú trasu, coverage ani cenu taxislužby.

Po Complete aj ABORT sa kontroluje release audit, čas a pôvodné receipts. Cena, quote a kontaktný
snapshot sa nemenia. CASH nie je PAID: neexistuje platobné spracovanie ani automatické vyúčtovanie.

## Samostatný Compose / Spring Boot JAR

Táto cesta slúži na lokálny bootstrap a kontrolu existujúceho HTTP API. Úplný manuálny workflow proti
samostatnému JAR ostáva **NO-GO bez dôveryhodného interného online/offer operátorského nástroja a
lokálneho routing mock procesu**. Neexistujúce endpointy nenahrádzajte SQL update. Odporúčaný plný
demo beh vyššie tieto kroky vykonáva v izolovanom harness prostredí.

Presný existujúci postup je v [backend README](../../backend/README.md), sekcie lokálna konfigurácia,
bootstrap rolí, samostatné Flyway migrácie, onboarding/ADMIN a runtime štart. Poradie:

1. Vytvoriť ignorované `.env` z `.env.example`, vyplniť tri odlišné náhodné heslá; nezobrazovať súbor.
2. `docker compose --env-file .env config --quiet`, potom `docker compose --env-file .env up -d --wait`.
   Nové prázdne volume spustí `00-bootstrap.sh` a `bootstrap.sql`; porty sú loopback. Nevykonávať
   `down -v` na existujúcom volume iba kvôli ukážke. Čistý začiatok bez jeho zmazania poskytuje harness.
3. Pri V19 upgrade pred V20 spustiť ako bootstrap owner `prepare-v20-roles.sql` podľa README; nové
   volume už správne NOLOGIN roly má. Migration nemá CREATEROLE. Neopravovať to rozšírením runtime práv.
4. V oddelenom migration shelli načítať iba DB meno/port a migration password; spustiť
   `.\mvnw.cmd -B -ntp -Pmigration flyway:migrate flyway:validate`, potom odstrániť migration heslo z env.
5. Zostaviť JAR cez verify. V novom runtime shelli nastaviť len app heslo, DB meno/port, HTTP/SMTP port;
   `java -jar target/taxido-backend-0.1.0-SNAPSHOT.jar --spring.profiles.active=local`.
   Datasource je taxido_app, Flyway false a ddl-auto validate. Žiadny provisioning/migration password.
6. Register → Mailpit token → verify pre budúceho ADMIN. V samostatnom psql ako bootstrap owner
   vytvoriť dedikovaný neprivilegovaný login člena taxido_admin_provisioner, nastaviť heslo cez
   maskované `\password`. Presný SQL a offline PropertiesLauncher príkaz sú v README onboarding sekcii.
7. LocalAdminBootstrap vyžaduje `TAXIDO_LOCAL_ADMIN_BOOTSTRAP=confirm-local-initial-admin`, *_local DB,
   loopback port, verified email a dedikované provisioning username/password; TAXIDO_DB_URL musí chýbať.
   Po jedinom úspešnom grante odstrániť provisioning env; ako bootstrap owner zakázať dedikovanému
   loginu LOGIN. Backend sa nikdy nespúšťa s týmto principalom.
8. Login pre ADMIN a syntetické účty, HTTP onboarding/Fleet/tarifa podľa tabuľky. Tu treba interný
   online a offer nástroj; tento task ho zámerne nepridáva do produkčného JAR. Použite celý harness.

Defaultne OSRM, search a dispatch nie sú zapnuté. Samotný profil local nevytvára tarifu ani mock.
Nevymýšľajte coverage/reálne tarify na účely pilotu. Testové dynamické property nastavenia sú iba
v test zdrojoch, neexistuje produkčný demo profil ani endpoint aktivovateľný env prepínačom.

## Bezpečnostné hranice a chýbajúce funkcie

Spring Security ostáva aktívne. Bearer vyžaduje skutočný login; cookie transport stále vyžaduje CSRF,
bearer + session cookie je odmietnutý. Iný zákazník nečíta Booking, iný vodič neprijme ponuku ani
nedokončí jazdu. Runtime nemá ADMIN provisioning EXECUTE ani priame role INSERT. ADMIN abort
vyžaduje živé oprávnenie aj pri retry. Kompletné varianty concurrency, revoked ADMIN role/session,
Fleet scope a DB guardov poskytujú existujúce integračné sady, nie iba tento jeden happy path.

Lokálny harness nepotrebuje GPS, matcher, platby, externé email/SMS, HTTPS ani React/Android.
Pilot potrebuje samostatné produktové a prevádzkové rozhodnutia; podrobné A–D rozdelenie je v reporte.
Žiadny benchmark sa z doby trvania testov neodvodzuje.
