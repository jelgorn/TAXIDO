# I12 — Driver self-service presence API

## HTTP kontrakt

`PATCH /api/v1/drivers/me/presence`, `Content-Type: application/json`:

```json
{"online":true}
```

`PresenceRequest` má jediné povinné pole `online`, JSON boolean `true` alebo `false`. Chýbajúca hodnota, null, string, číslo, pole, neobjektové telo, chybný JSON a neznáme polia vrátane driverId/accountId/approvalStatus/vehicleId/force sú `400 INVALID_REQUEST`. Lokálny deserializér nemení coercion pravidlá iných endpointov. Iný Content-Type je `415 UNSUPPORTED_MEDIA_TYPE`.

Úspech je `200 OK`, `Cache-Control: no-store`, existujúci `DriverView` s poľami `driverId` (UUID), `accountId` (UUID), `approvalStatus` (PENDING/APPROVED/REJECTED/SUSPENDED), `online` (boolean), `approvedAt` (nullable Instant), `createdAt` a `updatedAt` (Instant). Server vracia aktuálny potvrdený stav vlastného profilu. `GET /api/v1/drivers/me` zostáva read/recovery hranicou. Klient neposiela cieľové UUID ani actor ID.

## Authorization, cookie/Bearer a CSRF

Explicitný PATCH security matcher vyžaduje DRIVER. `DriverService.setOwnOnline(boolean)` odvodí accountId zo skutočného `AuthenticatedIdentity` cez `IdentityAccountAccess`, overí živú session, aktívny overený Account, aktuálnu databázovú DRIVER rolu a vlastný Driver profil. Po získaní Account a Driver lockov znovu kontroluje session/rolu. CUSTOMER ani ADMIN bez DRIVER nemajú prístup. ADMIN+DRIVER smie meniť iba svoj profil.

Cookie transport používa existujúci web login, session cookie, `GET /api/v1/web/auth/csrf` a `X-XSRF-TOKEN`. Chýbajúci/chybný CSRF je `403 CSRF_INVALID`. Overený Bearer používa existujúce tokenové pravidlá bez novej endpointovej výnimky. Cookie+Bearer zostáva `400 AMBIGUOUS_CREDENTIALS`. Nepribúda autentifikačná schéma ani vypnutie CSRF.

Chyby používajú `{status,code,message}` a `Cache-Control: no-store`:

| Status/code | Význam |
|---|---|
| 400 INVALID_REQUEST | Neplatné telo alebo nepovolené polia |
| 401 UNAUTHENTICATED | Neplatný/expired/revoked token alebo cookie session |
| 403 FORBIDDEN | Chýbajúca DRIVER rola alebo identita zneplatnená počas lock wait |
| 403 CSRF_INVALID | Cookie mutácia bez platného CSRF; aj anonymný PATCH bez CSRF podľa existujúceho filter poradia |
| 404 DRIVER_NOT_FOUND | DRIVER nemá vlastný profil |
| 409 DRIVER_NOT_APPROVED | ONLINE pre PENDING/REJECTED/SUSPENDED profil |
| 409 ADMINISTRATION_CONFLICT | Existujúci integrity konflikt alebo konflikt získania databázového locku |
| 503 DRIVERS_UNAVAILABLE | Nedostupný Driver store/audit; rollback transakcie |
| 503 IDENTITY_UNAVAILABLE | Identity store zlyhal už pri token autentifikácii |

Deaktivácia Account pred HTTP autentifikáciou dá 401, role revocation dá 403. Ak zmena commitne počas čakania už autentifikovaného requestu, aplikačná revalidácia dá 403. Odpovede neobsahujú SQL, lock stav ani credentials.

## Online/offline, approval a eligibility

ONLINE vyžaduje aktívny DRIVER Account a APPROVED profil. Vozidlo nie je podmienkou samotného online: toto zachováva kontrakt ADMIN `setOnline`. Dispatch naďalej vyžaduje aktuálne priradenie, schválené aktívne vozidlo, kategóriu, Fleet kontext a pri accept aj voľnú kapacitu. Online preto negarantuje eligibility ani voľnú kapacitu.

OFFLINE zastaví nové oprávnené offer/accept rozhodnutia. Pre živého DRIVER je povolené aj pri neschválenom profile. Nemení Booking, assignment, offer receipt ani kapacitnú rezerváciu. Už prijatá jazda zostáva ACTIVE; ARRIVE/START/COMPLETE používajú accepted kontext, aktuálnu autorizáciu a approval, nezávisle od online. Kapacitu uvoľní až existujúce COMPLETE alebo privilegované recovery podľa svojich pravidiel. Suspension alebo odobratie identity môžu naďalej blokovať workflow podľa pôvodnej politiky.

Existujúce OFFERED riadky sa hromadne nemenia. Read model odvodzuje aktuálnu dostupnosť a accept pre nové prijatie kontroluje eligibility pod lockmi. Replay už potvrdeného ACCEPT zostáva idempotentný aj offline, so živou autorizáciou a bez novej rezervácie.

## Transakcie, súbehy a audit

