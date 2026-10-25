# TAXIDO 1.0 – Driver Onboarding & Administration, etapa 2B.2B

Dátum: **24. 10. 2026**. Projekt a Git root: `C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0`.
Nadväzuje na [architektúru](target-architecture.md), [moduly](domain-modules.md), [roadmap](implementation-roadmap.md),
[Identity](identity-implementation.md) a [Drivers/Vehicles](drivers-vehicles-implementation.md).
Príkazy pre operátora a úplný zoznam endpointov obsahuje [backend README](../../backend/README.md#onboarding-a-administrácia-etapa-2b2b).

## Zistený základ a rozhodnutia

Identity vlastní účty, overenie emailu, roly a opaque serverové sessions. Verejná registrácia prideľuje
výhradne CUSTOMER; žiadne role/actor/approval polia neprijíma. V2 povoľuje runtime INSERT account_role,
ale neexistoval oprávnený onboarding use case ani bezpečný prvý ADMIN bootstrap. V6 obsahuje všetky
doménové agregáty, výlučné priradenia a len posledného schvaľovateľa; úplná história chýbala.
Existujúce aplikačné validačné a zamykacie operácie sa používajú aj z nových controllerov.

Pridáva sa jediná V7, kontrolovaný onboarding nad existujúcim účtom a konzolový lokálny bootstrap.
Nevznikol všeobecný permission framework, nový autentifikačný systém ani duplicitné identity.
Operácie sú centrálne ADMIN-only. Fleet organizácie, membership a fleet manager scope sa nepredstierajú
ako už vyriešené; budú vyžadovať konkrétne vlastníctvo a autorizačné pravidlá.

## Workflow a oprávnenia

1. Účet vznikne štandardnou CUSTOMER registráciou a verifikuje email. Musí byť ACTIVE.
2. Administrátor mimo tohto MVP posúdi spôsobilosť uchádzača. Automatické overovanie dokladov neexistuje.
3. POST admin/drivers s accountId volá DriverService.onboard. IdentityAccountAccess.provisionDriverRole
   overí živého ADMIN aktéra, zamkne target účet a dovolí len existujúci aktívny overený účet.
4. DRIVER rola, jej grant audit, nový PENDING/offline profil a CREATE audit vzniknú **v jednej transakcii**.
   Existujúca CUSTOMER rola zostáva; neudeľuje sa ADMIN. Duplicitný profil dá 409 a rollback celej operácie.
5. Iný ADMIN vodiča schváli. Ani účet s ADMIN + DRIVER nemôže schváliť/obnoviť vlastný profil.
6. DRIVER číta vlastný profil/väzby existujúcimi read-only endpointmi. Aj PENDING/REJECTED/SUSPENDED
   môže čítať svoj stav; čítanie nijako neudeľuje spôsobilosť na jazdu.
7. Administrátor samostatne schváli a aktivuje vozidlo, priradí ho vodičovi. Online stav zostáva internou
   privilegovanou operáciou; nevznikol driver self-service zápis ani automatické zapnutie online.

ADMIN sa overuje v Spring Security a opäť v application use case: skutočný AuthenticatedIdentity principal,
ROLE_ADMIN autorita, aktuálna ADMIN rola v DB a živá neodvolaná/neexpirovaná session aktívneho overeného účtu.
ID aktéra a čas sú serverové. Klient si ich nevyberá. Kontrola sa používa aj pri administratívnom čítaní a auditoch.
Bežný DRIVER/CUSTOMER nemá admin bypass, ani keď posiela vlastné accountId.

## Approval lifecycle

| Operácia | Povolený pôvodný stav | Výsledok |
|---|---|---|
| create/onboard | Profil neexistuje | PENDING, online=false; vozidlo PENDING, active=false |
| approve | PENDING, REJECTED, SUSPENDED | APPROVED, nový posledný approved_by/at; Driver zostáva offline po obnove |
| reject(reason) | PENDING, SUSPENDED | REJECTED; Driver offline; APPROVED → reject je 409, použiť suspend |
| suspend(reason) | PENDING, APPROVED, REJECTED | SUSPENDED; Driver offline |
| opakovanie dosiahnutého approval stavu | Ten istý cieľový stav | Úspešný no-op bez nového auditného riadka a bez prepisu dôvodu |

Reject/suspend vyžadujú stripovaný dôvod 1–500 znakov bez control znakov. Schválenie vodiča vyžaduje
stále aktívny DRIVER účet; self approval je zakázané aj pri opakovaní APPROVED. Reject/suspend funguje aj
pri následne deaktivovanom target účte, aby administratívna kontrola mohla oprávnenie obmedziť.
Posledné approved_by/at sa pri reject/suspend nemaže; aktuálny approval a úplný audit určujú jeho význam.
Identity stav účtu sa týmito operáciami nemení. Odobratie DRIVER roly alebo deaktivácia účtu okamžite
zneplatní prístup/eligibility bez prepisovania histórie.

Vehicle active je nezávislý od approval a pri reject/suspend sa zachováva, rovnako ako doteraz pri suspend.
Eligible vozidlo musí mať súčasne APPROVED a active=true. Re-approve zachová tento administratívny flag;
ak sa má po obnove vyžadovať nová aktivácia, ide o budúce explicitné prevádzkové rozhodnutie.
Online ≠ obsadenosť jazdou. Základná Driver eligibility vyžaduje aktívny DRIVER účet, APPROVED, online,
otvorené priradenie a APPROVED/active vozidlo; nič nerezervuje.

## REST API a transport

Drivers: POST `/api/v1/admin/drivers`, GET `/{id}`, GET `/{id}/audit`, POST `/{id}/approve`,
`/{id}/reject`, `/{id}/suspend`, `/{id}/vehicle-assignments`, `/{id}/vehicle-assignments/current/end`.
Vehicles: POST `/api/v1/admin/vehicles`, GET `/{id}`, GET `/{id}/audit`, POST `/{id}/approve`,
`/{id}/reject`, `/{id}/suspend`, `/{id}/activity`. Relatívne cesty sú voči príslušnému admin prefixu.
Presné JSON telá a úspešné statusy sú v README. Vstupy sú Bean Validation DTO, nie binding na JPA entity.
Neznáme JSON polia sa existujúcou konfiguráciou odmietajú; approvedBy/role/actor/online nemožno prepašovať
do vytvorenia. UUID/required polia, capacity/kategória a existujúca normalizácia EČV zostávajú kontrolované.

Web cookie používa existujúcu CSRF SPA ochranu vrátane admin POST. Načítanie tokenu a login zostávajú
na web auth cestách. Bearer smie mutovať iba po overení skutočnej session; neplatný token nedostane CSRF
výnimku. Authorization + auth cookie je stále 400 AMBIGUOUS_CREDENTIALS. SecurityConfiguration nepotrebovala
novú výnimku: existujúca ADMIN matcher politika a service guard pokrývajú všetky nové cesty.
Všetky odpovede/chyby sú JSON DTO s no-store. Chyby: 400 invalid request/account not eligible,
401 session, 403 oprávnenie/CSRF/self approval, 404 chýbajúci objekt, 409 konflikt/prechod/priradenie,
415 nesprávny content type, 503 nedostupný store. SQL, tokeny ani vstupné údaje sa vo výsledkoch chýb nevracajú.

## Transakcie, PostgreSQL a audit

[V7](../../backend/src/main/resources/db/migration/V7__create_onboarding_audit.sql) rozšíri CHECK approval
o REJECTED a pridá tri tabuľky. V1–V6 sa nemenia. Runtime Flyway je vypnutý; DDL vykonáva iba samostatný
migration účet, rovnako pri upgrade existujúcej lokálnej DB. V7 spätne nevymýšľa historické rozhodnutia
z obdobia V6; kompletné auditovanie začína až po upgrade.

| Tabuľka | Trvalý obsah |
|---|---|
| identity_role_grant_audit | Target account, DRIVER/ADMIN rola, serverový čas, ADMIN aktér + ADMIN_ONBOARDING alebo nulový aktér + LOCAL_BOOTSTRAP |
| driver_administration_audit | Driver, CREATE/APPROVE/REJECT/SUSPEND/ONLINE_CHANGED/ASSIGN_VEHICLE/END_ASSIGNMENT, predchádzajúci/nový approval a online, aktér/čas/dôvod, voliteľné vehicle/assignment ID |
| vehicle_administration_audit | Vehicle, CREATE/APPROVE/REJECT/SUSPEND/ACTIVITY_CHANGED, predchádzajúci/nový approval a active, aktér/čas/dôvod |

CREATE má previous_state/previous_online alebo previous_active NULL; ide o absenciu pred vytvorením.
Identity grant audit vzniká len pri skutočne pridanej role. Existujúca DRIVER rola sa negrantuje znova.
Každá skutočná administratívna zmena sa audituje aj pri použití pôvodného interného use case.
Staršie interné suspend(id) zostáva kompatibilné s pevným všeobecným administratívnym dôvodom;
HTTP vyžaduje explicitný dôvod a žiadny default neprijíma.

JdbcTemplate audit a role používajú tú istú Spring/JPA transakciu ako doménové zápisy. Po saveAndFlush
vznikne audit; pri chybe ktoréhokoľvek auditu sa rollbackne rola aj profil/rozhodnutie/väzba.
FK RESTRICT, operation/state CHECK, povinný dôvod pre reject/suspend a audit source CHECK chránia DB.
Od V20 má runtime na identity_role_grant_audit iba SELECT; DRIVER INSERT vykoná úzka auditovaná
funkcia grant_driver_role v rovnakej transakcii. Driver/Vehicle administration audity majú naďalej
runtime SELECT/INSERT, bez UPDATE/DELETE/TRUNCATE/DDL. Migration vlastník
môže údaje spravovať: nejde o kryptograficky nemenný externý ledger ani ochranu proti vlastníkovi DB.

Všetky pôvodné V6 FK/UNIQUE a partial UNIQUE otvoreného driver/vehicle assignmentu zostávajú.
Onboarding serializuje target Account row lock; ostatné zápisy dodržiavajú account → driver → vehicle
→ assignment a refresh zamknutej entity. Dvaja admini nevytvoria dva profily/role granty ani dva otvorené
assignmenty na jednej strane. Konflikt je 409; skončené väzby sa nemažú.
Audit GET je ADMIN-only, radený occurred_at/id; tento MVP zatiaľ nemá stránkovanie ani retenčné API.
Logy sú iba technické správy, nie business audit. Free-text dôvody môžu byť citlivé: operátor do nich
nesmie vkladať credentials/tokény; automatická klasifikácia obsahu nie je implementovaná.

## Prvý lokálny ADMIN

LocalAdminBootstrap je samostatný main v existujúcom boot JAR, spúšťaný PropertiesLauncher podľa README.
Nespúšťa Spring ani HTTP server a pri normálnom štarte aplikácie sa nevykonáva.
Vyžaduje `TAXIDO_LOCAL_ADMIN_BOOTSTRAP=confirm-local-initial-admin`, `TAXIDO_LOCAL_ADMIN_EMAIL`,
`TAXIDO_DB_NAME` končiace `_local`, platný `TAXIDO_DB_PORT` a oddelené
`TAXIDO_ADMIN_PROVISIONING_USERNAME`/`TAXIDO_ADMIN_PROVISIONING_PASSWORD`. App/migration username
sa odmietne; app heslo sa nepoužíva ako fallback. Odmieta nastavené `TAXIDO_DB_URL`; JDBC URL je
výhradne pre 127.0.0.1 a dedikovaný neprivilegovaný LOGIN, člen NOLOGIN taxido_admin_provisioner.
V20 bootstrap_initial_admin DB funkcia overí skutočný session_user a jeho bezpečné atribúty/členstvo,
*_local databázu a existujúci ACTIVE/verified účet. Pod pôvodným transaction advisory lockom overí
absenciu akejkoľvek ADMIN roly a atómovo vloží ADMIN + LOCAL_BOOTSTRAP audit. Runtime túto funkciu
nemôže vykonať; provisioning login nemá raw role INSERT ani writer/migration členstvo.
Pri ďalšom spustení odmietne ďalšieho admina;
aj súbežné spustenia môžu vytvoriť len jedného. Žiadne nové heslo, účet, email alebo session nevytvára.

Bootstrap je explicitná lokálna operátorská dôvera držiteľovi oddelených provisioning credentials. ADMIN aktér je NULL,
pretože pred ním žiadny ADMIN neexistuje; source jasne odlišuje operátorský zásah od autorizácie cez session.
Na existujúcej V19 DB je pred migráciou explicitný bootstrap-owner krok prepare-v20-roles.sql;
nový bootstrap ho nahrádza vytvorením tých istých NOLOGIN skupín. Postup, bezpečný príklad bez secrets
a presné privilégiá sú v [README](../../backend/README.md) a [F04 reporte](stabilization-f04-fix.md).
Nie je to produkčný provisioning alebo recovery existujúceho admina. V tejto etape nebolo na trvalom
Compose volume vykonané žiadne povýšenie reálneho účtu ani automatická migrácia.

## Overenie a hranice

DriverOnboardingIntegrationTest používa reálny PostgreSQL 17.11, V6→V7 upgrade, oddelené migration/runtime
credentials a skutočný HTTP server. Overuje onboarding/role, validáciu, self approval, históriu/dôvody,
rollback pri chybe profilu/role auditu/doménového auditu, paralelný onboarding aj rozhodnutia,
vozidlá/priradenia, runtime append-only práva, Bearer/cookie/CSRF, aktuálne roly/revokáciu a lokálny bootstrap
vrátane súbehu, neplatnej konfigurácie a rollbacku. Nepoužíva bezpečnostné skratky ani vypnutý CSRF.
Pôvodné testy sa zachovávajú; menia sa iba migračné počty/verzia a checksum fixture pre V7.
`mvnw.cmd -B -ntp verify`: **BUILD SUCCESS; 324 testov, 0 failures, 0 errors, 0 skipped**.
Zachovaných je všetkých 281 pôvodných scenárov; pribudlo 43 onboarding/admin/DB/bootstrap scenárov.
Log: `backend/target/onboarding-verify.log`; reporty: `backend/target/surefire-reports/`.
Aj zabalený konzolový bootstrap bol spustený cez PropertiesLauncher s úmyselne neplatným potvrdzovacím
flagom: bezpečne odmietol štart s exit 1, bez pripojenia do DB alebo spustenia servera.
Úspešné povýšenie, súbeh a rollback bootstrapu boli overené na izolovanej Testcontainers DB.

V1–V6 aj pôvodné tri architektonické dokumenty a legacy-references zostali nezmenené; pôvodné dokumenty
boli porovnané SHA-256 s predchádzajúcim stavom. Legacy bol iba referenčný/read-only. React/Android sa
nemenili, nevznikol Git commit. Testcontainers odstránil vlastné dočasné kontajnery; trvalý Compose volume
sa automaticky nemenil. Pred ďalším lokálnym runtime štartom treba explicitný migrate/validate V1–V7.

Otvorené: produkčný admin provisioning/recovery a silnejšie overenie privilegovaných akcií,
fleet ownership/scope, doklady vodiča/vozidla a ich expirácie, retencia/anonymizácia audit FK,
stránkovanie histórie, browser HTTPS/proxy overenie. **Administrátorské schválenie v tejto etape
ešte nepredstavuje úplnú produkčnú kontrolu zákonnej spôsobilosti.** STK/EK, poistenie, servis,
licencie a dokladové procesy nie sú implementované. Ďalší krok: navrhnúť tieto kontroly a konkrétny
Fleet autorizačný rozsah; žiadny Fleet/Booking/Dispatch/Pricing kód sa automaticky nepridáva.
