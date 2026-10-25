# TAXIDO 1.0 – Fleet Management & Authorization, etapa 2B.2C

Dátum: **24. 10. 2026**. Projekt aj Git root: `C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0`.
Nadväzuje na [architektúru](target-architecture.md), [doménové moduly](domain-modules.md),
[roadmap](implementation-roadmap.md), [Identity](identity-implementation.md),
[Drivers/Vehicles](drivers-vehicles-implementation.md) a [onboarding](driver-onboarding-implementation.md).
Aktuálne príkazy pre lokálny backend a tabuľka všetkých endpointov sú v [README](../../backend/README.md).

## Legacy podklady a rozdiely

Read-only preskúmaný bol iba relevantný výrez `C:/Users/Sebastián Šatan/Desktop/taxido_schema1.sql`:
`fleet` od riadka 1636, `fleet_obchodny_partner` od 1680, `fleet_portal_company/user` od 1728/1744,
`fleet_vodic` od 1790, `fleet_zakaznik` od 1809, `flotilovi_partner` od 1826 a `auto.id_fleet` od 104.
Súvisiaci [legacy slovník](../../../TAXIDO/docs/technical-audit/analysis/09-database-dictionary.md),
[Fleet portal README](../../../TAXIDO/deployment/subdomains_20261001/fleet/fleet_portal/README.md)
a [vehicles.php](../../../TAXIDO/deployment/subdomains_20261001/fleet/fleet_portal/vehicles.php)
boli použité iba ako referencie. Vehicles scope v PHP využíva aj join cez fleet_vodic a nie iba auto.id_fleet.

Legacy kombinuje organizáciu s bankovými, daňovými a dokladovými údajmi, samostatné portal credentials,
partnerský onboarding, zákaznícke väzby a plánovanie smien. `fleet_vodic` má UNIQUE id_vodic, čo podkladá
jednu aktuálnu príslušnosť, ale nemá intervalovú históriu. Portal company a partner nie sú automaticky
tá istá identita ako Fleet. Preto sa nekopíruje schéma ani prihlasovanie: jediný účet vlastní Identity,
Fleet je malé organizačné a autorizačné jadro. Žiadne legacy riadky, credentials ani produkčné dáta sa neprenášajú.

## Doménový model

F03/V19 dopĺňa databázovú monotónnosť `fleet_membership`, `fleet_driver_affiliation` a
`fleet_vehicle_affiliation`. Otvorený interval možno prvýkrát ukončiť cez pôvodné ended_at/ended_by;
uzavretý interval už nemožno otvoriť, retimovať ani zmeniť aktéra. Identita, rola a začiatok sú nemenné
aj pri otvorenom intervale. Identický no-op je prípustný. Nové členstvo/príslušnosť používa nový riadok,
pôvodné partial UNIQUE a promotion/end/audit workflow zostávajú. Guardy nepridávajú zámky ani granty.
Podrobnosti, read-only preflight a overenie: [F03](stabilization-f03-fix.md).

`eu.taxido.backend.fleet` má `api/application/domain/repository` a konkrétny JDBC repository.
Používa existujúci Spring transaction manager a datasource; nevzniká ďalší ORM alebo tenant framework.
Doménové záznamy sú immutable records, nie JPA entity bindované z requestu. HTTP vstupy sú samostatné
Bean Validation DTO; odpovede sú explicitne vybrané records bez credentials a kontaktov z Identity.

| Objekt | Účel a pravidlo |
|---|---|
| Fleet | UUID, name 1–160 stripovaných znakov bez control znakov, active, created/updated; default inactive |
| FleetMembership | História account členstva v konkrétnej Fleet; MEMBER alebo MANAGER; started/ended actor a čas |
| FleetAffiliation, Resource.DRIVER | História prevádzkovej príslušnosti existujúceho Driver profilu, samostatná DB tabuľka |
| FleetAffiliation, Resource.VEHICLE | Rovnaký intervalový tvar pre Vehicle, samostatná DB tabuľka/FK |
| FleetAuditView | Trvalá história Fleet zmien, target ID, before/after stav, aktér/čas/dôvod |

