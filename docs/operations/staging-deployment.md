# D2 — staging architektúra a deployment runbook

## Izolovaný routing kandidáta

Uzavretý kandidát má vypnutý routing aj platené volania. Testy používajú Google adaptéry
s lokálnymi HTTP odpoveďami mimo produkčného JAR. [Runbook](sandbox-candidate.md)

<a id="aktuálny-android-baseline-v46"></a>
## Staging kandidát

Aktuálna schéma je V83 (V78, V81 a V82 sú rezervované a nepoužité). Predchádzajúca verzia aplikácie na schéme V80 a vyššej nebeží; návrat vyžaduje obnovu DB.

### Google API

Finančné rozpočty a spotrebné kvóty sa nastavujú výhradne v Google Cloud Console. Aplikácia ich
nevedie: s platným kľúčom a `TAXIDO_ROUTING_PROVIDER=GOOGLE` volá Google bez schvaľovania. DEMO a
PROD majú vlastné kľúče. Vypnutie: provider `DISABLED` a `TAXIDO_DISPATCH_AUTOMATIC_ENABLED=false`
na všetkých replikách a reštart. Zamietnutia sleduj podľa `taxido.google.usage.rejected` a
`taxido.google.provider.results` (osobitne 429).

#### CLOUD-01 checklist

- [ ] Oddeliť projekty a kľúče pre prostredie, backend, Android aplikácie a Web.
- [ ] Povoliť iba používané API. Server obmedziť podľa egress IP, Android podľa package a podpisu, Web podľa referrerov.
- [ ] Nastaviť kvóty, rozpočtové upozornenia a sledovanie Cloud Billing podľa SKU v Google Cloud Console.

