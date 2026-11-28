# Administrative Ride Recovery & ABORTED – etapa 3D.4

**HISTORICAL (pre-V35).** Administratívne endpointy a ich diagramy patria k etape 3D.4.
Aktuálny rozsah vlastní [DEC-04 Driver abort na V44](booking-state-machine.md#storno-a-ukončenie-podľa-dec-04).

## Analýza pred implementáciou a pilotný význam

Pracovný a Git root: `C:\Users\Sebastián Šatan\source\repos\TAXIDO1.0`.
Podklady: [architektúra](target-architecture.md), [moduly](domain-modules.md),
[stavový automat](booking-state-machine.md), [acceptance](dispatch-acceptance-implementation.md),
[arrival](ride-arrival-implementation.md), [start](ride-start-implementation.md),
[completion](ride-completion-implementation.md), [onboarding](driver-onboarding-implementation.md)
a [backend README](../../backend/README.md).

Pôvodný domain-modules návrh obsahuje IN_PROGRESS → ABORTED ako prerušenie s dôvodom,
prideleným vodičom alebo dispečerom so zvláštnym právom, release kapacity a budúce finančné rozhodnutie.
Predštartové ukončenie smeruje do CANCELLED. Dokončené etapy povoľujú zákaznícke CANCELLED len zo
SEARCHING; COMPLETE vyžaduje živú DRIVER identitu a APPROVED profil. Pri suspension zostáva ACTIVE
kapacita zámerne zachovaná. ABORTED bol doteraz len enum a návrh bez vykonávacieho API.

**Pilotné pravidlo z aktuálneho zadania:** ABORTED je administratívne ukončenie nedokončenej služby
z ASSIGNED, ARRIVED alebo IN_PROGRESS. Oproti pôvodnému návrhu sa rozširuje na predštartové fázy
a vykonávateľom je výhradne globálny ADMIN. Toto pravidlo vyžaduje obchodné potvrdenie pred produkciou;
implementácia neznamená finančné ani produkčné schválenie. Nevzniká oprávnenie pre DRIVER ani Fleet Manager.
CANCELLED zostáva zákaznícke storno SEARCHING; COMPLETED je štandardné dokončenie vodičom.
Všetky tri stavy sú terminálne. ABORTED nie je COMPLETED, PAID, refund ani rozhodnutie o dlhu za čiastočnú službu.

Read-only legacy podklad: `TAXIDO/deployment/subdomains_20261001/driver/vodic.php:878–903`:
`cancel_order` zamyká vlastnú objednávku, mení PRIJATA/VYKONAVANA na ZRUSENA,
ukladá NOW a pevný text Zrusene vodicom, audituje pôvodný stav. To nerozlišuje
administratívny incident od storna a nepotvrdzuje nový finančný význam ABORTED.
Rezervácia cancellation vetva okolo 1045 tiež používa ZRUSENA pre PRIJATA/VYKONAVANA.
Domain-modules výslovne označuje mapovanie ZRUSENA/STORNOVANA ako závislé od aktéra, dôvodu a fázy.
Žiadny automatický prevod legacy stavov, zápis do legacy DB alebo prenesenie jeho oprávnení.

## Zvolený návrh pred kódovaním

Jedna READ_COMMITTED transakcia koordinovaná Dispatch. Bookings vlastní ABORTED, aborted_at
a rozhodnutie v append-only Booking transition audite; ten zároveň uloží hash idempotency kľúča
a requestu, takže nevzniká duplicitná evidencia toho istého rozhodnutia. Dispatch vlastní
ACTIVE → RELEASED s RIDE_ABORTED a release auditom odkazujúcim na presné rozhodnutie.
Pevné dôvody: DRIVER_UNAVAILABLE, VEHICLE_BREAKDOWN, SAFETY_INCIDENT, OPERATIONAL_FAILURE, OTHER.
Voliteľná poznámka najviac 500 znakov bez riadiacich znakov a okrajových medzier; nepatrí do zákazníckeho API/logov.

API: POST `/api/v1/admin/bookings/{bookingId}/abort`, povinný Idempotency-Key podľa existujúcej
16–128 znakovej konvencie. Minimálny ADMIN GET podľa rovnakého Booking ID pre aktívnu pridelenú jazdu.
Klient neurčuje aktéra, status, čas, kapacitu ani cenu. Nový V17 zachová V1–V16 a doterajšie completion doklady.

Zámky: distinct ADMIN/Driver Accounts zoradené rovnakým Java UUID poradím ako acceptance,
FOR NO KEY UPDATE → Booking FOR UPDATE → Driver + refresh → pôvodné rezervované Vehicle + refresh
→ Reservation FOR UPDATE → rozhodnutie/release audity. Bez Fleet/Offer zámku alebo neskorého Account zámku.
Pod zámkami sa overí živý globálny ADMIN, pôvodná nemenná väzba a časové/auditné doklady.
Pôvodný Driver účet môže byť disabled, rola odobratá, profil suspended alebo session expirovaná;
recovery nič z toho neopravuje ani neaktivuje. Úspešný commit je linearizačný bod.

Poškodené alebo neúplné dáta sa odmietnu kontrolovaným konfliktom vyžadujúcim vyšetrovanie.
Žiadna tichá rekonštrukcia rezervácie, automatický backfill alebo všeobecný opravný endpoint.

## Implementovaný workflow a modulové hranice

DispatchService.abortRide koordinuje jednu READ_COMMITTED transakciu. Bookings.abortRide používa
MANDATORY propagation a ako jediný mení Booking status/aborted_at a vkladá rozhodovací audit.
DispatchRepository mení iba vlastnú rezerváciu a release audit. Identity overuje živú ADMIN session,
aktívny účet a aktuálnu globálnu rolu; Drivers/Vehicles poskytujú dôveryhodné resource locks.
Nevzniká cyklická závislosť, druhý Ride state machine, REQUIRES_NEW, async release ani externé HTTP v transakcii.

1. Overí sa aktuálny globálny ADMIN, reason/note a formát kľúča. Hash requestu zahŕňa verziu operácie,
   Booking ID, reason a presnú poznámku. Už použitý kľúč s iným hashom znamená konflikt.
2. Predbežne sa načíta Booking a jeho vlastná historická rezervácia. Z pôvodného Driver profilu sa zistí
   nemenný Account ID bez kontroly Driver role, online/approval, aktuálneho assignmentu alebo session.
3. Accounts sa zamknú deterministicky, znovu sa overí ADMIN aj idempotency hash, potom Booking,
   pôvodný Driver, pôvodné rezervované Vehicle a konkrétna Reservation. Driver lock je osobitná
   ADMIN-only operácia; nemení existujúcu bezpečnostnú politiku vodičských endpointov.
4. Accepted Offer musí zodpovedať Booking/Driver/Vehicle, mať ACCEPTED, responded_at=reservation.created_at
   a zhodný driver acceptance audit. ASSIGN audit musí mať tú istú rezerváciu, Driver a čas.
5. Bookings overí doklady aktuálnej fázy. ASSIGNED nemá arrival/start čas ani audit;
   ARRIVED má zhodný ARRIVE čas/audit a nemá START; IN_PROGRESS má zhodné obidva časy/audity.
   Históriu nemožno preskočiť alebo ticho doplniť. CompletedAt musí zostať NULL.
6. Bookings podmieneným UPDATE zapíše ABORTED a serverový Clock čas, vloží ABORT/ADMIN rozhodnutie
   s pôvodnou fázou, dôvodom, poznámkou, rezerváciou a idempotency hashmi. Audit ID je decisionId.
7. Dispatch prepne tú istú ACTIVE rezerváciu na RELEASED, released_at=aborted_at,
   release_reason=RIDE_ABORTED a vloží release audit odkazujúci na presné decisionId.
8. Overí sa celá receipt a commit všetkých odložených FK. Až úspešný commit potvrdí výsledok klientovi.

Retry nad ABORTED musí nájsť pôvodné rozhodnutie toho istého ADMIN/kľúča/requestu, pôvodnú
RELEASED/RIDE_ABORTED rezerváciu, zhodný aborted_at/released_at, accepted aj pôvodnú fázovú históriu
a súvisiaci release audit. Samotný ABORTED enum nestačí. Nemení sa čas, poznámka, audit ani rezervácia;
novšej ACTIVE jazdy pôvodného Driver/Vehicle sa opakovanie nedotkne.

## REST kontrakt a read API

```http
POST /api/v1/admin/bookings/<booking-UUID>/abort
Authorization: Bearer <admin-access-token>
Idempotency-Key: <16-128 ASCII letters/digits/underscore/hyphen>
Content-Type: application/json

{"reasonCode":"VEHICLE_BREAKDOWN","note":"Short internal operational note"}
```

Dostupné reason codes sú DRIVER_UNAVAILABLE, VEHICLE_BREAKDOWN, SAFETY_INCIDENT,
OPERATIONAL_FAILURE a OTHER. Reason je povinný, note voliteľný. Prázdna poznámka, okrajové medzery,
riadiace znaky a dĺžka nad 500 sa odmietnu. Nie je povinné vymýšľať poznámku pre OTHER.
Neznáme polia vrátane status, aktéra, Driver/Vehicle ID, abortedAt/releasedAt, ceny alebo payment sa odmietnu.
Povinný je presne jeden Idempotency-Key; raw kľúč sa neukladá ani neloguje.

Úspech 200 s Cache-Control no-store:

```json
{
  "bookingId":"<booking-UUID>",
  "previousStatus":"IN_PROGRESS",
  "status":"ABORTED",
  "abortedAt":"<server UTC instant>",
  "capacityReleased":true,
  "decisionId":"<immutable-booking-audit-UUID>"
}
```

previousStatus je skutočná zamknutá fáza, vrátane zmeny po čakaní na paralelný START/ARRIVE.
Poznámka, hash, token, kontakty, SQL alebo cena sa vo výsledku nevracajú.

`GET /api/v1/admin/bookings/{bookingId}` je minimálne ADMIN-only čítanie aktívnej pridelenej jazdy.
Vracia bookingId, status, createdAt, arrivedAt, startedAt, pôvodné driverId/vehicleId a capacityReserved.
READ_ONLY REPEATABLE_READ dáva jeden konzistentný snapshot. Overuje doklady a ACTIVE rezerváciu;
neukazuje interné poznámky, kontakty, cenu ani kľúče. Terminálny Booking vracia 404.
Žiadny zoznam/dashboard alebo incident-management systém.

Customer `GET /api/v1/bookings/{id}` teraz obsahuje abortedAt, ak existuje, pôvodné arrivedAt/startedAt
a stav ABORTED. Vnútorné reason codes ani note sa zákazníkovi nevystavujú; ich bezpečný zákaznícky preklad
zostáva produktovým rozhodnutím. Creation idempotency stále vracia pôvodnú SEARCHING odpoveď;
nové NULL pole sa neemitovalo do starej odpovede. Driver active-booking GET vyberá iba ACTIVE rezervácie,
takže ABORTED nevráti ako aktívny. Po novom oprávnenom prijatí vráti ďalšiu jazdu.

| Situácia | Výsledok |
|---|---|
| platný prvý ABORT alebo totožný autorizovaný replay | 200, rovnaké rozhodnutie a časy |
| neznámy Booking | 404 BOOKING_NOT_FOUND |
| nepovolený stav alebo nový odlišný príkaz po ABORTED | 409 BOOKING_STATE_CONFLICT |
| rovnaký ADMIN/kľúč s iným Booking/reason/note | 409 IDEMPOTENCY_CONFLICT |
| chýbajúce alebo nesúvisiace doklady/rezervácia/release receipt | 409 RECOVERY_STATE_INCONSISTENT, vyžaduje vyšetrovanie |
| conditional release nezasiahne riadok | 409 CAPACITY_STATE_CONFLICT, rollback |
| nesprávny kľúč, reason/note, UUID, JSON, neznáme polia | 400; nevhodný Content-Type 415 |
| session/rola/account alebo CSRF odmietnutie | existujúce 401/403; anonymný POST bez CSRF 403 |
| DataAccess chyba | 503 DISPATCH_UNAVAILABLE bez interných detailov, rollback |
| integrity konflikt pri zápise/commite | existujúce 409 OFFER_STATE_CONFLICT, rollback |

ADMIN právo sa overuje aj po skutočnom čakaní na Account lock a v Bookings pred zápisom.
Nová rola/kľúč/transport sa nezavádza. Cookie vyžaduje CSRF, mixed Bearer/cookie sa odmieta.
Fleet manager scope, DRIVER a CUSTOMER nie sú globálny ADMIN. Retry nemá výnimku zo živej autorizácie.

## Časy, história a finančné hranice

Server Clock sa normalizuje na PostgreSQL mikrosekundy. Pre ASSIGNED je aborted_at>=acceptedAt;
pre ARRIVED aborted_at>=arrived_at; pre IN_PROGRESS aborted_at>=started_at. Platí pôvodná chronológia
created_at<=acceptedAt<=arrivedAt<=startedAt tam, kde udalosti existujú. Rovnaký okamih je prípustný.
released_at=aborted_at, auditné časy sú zhodné. Existujúce časy sa neprepisujú a completed_at zostáva NULL.

ABORTED nemení pôvodný PriceQuote, tarifnú verziu, cenu, plánovanú trasu/stops, kontaktné snapshoty,
CASH ani pôvodnú creation odpoveď. Nevytvára platbu PAID, refund, storno poplatok, odmenu vodiča,
finálnu fakturáciu alebo odhad skutočne prejdenej vzdialenosti. Časť služby už mohla byť poskytnutá;
finančný dôsledok musí schváliť samostatná obchodná politika a neskorší Payments modul.

## Presné zámky a linearizácia

`distinct sorted ADMIN/Driver Accounts FOR NO KEY UPDATE → Booking FOR UPDATE
→ pôvodný Driver PESSIMISTIC_WRITE + refresh → pôvodné rezervované Vehicle PESSIMISTIC_WRITE + refresh
→ Reservation FOR UPDATE → rozhodnutie/release/audit`.

Accounts používa Java UUID compareTo, presne ako acceptance. Ak ADMIN a Driver účet splývajú,
zamkne sa jeden riadok. Dva vzájomne krížené ADMIN/Driver páry pre rôzne Bookingy používajú rovnaké poradie.
Predbežné čítania nič nezamykajú. Bookings opätovne použije už držaný Booking zámok; nezískava nový skorší lock.

Acceptance má Fleet shared → sorted Accounts → Booking → Driver → aktuálne Vehicle → Offers → Reservation/audit.
Arrival/START majú Driver Account → Booking → Driver. COMPLETE pridáva pôvodné Vehicle a Reservation.
Suspension má Account pred Driver. Administratívny assignment a Fleet resource zmeny získavajú Fleet exclusive
pred cieľovým Account/Driver/Vehicle. Fleet membership/activity získava gate pred vlastnými zápismi;
ABORT gate nepotrebuje. Audit FK KEY SHARE je kompatibilný s držanými Account NO KEY UPDATE zámkami.
ABORT nikdy po Bookingu nezískava ADMIN ani Driver Account, Fleet alebo Offer writer lock.

**Linearizačný bod je úspešný commit** Bookingu, rozhodnutia, release a release auditu. Booking zámok
určuje poradie lifecycle; Account/Driver a pôvodný Vehicle zabránia inej acceptance využiť necommitnutý release.
Pri rollbacku zostáva pôvodný stav aj ACTIVE kapacita. Žiadny globálny synchronized ani automatický deadlock retry.

## V17 a integrita PostgreSQL

V1–V16 zostávajú nezmenené. Jediný nový runtime UPDATE grant je booking.aborted_at.
Rezervácia používa úzke V16 UPDATE(status,released_at,release_reason); povolené dôvody sa rozšíria o RIDE_ABORTED.
Nové stĺpce auditu sa zapisujú cez existujúce SELECT/INSERT práva; žiadny audit/idempotency UPDATE/DELETE,
DDL, TRUNCATE, trigger-control alebo všeobecný DELETE grant.

- booking.aborted_at CHECK: konečný čas, status ABORTED, completed_at NULL, >= posledný existujúci fázový čas.
  Runtime INSERT/UPDATE ABORTED bez aborted_at sa odmietne; prvý čas je iba z troch povolených fáz.
  Po aborted_at sú status a celá historická časová reťaz nemenné. V16 COMPLETED immutability zostáva.
- Generated abort pointer a deferred FK vyžadujú jeden ABORT audit pri novom aborted_at.
  Existujúce UNIQUE(booking_id,operation) zabráni druhému ABORT rozhodnutiu.
- Rozhodovací audit má ADMIN aktéra, pôvodný Driver/reservation, pôvodnú fázu, pevný reason,
  validovanú note a 32-bajtové key/request hashe. Tieto nové polia sú pre staré operácie NULL.
  Partial UNIQUE(actor_account_id,idempotency_key_hash) pre ABORT implementuje ADMIN scope kľúča.
- Driver/Account kompozitný FK auditu sa zachová pre DRIVER aktérov cez generated driver_actor_account_id.
  Pri ADMIN aktérovi sa original Driver stále viaže na rezerváciu; ADMIN má vlastný identity Account FK.
  História sa zámerne neviaže na dnešnú ADMIN rolu, ktorá môže byť neskôr odobratá.
- ABORT audit má deferred FK na tú istú RELEASED rezerváciu, Booking/Driver, occurred_at=released_at
  a RIDE_ABORTED. Generated release pointer vyžaduje release audit aj pre nový dôvod.
- Release audit rozlišuje DRIVER/RIDE_COMPLETED a ADMIN/RIDE_ABORTED. Pre abort vyžaduje decision_id;
  šesťstĺpcový deferred FK ho viaže na presné rozhodnutie/Booking/reservation/Driver/ADMIN/čas.
  UNIQUE(reservation_id) zachová jeden release audit. Completion má naďalej Driver/Account FK a NULL decision_id.
- Generated Booking capacity_released_at=COALESCE(completed_at,aborted_at) umožňuje spoločný terminal FK
  release auditu na správny status a čas; pôvodný completion graf a jeho časy sa zachovajú.
- Reservation guard stále povoľuje INSERT iba ACTIVE a UPDATE iba ACTIVE → RELEASED s jedným z dvoch
  lifecycle dôvodov. Všetky ID a created_at sú nemenné, RELEASED nie je možné meniť/reanimovať.
  Pôvodné tri ACTIVE partial UNIQUE pre Booking/Driver/Vehicle zostávajú nedotknuté.

Nové UNIQUE indexy slúžia konkrétnym FK alebo idempotency lookupu; nezavádza sa špekulatívne indexovanie.
Odložený graf odmietne pri commite čiastočný abort, release bez Bookingu alebo rozhodnutia, zameneného aktéra,
čas či rezerváciu. DB nenahrádza živú aplikačnú autorizáciu.

Historický V16 ABORTED enum nemal vykonávací use case a môže mať NULL aborted_at. V17 nevymyslí čas,
dôvod, ADMIN rozhodnutie ani release. Takýto Booking nie je úspešný replay a nie je cieľom automatickej opravy.
Rovnako sa odmietne IN_PROGRESS bez rezervácie, predčasne uvoľnená kapacita a nezhodná auditná história.
Konzistentná diagnostika/oprava poškodených dát je samostatná budúca úloha s vlastným auditom a autorizáciou.

## Testovanie a prevádzkové overenie

RideRecoveryIntegrationTest používa JUnit, Spring Security, skutočné HTTP a PostgreSQL 17.11/Testcontainers.
Izolované tarify, lokálny OSRM mock a injektovaný Clock. Dva celé scenáre pokrývajú
quote → Booking → ACCEPT → ARRIVE → START → COMPLETE aj rovnaký základ → administratívny ABORT.

Riadené latch testy overujú pg_blocking_pids a výsledný stav DB:

- dve ADMIN požiadavky: totožný ADMIN/kľúč vráti tú istú receipt; dvaja ADMIN majú jeden víťazný prechod;
- oba poradia ABORT/COMPLETE: iba jeden terminálny výsledok a jeden release;
- oba poradia ABORT/START a ABORT/ARRIVE: správna skutočná previousStatus, žiadna regresia ani prepis času;
- oba poradia acceptance rovnakého Driver aj rovnakého Vehicle iným Driverom: nová kapacita až po commite;
- oba poradia suspension, Vehicle deaktivácie a administratívnej výmeny Vehicle: ADMIN recovery uspeje,
  historické Vehicle ostane pôvodné a nevykoná reaktiváciu;
- Fleet activity počas držaného ABORT a už držaný exclusive Fleet gate: bez neskorého gate a cyklu;
- odobratie ADMIN role, session alebo účtu počas reálneho Account lock wait: kontrolované odmietnutie;
- ADMIN=Driver Account aj dva krížené ADMIN/Driver páry: deterministické Accounts, bez duplicitného locku/cyklu.

Fault injection po skutočnom release UPDATE, po Booking audite a po Dispatch audite overuje celý rollback,
vrátane idempotency kľúča. Ten po rollbacku možno znovu použiť. Overujú sa aj nezasiahnutý release riadok,
response-loss retry, zmenené reason/note/Booking pri rovnakom kľúči, iný ADMIN, retry po strate oprávnení,
scoped Fleet manager bez ADMIN, cookie/CSRF/mixed transport, note/key/DTO validácia, immutable snapshots/CASH,
corrupt history odmietnutie, zákaz reaktivácie a runtime práva.

V16→V17 upgrade testy uchovávajú ASSIGNED, ARRIVED, IN_PROGRESS, hotovú COMPLETED release receipt
a starý neúplný ABORTED bez doplnenia falošných údajov. COMPLETED fixture v pôvodnej V16 vytvorí rezerváciu
ako ACTIVE a riadne ju uvoľní s dokladmi v jednej transakcii; neobchádza V16 lifecycle guard.
Krížené účty si profily neschvaľujú samy: rešpektujú existujúci zákaz self-approval.

Nová sada drží jedno explicitne zatvárané testové owner spojenie pre kontroly, namiesto nového TCP spojenia
pre každý SQL príkaz. Po jednom Windows BindException v prvom behu sa tým odstránilo zbytočné vytváranie
spojení. Runtime pool, timeouty, retry politika alebo OS konfigurácia sa nemenili. Po triede sa spojenie
zničí, OSRM zatvorí a DirtiesContext AFTER_CLASS uzavrie Spring/Hikari pred zastavením Testcontainer DB.
Kontroly počas dvoch HTTP transakcií nepoužívajú tretie pripojenie z dvojpripojového runtime poolu.

Cielený beh: **129 recovery testov, 0 failures/errors/skipped, BUILD SUCCESS**.
Log: `backend/target/recovery-focused-fixed.log`.

Záverečné overenie 24. 10. 2026, **17:23 CEST**: Maven `verify` **BUILD SUCCESS**, exit 0,
**1 095 testov, 0 failures, 0 errors, 0 skipped**, vrátane Spring Boot JAR repackage.
Zachovaných všetkých **966 pôvodných scenárov v 27 sadách**, rovnaký počet v každej sade;
pridaných **129 recovery scenárov**. Oba end-to-end procesy, všetky riadené súbehy, rollbacky a read API prešli.
SHA-256 **V1–V16 zostali nezmenené**. Startup/checksum očakávania sú V17;
historické V12→V13, V13→V14, V14→V15 a V15→V16 testy zostávajú na svojich výslovných cieľových verziách.
Staré JSON projekcie oddeľujú nové nullable/generated polia; nemenia pôvodné obchodné scenáre.

**19 pool štartov a 19 riadnych shutdown completed**, bez Surefire forced-exit, connection-refused/
validation alebo Windows BindException v záverečnom behu. Nové owner spojenie je explicitne zatvorené.
Maven aj fork JVM skončili, dočasné PostgreSQL/Ryuk kontajnery sa automaticky odstránili.
Nesúvisiace Docker služby sa nemenili. Oprava shutdown z 3D.3 zostáva funkčná bez zmeny timeoutov/skips.

Dôkazy: `backend/target/ride-recovery-verification.json`, `backend/target/ride-recovery-process-check.json`.
Log: `backend/target/ride-recovery-verify.log`; reporty: `backend/target/surefire-reports/`.
JAR: `backend/target/taxido-backend-0.1.0-SNAPSHOT.jar`.
Reprodukcia: z backend `.\mvnw.cmd -B -ntp verify`, Docker engine a Windows NIO workaround z README.

Bez Git commitu, produkčnej migrácie, zmeny legacy/React/Android alebo trvalého Compose volume.
Po skončení etapy sa nepokračuje na Payments, refundy, GPS/matching ani dashboard.

## Otvorené rozhodnutia a odporúčaný ďalší krok

Pred produkciou potvrdiť pilotný význam ABORTED aj pre ASSIGNED/ARRIVED, oprávnených globálnych
administrátorov a prevádzkový postup pri incidente. Note môže obsahovať interné osobné údaje;
retenciu a oprávnený auditný prístup treba schváliť samostatne. Poškodené/neúplné dáta sa odmietajú;
prípadná oprava potrebuje samostatný kontrolovaný proces, nie priamy univerzálny endpoint.

ABORTED nerozhoduje, či zákazník dlhuje za časť služby, či vzniká refund, kompenzácia alebo odmena.
Tieto obchodné a platobné pravidlá zostávajú otvorené. Produkčná prevádzka a záťaž neboli overované;
každý ďalší Account/Booking/Driver/Vehicle writer musí zachovať zdokumentovanú lock hierarchy.
DDL/migration owner zostáva dôveryhodnou privilegovanou hranicou; runtime API nepovoľuje obchádzanie constraints.

Odporúčaný ďalší krok je schváliť pilotnú recovery politiku a prevádzkový/auditný postup pred nasadením.
Ďalšie funkcie sa automaticky neimplementujú.