Pre spoločný intervalový tvar sa nepíšu dve duplicitné Java implementácie. Databáza má napriek tomu
oddelené driver a vehicle FK, takže nevzniká polymorfný resource FK bez integrity.
Name nie je globálny identifikátor ani jedinečný právny názov; identita je UUID.

Používateľ môže mať rôzne organizačné členstvá vo viacerých flotilách. Jedna dvojica Fleet/Account
má najviac jedno otvorené členstvo. MEMBER je obyčajný člen bez portálových administračných práv;
MANAGER je scope grant v tejto flotile. Zmena MEMBER → MANAGER ukončí starý interval a vytvorí nový,
bez prepísania historickej roly. Revoke ukončí manager členstvo; automaticky ho nemení na MEMBER.

Driver a Vehicle majú každý najviac jednu aktívnu prevádzkovú Fleet príslušnosť celkovo.
Bez otvorenej affiliation sú samostatní. Ich affiliation je nezávislá od account portal membership:
pridanie vodiča neudeľuje MANAGER ani globálnu DRIVER rolu a nepridáva duplicitný implicitný MEMBER.
DRIVER rolu stále prideľuje iba existujúci administrátorský onboarding. Príslušnosť nie je právne vlastníctvo.

## Matrica oprávnení a workflow

| Činnosť | Globálny ADMIN | MANAGER Fleet | MEMBER / DRIVER bez MANAGER |
|---|---|---|---|
| Vytvoriť/aktivovať/deaktivovať Fleet | Áno | Nie | Nie |
| Udeliť/odobrať MANAGER | Áno | Nie, ani sebe | Nie |
| Čítať Fleet/členov/zdroje/audit | Všetky, aj inactive | Iba vlastné active Fleet | Nie |
| Pridať/ukončiť MEMBER | Áno | Vlastná active Fleet | Nie |
| Nová Driver/Vehicle affiliation | Áno | Nie | Nie |
| Ukončiť Driver/Vehicle affiliation | Áno | Vlastná active Fleet | Nie |
| Schváliť Driver/Vehicle alebo meniť globálne roly | Pôvodné admin use cases | Nie | Nie |
| Driver vlastné read-only API | Ak má aj DRIVER | Ak má aj DRIVER | DRIVER podľa pôvodných pravidiel |

ADMIN najprv vytvorí inactive Fleet, pridelí MANAGER overenému aktívnemu účtu a zaradí zdroje.
Po aktivácii manager vidí Fleet a môže spravovať bežných členov či ukončiť vlastné affiliations.
Nové zaradenie zdrojov je úmyselne centrálne ADMIN-only: managerovi samotné poznanie cudzieho alebo
samostatného resource UUID nedáva právo si ho prisvojiť. Self-service žiadosti alebo explicitné delegácie
na prevzatie zdroja nie sú implementované. ADMIN môže konfigurovať aj inactive Fleet.

Členstvo vyžaduje existujúci ACTIVE/verified účet. Pri novej Driver affiliation sa vyžaduje existujúci
Driver profil a aktívny DRIVER účet; Vehicle musí existovať. PENDING profil možno organizačne zaradiť,
ale členstvo ho automaticky neschváli, neprepne online ani neaktivuje vozidlo.
Deaktivácia Fleet zachová všetky intervaly a DriverVehicleAssignment, ale zneplatní manager scope aj
prevádzkový kontext. Reaktivácia obnoví existujúce otvorené grants/kontext; nejde o revoke všetkých členov.
Revoke konkrétneho managera preto treba použiť, ak sa nemá oprávnenie po reaktivácii obnoviť.

## Serverová izolácia a sessions

IdentityAccountAccess poskytuje novú úzku hranicu `requireAuthenticatedAccount`, `isAdministrator`
a `lockVerifiedAccount`; Fleet nečíta Identity repository ani credentials. Overenie vyžaduje skutočný
AuthenticatedIdentity principal a aktuálnu serverovú session aktívneho overeného účtu. ADMIN navyše
aktuálnu DB rolu aj autoritu SecurityContextu. Klientské role, actor ID, query parametre ani UUID nie sú autorita.