[Obmedzenia kľúčov](https://developers.google.com/maps/api-security-best-practices) · [Routes a Navigation SKU](https://developers.google.com/maps/billing-and-pricing/sku-details/routes)

### Nasadzovaný základ

DEMO-02-PREP overil migrácie V1–V42 a DEMO-RC-FINAL zabalil V46. STAGING-COMPAT-01 pridáva V47
k pôvodnému rozpočtu V46. Cieľový host, certifikát, ingress a spoločný HTTPS origin oboch APK
vyžadujú vlastný dôkaz pri schválenom nasadení. [STAGING-COMPAT-01](../STATUS.md).

| Prostredie | Konfigurácia a hranica |
| --- | --- |
| DEV | Lokálny Spring `local` alebo `test`, lokálny PostgreSQL/PostGIS alebo jednorazový Testcontainers, controlled provider adaptéry a fixture identities. Next lokálny controlled preview, debug APK s lokálnym originom. |
| STAGING | Jeden Spring s čistým profilom `staging`, oddelená PostgreSQL 17/PostGIS V83 s TLS, vlastné účty a secrets, nginx HTTPS, dva debug staging buildy s rovnakým API originom. Po prvom provider-OFF nasadení majú GoPay Sandbox a Google vlastné aktivačné brány. |
| PROD | Samostatné dáta, host/config, credentials, signery a schválenia. Produkčný profil, merchant, routing a účty zostávajú mimo staging runtime. |

**V43, V46 a V47.** Provider-OFF je štandardný staging aj CD. Samostatne autorizovaný čistý
`staging` podporuje nevyplatiteľnú V43 policy a V46 natívny rozpočet s jednorazovým V47 súhlasom
pre presný quote a centy. Štandardný preflight ani `--allow-live-config` samostatne túto cestu
neotvoria. Prevádzkový opt-in vyžaduje `--allow-staging-sandbox --check-db --jar` s pripnutým
artefaktom a schváleným merchantom. [Postup a dobeh](gopay-sandbox.md#isolated-staging-activation-and-quote-approval-v47).
[Implementácia a aktivácia](../FEATURE_MATRIX.md).

| Vrstva | Aktuálny stav a cieľ |
| --- | --- |
| Android | Dve samostatné debug APK a session úložiská. V controlled APK boli rozdielne loopback porty; pri schválenom nasadení nastaviť rovnakú HTTPS hodnotu `taxido.debug.baseUrl` v oboch buildoch. Preflight kontroluje zhodu a izoláciu release. |
| Mobilný HTTPS | [Neaktívny nginx template](../../ops/staging/nginx-android.conf.example). Samostatný host → nginx na 443 → Spring na loopback 8081. Nasadiť iba s potvrdeným DNS/CA a privátnym kľúčom, po nahradení všetkých výskytov placeholder hosta aj ciest k certifikátu. |
| Customer web | Next.js na vlastnom HTTPS origine, loopback 3001 a jeho existujúce presné rewrites/cookie/CSRF. Historický `sandbox.taxido.eu` je oddelená web/reset a GoPay Sandbox hranica. Overenie tejto hranice zostáva vo vlastnom runbooku. [Next HTTPS](web-https.md). |
| GoPay return/notification | Osobitný uzavretý Sandbox ingress s presným return odkazom a existujúcim notification kontraktom. Otvoriť až po samostatnom povolení. Mobilný host obsluhuje owner intent/reconcile a receipt `GET /api/v1/bookings/{id}/payment`. [GoPay](gopay-sandbox.md). |
| DB a interné operácie | Nová oddelená DB s PostGIS, auditovaným bootstrapom a samostatnými `taxido_migration` a `taxido_app`. ADMIN onboarding, 8081/5432, health/readiness, debugging a Mailpit ostávajú privátne. Historické DB/volumes treba zachovať na pôvodnej revízii. |

Mobilný ingress povoľuje presné metódy a raw cesty pre bearer auth vrátane refresh/logout,
Customer profil a quote, owner booking/payment, Driver profil, vozidlo, presence/GPS upload,
ponuky a výslovný lifecycle jazdy. Iné cesty vrátia 404, browser Origin 403 a cookie/CSRF hlavičky
sa nepreposielajú.
Registrácia vodiča má presné cesty; iba upload fotografií prijme telo do 8 MiB.
Driver GPS upload a Customer owner tracking majú presné cesty. Živé doručenie a fyzické meranie
podliehajú samostatným bránam. Spring na loopbacku dôveruje len hlavičkám prepisovaným týmto priamo
pripojeným nginx. Pri ďalšom proxy/LB treba vopred overiť trust model. Access log vynecháva
URI, query, identitu a headers. Backend vlastní bearer/RBAC, ownership, idempotency a serverové prechody.

### Príprava a overenie runtime

1. DBA schváli nový cieľ DB, PostGIS, TLS CA a role. Flyway z adresára presne zhodného s JAR
   spustiť účtom `taxido_migration` v poradí validate → migrate → validate pre všetky migrácie zabalené v JAR (aktuálne V1–V77, V79, V80 a V83; zoznam musí zodpovedať `MIGRATIONS` v `ops/staging/preflight.py`).
   Použiť `createSchemas=false`, `cleanDisabled=true`. Runtime používa iba `taxido_app`,
   `sslmode=verify-full`, CA read-only a `ddl-auto=validate`. Spring nespúšťa migrácie.
2. Priradiť presný JAR, digest image/DB CA a súbory konfigurácie k checkoutu. Použiť
   [systemd šablónu](../../ops/staging/taxido-staging.service.example) a [env príklad](../../ops/staging/backend.env.example).
   Reprodukcia na vývojovom stroji je `pwsh -File ops/staging/Run-LocalDbGate.ps1 -OpenSsl <openssl> -Jar <JAR> -OutputDirectory <nový-privátny-adresár>`.
   Vyžaduje lokálny pripnutý PostGIS image a Maven cache. Runner vlastní iba svoju jednorazovú DB
   a dočasné súbory. Preflight s oboma Android properties
   skontroluje offline zhodu originov, balenú schému a provider OFF. Prepínač `--check-db`
   je až druhý, explicitne autorizovaný read-only krok voči cieľovej DB.
3. Štart baseline so zakázanými providermi a workermi. Interný health musí byť UP bez detailov
   a runtime SQL musí potvrdiť identitu, TLS a granty. Overiť korektné zastavenie služby.
   Pri nesúlade ponechať ingress uzavretý a zachovať databázu. Pre rollback vopred overiť
   kompatibilitu artefaktu so skutočnou schémou. Vypnutie nového platobného admission a dobeh
   rozpracovaných operácií sa riadia osobitným platobným runbookom.
4. Po schválení hosta vykonať `nginx -t`. Overiť DNS/SAN, chain, platnosť a Android system trust
   zo skutočného Customer aj Driver artefaktu vrátane odmietnutia neplatnej identity certifikátu.
   Obe APK musia prejsť prihlásením, refresh, owner GET a logout nad rovnakou DB.
   Overiť, že ADMIN, management, cookie-web a GoPay callback na mobilnom hoste zostávajú uzavreté.
   Uložiť iba výsledné statusy a identity artefaktov. Poradie live brán.

### Manuálny staging CD po samostatnej autorizácii

Workflow **Staging deploy** povyšuje existujúci backend JAR do provider-OFF stagingu. Prvý
host setup a HTTPS, Next a oba staging APK zostávajú podľa svojich existujúcich runbookov.
CD sa nespúšťa pri merge. Potrebuje schválený čistý `main` commit, jeho úspešný úplný
manuálny CI beh na `main`, číslo behu a SHA-256 JAR-u. Artefakt končí 14 dní od uploadu.
Nový manuálny beh na tom istom schválenom SHA má nový run ID/digest a vlastnú autorizáciu.

1. Vlastník/DBA potvrdí VPS, DNS a certifikát, privátnu DB a CA, role, kapacitu a uchovanie
   záloh, restore rehearsal, maintenance okno a scope provider-OFF. V GitHub Environment
   `staging` pripnúť branch `main`, `STAGING_SSH_TARGET` (user@host na porte 22),
   `STAGING_SSH_PRIVATE_KEY`, `STAGING_SSH_KNOWN_HOSTS` získaný dôveryhodným kanálom a
   dočasne `STAGING_CD_ENABLED=true`. Secrets nevkladať ako repo-level fallback.
   [GitHub nastavenia](../development/workflow.md#github-nastavenia-pre-jedného-vývojára).
2. Na schválenom VPS nainštalovať Java 21, Python 3.11+, Maven a PostgreSQL 17 client tools.
   Použiť existujúci `taxido-staging.service`. Root nasadí príslušný checkout `ops/staging`
   do `/srv/taxido-staging/ops` vrátane `backend/pom.xml` ako `ops/backend-pom.xml` a naplní
   Maven cache pre existujúci `migration` profil. Príkaz používa Maven offline a SQL výhradne
   z vybraného JAR-u. `/usr/local/sbin/taxido-stage-backend` je root-owned spúšťač s jediným
   riadkom `exec /usr/bin/python3 -B /srv/taxido-staging/ops/deploy_backend.py "$@"` po shebangu.
   Priečinky, skripty, POM a systemd jednotku smie meniť iba root. Existujúci `backend.env`
   a nový `migration.env` sú samostatné root:root 0600 súbory. `migration.env` obsahuje iba
   `TAXIDO_DB_MIGRATION_PASSWORD` pre `taxido_migration`. Systemd spúšťa offline preflight
   s prefixom `+`, aby preflight mohol čítať root-only `backend.env`. Samotná Java služba
   beží pod `taxido-staging` a dostáva iba runtime env cez `EnvironmentFile`. Privátny adresár `/srv/taxido-staging/releases`
   je root:root 0700 a na rovnakom filesystéme ako `backend.jar`.
3. Deploy SSH účet má iba tento release príkaz. Nastaviť root-owned wrapper s nasledujúcim obsahom.
   V `authorized_keys` použiť `restrict,command="/usr/local/libexec/taxido-staging-ssh"` pre dedikovaný
   public key. Cez `visudo` povoliť deploy účtu `NOPASSWD: NOSETENV: /usr/local/sbin/taxido-stage-backend`
   ako root bez ďalších programov alebo shellu. Host key musí sedieť s GitHub Environment.
   Host provisioning vrátane negatívneho testu iného príkazu potrebuje schválenie a vlastné overenie.

   ```bash
   #!/bin/bash
   pattern='^sudo -n /usr/local/sbin/taxido-stage-backend ([0-9a-f]{64})$'
   [[ ${SSH_ORIGINAL_COMMAND-} =~ $pattern ]] || exit 1
   exec /usr/bin/sudo -n /usr/local/sbin/taxido-stage-backend "${BASH_REMATCH[1]}"
   ```
4. Operátor uzavrie staging ingress a zaháji dobeh podľa [GoPay runbooku](gopay-sandbox.md).
   Ak existujú jazdy, holdy alebo neistá finančná práca, rieši ich pred maintenance. Potom koreluje
   `main` SHA, run ID a JAR digest s approval a vytvorí root:root 0600
   `/etc/taxido-staging/deployment.approved` s jediným riadkom schváleného JAR SHA-256.
   Host tento jednorazový súhlas spotrebuje pred zastavením služby.
5. V **Actions → CI → Run workflow** zvoľ `main` a úspešný beh na schválenej revízii. Stiahni
   `backend-jar-<commit>-<run>-<attempt>`, over `provenance.txt` a `SHA256SUMS`. V **Actions →
   Staging deploy → Run workflow** zvoľ `main` a zadaj `revision`, `ci_run_id`, `jar_sha256`
   a `confirmation=DEPLOY-STAGING`. Workflow znovu overí pôvod a SHA, vyžaduje staging Environment
   a jeho enable premennú a pošle iba JAR na schválený host s pripnutým host key.
6. Pre zmenu schémy najprv vykonaj schválenú údržbu s overenou obnovou podľa
   [databázového runbooku](staging-database.md). Host release command vyžaduje
   hotovú Flyway históriu zodpovedajúcu JAR-u, provider-OFF config, TLS/PostGIS/roly, validné checksumy
   a runtime granty. Overí dobeh, zastaví službu, overí absenciu runtime spojení a zopakuje validáciu.
   Potom atomicky vymení JAR a vyžaduje `UP` na loopback health. Zaznamenaj run/host, SHA-256 JAR-u,
   výsledok obnovy a schválený HTTPS smoke. Po okne odstráň `STAGING_CD_ENABLED=true` a nepoužitý host approval.
7. Zlyhanie má neúspešný workflow. Pri chybe štartu alebo health sa automaticky skúsi vrátiť
   predchádzajúci spravovaný JAR iba pri overenom hashi a totožnom balenom inventári SQL. Inak služba
   ostane zastavená. Pri chybe zálohy/migrácie držať ingress zavretý a postup vyhodnotí DBA.
   Starší kompatibilný CI artefakt možno povýšiť samostatným schváleným dispatchom.
   Automatika nikdy nemení DB späť, nemaže zálohy a nespúšťa `clean` ani `repair`.

Host setup, prvý hosted workflow, SSH a systemd zostávajú pred prvým schváleným deploymentom
samostatnými overovacími krokmi.

### Syntetický onboarding po schválení stagingu

1. DBA dodá auditovaného syntetického ADMIN cez schválený provisioning postup. Lokálny
   `bootstrap_initial_admin` je viazaný na `_local`. Operátor potrebuje autentifikovaný
   privátny prístup a izolované staging identity.
2. Pre dva rôzne schválené testovacie účty použiť `POST /api/v1/auth/register`, privátne
   doručenie kódu a `POST /api/v1/auth/verify-email`. Overiť login a `GET /api/v1/auth/me`.
   Customer dokončí vlastný profil cez `POST /api/v1/customers/me` a overí ho cez GET.
3. ADMIN použije `POST /api/v1/admin/drivers` s verifikovaným account ID a schváleným
   testovacím menom, potom `POST /api/v1/admin/drivers/{id}/approve`. Cez
   `POST /api/v1/admin/vehicles` vytvorí syntetické vozidlo, potvrdí `POST .../{id}/approve`
   a `POST .../{id}/activity` s `active=true`. Priradenie urobí cez
   `POST /api/v1/admin/drivers/{id}/vehicle-assignments`.
4. Driver sa znovu autentifikuje a overí rolu DRIVER cez `GET /api/v1/auth/me`, stav cez
   `GET /api/v1/drivers/me` a aktívne vozidlo cez `GET /api/v1/drivers/me/active-vehicle`.
   Použije `PATCH /api/v1/drivers/me/presence` pre online/offline a existujúci
   `PUT /api/v1/drivers/me/location` na čerstvú polohu v rámci povolenej pilotnej trasy.
   Overí serverovú eligibility a ukončí test offline. Heslá, OTP, GPS a identifikátory ostávajú privátne.

## Izolácia prostredia

Staging má samostatný neprodukčný Google projekt s vlastnými serverovými, Android a webovými
credentials. Produkčné účty, DB, backups, doména, secret mounty a log storage sa nezdieľajú.
Staging používa debug package `eu.taxido.mobile.debug` (release je `eu.taxido.mobile`); nevzniká nový build type
ani premenovanie aplikácie. Release signing a Play ostávajú pilotná brána.

## Deployment od prázdneho hosta — zatiaľ nevykonaný

1. Owner pridelí izolovaný host, doménu, DNS, firewall a operátorský SSH prístup. Inbound len 443,
   80 pre redirect/obnovu certifikátu a obmedzené SSH. 8081/5432 nikdy verejne. Všetky zmeny evidovať.
2. Nainštalovať Java21, PostgreSQL17, nginx, Python3.12+ a psql. Vytvoriť OS účet `taxido-staging`
   bez sudo. Pripnúť schválené OS balíky/image digest v deployment zázname; žiadne `latest` tagy.
3. Vytvoriť výhradne novú DB `taxido_staging`. PostgreSQL bind iba loopback, SCRAM a serverový certifikát
   so SAN pre použitý DB hostname; JDBC `sslmode=verify-full`, dôveryhodná CA v read-only mount.
   `jdbc:postgresql://localhost:5432/taxido_staging?sslmode=verify-full&sslrootcert=/etc/taxido-staging/db-ca.pem`
   je štruktúrny príklad, nie vytvorená DB. Runtime user je existujúci `taxido_app`.
4. Bootstrap owner aplikuje existujúci `backend/docker/postgres/bootstrap.sql` cez psql na explicitnú
   prázdnu staging DB, s `db_name` a dvoma rôznymi heslami z privátneho procesu. Skript je označený
   local/test: jeho použitie na schválenom neprodukčnom hoste musí DBA review potvrdiť. Obsah sa nemení.
   Pre existujúcu DB sa bootstrap znovu nespúšťa; postup rolí V20 je v backend README.
5. Flyway vykonať samostatne účtom `taxido_migration`: validate → migrate → validate, všetky zabalené migrácie bez zmien,
   `createSchemas=false`, `cleanDisabled=true`. Maven profil `migration` má lokálnu URL a nie je staging
   launcher. Použiť Flyway deployment konfiguráciu s explicitnou staging JDBC URL, CA a migration identity;
   heslo cez secret store/environment, žiadne `-D...password`. Napr. schválený Flyway CLI s
   `FLYWAY_URL`, `FLYWAY_USER=taxido_migration`, `FLYWAY_PASSWORD`, `FLYWAY_DEFAULT_SCHEMA=taxido`,
   `FLYWAY_SCHEMAS=taxido`, `FLYWAY_CREATE_SCHEMAS=false`, `FLYWAY_CLEAN_DISABLED=true`,
   `FLYWAY_LOCATIONS=filesystem:/srv/taxido-staging/migrations`. Overiť aj úspešné checksumy všetkých migrácií ako
   migration principal; runtime nesmie dostať SELECT na Flyway históriu. Verziu CLI pripnúť podľa
   backend dependency management pred provisioningom; CLI nebol v D2A nasadený.
6. **ADMIN provisioning gate:** V20 `bootstrap_initial_admin` aj `LocalAdminBootstrap` explicitne
   vyžadujú lokálnu DB s `_local`. Nepremenovávať staging DB kvôli obídeniu kontroly, nevypínať assertion,
   nevkladať business/role seed SQL. DBA musí dodať schválenú sanitizovanú staging zálohu s existujúcou
   auditovanou syntetickou ADMIN identitou alebo samostatne schválený provisioning postup.
   Kým chýba, onboarding driver/tarify a live E2E sú BLOCKED. Táto etapa ho neimplementuje.
7. Z úspešného lokálneho buildu preniesť produkčný JAR, webový build, nezmenené migrations a `ops/staging`
   na `/srv/taxido-staging` (ops obsah do `/srv/taxido-staging/ops`). Zapísať SHA256/build SHA.
   Nenasadzovať `backend/demo/Run-D1.ps1`, test classpath, fixture server, Mailpit UI ani Next dev server.
8. Root/secret owner vytvorí `/etc/taxido-staging` a externý `backend.env` z
   [príkladu](../../ops/staging/backend.env.example); žiadne skutočné hodnoty do Git. Práva 0600 pre
   environment; čítanie runtime účtom zabezpečiť explicitným vlastníctvom/ACL, nie world-readable.
   Súbor `application-staging.properties` kopírovať byte-for-byte z [reviewovanej konfigurácie](../../ops/staging/application-staging.properties).
   OS service nemá migration heslo, DB owner ani ADMIN bearer.
9. Spustiť offline preflight ako runtime OS účet:

   ```text
   python3 /srv/taxido-staging/ops/preflight.py --env-file /etc/taxido-staging/backend.env --jar /srv/taxido-staging/backend.jar
   python3 /srv/taxido-staging/ops/preflight.py --env-file /etc/taxido-staging/backend.env --jar /srv/taxido-staging/backend.jar --check-db
   ```

   Prvý príkaz neotvára sieť. Druhý ide iba na explicitnú staging DB, read-only, psql timeout 15 s.
   Spustiť v čistom procese bez iných Spring/TAXIDO/JVM overrides. Výsledok `VALID_OFFLINE` potvrdzuje
   iba config; IAM, deployment TLS a provider delivery zostávajú UNVERIFIED. Chýbajúce vstupy = exit 2.
10. Nainštalovať [systemd šablónu](../../ops/staging/taxido-staging.service.example), `daemon-reload`,
    štart baseline so všetkými workers/provider flags=false. Overiť loopback health a runtime DB účet.
    Baseline pri reštarte vždy znovu vykonáva preflight; jeho výstup neobsahuje hodnoty secrets.
11. Nasadiť [nginx include](../../ops/staging/nginx.conf.example). Owner musí nahradiť **všetky** výskyty
    `staging.invalid` vrátane origin mapy/forwarded hosta a pripojiť CA-valid cert/key. `nginx -t` pred reload.
    Web aj `/api` sú same-origin; ADMIN je na public proxy 404 a health ostáva interný.
12. Overiť z externého klienta: HTTP→HTTPS, hostname/chain/expiry bez `-k`, TLS1.2/1.3, cudzie Origin 403,
    oversized request 413, bezpečné login/session/refresh/CSRF cookies a request bez CSRF 403.
    Následne krátky HSTS `max-age=86400`; bez preload/includeSubDomains. Až po tomto live transport PASS.

Proxy do overenia skrýva aj automatický upstream Spring HSTS header, aby dlhá default politika nepredbehla
doménový gate. Cache/security headers sú v server scope a dedia sa aj v API location.

## Doklady vodičov

Iba syntetické dáta, kým nie sú schválené produkčné pravidlá uchovávania a schvaľovania dokladov.

- systemd (`StateDirectory`) vytvorí `/var/lib/taxido-staging/driver-files` s právami 0700 pre `taxido-staging`.
  Je to jediná zapisovateľná cesta služby popri privátnom `/tmp`, nginx ju neobsluhuje. `backend.env` ju uvádza
  v `TAXIDO_DRIVER_FILES_DIR` a zapína čistenie osirotených súborov. Adresár smie používať iba jedna DB.
  Preflight `DRIVER_FILES_PRIVATE` odmietne iného vlastníka, širšie práva a symlink.
- Registrácia posiela overovací kód e-mailom. Bez schváleného SMTP a `TAXIDO_IDENTITY_DELIVERY_ENABLED=true`
  (preflight `--allow-live-config`) sa nový vodič neoverí a registráciu nedokončí.
- nginx počas prijímania tela dočasne zapisuje upload do svojho `client_body_temp_path`; adresár musí byť privátny.
- Spoločná záloha DB a dokladov za behu služby, ako root do existujúceho adresára 0700:

  ```bash
  sudo python3 -B /srv/taxido-staging/ops/backup_staging.py --output /var/backups/taxido-staging
  sudo python3 -B /srv/taxido-staging/ops/backup_staging.py --verify /var/backups/taxido-staging/<čas>
  ```

  Najprv vznikne snapshot DB, potom kópia presne tých súborov, na ktoré snapshot odkazuje. Ak vodič medzitým
  súbor nahradil, celá záloha sa zopakuje. Exit 3 znamená, že niektorý referencovaný súbor chýba aj po treťom pokuse.
  Výsledok obsahuje osobné údaje a nie je šifrovaný: hneď ho presuň do šifrovaného úložiska zálohy.
- Obnova: zastav službu, obnov DB aj `driver-files/` z tej istej zálohy, nastav vlastníka `taxido-staging` a práva
  0700/0600, až potom službu spusti. Overenie obnovy patrí do DATABASE-READINESS-01.

## Transport a runtime hranice

`WebCookiePolicy` bez local/test používa `__Host-` Secure/HttpOnly session a refresh, Path=/, SameSite=Lax;
CSRF cookie je úmyselne čitateľná pre SPA. Pôvodná CSRF a bearer authorization zostáva. Žiadne wildcard
CORS s credentials. Proxy odmieta cudzí Origin aj pre preflight; Android bearer štandardne Origin neposiela.
Same-origin bez Origin ostáva chránený Spring CSRF, cookie-only mutation bez tokenu nesmie prejsť.

`server.forward-headers-strategy=framework` je bezpečný iba pri tejto topológii: backend loopback a jediný
trusted proxy prepíše všetky forwarded headers. Nepoužiť wildcard bind ani druhý nedôveryhodný proxy hop.
Forwarding overiť aj spoofnutým `Forwarded`/`X-Forwarded-*` na hrane. Session expiry zostáva pôvodný
Identity kontrakt (access 15 min, refresh 7 dní/absolute 30 dní); serverová revokácia a logout sa musia overiť.
nginx obmedzuje request bodies na 64 KiB; výnimkou je mobilný upload fotografií vodiča s 8 MiB. Upstream retry je off, connect/read/send 3/15/15 s.

Pre ADMIN použiť SSH tunel na loopback a existujúci autorizovaný bearer klient. Tunel nenahrádza ADMIN
role/session kontrolu; bearer/heslá nepatria do shell history. Verejná ADMIN UI môže načítať statický shell,
API na hrane zostane 404. Interné oprávnenia sa nemenia.

## Logy a databáza pri poruche

Na hoste ich robí operátor so sudo, nie obmedzený deploy účet. Staging zatiaľ nie je overený.

```bash
sudo systemctl status taxido-staging            # beží služba?
sudo journalctl -u taxido-staging -n 300 --no-pager   # posledné logy backendu
sudo journalctl -u taxido-staging -f            # živé sledovanie
sudo journalctl -u taxido-staging --since "1 hour ago" | grep -E 'ERROR|WARN|Exception'
sudo tail -n 100 /var/log/nginx/error.log       # predvolená cesta nginx
# pozeranie do databázy (read-only session, schéma taxido):
sudo -u postgres env PGOPTIONS='-c default_transaction_read_only=on' psql -d <databáza>
```

Lokálne: backend loguje do konzoly; z `backend/` je `docker compose --env-file .env logs postgres` a
`docker compose --env-file .env exec postgres psql -U taxido_bootstrap -d taxido_local`.
Logy a výstupy z DB môžu obsahovať osobné údaje; neposielať ich mimo operátorov a pred zdieľaním sanitizovať.

## Backup, monitoring, rollback

Zálohu DB spolu s dokladmi vodičov vytvára [`backup_staging.py`](#doklady-vodičov).

DBA: šifrovaný denný backup do samostatného staging bucketu/účtu, 7-dňová retencia ako počiatočný návrh;
obmedzené restore práva a skutočný restore test pred live E2E. RPO24h/RTO4h sú navrhnuté ciele na
schválenie, nie dokázané SLA. Backups/WAL obsahujú osobné dáta aj ciphertext; kľúče majú vlastný custody.
Žiadne produkčné dumpy do staging ani verejné Mailpit/DB/metrics porty.

Základné alarmy: interný health/DB, disk/backup age/cert expiry, HTTP5xx/latencia, AD03 backlog/budget.
Pôvodný JAR má iba health exposure, nie Prometheus endpoint.
Metriky čítať schváleným interným mechanizmom alebo agregovanými SQL kontrolami z pôvodných runbookov;
nepredstierať existujúci scraper/exporter. Log retention 7 dní a prístup iba ops/security; request body,
query strings, GPS, kontakty, headers a verification tokeny sa neexportujú. nginx error log môže
obsahovať request URI pri chybe: držať privátne, pred publikovaním sanitizovať; nemať secrets v URL.

Pred každým provider krokom schváliť diff privátneho env, limit a rollback. Zastaviť service, zmeniť env,
preflight `--allow-live-config`, potom restart. V systemd drop-in nahradiť `ExecStartPre` verziou s týmto
flagom až po schválení aktivácie; flag iba validuje, neposiela. Na baseline rollback drop-in odstrániť.

Systemd override najprv vymaže pôvodný zoznam, potom vloží nový preflight:

```ini
[Service]
ExecStartPre=
ExecStartPre=+/usr/bin/python3 -B /srv/taxido-staging/ops/preflight.py --env-file /etc/taxido-staging/backend.env --jar /srv/taxido-staging/backend.jar --allow-live-config
```

Po úprave aj rollbacku vykonať `systemctl daemon-reload` a riadený restart; samotný env edit nestačí.

Pri aplikačnom rollbacku použiť posledný overený JAR kompatibilný so schémou databázy a jeho web artefakt. Žiadny down migration, reset, mazanie histórie ani restore
nad novými committed jazdami bez incident rozhodnutia. Vypnutie workerov vyžaduje skutočný restart.

## TAXIDO Operations (vypnuté v predvolenom stave)

Backend: `TAXIDO_OPERATIONS_ENABLED=true`. Web: `TAXIDO_OPERATIONS_PANEL=true` pri builde aj behu, adresa `/prevadzka`.
Účet potrebuje rolu ADMIN (žiadna verejná registrácia, žiadne zdieľané účty). Pred produkciou je povinné MFA a
obmedzenie sieťového prístupu; panel ich sám neposkytuje.
