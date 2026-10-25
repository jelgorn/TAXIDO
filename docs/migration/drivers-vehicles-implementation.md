# TAXIDO 1.0 – Drivers a Vehicles, etapy 2B.2A a 2B.2B

Dátum: **24. 10. 2026**. Základné moduly Drivers/Vehicles používajú existujúce Identity a PostgreSQL.
Nadväzujú na [architektúru](target-architecture.md), [doménové pravidlá](domain-modules.md),
[roadmap](implementation-roadmap.md), [Identity](identity-implementation.md) a [Customers](customers-implementation.md).
V tejto etape nevzniká Fleet, Booking, Dispatch, Pricing, Payments ani frontend implementácia.
Etapa 2B.2B pridáva kontrolovaný onboarding, admin REST API, REJECTED a trvalý audit cez V7.
Podrobný aktuálny workflow, lifecycle, API a bootstrap: [Driver onboarding](driver-onboarding-implementation.md).

## Legacy podklady a rozsah

Read-only preskúmané len relevantné DDL v `C:/Users/Sebastián Šatan/Desktop/taxido_schema1.sql`:
auto od 101, vodic od 3795, vodic_auto od 3916, vodic_setup od 4005, fleet_vodic od 1790.
Súvisiaci [legacy slovník](../../../TAXIDO/docs/technical-audit/analysis/09-database-dictionary.md)
odkazuje na rovnaké tabuľky. Nešlo o novú analýzu všetkých tabuliek ani o skúšanie produkcie.

Legacy vodic mieša credentials, kontakty, schválenie, doklady, účtovné údaje, platby a fleet väzby;
vodic_setup nesie rozsiahle osobné/dokladové údaje. auto má EČV, značku/model, kapacitu, aktivitu,
triedy economy/business/first class/XX7, ale aj technické doklady, poistky, servis a ďalšie detaily.
vodic_auto má aktívny príznak a UNIQUE dvojicu, čo samo nevynucuje výlučné aktívne použitie na oboch stranách.
Fleet väzby sú na viacerých miestach; nepreberajú sa do nového modelu bez jednotného vlastníctva.

Vybraný minimálny Driver je UUID, Identity account a nezávislé prevádzkové stavy; neprenáša kontakty,
licenčné/dokladové údaje ani credentials. Tie sa doplnia po návrhu kontrolovaného onboardingu.
Vehicle má EČV, značku/model, počet pasažierov, kategóriu a stav; bez bankových/poistných/technických dokumentov.
Kategórie ECONOMY/BUSINESS/FIRST_CLASS/XX7 označujú základný katalóg podľa doložených legacy tried,
nepridávajú tarify ani cenové pravidlá. Väzba kategórie na kapacitu/cenník sa zatiaľ nevymýšľa.
Žiadne legacy riadky, heslá, API kľúče ani produkčné dáta sa neimportovali.

## Moduly a dátový model

- `drivers`: API, application, domain a repository; vlastní Driver a históriu DriverVehicleAssignment.
- `vehicles`: API, application, domain a repository; vlastní Vehicle. V 2B.2B pribudol admin controller
  používajúci existujúci VehicleService a jednotné bezpečné HTTP chyby.
- Drivers → Vehicles.application a Identity.application; Vehicles → Identity.application.
  Identity/Customers nemajú spätnú závislosť na Drivers. Cudzie repositories ani JPA entity sa nevolajú.

Agregáty používajú JPA, verejné application rozhrania immutable DTO a samostatné eligibility výsledky.
Medzimodulové väzby sú UUID/FK, bez JPA kolekcií alebo väzieb na cudzie entity.
Nová [V6 migrácia](../../backend/src/main/resources/db/migration/V6__create_drivers_vehicles.sql):