`/api/v1/admin/**` zostáva Spring Security ADMIN-only. Nové `/api/v1/fleets` cesty vyžadujú autentifikáciu
a následne FleetPolicy v application vrstve kontroluje aktuálny scoped MANAGER grant a active Fleet.
Nepribudla globálna FLEET_MANAGER rola ani zmena CHECK globálnych rolí.
Neprístupná aj neexistujúca Fleet vracia rovnakú 404 FLEET_NOT_FOUND, aby sa neodhaľovala jej existencia.
Nested membership/affiliation lookup obsahuje aj overené fleet_id; cudzí nested UUID v oprávnenej URL tiež dá 404.
Filtrovanie fleet listu podľa aktuálneho oprávnenia prebieha v SQL pred LIMIT/OFFSET.

Bearer aj cookie transport využívajú pôvodný filter, opaque session, živé DB roly a revokáciu.
Cookie POST vyžaduje aktuálny CSRF cookie/header; nevznikla výnimka. Bearer preskočí CSRF iba po
skutočnom overení tokenu existujúcim filtrom. Kombinácia Bearer + auth cookie zostáva 400.
Po revoke MANAGER ďalšia požiadavka s tou istou session zlyhá, bez nového loginu alebo čakania na token expiry.
Po čakaní zapisujúcej požiadavky na context lock sa scope znovu preveruje; paralelný revoke ju zastaví.

Read use cases FleetService používajú REPEATABLE READ, aby kontrola scope, affiliations a ich details
tvorili jeden DB snapshot aj pri presune zdroja. Už rozbehnuté čítanie sa posudzuje v tomto snapshote;
revoke nevracia späť už odoslané dáta. Zápisy majú samostatné @Transactional použitie s predvoleným
READ COMMITTED a živé opakované overenie po zámku. Historické affiliation riadky vracajú iba ID a časy,
`driver`/`vehicle` je NULL, takže pôvodný manager nečíta aktuálne detaily presunutého zdroja.

## Databáza, transakcie a konzistencia

[V8__create_fleet.sql](../../backend/src/main/resources/db/migration/V8__create_fleet.sql) pridáva:

| Tabuľka | Integrita a indexy | Runtime |
|---|---|---|
| fleet | UUID PK, name CHECK, updated>=created | SELECT/INSERT, UPDATE active/updated_at |
| fleet_membership | Fleet/Account/actor FK RESTRICT, role CHECK, paired ended actor/time, ended>=started; partial UNIQUE fleet/account WHERE end NULL, actor a history index | SELECT/INSERT, UPDATE iba ended_by/ended_at |
| fleet_driver_affiliation | Fleet/Driver/actor FK RESTRICT, interval CHECK; partial UNIQUE driver_id WHERE end NULL, fleet history index | SELECT/INSERT, UPDATE iba ended_by/ended_at |
| fleet_vehicle_affiliation | Fleet/Vehicle/actor FK RESTRICT, interval CHECK; partial UNIQUE vehicle_id WHERE end NULL, fleet history index | SELECT/INSERT, UPDATE iba ended_by/ended_at |
| fleet_audit | Fleet/actor FK RESTRICT, operation/state CHECK, reason CHECK/povinnosť, history index | SELECT/INSERT |

Runtime nemá DELETE, TRUNCATE, CREATE/ALTER/DROP, prepisovanie fleet/resource/account ID alebo roly
existujúceho členstva, ani UPDATE/DELETE auditov. DDL vlastní migration účet; V1–V7 sú nezmenené,
runtime Flyway zostáva vypnutý. Apply/validate V1–V8 sa vykonáva explicitne pred runtime štartom.

Všetky Fleet oprávnenia, aktivita a affiliations sa menia pod jedným krátkym PostgreSQL transaction
advisory lockom. Rovnaký lock získava DriverService.assignVehicle/endAssignment **pred** existujúcimi
account → driver → vehicle row lockmi. Fleet membership následne zamyká target účet pri kontrole verified
stavu. Zápisy nemajú externé HTTP volania. Tento jednoduchý koordinátor zabraňuje súbežnému vytvoreniu
assignmentu a zmene príslušnosti; nie je náhradou DB UNIQUE/FK ani globálnym permission frameworkom.

