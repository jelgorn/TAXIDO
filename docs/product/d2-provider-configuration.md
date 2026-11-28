# D2 — konfiguračný kontrakt, ownership a IAM

Audit zdrojov a oficiálnych požiadaviek 28. 10. 2026. [Deployment](d2-staging-architecture.md),
[smoke a blockery](d2-live-validation.md), [cost controls](d2-cost-controls.md).
`ops/staging` je externý deployment vstup; nemení packaged defaults. Žiadne live credentials dodané ani použité.

## DEMO-02 — checklist pre vlastníka

Aktuálnu prípravu V47 a rozdelenie rolí vlastní staging checklist. Kľúče, účty a schválenia patria
do privátneho registra. Nákladový dopad opisuje jednotky, z ktorých treba schváliť strop.
[V47 staging checklist](d2-live-validation.md#kontrolný-zoznam-pred-interným-staging-demom) · [Historická DEMO-02-PREP evidencia V42](../STATUS.md#demo-02-prep).

| Služba | Konfiguračný názov | Účel | Existuje | Chýba | Restrictions | Potrebné schválenie | Nákladový dopad |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Google Cloud | Projekt/owner v privátnom registri | Oddelené API/IAM | Klientské a serverové adaptéry | Potvrdený projekt a vlastník | Bez zdieľania s produkciou. API, kľúče aj billing pod oddeleným ownership | Projekt, owner, API a egress | Schváliť billing, rozpočet a alerty pred použitím |
| Customer Maps SDK | `taxido.debug.google.enabled`, `taxido.debug.google.key` | Natívna mapa a potvrdenie bodu | Adaptér, release OFF, controlled debug OFF | API entitlement a samostatný Customer key | Android package + podpis; len potrebné Maps/Places API | Debug cert, povolené API, trasa a počet načítaní | Načítania mapy podľa schváleného limitu |
| Customer Places | Rovnaký Customer Google config | Autocomplete, details, výber bodu | Adaptér, fallback pri OFF/chybách | Skutočný PLACES výber a detail | Customer Android key, žiadne serverové kľúče; schválené sessions/details | Počet sessions a details, pilotná lokalita | Autocomplete sessions a details |
| Server Routes | `TAXIDO_ROUTING_PROVIDER`, `TAXIDO_GOOGLE_ROUTES_API_KEY`, `TAXIDO_GOOGLE_ROUTES_COVERAGE_FILE` | Autoritatívna cestná vzdialenosť, trvanie, quote | HTTP fixture PASS, staging DISABLED; samostatný OSRM route adaptér zostáva | Schválený Google projekt/kľúč/coverage a skutočná trasa | Statická egress IP, iba Routes API, read-only coverage, bez fallbacku pri chybe | Coverage, verzia tarify, server owner, request strop | Compute Routes requesty |
| Server Matrix | `TAXIDO_DISPATCH_AUTOMATIC_APIKEY`, `TAXIDO_DISPATCH_AUTOMATIC_ENABLED/WORKERENABLED` | Dispatch ETA a poradie kandidátov | Fixture PASS, workers OFF; existuje samostatný OSRM Table adaptér | Skutočné validné matrix elementy a schválený dispatch envelope | Server IP, Routes API, oddelené od APK; limity calls/elements/concurrency a nulové transport retry | Kandidáti, počet requestov/elementov, search okno | Matrix elementy a requesty podľa schváleného limitu |
| Driver Navigation SDK | `taxido.debug.navigation.apiKey` | Vedomý štart, guidance pickup → VIA → dropoff a cleanup | Jeden NavigationOwner, controlled OFF/fake ETA/GPS/cleanup | Schválený SDK key a reálna jazda | Driver Android package + podpis, iba Navigation SDK | Forma súhlasu/terms, count destinations, testovacie zariadenie | Navigačné destinations a povolené testovacie jazdy |
| APK podpisy | `eu.taxido.customer.debug`, `eu.taxido.mobile.debug` | Android application restrictions | Lokálne overené APK/cert SHA-1 a SHA-256 | Schválené fingerprints konkrétneho staging build signer certu | Porovnať `apksigner verify --print-certs`; release identita samostatná | Obe app ID a podpisy v Console | Bez provider volania pri kontrole podpisu |
| Serverové credentials | Routes/Matrix kľúče, SMTP env, `GOOGLE_APPLICATION_CREDENTIALS` | Server access a custody | Príklady mien, validácia OFF a tvaru | Privátny mount, allowlist egress, rotácia | Žiadny server kľúč v APK, minimálne IAM; systemd read-only, operátorské zmeny | IAM/key owner, egress IP, expiry/rotácia | Spotreba podľa konkrétnej služby |
| Billing a kvóty | Console quotas/budgets, reviewed env limity | Oddelenie usage a súhlasu | Aplikačné throttles, timeout a outage handling | Console billing, stropy, alert owner, časové a peňažné limity | Aplikačný limiter a billing alert samy nevynucujú peňažný strop | Počet Maps loads, Places sessions/details, Routes calls, Matrix elements, Navigation destinations a suma | Maximum zapísať pred prvým live requestom |
| Firebase/FCM | Driver `taxido.debug.firebase.appId/apiKey/projectId/senderId/environment`, backend `TAXIDO_PUSH_*` a ADC | Príprava DEMO-08 | Customer aj Driver adaptéry a V45 backend, sends aj registration OFF. Dve samostatné APK identity | Projektové registrácie, ADC, signer a fyzický delivery dôkaz oboch debug APK | Oddelené registrácie a client keys, send-only IAM, žiadne SA JSON v APK | Projekt/owners, app IDs, serverová identita, scoped počet sends v DEMO-08 | Schváliť prevádzkové limity a súvisiace služby osobitne |
| HTTPS a certifikát | Obe `taxido.debug.baseUrl`, Customer `taxido.auth.linkHost`, server `TAXIDO_PASSWORD_RESET_PUBLIC_ORIGIN` | Jeden mobilný origin, samostatný reset host | Šablóna, TLS a config fixture PASS | Spoločný schválený origin, CA chain, SAN, platnosť a reset App Links | Android system trust, bez bypassu; reset host zhodný s voliteľným web HTTPS originom v Spring | Doména, cert owner, obnova a APK smoke | Hosting, cert a prevádzka |
| DNS a ingress | `nginx-android.conf.example`, web a GoPay samostatne | Viesť bearer API na privátny Spring | Presný loopback nginx allowlist | Potvrdený DNS/firewall, log retention, operator access | Len potrebné 443, privátne ADMIN/management/DB/SMTP, dôveryhodné forwarded headers | Hosta, firewall a ingress review | Hosting a sieť |
| SMTP/identity | `TAXIDO_IDENTITY_DELIVERY_ENABLED`, `TAXIDO_SMTP_*` | Verifikácia a obnova | Privátny Mailpit fixture, delivery OFF v staging šablóne | Sender, dostupný SMTP, kontrolovaný cohort | AUTH + povinné STARTTLS a hostname check; len schválené schránky | Sender/doména a max správ | Doručenia a SMTP plán |
| GoPay Sandbox | `TAXIDO_GOPAY_ENABLED/WORKER_ENABLED/CHECKOUT_ENABLED`, `TAXIDO_GOPAY_NATIVE_ADMISSION_FILE` | Oddelený owner checkout a recovery v DEMO-13-V | CARD-only, V46 DB budget a V47 quote approval; všeobecný staging má native admission OFF | DEC-02, merchant, schválený budget/okno/účty, zavretie, presný return/notification host | Samostatný Sandbox merchant a DB, A/B režim izolovaný od native; privátny admission file | Samostatná finančná a prevádzková autorizácia | Otvorené autorizácie a agregátny EUR strop |
| Testovacie identity | Identity API + privátne ADMIN onboard/vehicle | Customer/Driver/vehicle eligibility | Existujúce API, controlled syntetický onboarding | Schválený ADMIN provisioning, syntetické účty/schránky/vozidlo | Oddelené roly, žiadne priame seeding SQL, žiadna produkčná PII | DBA, testeri, vlastníci identít a vozidla | SMTP/prevádzka |
| Coverage a tarifa | Approved coverage file, backend kategórie a účinná tarifa | Bratislava, najprv Economy, cena EUR | Existujúca Pricing a dispatch logika; 15 s response window | Hranica/cells, pickup/VIA/dropoff, reálne dostupné kategórie, identita tarify a účinnosť | Backend vlastní cenu a podmienky, GPS čerstvosť a eligible vozidlo | Pilotná oblasť, schválená tarifa, dátumy od–do, testovací interval | Routes/Matrix podľa pokrytia a počtu pokusov |
| Fyzické zariadenia | OS/device/signer v privátnom testovacom pláne | GPS, permissions, TLS, Navigation, cleanup | Controlled API 37 emulátor. Historické gates majú vlastný scope | Dve schválené zariadenia, oprávnenia, vonkajšia trasa a okno | Merania bez osobných exportov. Capture vypnutý | Model/OS, testeri, testovacie miesto a čas | Prevádzka testu a schválené provider jednotky |

Customer backendový quote používa vzdialenosť a trvanie. Natívny mapping polyline a Home GPS/recenter
zostávajú v DEMO-06. Driver používa jediný NavigationOwner a existujúci zdroj polohy/FGS.
Arrival callback mení guidance UI. ARRIVE, START a COMPLETE spúšťa výslovná používateľská akcia.

## Historický D2A kontrakt a zdroje

Nasledujúce limity 60 s a V26 granty opisujú starý checkpoint. Aktuálny príklad má
`TAXIDO_DISPATCH_AUTOMATIC_RESPONSEWINDOW=PT15S` a schému V47.

## Presné názvy a vstupy

[Backend env](../../ops/staging/backend.env.example), [Android properties](../../ops/staging/android.properties.example),
[offline validator](../../ops/staging/preflight.py). Hodnoty sa nevypisujú. Validátor parsuje iba jednoduché
neúvodzovkované `KEY=value`, bez shell expansion/continuations/duplicitných kľúčov. Na deploy sa tento istý
env súbor odovzdá systemd. Nenahrávať ho pomocou shell `source`. Nesmie byť druhý config override ani
CLI properties; preflight odmieta neznáme názvy a konfliktné zdedené `TAXIDO_`/`SPRING_`/JVM nastavenia.

Backend má dve cesty bindingu: explicitné `${TAXIDO_*}` v `application.yaml` a canonical Spring binding
pre `@ConfigurationProperties`/`@Value`. Pri canonical env sa pomlčky **odstraňujú**:
`taxido.dispatch.automatic.api-key` → `TAXIDO_DISPATCH_AUTOMATIC_APIKEY`,
`worker-enabled` → `TAXIDO_DISPATCH_AUTOMATIC_WORKERENABLED`. Nie vymyslený `_API_KEY` alias.
Nový `StagingConfigurationContractTest` overuje skutočný Spring binder aj @Value hodnoty.

Nasledujúca matica spolu so súbormi príkladov je úplný reviewed D2 envelope. Každá skupina združuje
nastavenia s rovnakým ownership, uložením, rotáciou a deaktiváciou; samostatné výnimky sú uvedené.

| Nastavenia / účel | Kde vznikajú; bezpečné vloženie | Oprávnenia / APK | Rotácia a bezpečné vypnutie |
|---|---|---|---|
| `SPRING_PROFILES_ACTIVE=staging`, `SPRING_CONFIG_ADDITIONAL_LOCATION` | Ops deploy, externý env + byte-identické properties | Runtime read-only; nikdy APK | Nový reviewovaný deployment; rollback artifactu/configu, žiadny local/test profil |
| `TAXIDO_DB_URL`, `TAXIDO_DB_APP_PASSWORD` | DBA vytvorí oddelenú staging DB/CA a runtime secret; privátny env | `taxido_app`, V20/V25/V26 column grants, bez DDL; pôvodné Identity/GPS retention DELETE zostávajú; nikdy APK | DBA koordinuje password + restart; incident stop backend; migration heslo sa runtime nedáva |
| `TAXIDO_VERIFICATION_HMAC_SECRET` | Security owner CSPRNG ≥32 B base64url; secret manager → env | Len server HMAC; nikdy APK | Riadená výmena s expiráciou starých challenge; registráciu nevydávať za funkčnú bez nového key |
| `TAXIDO_IDENTITY_DELIVERY_ENABLED`, `TAXIDO_IDENTITY_MAIL_FROM` | SMTP owner overí sender/doménu; env, initial false | Iba schválené syntetické adresy; nikdy server SMTP v APK | Flag false + restart pozastaví queued sends; sender/domain meniť po overení |
| `TAXIDO_SMTP_HOST/PORT/USERNAME/PASSWORD`, `AUTH`, `STARTTLS_ENABLED/REQUIRED`, `SSL_ENABLED` | SMTP provider/account owner; env; 587, AUTH + povinné STARTTLS, implicit SSL false | Send-only credential pre staging identitu; nikdy APK | Rotovať u providera a reštartovať; delivery false pri incidente; žiadny trust-all TLS |
| `TAXIDO_ROUTING_PROVIDER`, `TAXIDO_GOOGLE_ROUTES_API_KEY/ENDPOINT/ISOLATED_TEST/COVERAGE_FILE/RETRIES/REQUESTS_PER_MINUTE` | Google owner restricted key + prevádzka schválený coverage JSON; env, JSON read-only | Server IP + iba Routes API; key nikdy APK/web | Nový restricted key, smoke, revoke starý; provider DISABLED + restart. Endpoint iba oficiálny, isolated-test=false, retries=0, RPM=2 |
| `TAXIDO_GOOGLE_ENABLED=false`, `TAXIDO_OSRM_ENABLED=false` | Ops; env | D2 nepridáva OIDC ani OSRM fallback | Zostávajú off, samostatné schválenie iného režimu |
| `TAXIDO_DISPATCH_OFFERS_ENABLED`, `OFFER_TTL`, `WORKER_ENABLED`, `POLL_DELAY` | Ops; env; false/60 s/false/1 s | Pôvodné Dispatch/CSRF/RBAC; bez APK secret | Vypnúť nové offers podľa runbooku; reconciliation pre existujúce ponuky zachovať |
| `TAXIDO_BOOKING_SEARCH_ENABLED/TIMEOUT`, `TAXIDO_BOOKING_EXPIRATION_WORKER_ENABLED/POLL_DELAY` | Ops; env; false/3 min/false/1 s | Pôvodný server search deadline | Pri AD03 musí search/expiry bežať; rollback nepreruší už existujúce expiry |
| `TAXIDO_DISPATCH_AUTOMATIC_ENABLED/WORKERENABLED/PROVIDER/APIKEY/ENDPOINT/ISOLATEDTEST/ROUTINGPREFERENCE` | Google owner + ops; env, GOOGLE/TRAFFIC_AWARE; workers false | Server Routes API restrictions; key nikdy APK | Worker false a enabled false + restart, bounded in-flight dobeh; bez automatického provider fallbacku |
| `TAXIDO_DISPATCH_AUTOMATIC_CANDIDATES/RADIIMETERS/MAXROUNDS/BOOKINGELEMENTS/ELEMENTSPERMINUTE/CALLSPERMINUTE/CONCURRENTREQUESTS/RETRIES` | Ops reviewovaný smoke envelope; env | 2/5000/1/4/4/2/1/0; nikdy finančný project cap | Každé zvýšenie nový review a ledger; preflight iný envelope odmieta |
| `TAXIDO_DISPATCH_AUTOMATIC_MAXBOOKINGSPERBATCH/MAXCONCURRENTEVALUATIONS/MAXBOOKINGATTEMPTS/RESPONSEWINDOW/MAXSEARCHAGE` | Ops; env | 1/1/2/60 s/3 min, len izolovaný cohort | Worker off + restart; trvalé počítadlá nemazať pri reštarte |
| `TAXIDO_GOOGLE_CALLSPERMINUTE/PRICINGRESERVE` | Ops env; 4/2 | Shared JVM HTTP guard; bez APK | Mení sa len reviewom, quota sa nastavuje oddelene |
| `TAXIDO_PUSH_ENABLED/REGISTRATION_ENABLED/PROJECT_ID/APPLICATION_ID/ENVIRONMENT` | Firebase owner projekt/app + ops; env; flags false, debug package, staging | Izolovaný deployment; žiadna per-driver allowlist v MD01 | Sends false, podľa incidentu registration false, restart; nesiahnuť na I22 |
| `TAXIDO_PUSH_ENCRYPTION_KEY` | Security CSPRNG 32 B standard base64; secret manager → env | AES-GCM iba server, nikdy APK; oddelene od HMAC/ADC | Disable sends/registrations, maintenance revocation starých registrations, nový key a fresh registration. Bez key ring nie je samotná výmena bezpečná rotácia |
| `GOOGLE_APPLICATION_CREDENTIALS` | IAM owner: workload/external-account ADC alebo schválený read-only SA JSON mimo checkoutu | Len `cloudmessaging.messages.create` na staging projekte; nikdy APK | Federated session krátkodobá; revoke binding/SA key pri incidente; push off + restart |
| `TAXIDO_NOTIFICATIONS_PUSH_BATCHSIZE/MAXATTEMPTS/SENDINTERVAL` | Ops env | 1/1/1 s, persistent pacing; cohort izolovaný DB/projektom | Nový send limit iba po review; queued expired events sa nereplayujú |
| `taxido.debug.baseUrl`, `taxido.release.baseUrl` | Ops schválený HTTPS origin → ignorovaný `local.properties` | URL smie APK; debug staging a release input oddelene | Rebuild/reinstall; bez HTTP bypassu, pri incidente zastaviť API na hrane |
| `taxido.<variant>.navigation.apiKey` | Google key owner; samostatná Android key + package/SHA-1 → build secret input | Restricted Android identifikátor viditeľný v APK, nie server secret | Nový restricted key + rebuild, revoke starý; prázdny key → NOT_CONFIGURED, I22 ostáva |
| `taxido.<variant>.firebase.appId/apiKey/projectId/senderId/environment` | Skutočná Firebase Android registrácia → `local.properties`; programmatic FirebaseOptions | Client config smie APK, iba príslušná app/API. Nikdy SA JSON | Rotovať/obmedziť client key, rebuild; prázdne client hodnoty → NOT_CONFIGURED; server registráciu/send tiež vypnúť |
| `sdk.dir` | Lokálny Android SDK install, len build machine | Nie APK ani server | Toolchain upgrade osobitne; D2 nemení pin/lockfiles |
| `/map-config.json` `enabled/browserApiKey/mapId/language/region` | Web owner, runtime deploy súbor; initial `enabled:false` | Browser key verejný, iba staging HTTPS referrer + Maps JS/Places UI Kit/Places New APIs; nikdy server keys | disabled + reload; key/mapId zmena vyžaduje celý reload. Web Maps/Places smoke má samostatný rozpočet |
| nginx host/origin/cert/body/timeouts/HSTS, systemd účet/JAR/secret paths, DB CA | Hosting/security owner; reviewed templates + externé mounty | Privátne keys/cert práva, loopback backend; nikdy APK private key | Obnova certifikátu + nginx test/reload; HSTS až po TLS overení; worker rollback vyššie |

Nastavenia neuvedené v env príklade ostávajú existujúce validované backend defaults, nie skryté nové
aliasy. Napr. Matrix deadline4 s/timeout2.5 s/ETA TTL5 s, GPS freshness30 s, lease30 s;
search180 s > response60 s + round4 s a offer TTL60 s ≥ response60 s. Preflight zámerne fixuje tento
prvý dvojvodičský envelope. Iný deployment potrebuje rozšírenie reviewu aj testov, nie jeho obídenie.

Externý profil explicitne nastavuje `spring.mail.properties.mail.smtp.ssl.checkserveridentity=true`;
hostname/CA kontrola nesmie byť vypnutá ([Angus SMTP kontrakt](https://eclipse-ee4j.github.io/angus-mail/docs/api/org.eclipse.angus.mail/org/eclipse/angus/mail/smtp/package-summary.html)).
Preflight na POSIX kontroluje privátny mód env/ADC; na Windows oznámi `UNVERIFIED_WINDOWS_ACL` a owner
musí samostatne overiť NTFS ACL. Čitateľnosť súboru/type ADC nenahrádza cloud IAM alebo custody audit.

## Google/Firebase owner checklist

1. Schváliť nový neprodukčný projekt a billing; žiadny projekt/billing sa v D2A nezakladal.
   Oddeliť od produkcie, zapísať pseudonym, konkrétne owners a schválenie v privátnom registri.
2. Povoliť Routes API a Navigation SDK for Android; FCM HTTP v1 API pre Firebase projekt.
   Server Routes/Matrix používajú **API key header**, nie ADC; existujúci adaptér sa kvôli setupu nemení.
   API restrictions iba Routes API a application restriction statická egress IP VPS. Žiadne browser
   referer restrictions pre serverový key. Zmenu NAT/IP koordinovať s key ownerom.
3. Android Navigation key: iba schválený debug package + skutočný debug cert SHA-1, API restriction
   Navigation SDK podľa Console. Release má iný projekt/credentials, package a distribučný certifikát.
   Podpis overiť `apksigner verify --print-certs` na skutočnej APK, nepreberať cudzí SHA-1.
4. Firebase Android app registrovať pre `eu.taxido.mobile.debug`, porovnať appId/projectId/senderId;
   release `eu.taxido.mobile` konfigurovať oddelene. Firebase client key restrictions musia zachovať
   potrebné Firebase Installation/FCM registračné API podľa aktuálneho projektu; neobmedziť ho iba
   na Navigation. Testovať obmedzenia na skutočnom podpísanom APK. Nepridávať service-account asset.
5. FCM identity: workload identity, ak ju hosting podporuje; na prostom VPS bez federation je read-only
   SA JSON explicitná owner výnimka s rotáciou. Runtime nemá Owner/Editor, API enable, IAM ani billing
   práva. Custom send-only role, ak politika projektu dovolí, s `cloudmessaging.messages.create`;
   preddefinovaný `roles/firebasecloudmessaging.admin` je širší a vyžaduje review.
   ADC scope zostáva `https://www.googleapis.com/auth/firebase.messaging`.
6. Offline ADC shape ≠ IAM PASS. IAM owner nezávisle skontroluje binding/service account na cieľovom
   projekte a token mint/access v schválenom live intervale. Identity access sa preukáže až autentifikovaným
   FCM sendom; neprintovať access token, JSON ani úplný environment.
7. Schváliť slovenské coverage cells/tarifu, API quotas a budget alert; žiadny fake coverage JSON
   z testov nepremeniť na schválenie. Console quotas a billing záznamy sú oddelené od AD03 DB budgetov.

## Aktuálne oficiálne kontrakty

Znovu otvorené 28. 10. 2026: [Routes billing](https://developers.google.com/maps/documentation/routes/usage-and-billing),
[Matrix](https://developers.google.com/maps/documentation/routes/compute_route_matrix),
[coverage](https://developers.google.com/maps/documentation/routes/coverage),
[API security](https://developers.google.com/maps/api-security-best-practices),
[Navigation setup](https://developers.google.com/maps/documentation/navigation/android-sdk/android-studio-setup),
[8.0.0 release notes](https://developers.google.com/maps/documentation/navigation/android-sdk/release-notes),
[Navigation policies](https://developers.google.com/maps/documentation/navigation/android-sdk/policies),
[FCM client](https://firebase.google.com/docs/cloud-messaging/android/get-started),
[HTTP v1/ADC](https://firebase.google.com/docs/cloud-messaging/send/v1-api),
[FCM IAM](https://docs.cloud.google.com/iam/docs/roles-permissions/firebasecloudmessaging).

Messaging26.0.1 v tomto projekte používa `register()`/`onRegistered()` a HTTP v1 `message.fid`.
Aktuálna [REST referencia](https://firebase.google.com/docs/reference/fcm/rest/v1/projects.messages)
tento kontrakt potvrdzuje; staré `token`/`onNewToken` sú deprecated. Používateľský pojem „registration token“
v smoke preto znamená skutočný provider routing identifikátor/FID tejto pripnutej implementácie.
Nevracať adaptér na staré API podľa historického návodu. Identifikátor sa nevypisuje ani neukladá do evidencie.
Navigation8.0.0 callback overload a desugaring zostávajú pôvodné; úspešný build nepreukazuje natívny init.