| Tabuľka | Dôležité pravidlá |
|---|---|
| driver_profile | UUID PK, UNIQUE account_id/FK Identity RESTRICT, approval PENDING/APPROVED/SUSPENDED, online, posledný approved_by/at, created/updated |
| vehicle | UUID PK, UNIQUE normalizovaná EČV, značka/model, passenger_capacity 1–8, kategória, approval, active, posledný approved_by/at, created/updated |
| driver_vehicle_assignment | UUID PK, driver/vehicle FK RESTRICT, assigned_by/at, ended_by/at; žiadne mazanie histórie |

V6 zostáva nezmenená. Nadväzujúca V7 rozširuje approval CHECK o REJECTED a pridáva
identity_role_grant_audit, driver_administration_audit a vehicle_administration_audit.
Runtime ich môže iba SELECT/INSERT; úplný audit dopĺňa doterajšie posledné approved_by/at.

Všetky časy sú serverové Instant/timestamptz s mikrosekundovou presnosťou. CHECK kontrolujú stavy,
kapacitu, EČV, texty, poradie časov a páry approval/end actor+timestamp. APPROVED vyžaduje approvera/čas;
online driver vyžaduje APPROVED. Driver approver nesmie byť jeho vlastný Account (aj DB CHECK).
Účet vlastní iba Identity; nevzniká druhý Account active flag v Driver profile.

Runtime má SELECT/INSERT. Driver môže aktualizovať iba approval/online/approval audit/updated_at,
Vehicle iba approval/active/approval audit/updated_at, Assignment iba ended_by/ended_at.
Nemá DELETE, DDL/TRUNCATE, zmenu account/driver/vehicle identity, EČV/deskriptorov alebo pôvodných časov.
DDL vlastní migration účet. V1–V5 sa nemenia, runtime Flyway zostáva vypnutý, Hibernate validate kontroluje
nové entity. EČV/deskriptory sa v tejto etape editáciou nemenia; ďalší návrh musí zohľadniť historické snapshoty.

## Pravidlá schvaľovania a Identity

Všetky zapisujúce use cases sú **privilegované**; admin controllery volajú tie isté aplikačné operácie.
IdentityAccountAccess.requireAdministrator
vyžaduje autentifikovaný AuthenticatedIdentity principal zo SecurityContextu, ROLE_ADMIN autoritu,
aktuálnu ADMIN rolu v DB a platnú neexpirovanú/neodvolanú session toho istého aktívneho overeného účtu.
Nestačí poslať actor/account ID alebo deklarovať ROLE_ADMIN; overenie neposkytuje nový login systém.
Kontrola je verejná application hranica Identity, neodhaľuje tokeny/repository do Drivers/Vehicles.

DriverService.create(accountId) vyžaduje existujúci ACTIVE/verified účet s už pridelenou DRIVER rolou.
Rolu nemení ani účet nezakladá. Účet CUSTOMER bez DRIVER sa odmietne. Nový profil je PENDING a offline.
Schválenie vyžaduje iného admina; DRIVER + ADMIN kombinácia nedovoľuje schváliť vlastný Driver profil.
Approve je idempotentné pre už APPROVED. Suspend nastaví SUSPENDED a offline; re-approve ho automaticky
nevracia online. Account deaktivácia alebo odobratie DRIVER roly nemení históriu approval, ale zneplatní eligibility.
DriverService.onboard z 2B.2B najprv cez Identity application hranicu udelí DRIVER rolu a následne
zavolá pôvodné create. Rola, profil a audity sú v jednej transakcii, so zamknutým target Accountom.
Externé HTTP vytvorenie používa onboard, nie create. Verejná registrácia zostáva CUSTOMER-only.
Reject pridáva REJECTED/offline s povinným dôvodom; APPROVED sa obmedzuje cez suspend, nie reject.

VehicleService.create vytvorí PENDING a inactive vozidlo. Approve a setActive sú oddelené administratívne
operácie. Suspend nemení active flag, no vozidlo prestáva byť eligible. Stavy sú nezávislé a kontrolujú sa spolu.
Approved_by/at drží posledné schválenie; V7 audit tabuľky zachovávajú každú skutočnú zmenu a dôvod.
Vozidlo možno aj rejectnúť s dôvodom, APPROVED vozidlo sa obmedzuje cez suspend.