Pravidlá pre DriverVehicleAssignment sa sprísňujú o prevádzkový kontext: obaja bez Fleet alebo obaja
v tej istej active Fleet. Rozdielne flotily, zmiešaný samostatný/fleet zdroj či inactive Fleet sú 409.
Pôvodné approval, active Account, active Vehicle a oba V6 partial UNIQUE zostávajú povinné.
Pri otvorenom assignmente sa affiliation nedá pridať ani ukončiť; presun vyžaduje najprv ukončiť
assignment, následne starú affiliation a až potom vytvoriť novú. História sa nemaže a automatický prevod
oboch zdrojov ani implicitné odobratie cudzieho vozidla neexistujú.

Všetky Fleet zmeny a audit používajú tú istú Spring/JPA/JDBC transakciu. Audit failure rollbackne aj
vytvorenie Fleet, nový grant/promotion alebo affiliation. Paralelné granty toho istého MANAGER sú
idempotentné; opakovanie ukončeného intervalu nevytvára falošnú zmenu. Duplicitné obyčajné členstvo
alebo affiliation dá 409. Nový interval po ukončení dostane nový UUID.

## API kontrakty a audit

Presná tabuľka 16 endpointov a request tiel je v [backend README](../../backend/README.md).
Admin prefix: POST create, activity, managers/revoke a drivers/vehicles affiliations.
Scoped prefix: GET list/detail/members/drivers/vehicles/audit, POST members a end jednotlivých väzieb.
Listy majú `page` 0–10000, `size` 1–100, default 0/20 a odpoveď `{items,page,size,hasNext}`.
Radenie je created/started/occurred_at a UUID; všetky listy sú bounded. `history=true` zahŕňa ukončené
memberships/affiliations. Resource detail DTO obsahuje len základné vlastné polia schválenia/stavu,
Driver account ID, prípadne EČV/značku/model; nevracia credentials, email alebo doklady.

Vstupy majú Bean Validation; chýbajúce/neplatné UUID, polia navyše ako role/active/actor pri nesprávnom
príkaze, neplatné rozsahy a control znaky sú 400. Fleet create vráti 201 + Location, resource/member
create 201, manager grant a zmena activity 200, end/revoke 204. Všetko má no-store.
Chyby majú existujúci tvar `{status,code,message}`: 400 vstup, 401 session, 403 globálne oprávnenie/CSRF,
404 scope/objekt, 409 stav/integrita, 415 content type, 503 FLEET_UNAVAILABLE. SQL a vstupné hodnoty sa nevracajú.

Audit operácie: CREATE, ACTIVATE/DEACTIVATE, MEMBER_ADDED/MEMBERSHIP_ENDED,
MANAGER_GRANTED/MANAGER_REVOKED, DRIVER_ADDED/DRIVER_ENDED, VEHICLE_ADDED/VEHICLE_ENDED.
Každá má fleet ID, target ID, predchádzajúci/nový stav, serverového aktéra/čas. Target je Fleet UUID pre
activity/create, Account UUID pre membership/grant, Driver/Vehicle UUID pre affiliation; op určuje typ.
CREATE/nový membership má previous NULL, affiliation UN/AFFILIATED, end membership ENDED.
Deaktivácia, revoke a end vyžadujú stripovaný dôvod 1–500 znakov bez control znakov.
História sa ďalším rozhodnutím neprepisuje. Logy obsahujú iba technické správy, nie business históriu.
Do dôvodov nepatria heslá/session tokeny; automatická klasifikácia obsahu free textu neexistuje.

## Integrácia a hranice pre Dispatch

DAG ostáva `Drivers → Fleet.application, Vehicles.application, Identity.application`, `Fleet → Identity.application`,
`Vehicles → Identity.application`. FleetResources je úzky port definovaný vo Fleet.application;
DriverFleetResources ho implementuje cez vlastné Driver/Assignment repositories a VehicleService.get.
Fleet nemá import cudzieho repository/domain ani SQL join do cudzej domény. Port dodáva len existenciu,
minimálne resource DTO a informáciu o otvorenom assignmente, nie mutácie approval.