Self-service používa READ COMMITTED a poradie **Account (FOR NO KEY UPDATE) → Driver (PESSIMISTIC_WRITE + refresh)**. Account serializuje existujúcich Identity/ADMIN/Dispatch writerov; NO KEY UPDATE neblokuje auditné FK KEY SHARE kontroly. Presence nezískava Fleet/Booking/Vehicle/Offer/Reservation lock. Dispatch zostáva Fleet context → zoradené Accounts → Booking → Driver → Vehicle → Offers/Reservation a číta eligibility po čakaní a refreshi Drivera.

- OFFLINE commitne prvý: accept počká a zlyhá na aktuálnej eligibility bez rezervácie.
- ACCEPT commitne prvý: OFFLINE počká, zmení iba Driver.online a rezervácia zostane ACTIVE.
- ONLINE pred suspension: neskoršia suspension vynúti offline. Suspension prvá: ONLINE po čakaní zlyhá s DRIVER_NOT_APPROVED.
- Paralelné rovnaké PATCH: jeden mení stav, ďalší vracia rovnaké updatedAt bez druhého auditu.

Skutočná zmena a `ONLINE_CHANGED` v `driver_administration_audit` commitnú atomicky. Audit obsahuje skutočný accountId vodiča, previous/new online a approval stav. No-op nemení updatedAt ani audit. ADMIN `setOnline(UUID,boolean)` zostáva privilegovaný use case so skutočným ADMIN aktérom a spoločným doménovým pravidlom. Nový ADMIN HTTP setOnline endpoint sa nepridáva.

**Migrácia nie je potrebná:** V7 povoľuje ONLINE_CHANGED, actor FK na existujúci Account a nemá ADMIN-only CHECK. Append-only runtime oprávnenia ostávajú zachované. Historické Flyway migrácie sa nemenia; PostgreSQL zostáva zdroj pravdy.

## Testy a izolovaný E2E

`DriverOnboardingIntegrationTest`: vlastný profil, role/approval, presný JSON boolean, zakázané polia, transport/CSRF, no-op timestamp/audit, audit rollback, sanitizované 503/409, súbežné rovnaké PATCH, oba poradia ONLINE/suspension a skutočné PostgreSQL lock wait s revalidáciou deaktivácie, role, revokovanej aj expirovanej session.

`DispatchAcceptanceIntegrationTest`: oba commit poradia OFFLINE/ACCEPT cez reálne HTTP transakcie pozastavené po zápise, oba poradia OFFLINE/trusted offer creation, dôkaz blokovania cez `pg_blocking_pids`, zachovanie ACTIVE rezervácie a accepted auditu, offline replay a nemožnosť získať druhú rezerváciu ani po opätovnom online.

Samostatný test `isolatedPresenceHttpLifecycleUsesOwnLoginAndTrustedDispatchBoundary` pripraví syntetického vodiča cez ADMIN onboarding/approval/assignment API, prihlási ho vlastnou cookie session a overí GET offline → PATCH online → GET online → audit actor → PATCH offline → GET offline. V rovnakom izolovanom PostgreSQL teste dôveryhodná `DispatchService.offer` hranica preukáže online offer a odmietnutie nového offer aj accept starého offer po offline. Verejné create-offer API neexistuje; toto nie je HTTP-only dispatch E2E.

`DriverArrivalIntegrationTest`: OFFLINE po confirmed accept a počas ARRIVED/IN_PROGRESS, nemenná rezervácia pri offline/arrive/start a jediný release pri COMPLETE. Oba skutočné lock wait súbehy OFFLINE/COMPLETE skončia COMPLETED, offline vodičom a jediným RIDE_COMPLETED release auditom. Existujúce Driver/Dispatch/Fleet/Identity testy tvoria regresiu ADMIN správy, assignmentov, scope a session transportu.

Cielená sada z `backend/`:

```sh
sh mvnw -B -ntp -Dtest=DriverOnboardingIntegrationTest,DispatchAcceptanceIntegrationTest,DriverArrivalIntegrationTest,DriversVehiclesIntegrationTest,FleetIntegrationTest,IdentityIntegrationTest test
sh mvnw -B -ntp verify
```

Na Windows s Docker Linux enginom použiť [existujúci Linux Maven runner s dočasným target volume](google-routes-pricing.md). Bez skip flagov, GitHub Actions, pracovnej DB, produkčných účtov alebo platených providerov.

### Validačné výsledky 2026-10-26

Cielená finálna sada: **BUILD SUCCESS**, 410 testov, 0 failures/errors/skipped, 4:35 min. Log `backend/target/i12-targeted-final.log`, Surefire XML `backend/target/i12-targeted-final/surefire-reports/` (ignored lokálne artefakty).

Úplné `sh mvnw -B -ntp verify`: **BUILD SUCCESS**, 1 558 testov, 0 failures/errors/skipped, 12:53 min. Úspešné Maven JAR vytvorenie aj Spring Boot 4.1.2 repackage. Log `backend/target/i12-verify.log`, Surefire XML `backend/target/i12-verify/surefire-reports/`, repackaged JAR `backend/target/i12-verify/taxido-backend-0.1.0-SNAPSHOT.jar`. Celý beh bez test filters/skip flagov, na izolovaných Testcontainers DB. Historických 22 Flyway migrácií zostáva nezmenených.

