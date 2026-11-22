# D2 — staging architektúra a deployment runbook

> Canonical Next.js deployment: see [WEB-NEXT-01C](../development/web-next-https-deployment-gate.md), `ops/staging/nginx-next.conf.example` and `ops/staging/taxido-next.service.example`. Vite/static-web assumptions below are historical. Backend preflight and staging approval gates still apply; no deployment is authorized here.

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
ExecStartPre=/usr/bin/python3 /srv/taxido-staging/ops/preflight.py --env-file /etc/taxido-staging/backend.env --jar /srv/taxido-staging/backend.jar --allow-live-config
```

Po úprave aj rollbacku vykonať `systemctl daemon-reload` a riadený restart; samotný env edit nestačí.

Poradie a vypnutie [live runbook](d2-live-validation.md). Pri aplikačnom rollbacku použiť posledný
overený V26-kompatibilný JAR a web artifact. Žiadny down migration, reset, mazanie histórie ani restore
nad novými committed jazdami bez incident rozhodnutia. Vypnutie workerov vyžaduje skutočný restart.