EČV: orezať okrajové whitespace, odstrániť ASCII medzery/pomlčky, overiť 5–10 ASCII písmen/číslic a
previesť na uppercase Locale.ROOT. NeASCII znaky sa neprevádzajú na podobné ASCII znaky.
UNIQUE je nad normalizovanou EČV. Ide o MVP syntaktické pravidlo, nie kontrolu existencie platnej registrácie
ani medzinárodný register; krajina EČV/recyklácia značiek potrebujú neskoršie rozhodnutie.
Značka/model sú neprázdne, stripované, max 100 znakov, bez control znakov. Kapacita 1–8 je MVP počet
**cestujúcich bez vodiča**, nie náhrada kontroly technického preukazu. Kategória je povinný enum.

## Priradenia a súbežnosť

F03/V19 chráni `driver_vehicle_assignment` BEFORE UPDATE guardom: prvé ended_at/ended_by zostávajú
povolené, uzavretý interval je nemenný vrátane NULL reopenu, času a aktéra. Identita a assigned_by/at
sa nemenia ani pred uzavretím. Identický no-op je prípustný; nové priradenie vyžaduje nový UUID.
JPA end/flush, partial UNIQUE a existujúce lock poradie sa nemenia. [F03 report](stabilization-f03-fix.md).

Používateľ v tomto zadaní výslovne potvrdil **jedno aktívne administratívne priradenie na oboch stranách**.
Jeden vodič môže mať historicky viac vozidiel a vozidlo viac vodičov, ale najviac jeden otvorený interval súčasne.
Partial UNIQUE driver_id WHERE ended_at IS NULL a vehicle_id WHERE ended_at IS NULL to vynucujú v DB.
Index driver_id/assigned_at/id slúži vlastnej histórii; vehicle_id index a FK chránia aj historické väzby.
Tento model neumožňuje vopred plánované smeny s prekrývajúcimi sa intervalmi.

assignVehicle(driverId,vehicleId) vyžaduje ADMIN, aktívny DRIVER účet, schváleného vodiča a schválené aktívne
vozidlo. Offline vodiča možno administratívne priradiť. Už otvorené priradenie na ktorejkoľvek strane je
409 ACTIVE_ASSIGNMENT_EXISTS, aj pri opakovaní tej istej dvojice. Nevykonáva sa implicitné odobratie cudzieho vozidla.
endAssignment(driverId) uzatvorí aktuálny riadok a zaznamená admina/čas. Ďalšie priradenie vytvorí nový
riadok/UUID, aj pri tej istej dvojici. Pôvodné driver/vehicle/assigned_by/at sú pre runtime nemenné.