| Suite | Testy | Failures/errors/skipped |
|---|---:|---|
| DriverOnboardingIntegrationTest | 72 | 0/0/0 |
| DispatchAcceptanceIntegrationTest | 73 | 0/0/0 |
| DispatchOffersIntegrationTest | 70 | 0/0/0 |
| DriverArrivalIntegrationTest | 49 | 0/0/0 |
| DriversVehiclesIntegrationTest | 48 | 0/0/0 |
| FleetIntegrationTest | 54 | 0/0/0 |
| IdentityIntegrationTest | 44 | 0/0/0 |

Prvý cielený beh mal jeden infraštruktúrny error pri seedovaní existujúcej Dispatch fixture: odmietnuté spojenie na Docker mapped PostgreSQL port, ešte pred business volaním. Ostatných 335 testov prešlo. Finálna kompletná cielená sada vyššie používa nové izolované kontajnery a prešla bez zmeny testov na obchádzanie chyby.

Konkrétne dôkazy zo Surefire XML finálnej cielenej sady:

| Test | Výsledok a overovaný invariant |
|---|---|
| presenceChangesAreOwnedIdempotentAndAuditedWithoutRequiringVehicle | PASS; presne 2 ONLINE_CHANGED pri 4 toggle požiadavkách, oba actor_account_id = skutočný vodič, CREATE/APPROVE aktér = ADMIN, no-op má identickú odpoveď aj updatedAt |
| concurrentIdenticalPresenceRequestsProduceOneAuditAndSameTimestamp | PASS; oba HTTP 200, identické odpovede, jediný ONLINE_CHANGED |
| presenceRevalidatesStaleIdentityAfterRealAccountLockWait | 4/4 PASS; deaktivácia, rola, session revoke aj expiry commitnú pred revalidáciou, žiadny úspešný presence audit |
| presenceAndAdministrativeSuspensionSerializeInBothCommitOrders | 2/2 PASS; ONLINE prvý → následný suspend offline, suspend prvý → ONLINE 409 |
| presenceVersusAcceptancePreservesEligibilityAndCapacityInBothCommitOrders | 2/2 PASS; OFFLINE prvý → accept 409 a 0 rezervácií; accept prvý → ACTIVE rezervácia, accepted receipt/audit a žiadny release |
| presenceAndOfferCreationSerializeWithoutDeadlock | 2/2 PASS; OFFLINE prvý → offer 409; offer prvý → vytvorená ponuka a následný offline |
| offlineAndCompletionSerializeAndOnlyCompletionReleasesCapacity | 2/2 PASS; obe poradia končia COMPLETED/offline a práve jedným RIDE_COMPLETED release |
| isolatedPresenceHttpLifecycleUsesOwnLoginAndTrustedDispatchBoundary | PASS; samostatný izolovaný E2E, dva presence audity so skutočným vodičom, offline blokuje nový offer aj accept |

## Otvorené hranice

React driver UI zostáva I17. GPS, matching, WebSocket, automatický dispatch, ADMIN create-offer HTTP a nové customer workflow nie sú súčasťou I12. Presence negarantuje ponuku ani voľné vozidlo. Session generation/refresh/revocation zostávajú existujúce Identity mechanizmy; nepridáva sa druhý tokenový model.

Po úspešnej cielenej aj úplnej validácii nebol identifikovaný otvorený technický blocker I12. Verejný HTTP-only dispatch zostáva zámerne otvorený pre nasledujúce etapy.

## Zmenené súbory

- `backend/src/main/java/eu/taxido/backend/drivers/api/DriverController.java`: endpoint, DTO a lokálna strict boolean validácia.
- `backend/src/main/java/eu/taxido/backend/drivers/application/DriverService.java`: samostatný own use case, lock/revalidácia a spoločné doménové pravidlo s privilegovaným ADMIN use case.
- `backend/src/main/java/eu/taxido/backend/drivers/api/DriverExceptionHandler.java`: bezpečný existujúci 409 kód aj pre konflikt databázového locku.
- `backend/src/main/java/eu/taxido/backend/configuration/SecurityConfiguration.java`: explicitný DRIVER PATCH matcher.
- `backend/src/test/java/eu/taxido/backend/DriverOnboardingIntegrationTest.java`: HTTP/authorization/validation/audit/presence súbehy.
- `backend/src/test/java/eu/taxido/backend/DispatchAcceptanceIntegrationTest.java`: isolated E2E a OFFLINE/accept/offer/capacity regresie.
- `backend/src/test/java/eu/taxido/backend/DriverArrivalIntegrationTest.java`: offline lifecycle a OFFLINE/COMPLETE súbehy.
- `docs/product/driver-presence-api.md`, `docs/product/frontend-mvp-roadmap.md`, `docs/product/frontend-api-gap-analysis.md`, `backend/README.md`: kontrakt, dôkazy a aktuálny integračný stav.
