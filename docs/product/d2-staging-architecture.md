# D2 — staging architektúra a deployment runbook

## Izolovaný routing kandidáta

Spring vyberá jediný provider pre pricing a quote. OSRM Route používa schválené pokrytie a vracia dôveryhodné metre a sekundy. Dispatch má samostatný OSRM Table origin a budget. A3 overuje Route cez loopback bridge ku privátnemu OSRM kontajneru. Report sa viaže na identitu uzavretého kandidáta po kontrole CI proveniencie a artefaktov. Staging nasadenie, runtime ACL a restore majú samostatné brány. [Runbook](../operations/sandbox-candidate.md#izolovaná-kontrola-osrm)

<a id="aktuálny-android-baseline-v46"></a>
## Staging kandidát V50

### Google free-tier

[FINOPS-DEC-01](google-routes-pricing.md#finops-dec-01--free-tier-only) určuje 0 EUR mesačne.
Nasledujúci blok je ilustračný návrh budúcej konfigurácie pre STAGING. Aktuálny preflight aj
aplikácia držia živé volania vypnuté. Pred výberom hodnôt treba uzavrieť FINOPS-02, CLOUD-01
a získať samostatný súhlas. 900 Routes jednotiek tvorí ilustračnú owned rezervu *v rámci* 9 000.

```dotenv
TAXIDO_GOOGLE_USAGE_PAID_CALLS_ENABLED=false
TAXIDO_GOOGLE_USAGE_BILLING_SCOPE=taxido-staging
TAXIDO_GOOGLE_USAGE_ROUTES_DAILY_LIMIT=9000
TAXIDO_GOOGLE_USAGE_ROUTES_MONTHLY_LIMIT=9000
TAXIDO_GOOGLE_USAGE_ROUTES_DAILY_OWNED_RESERVE=900
TAXIDO_GOOGLE_USAGE_ROUTES_MONTHLY_OWNED_RESERVE=900
TAXIDO_GOOGLE_USAGE_MATRIX_DAILY_ELEMENT_LIMIT=4500
TAXIDO_GOOGLE_USAGE_MATRIX_MONTHLY_ELEMENT_LIMIT=4500
TAXIDO_GOOGLE_USAGE_OWNED_QUOTE_MAX_REQUESTS=5
TAXIDO_GOOGLE_USAGE_OWNED_QUOTE_WINDOW=PT60S
```

**Účet a čas.** V50 povoľuje jeden pripnutý scope na databázu. Denné počítadlo sa resetuje
o 00:00 UTC. Mesačné sa resetuje o 00:00 v `America/Los_Angeles` podľa zimného alebo letného času.
Rezervácia používa jednu vzorku DB času pre obe obdobia. Routes aj Matrix po commite overia
mesiac znovu. Posledná sekunda pred resetom je pre odoslanie uzavretá. Matrix zároveň overí
owner, generation, lease, deadline a aktuálnu spôsobilosť bookingu na dispatch. Zrušenie
potvrdené pred finálnou kontrolou zablokuje odoslanie. Zrušenie po kontrole môže prebehnúť
súbežne s odoslaním. Commitnuté jednotky sa pri zamietnutí nevracajú.

**Provider-OFF migrácia V49 → V50.** Vypni Google na všetkých replikách, zastav staré procesy
a nechaj dobehnúť už odovzdané požiadavky. Zálohuj DB a zachovaj oba typy counterov aj Identity
záznamy. Migrácia nemení historické riadky. Ak legacy agregáty môžu patriť do aktuálneho
pacifického mesiaca, blokuje rezerváciu do jeho konca. Pri čerpanom legacy UTC dni platí aj blok
do konca dňa. Neprerozdeľuj historické agregáty a neskracuj tieto bloky. Ak sa po resete zhoduje
kľúč legacy mesačného riadku s novým pacifickým mesiacom, záznam zostáva započítaný. Provider-OFF
beží bez pripnutého scope.

Po samostatnom schválení over existujúcu spotrebu a nechaj vlastníka DB jednorazovo nastaviť
`taxido.google_billing_policy.approved_scope` na schválený scope (`id = 1`, pôvodná hodnota `NULL`).
Rovnaký scope nastav na všetkých replikách. Runtime rola binding nezapíše a po pripnutí DB
odmieta jeho zmenu. Oddelené DB, ostatné projekty a klientské SDK sa do lokálnej kontroly
nezapočítajú. [Cenové obdobia](https://developers.google.com/maps/billing-and-pricing/overview)

**Vypnutie a diagnostika.**

1. Nastav `TAXIDO_GOOGLE_USAGE_PAID_CALLS_ENABLED=false` na všetkých replikách a vykonaj
   kontrolovaný drain a reštart. Účinnosť over pre každú repliku po zastavení procesov so
   starou konfiguráciou. Google worker pri OFF preskočí scan aj nové vyhodnotenie. Worker
   pre expiráciu vyhľadávania a ponúk a GoPay reconciliation bežia ďalej. OSRM dispatch má
   vlastnú konfiguráciu. Po schválenom obnovení Google pokračuje iba s pôvodnými platnými
   vyhľadávaniami. Už odovzdané HTTP pokusy môžu dobehnúť a commitnuté jednotky ostávajú rezervované.
2. Skontroluj `limit`, `reserved` a `remaining` pre deň a mesiac. V OFF režime alebo
   pri chýbajúcej vzorke čítaj agregáty read-only z `taxido.google_usage_counter` pre schválený
   scope a obdobia z `taxido.google_usage_period` (`utc_day`, `billing_month`).
   Zostatok je `limit_units - reserved_units`. Routes non-owned zostatok je `nonowned_limit_units - nonowned_units`. Absencia riadku sama nepotvrdzuje nulovú
   spotrebu po restore. Pri vyčerpaní aplikácia nové príslušné Google pokusy odmieta bez
   automatického fallbacku na plateného providera.
3. Plánovanú zmenu stropov nasmeruj na ďalšie obdobie a koordinuj ju na všetkých replikách.
   Pri nezhode uložených hodnôt port zlyhá bezpečne. Ak zmena musí platiť v otvorenom období,
   vyžaduje samostatne schválený DB postup pri vypnutých provideroch. Zachovaj využité jednotky
   v oboch obdobiach. Pri strope pod už využitou spotrebou nechaj provider vypnutý do ďalšieho
   obdobia. Nový scope ani nulovanie counterov neslúžia na zvýšenie dostupnej kapacity.
4. Po DB restore ponechaj Google OFF. Porovnaj dnešné a mesačné súčty s posledným dôveryhodným
   snapshotom, evidenciou odoslaní a billingom. Doplň chýbajúce rezervácie konzervatívne v
   kontrolovanom postupe vlastníka DB. Ak sa nedá určiť bezpečný horný odhad, počkaj na
   bezpečné nové obdobie podľa oboch hodín. Pred opätovnou aktiváciou over SKU, kapacitu,
   spoločný scope, kvóty, repliky, schválenie a fungovanie vypnutia.

**Micrometer.** `taxido.google.usage.reservation.units` počíta potvrdené rezervácie z commitu.
`taxido.google.provider.attempts` a `taxido.google.provider.dispatched.units` počítajú
odovzdania transportu, oddelene pre `initial` a `retry`. `taxido.google.provider.results`
má triedu HTTP odpovede, osobitné 429 a triedu transportnej chyby alebo timeoutu.
`taxido.google.provider.latency` meria HTTP pokus. Matrix má aj existujúce ETA výsledky
po parsovaní. Finálne účtované jednotky poskytuje Cloud Billing.

`taxido.google.usage.limit`, `taxido.google.usage.reserved` a `taxido.google.usage.remaining`
sú DB snapshoty obnovované každých 30 sekúnd. Rovnaký snapshot z viacerých replík sa nesčítava.
Z alarmu `reserved / limit` sleduj pre nenulové limity 50 % (informácia), 75 % (kontrola
spotreby), 90 % (urgentná kontrola a príprava OFF) a 100 % (vyčerpanie). Pre chýbajúcu vzorku alebo
`policy_mismatch` a `storage` nastav samostatnú diagnostiku. Zamietnutia sleduj podľa
`taxido.google.usage.rejected`, account admission podľa `taxido.google.quote.admission`.
Použi schválený interný zber Micrometer alebo lokálnu JMX diagnostiku s read-only
Actuator metrics a bez otvárania sieťového JMX. Webová Actuator expozícia ostáva health-only.

#### CLOUD-01 checklist

- [ ] Inventarizovať DEV, STAGING a PROD projekty. Oddeliť kľúče pre prostredie, backend, Android aplikácie a Web. Overiť všetky projekty pripojené k spoločnému billing účtu a existujúcu spotrebu po SKU.
- [ ] Povoliť iba posúdené API. Overiť aplikačné obmedzenia podľa typu kľúča. Server podľa egress IP, Android podľa package a podpisu, Web podľa schválených referrerov.
- [ ] Overiť konkrétne payloady, účtované SKU a jednotky. Routes má pokusy, Matrix elementy, Maps načítania podľa SKU a Navigation vlastné requests. Overiť kvóty pre skutočné jednotky a pripísanie
  pokusov tesne pri resete. Lokálna kontrola ohraničuje začiatok odoslania, čas zaúčtovania a
  oneskorenie fakturácie sa posudzujú samostatne v CLOUD-01. Jednosekundové okno samo osebe
  negarantuje nulovú platenú spotrebu. CLOUD-01 zostáva `ACTIVATION_BLOCKER`, kým koordinované
  zastavenie a drain alebo preukázateľná konzervatívna alokácia neohraničia prenesené požiadavky
  medzi obdobiami.
- [ ] Zmapovať SDK a klientské požiadavky mimo V48. Overiť session tokeny, ukončenie Autocomplete, neúplné relácie účtované po requeste a Place Details SKU podľa najvyššej kategórie požadovaných polí.
- [ ] Skontrolovať Cloud Billing podľa SKU a projektov, nastaviť upozornenia a odskúšať operátorský zásah. Billing alert potvrdzuje oznámenie. Limity vyžadujú samostatnú vynucovaciu kontrolu.
- [ ] Zdokumentovať ohraničenie spotreby vrátane cudzích projektov, rollout, OFF, recovery a povolenie vlastníka. Integrácie bez preukázaného ohraničenia ponechať OFF.

[Obmedzenia kľúčov](https://developers.google.com/maps/api-security-best-practices) · [Autocomplete JavaScript](https://developers.google.com/maps/documentation/javascript/session-pricing) · [Autocomplete Android](https://developers.google.com/maps/documentation/places/android-sdk/session-pricing) · [Routes a Navigation SKU](https://developers.google.com/maps/billing-and-pricing/sku-details/routes)

### Nasadzovaný základ

DEMO-02-PREP overil migrácie V1–V42 a DEMO-RC-FINAL zabalil V46. STAGING-COMPAT-01 pridáva V47
k pôvodnému rozpočtu V46. Cieľový host, certifikát, ingress a spoločný HTTPS origin oboch APK
vyžadujú vlastný dôkaz pri schválenom nasadení. [STAGING-COMPAT-01](../STATUS.md#staging-compat-01).

| Prostredie | Konfigurácia a hranica |
| --- | --- |
| DEV | Lokálny Spring `local` alebo `test`, lokálny PostgreSQL/PostGIS alebo jednorazový Testcontainers, controlled provider adaptéry a fixture identities. Next lokálny controlled preview, debug APK s lokálnym originom. |
| STAGING | Jeden Spring s čistým profilom `staging`, oddelená PostgreSQL 17/PostGIS V50 s TLS, vlastné účty a secrets, nginx HTTPS, dva debug staging buildy s rovnakým API originom. Po prvom provider-OFF nasadení majú GoPay Sandbox, Google a Firebase vlastné aktivačné brány. |
| PROD | Samostatné dáta, host/config, credentials, signery a schválenia. Produkčný profil, merchant, Firebase, routing a účty zostávajú mimo staging runtime. |

FINOPS-01B pridáva V48 so serverovými Google usage countermi. Provider-OFF preflight
vyžaduje `TAXIDO_GOOGLE_USAGE_PAID_CALLS_ENABLED=false` aj pri ostatných schválených opt-inoch.
Prechod z V47 má odlišnú množinu migračných hashov. Pri zlyhaní zdravia deployer nemôže
automaticky vrátiť V47 JAR. [Overenie kandidáta](../STATUS.md#finops-01b)

**V43, V46 a V47.** Provider-OFF je štandardný staging aj CD. Samostatne autorizovaný čistý
`staging` podporuje nevyplatiteľnú V43 policy a V46 natívny rozpočet s jednorazovým V47 súhlasom
pre presný quote a centy. Štandardný preflight ani `--allow-live-config` samostatne túto cestu
neotvoria. Prevádzkový opt-in vyžaduje `--allow-staging-sandbox --check-db --jar` s pripnutým
artefaktom a schváleným merchantom. [Postup a dobeh](../operations/gopay-sandbox.md#isolated-staging-activation-and-quote-approval-v47).
[Implementácia a aktivácia](../FEATURE_MATRIX.md#android-demo-baseline).

| Vrstva | Aktuálny stav a cieľ |
| --- | --- |
| Android | Dve samostatné debug APK a session úložiská. V controlled APK boli rozdielne loopback porty; pri schválenom nasadení nastaviť rovnakú HTTPS hodnotu `taxido.debug.baseUrl` v oboch buildoch. Preflight kontroluje zhodu a izoláciu release. |
| Mobilný HTTPS | [Neaktívny nginx template](../../ops/staging/nginx-android.conf.example). Samostatný host → nginx na 443 → Spring na loopback 8081. Nasadiť iba s potvrdeným DNS/CA a privátnym kľúčom, po nahradení všetkých výskytov placeholder hosta aj ciest k certifikátu. |
| Customer web | Next.js na vlastnom HTTPS origine, loopback 3001 a jeho existujúce presné rewrites/cookie/CSRF. Historický `sandbox.taxido.eu` je oddelená web/reset a GoPay Sandbox hranica. Overenie tejto hranice zostáva vo vlastnom runbooku. [Next HTTPS](../development/web-next-https-deployment-gate.md). |
| GoPay return/notification | Osobitný uzavretý Sandbox ingress s presným return odkazom a existujúcim notification kontraktom. Otvoriť až po samostatnom povolení. Mobilný host obsluhuje owner intent/reconcile a receipt `GET /api/v1/bookings/{id}/payment`. [GoPay](../operations/gopay-sandbox.md). |
| DB a interné operácie | Nová oddelená DB s PostGIS, auditovaným bootstrapom a samostatnými `taxido_migration` a `taxido_app`. ADMIN onboarding, 8081/5432, health/readiness, debugging a Mailpit ostávajú privátne. Historické DB/volumes treba zachovať na pôvodnej revízii. |

Mobilný ingress povoľuje presné metódy a raw cesty pre bearer auth vrátane refresh/logout,
Customer profil a quote, owner booking/payment, Driver profil, vozidlo, presence/GPS upload,
ponuky a výslovný lifecycle jazdy. Iné cesty vrátia 404, browser Origin 403 a cookie/CSRF hlavičky
sa nepreposielajú. Customer aj Driver device registrácia majú presné `PUT` a `DELETE` cesty.
Driver GPS upload a Customer owner tracking majú presné cesty. Živé doručenie a fyzické meranie
podliehajú samostatným bránam. Spring na loopbacku dôveruje len hlavičkám prepisovaným týmto priamo
pripojeným nginx. Pri ďalšom proxy/LB treba vopred overiť trust model. Access log vynecháva
URI, query, identitu a headers. Backend vlastní bearer/RBAC, ownership, idempotency a serverové prechody.

### Príprava a overenie runtime

1. DBA schváli nový cieľ DB, PostGIS, TLS CA a role. Flyway z adresára presne zhodného s JAR
   spustiť účtom `taxido_migration` v poradí validate → migrate → validate pre V1–V50.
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
   Uložiť iba výsledné statusy a identity artefaktov. [Poradie live brán](d2-live-validation.md).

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
4. Operátor uzavrie staging ingress a zaháji dobeh podľa [GoPay runbooku](../operations/gopay-sandbox.md).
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
   [databázového runbooku](../operations/staging-database.md). Host release command vyžaduje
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

## Historický D2A / V26 checkpoint

Nasledujúce odseky zachovávajú pôvodný V26 návrh, pôvodný Driver-only ingress a merania z októbra.
V50 je pracovný kandidát. Stav reálneho staging nasadenia eviduje STATUS.

Audit 28. 10. 2026; základ `dev`/`origin/dev` `0133c3b9f3bb9c84273c1fb446f454effc8dafdf`.
**D2A** pripravuje reprodukovateľný staging bez platených volaní. **D2B / D2-LIVE je BLOCKED**,
kým neprejdú všetky [živé brány](d2-live-validation.md). D1-TECH PASS, D1-LIVE a COMMERCIAL PILOT
sú naďalej tri oddelené rozhodnutia. [Aktuálna evidencia](d2-evidence/README.md).

## Najmenšie prostredie

Jeden schválený Linux VPS: nginx, jeden Java21 Spring proces, PostgreSQL17, statický React build.
Android Driver používa ten istý HTTPS origin. Žiadny Kubernetes, BFF ani nový modul/endpoint.
Sizing 2 vCPU/4 GB RAM je počiatočný návrh pre malý syntetický cohort, nie zmeraná kapacitná garancia.
VPS/doména/nákup sa v D2A nevytvárajú. Hostingový owner musí potvrdiť ponuku a dátovú lokalitu.

```mermaid
flowchart LR
  W[React customer] --> P[nginx HTTPS / jeden staging origin]
  A[Driver Android debug / staging config] --> P
  P --> B[Spring / loopback 8081 / taxido_app]
  B --> D[(PostgreSQL / lokálne TLS)]
  M[Oddelený Flyway principal] --> D
  B --> G[Google Routes a Matrix / server key]
  B --> F[FCM / ADC identity]
  B --> S[SMTP / povinné STARTTLS]
  A --> N[Google Navigation / Android key]
```

Oddelený neprodukčný Google projekt s Firebase je minimum; má samostatné serverové, Android a webové
credentials. Produkčné účty, DB, Firebase apps, backups, doména, secret mounty a log storage sa nezdieľajú.
Staging debug package zostáva `eu.taxido.mobile.debug`, release `eu.taxido.mobile`; nevzniká nový build type
ani premenovanie aplikácie. Staging je samostatný deployment existujúceho debug variantu, bez distribúcie
zákazníkom. Release signing/Play ostáva pilotná brána.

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
5. Flyway vykonať samostatne účtom `taxido_migration`: validate → migrate → validate, nezmenené V1–V26,
   `createSchemas=false`, `cleanDisabled=true`. Maven profil `migration` má lokálnu URL a nie je staging
   launcher. Použiť Flyway deployment konfiguráciu s explicitnou staging JDBC URL, CA a migration identity;
   heslo cez secret store/environment, žiadne `-D...password`. Napr. schválený Flyway CLI s
   `FLYWAY_URL`, `FLYWAY_USER=taxido_migration`, `FLYWAY_PASSWORD`, `FLYWAY_DEFAULT_SCHEMA=taxido`,
   `FLYWAY_SCHEMAS=taxido`, `FLYWAY_CREATE_SCHEMAS=false`, `FLYWAY_CLEAN_DISABLED=true`,
   `FLYWAY_LOCATIONS=filesystem:/srv/taxido-staging/migrations`. Overiť aj 26 úspešných checksumov ako
   migration principal; runtime nesmie dostať SELECT na Flyway históriu. Verziu CLI pripnúť podľa
   backend dependency management pred provisioningom; CLI nebol v D2A nasadený.
6. **ADMIN provisioning gate:** V20 `bootstrap_initial_admin` aj `LocalAdminBootstrap` explicitne
   vyžadujú lokálnu DB s `_local`. Nepremenovávať staging DB kvôli obídeniu kontroly, nevypínať assertion,
   nevkladať business/role seed SQL. DBA musí dodať schválenú sanitizovanú staging zálohu s existujúcou
   auditovanou syntetickou ADMIN identitou alebo samostatne schválený provisioning postup.
   Kým chýba, onboarding driver/Fleet/tarify a live E2E sú BLOCKED. Táto etapa ho neimplementuje.
7. Z úspešného lokálneho buildu preniesť produkčný JAR, `web/dist`, nezmenené migrations a `ops/staging`
   na `/srv/taxido-staging` (ops obsah do `/srv/taxido-staging/ops`). Zapísať SHA256/build SHA.
   Nenasadzovať `backend/demo/Run-D1.ps1`, test classpath, fixture server, Mailpit UI ani Vite dev server.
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
    React aj `/api` sú same-origin; ADMIN je na public proxy 404 a health ostáva interný.
12. Overiť z externého klienta: HTTP→HTTPS, hostname/chain/expiry bez `-k`, TLS1.2/1.3, cudzie Origin 403,
    oversized request 413, bezpečné login/session/refresh/CSRF cookies a request bez CSRF 403.
    Následne krátky HSTS `max-age=86400`; bez preload/includeSubDomains. Až po tomto live transport PASS.

Proxy do overenia skrýva aj automatický upstream Spring HSTS header, aby dlhá default politika nepredbehla
doménový gate. Cache/security headers sú v server scope a dedia sa aj v API location.

## Transport a runtime hranice

`WebCookiePolicy` bez local/test používa `__Host-` Secure/HttpOnly session a refresh, Path=/, SameSite=Lax;
CSRF cookie je úmyselne čitateľná pre SPA. Pôvodná CSRF a bearer authorization zostáva. Žiadne wildcard
CORS s credentials. Proxy odmieta cudzí Origin aj pre preflight; Android bearer štandardne Origin neposiela.
Same-origin bez Origin ostáva chránený Spring CSRF, cookie-only mutation bez tokenu nesmie prejsť.

`server.forward-headers-strategy=framework` je bezpečný iba pri tejto topológii: backend loopback a jediný
trusted proxy prepíše všetky forwarded headers. Nepoužiť wildcard bind ani druhý nedôveryhodný proxy hop.
Forwarding overiť aj spoofnutým `Forwarded`/`X-Forwarded-*` na hrane. Session expiry zostáva pôvodný
Identity kontrakt (access 15 min, refresh 7 dní/absolute 30 dní); serverová revokácia a logout sa musia overiť.
nginx obmedzuje všetky request bodies na 64 KiB, upstream retry je off, connect/read/send 3/15/15 s.

Pre ADMIN použiť SSH tunel na loopback a existujúci autorizovaný bearer klient. Tunel nenahrádza ADMIN
role/session kontrolu; bearer/heslá nepatria do shell history. Verejná ADMIN UI môže načítať statický shell,
API na hrane zostane 404. Interné oprávnenia sa nemenia.

## Backup, monitoring, rollback

DBA: šifrovaný denný backup do samostatného staging bucketu/účtu, 7-dňová retencia ako počiatočný návrh;
obmedzené restore práva a skutočný restore test pred live E2E. RPO24h/RTO4h sú navrhnuté ciele na
schválenie, nie dokázané SLA. Backups/WAL obsahujú osobné dáta aj ciphertext; kľúče majú vlastný custody.
Žiadne produkčné dumpy do staging ani verejné Mailpit/DB/metrics porty.

Základné alarmy: interný health/DB, disk/backup age/cert expiry, HTTP5xx/latencia, AD03 backlog/budget,
MD01 expired/accepted/credential failures. Pôvodný JAR má iba health exposure, nie Prometheus endpoint.
Metriky čítať schváleným interným mechanizmom alebo agregovanými SQL kontrolami z pôvodných runbookov;
nepredstierať existujúci scraper/exporter. Log retention 7 dní a prístup iba ops/security; request body,
query strings, GPS, kontakty, headers, FID a verification tokeny sa neexportujú. nginx error log môže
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

Poradie a vypnutie [live runbook](d2-live-validation.md). Pri aplikačnom rollbacku použiť posledný
overený V26-kompatibilný JAR a web artifact. Žiadny down migration, reset, mazanie histórie ani restore
nad novými committed jazdami bez incident rozhodnutia. Vypnutie workerov vyžaduje skutočný restart.