Všetky tieto operácie majú spoločnú transakciu a poradie: target Identity account → Driver row → Vehicle row
→ assignment. Vozidlo sa zamyká cez verejné application rozhranie Vehicles, nikdy cez jeho repository.
Stabilné rodičovské riadky serializujú aj súbeh rôznych vodičov o jedno vozidlo; kontrola COUNT bez zámku by nestačila.
Pessimistic row lock sa spája s refresh entity z DB, aby skoršia JPA cache nerozhodovala podľa starého approval/active.
Používa sa štandardné [Jakarta EntityManager.refresh s lock mode](https://jakarta.ee/specifications/persistence/3.2/apidocs/jakarta.persistence/jakarta/persistence/EntityManager.html).
Preto aj suspension/activation vozidla používa ten istý vehicle lock. Ak suspend dokončí prvý, priradenie zlyhá;
ak priradenie dokončí prvé, suspension zneplatní eligibility a riadok administratívnej väzby zostane zachovaný.
Aktuálne use cases menia po jednom vodičovi/vozidle; budúce batch/swap operácie musia zaviesť jednotné poradie viacerých ID.

## Read-only REST API

| Cesta | Úspech / neprítomnosť |
|---|---|
| GET `/api/v1/drivers/me` | 200 DriverView; bez profilu 404 DRIVER_NOT_FOUND, bez skrytého vytvárania |
| GET `/api/v1/drivers/me/vehicles` | 200 zoznam vlastných assignment DTO vrátane ukončených; bez väzieb prázdny zoznam |
| GET `/api/v1/drivers/me/active-vehicle` | 200 VehicleView aktuálne administratívne priradeného vozidla; bez väzby 404 ACTIVE_VEHICLE_NOT_FOUND |

DRIVER rola a aktívna session sú povinné pre obe transportné cesty. Account ID pochádza iba z overeného
principalu. Cudzie accountId/driverId v query nemôže vybrať cieľ. ADMIN alebo CUSTOMER bez DRIVER nemá prístup.
Neschválený vodič môže čítať vlastný stav, čítanie samo neudeľuje schválenie ani spôsobilosť na jazdu.
Drivers.me/vehicles vracia len vlastné historické väzby; iní vodiči, ich kontakty, účty a schvaľujúci actor ID sa neodhaľujú.
Historické DTO ukazuje **aktuálne** údaje/stavy daného vozidla, nie historický Booking snapshot.
Active-vehicle je otvorené administratívne priradenie, môže teda vrátiť aj práve suspendované/deaktivované vozidlo
s príslušnými flagmi; toto čítanie sa nesmie zamieňať za pozitívnu eligibility.

DTO: DriverView(driverId,accountId,approvalStatus,online,approvedAt,createdAt,updatedAt),
AssignedVehicleView(assignmentId,vehicle,assignedAt,endedAt), VehicleView(vehicleId,registrationNumber,brand,model,
passengerCapacity,category,approvalStatus,active,createdAt,updatedAt). Žiadne credentials, emaily, doklady alebo platobné údaje.
Odpovede/chyby majú no-store. Chyby zachovávajú status/code/message, 401 session, 403 role/CSRF/transport,
404 chýbajúci profil/assignment a 503 DRIVERS_UNAVAILABLE pri DB zlyhaní, bez technických detailov.
Zmiešané Authorization + auth cookie vracia existujúce 400 AMBIGUOUS_CREDENTIALS.

Bearer aj web cookie používajú rovnaké tri GET cesty. Nepribudla CSRF výnimka ani CORS allowlist.
Vlastné `/drivers/me` cesty zostávajú read-only. V 2B.2B pribudli oddelené `/api/v1/admin/drivers`
a `/api/v1/admin/vehicles` controller cesty; úplný zoznam je v [README](../../backend/README.md).
Cookie mutácie tam vyžadujú platný CSRF aj ADMIN, Bearer mutácie rovnako prísne overenú ADMIN session.
Online nemá HTTP mapping a samoobslužná registrácia DRIVER rolí neexistuje.

## Verejné application rozhrania a Dispatch hranica

DriverService: ADMIN create/onboard/approve/reject/suspend/setOnline/assignVehicle/endAssignment a administratívne čítanie/audit;
vlastné read operácie me/ownVehicles/ownActiveVehicle a dôveryhodné interné eligibility(driverId).
VehicleService: ADMIN create/approve/reject/suspend/setActive/lockForAdministrativeAssignment a administratívne čítanie/audit;
dôveryhodné interné get(vehicleId) a eligibility(vehicleId). Tieto ľubovoľné-ID čítania nie sú verejné HTTP API.
Invalid create Vehicle vstup vyhodí generickú IllegalArgumentException, duplicate EČV VehicleException;
onboarding controller tieto výsledky explicitne mapuje, nepoužíva univerzálny CRUD entity binding.

DriverEligibility uvádza existenciu profilu, accountEligible, driver approved/online, activeVehicleId,
vehicle approved/active a výsledné eligible. VehicleEligibility uvádza exists/approved/active/eligible.
Základný výsledok je true iba pri aktívnom overenom DRIVER účte, APPROVED vodičovi, online=true,
otvorenom priradení a APPROVED + active vozidle. Chýbajúci profil/vozidlo dá negatívny eligibility výsledok.

Tieto čítania **nič nerezervujú**, neriešia obsadenosť jazdou ani garantovanú budúcu spôsobilosť.
Budúci Dispatch/Bookings musí konečný stav znovu preveriť a kapacitu rezervovať pod vlastnými transakčnými
invariantmi. Read model nie je atómový multi-entity rezervačný snapshot. Neexistuje prijatie objednávky,
zmena Booking stavu alebo vytvorenie jazdy. Online ≠ voľný vodič, administratívne priradenie ≠ rezervácia kapacity.
Základná eligibility zatiaľ nekontroluje technické/licenčné/poistné doklady ani ich expirácie.

## Otvorené rozhodnutia

Kontakty vodiča a dokladové kontroly, fleet membership/
ownership/scope, tenant autorizácia adminov, medzinárodné EČV/krajina, prípadná kategorizácia a kapacitné pravidlá,
retencia/anonymizácia audit FK a plánované zmeny smien zostávajú samostatné úlohy.
Aktuálny ADMIN scope je globálny; admin API nie je fleet-admin API s obmedzením na organizáciu.
Profil/status approval nie sú právnym dôkazom spôsobilosti poskytovať taxi služby.
Browser HTTPS/proxy integrácia a produkčné nasadenie sa týmto nepredstierajú ako overené.

## Overenie

Nasledujúci výsledok zachytáva dokončenú etapu 2B.2A. Výsledok 2B.2B je v [novom reporte](driver-onboarding-implementation.md).

`mvnw.cmd -B -ntp verify`: **BUILD SUCCESS; 281 testov, 0 failures, 0 errors, 0 skipped**.
Pôvodných 231 scenárov zostalo zachovaných: 22 Bootstrap, 51 Customers, 39 Identity, 39 reset,
31 refresh, 30 web auth, 17 konfigurácia/cookie a 2 pôvodné module-boundary kontroly.
Pribudlo 48 Drivers/Vehicles integračných scenárov a 2 ďalšie module-boundary kontroly.
Migračné počty/current version/checksum fixture boli rozšírené na V6; pôvodné bezpečnostné kontroly sa
neodstraňovali ani nepreskakovali. Testy používajú reálny PostgreSQL 17.11 cez
Testcontainers, migration/runtime roly a skutočný HTTP server. Pokrývajú živú ADMIN autorizáciu, zákaz
self approval, validáciu vozidla, profile/account väzby, históriu, dual UNIQUE, súbehy create/assign/suspend,
eligibility, vlastníctvo HTTP údajov, Bearer/cookie/CSRF, V5→V6 upgrade, práva a hranice modulov.
Úspešný prístup aj mutácie používajú existujúce serverové sessions; testoví admini vznikajú len v izolovanej DB.

Lokálny Docker Desktop najprv neštartoval pre neprístupný starý diagnostický AF_UNIX socket.
Po zastavení chybujúcich Desktop procesov bol iba runtime `AppData/Local/Docker/run` vratne odložený
ako `run.taxido-preserved-20261024-042309`; nový runtime priečinok umožnil engine 28.0.1 spustiť.
Žiadny factory reset, zmazanie volumes, úprava Docker settings ani WSL unregister sa nevykonali.
Podobný [stale socket problém](https://github.com/docker/desktop-feedback/issues/532) je evidovaný aj v Docker projekte.
JVM Windows socket-directory workaround z README zostal použitý aj pri Maven verify.

Log: `backend/target/drivers-vehicles-verify.log`; XML: `backend/target/surefire-reports/`.
V1–V5 a pôvodné architektonické dokumenty boli hashmi overené ako nezmenené; legacy ostal read-only.
Testcontainers po teste odstránil vlastné kontajnery. Lokálny Compose DB volume sa
automaticky nemigruje: pred ďalším runtime štartom treba explicitný Flyway migrate/validate V1–V6.
Git commit sa nevykonal; React/Android, Fleet, Booking ani Dispatch sa v tejto etape nemenili/nevytvorili.
Odporúčaný ďalší krok je samostatný návrh kontrolovaného onboardingu a fleet/admin autorizačného rozsahu.