FleetPolicy.operationalContext(driverId,vehicleId) poskytuje trusted interný read:
driver/vehicle Fleet ID (NULL pre bez otvorenej affiliation) a príznak allowed.
Platí pre vstupy, ktorých existenciu overujú owning moduly; samotné dve chýbajúce affiliation nie sú
dôkazom existencie profilu alebo schválenia. FleetPolicy.manages overí živé manager oprávnenie aktuálneho
autentifikovaného aktéra. requireScope a requireOperationalContext sú aplikačné guardy.
DriverService.eligibility navyše používa operationalContext, takže inactive Fleet znamená ineligible.
Základné Vehicle eligibility ostáva approval + active; vodičská readiness dopĺňa Fleet kontext oboch zdrojov.

Tieto read rozhrania nič nerezervujú, neprijímajú objednávku a nemenia Booking/payment status.
Dispatch musí po overení existencie a schválenia znovu overiť kontext a rezervovať kapacitu pod vlastným
transakčným modelom. Readiness mimo zamknutej finálnej operácie nie je záruka budúcej dostupnosti.

## Overenie a otvorené otázky

FleetIntegrationTest má 54 scenárov na PostgreSQL 17.11 cez Testcontainers a skutočný HTTP server.
Pokrýva matrix, IDOR na fleet aj nested UUID, scopes/pagináciu, revoke aj pri čakaní na DB zámok,
históriu po presune, Bearer/cookie/CSRF, account/session/role revokáciu, samostatné zdroje,
approval ochrany, affiliation vs assignment súbeh, grant súbeh, audit rollback a DDL/DML zákazy.
ModuleBoundaryTest má dve nové kontroly Fleet hraníc. Migračné testy existujúcich modulov sa rozšírili
iba o V8 počty/verziu a checksum fixture; žiadny pôvodný bezpečnostný scenár sa neodstraňuje.
`mvnw.cmd -B -ntp verify`: **BUILD SUCCESS; 380 testov, 0 failures, 0 errors, 0 skipped**.
Zachovaných všetkých 324 pôvodných scenárov + 54 Fleet integračných a 2 nové module-boundary kontroly.
Log: `backend/target/fleet-verify.log`; XML reporty: `backend/target/surefire-reports/`; zabalený JAR v `backend/target/`.
Použitý bol existujúci Windows JVM socket-directory workaround z README. Žiadny H2, vypnutá security
alebo preskočené Docker testy. Migračné a architektonické súbory V1–V7 a tri pôvodné architektonické
dokumenty zostali nezmenené (SHA-256 porovnanie s predchádzajúcou etapou).

Testcontainers odstránil vlastné dočasné kontajnery. Trvalý lokálny Compose volume sa automaticky
nemigroval: pred runtime použitím vykonať explicitný migrate/validate V1–V8 podľa README.
Legacy zostal read-only, React/Android sa nemenili, Git commit sa nevytvoril.

Otvorené body:

- Jeden context advisory lock úmyselne serializuje aj zápisy rôznych flotíl. Je primeraný malému MVP;
  pred vysokou prevádzkovou záťažou/Dispatch treba navrhnúť a otestovať jemnejšie poradie resource lockov.
- Guard je aplikačný protokol zdieľaný všetkými aktuálnymi writermi, nie DB trigger ani RLS. Priame SQL
  s dôveryhodnými runtime credentials nesmie obchádzať use cases; budúci writer musí použiť rovnaký protokol.
- IDOR izolácia je serverová aplikačná kontrola, nie samostatná DB rola/schéma pre každého tenanta.
  Držiteľ migration credentials môže meniť aj audity; append-only runtime práva nie sú externý nezmeniteľný ledger.
- Právne vlastníctvo, delegované prevzatie zdrojov, pozvánky/súhlas, dokumenty/licencie/STK/EK/poistenie,
  auditná retencia/anonymizácia a produkčný privileged provisioning nie sú vyriešené touto etapou.
- Offset stránkovanie a bounded resource detail reads postačujú MVP; pri väčšom objeme zmerať query plán
  a zvážiť cursor/bulk reads. História nie je historický snapshot všetkých Driver/Vehicle deskriptorov.

Odporúčaný ďalší krok je návrh dokladovej spôsobilosti a finálnych Dispatch kapacitných pravidiel
s meraním a testami zámkov. Booking, Dispatch, Pricing, účtovníctvo, platby ani frontend sa tu neimplementujú.
