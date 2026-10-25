# Bookings – etapy 3B.1 a 3B.2

Etapa 3B.2 dopĺňa centralizovaný stavový guard, zákaznícke storno a serverovú expiráciu hľadania.
Podrobná matica, V11, konfiguračné pravidlá, locking a kontrakt pre etapu 3C:
[Booking State Machine](booking-state-machine.md).

Projekt a Git root: `C:\Users\Sebastián Šatan\source\repos\TAXIDO1.0`.
Implementácia: `backend/src/main/java/eu/taxido/backend/bookings`, vrstvy api/application/domain/repository.
Legacy je iba referenčný zdroj; stará databáza sa nepoužíva.

## Rozsah a model

Aktívny, overený CUSTOMER s platným Customers profilom môže vytvoriť okamžitú TAXI objednávku
z vlastného neexpirovaného quote. Podporovaný je iba CASH, dočasne potvrdený vývojový rozsah;
nejde o produkčne schválenú platobnú politiku. Cena ani routing sa pri vytvorení znovu nepočítajú.

`Booking` vlastní identitu, Customer/Account/Quote referencie, stav, platobný režim, serverový čas,
kontaktný snapshot, `BookingPriceSnapshot` a usporiadané `BookingStop`.
Cena, tarifa, kategória, mena, trasa a všetky zastávky pochádzajú výhradne z Pricing snapshotu.
Cena obsahuje net/DPH/gross a úplný pôvodný quote JSON vrátane tarifných a routing metadát.
Samostatná tabuľka cenového snapshotu nie je potrebná: je súčasťou Booking riadka.
Mená a telefón sa kopírujú cez Customers.application; e-mail, heslá, billing a právne údaje sa nekopírujú.
Neskoršia zmena profilu alebo tarify nemení žiadny historický Booking snapshot.

Tvorba nastavuje `SEARCHING` s auditom `CREATE`, previous state NULL.
Znamená čakanie na budúci Dispatch; nepotvrdzuje vodiča, rezerváciu vozidla, jazdu ani prijatú platbu.
Enum rezervuje WAITING_PAYMENT, SEARCHING, ASSIGNED, ARRIVED, IN_PROGRESS, COMPLETED, CANCELLED,
EXPIRED a ABORTED podľa návrhu. Od 3B.2 sú implementované SEARCHING → CANCELLED (vlastník CUSTOMER)
a SEARCHING → EXPIRED (SYSTEM po samostatnom search deadline). Ostatné prechody nemajú vykonávacie API.
Všetky budúce prechody musí vlastniť Bookings; Rides nesmie zaviesť druhý nezávislý automat.

## PostgreSQL a V10

`backend/src/main/resources/db/migration/V10__create_bookings.sql` vytvára:

| Tabuľka | Obsah a poistky |
|---|---|
| booking | UUID PK, Customer/Account composite FK, Quote FK a trvalý UNIQUE quote_id, kontakty, cena, celý quote JSONB, status/CASH/mena/sumy/časové CHECK, index vlastníka a partial index SEARCHING |
| booking_stop | Booking FK, UUID PK, UNIQUE booking/position, poradie 0–9, PICKUP/VIA/DROPOFF, rozsahy súradníc, partial UNIQUE pre pickup/dropoff |
| booking_transition_audit | UUID PK, CREATE → SEARCHING, actor/time, UNIQUE booking/operation, composite FK viažuci aktéra k vlastníkovi Booking |
| booking_creation_idempotency | PK account/operation/key_hash, request_hash, UNIQUE booking_id, Booking/Account FK, čas a pôvodný response JSONB |

V10 dopĺňa aj UNIQUE customer_profile(id,account_id), aby composite FK zabránil spojeniu cudzieho profilu
s vlastným Account ID. V1–V9 sa nemenia. Snapshot CHECK porovnáva quote/owner/tariff/category/service,
menu a net/DPH/gross s relačnými stĺpcami; čas vytvorenia Booking musí spadať do platnosti quote.
Stop constraints chránia lokálne invarianty; úplnosť, nadväznosť poradia a zhodu so zdrojovým quote
zabezpečuje aplikačná služba pri jedinom atomickom zápise všetkých zastávok.

V10 udelila runtime `taxido_app` na štyroch nových tabuľkách iba SELECT/INSERT.
V11 pridáva výhradne UPDATE(status) na booking a nullable search_deadline bez historického backfillu.
Runtime nemôže prepísať kontakty, cenu, quote, zastávky, deadline, audit ani idempotency výsledok;
nemá DELETE/DDL. Migračný účet zostáva privilegovaným vlastníkom schémy.
Audit získava CUSTOMER/SYSTEM a pevný reason code, pričom pôvodné CREATE záznamy zostávajú zachované.
FK sú RESTRICT; neexistuje automatické mazanie objednávkovej ani finančnej histórie.
Migrácia bola aplikovaná iba na izolované testovacie databázy, nie na trvalý Compose alebo produkciu.

## Verejné rozhrania modulov a transakcia

Bookings používa Customers.application, Pricing.application a od acceptance 3C.2 Identity.application
na autorizáciu DRIVER prechodu. Cudzie domain/repository importy sú zakázané architektonickými testami. Customers získava živú identitu
existujúcim Identity rozhraním; Pricing ani Customers neimportujú Bookings.

POST beží v jednej Spring transakcii READ_COMMITTED nad spoločným PostgreSQL:

1. Validuje DTO, CASH a formát jedného Idempotency-Key.
2. Customers.lockCurrentAccountForBooking overí živú identitu, zamkne Account riadok a znovu overí aktívny CUSTOMER prístup.
3. Pod Account zámkom hľadá dokončený idempotency výsledok. Zhodný request vráti pôvodný výsledok, odlišný konflikt.
4. Pri novom requeste získa platný profil cez Customers.requireActiveCustomer; skontroluje vlastníctvo, meno a E.164 telefón.
5. Pricing.lockForBookingCreation vyžaduje transakciu volajúceho, overí vlastníctvo a drží transakčný advisory lock quote; po čakaní znovu overí expirácie/spôsobilosť.
6. Overí nepoužitie quote a vloží Booking SEARCHING, všetky zastávky, creation audit a idempotency response.
7. Commit potvrdí všetky záznamy spolu. Výnimka rollbackne všetky zápisy a uvoľní oba zámky.

Poradie zámkov je Account → quote. Rovnaký Account serializuje aj rôzne kľúče a quote;
zhoduje sa s Customers profile-update koordináciou, takže kontaktný snapshot nie je roztrhnutý súbežnou úpravou.
Ide o jednoduchý konzervatívny MVP kompromis: priechodnosť jedného účtu môže limitovať čakanie na zámok.
Zmenšenie rozsahu zamykania má zmysel až po meraní, pri zachovaní koordinácie profilu a revokácie.
Počas tejto transakcie neprebieha routing HTTP ani platobné volanie.

Spotrebu quote vyjadruje existujúci Booking s daným quote_id. **Posledná autorita je DB UNIQUE**, nie SELECT.
Pricing quote zostáva immutable, bez UPDATE/used flagu alebo oddelene commitovanej rezervácie.
Dva nové kľúče na jeden quote skončia jedným úspechom a jedným konfliktom; rollback quote nespotrebuje.
Platnosť sa neposudzuje podľa dnešnej aktívnej tarify: oprávnený platný historický quote ostáva pôvodným kontraktom.

## Idempotency pravidlá

Vyžaduje sa presne jedna hlavička `Idempotency-Key`, 16–128 ASCII znakov `[A-Za-z0-9_-]`.
Klient má generovať náhodný kľúč, napríklad UUID, a pri retry zachovať kľúč aj request.
DB uchováva SHA-256 kľúča; surový kľúč sa neukladá ani neloguje.
Scope je autentifikovaný Account + `CREATE_BOOKING_V1` + hash kľúča.
Request hash je SHA-256 kanonického reťazca `CREATE_BOOKING_V1\n<quote UUID>\nCASH`;
poradie JSON polí ani whitespace nemenia význam requestu.

Zhodný scope/request vracia pôvodný Booking ID, status, čas, snapshot a HTTP 201/Location,
aj po expirácii quote alebo zmene kontaktného profilu. Ukladá sa pôvodný response, nepoužíva sa
nové čítanie potenciálne budúceho stavu Booking. Živá autentifikácia a aktívny CUSTOMER prístup
sa vyžadujú aj pri replay. Odlišný request vracia 409 IDEMPOTENCY_CONFLICT.
Rovnaký kľúč iného účtu je nezávislý; nový kľúč neobíde UNIQUE quote_id.
Rollback nezanechá úspešný idempotency záznam. Pri strate HTTP odpovede po commite retry vráti
uložený úspech; pri strate pred commitom sa vykoná nový pokus alebo počká na pôvodnú transakciu.

Retencia je teraz **bez časového limitu**, bez cleanup jobu a runtime DELETE práv.
Budúce TTL technických výsledkov vyžaduje explicitné rozhodnutie a migráciu; nesmie zrušiť
trvalý UNIQUE booking.quote_id ani objednávkovú históriu. Po prípadnom odstránení technického
výsledku by retry nemohol znovu spotrebovať quote, ale už by nemusel vrátiť pôvodný 201 response.
Response snapshot duplikuje minimálne kontaktné údaje; retenčné rozhodnutie musí zahrnúť aj túto kópiu.

## REST kontrakty

| Metóda a cesta | Správanie |
|---|---|
| POST /api/v1/bookings | CUSTOMER, vlastný platný quote, Idempotency-Key, 201 + Location a Cache-Control: no-store |
| GET /api/v1/bookings/{id} | CUSTOMER, iba vlastná objednávka, 200; cudzia aj neexistujúca majú rovnaké 404 |
| POST /api/v1/bookings/{id}/cancel | CUSTOMER, vlastný SEARCHING → CANCELLED; 200, opakovanie bez nového auditu |

Príklad po vytvorení skutočného quote cez existujúce Pricing API:

```http
POST /api/v1/bookings
Authorization: Bearer <access-token>
Content-Type: application/json
Idempotency-Key: <client-generated-UUID>

{"quoteId":"<own-quote-UUID>","paymentMethod":"CASH"}
```

Klient neposiela Customer/Driver/Vehicle ID, cenu, tarifu, trasu ani stav. Neznáme polia sa odmietajú.
Odpoveď obsahuje bookingId, customerId, quoteId, status, paymentMethod, createdAt,
contact(name,phoneNumber), price(tariffVersionId,vehicleCategory,currency,netTotal,vatTotal,grossTotal)
a stops(position,kind,latitude,longitude). Úplný zdrojový quote JSON zostáva uložený v DB;
pri čítaní Booking sa cena ani kontakty nenačítavajú z dnešnej tarify/profilu.

Bearer, web cookie, CSRF a pravidlo odmietnutia zmiešaných transportov zostávajú existujúce.
Cookie POST vyžaduje existujúci CSRF flow; Booking nemá CSRF výnimku. GET neudeľuje ADMIN/DRIVER bypass.

| Výsledok | Kontrakt |
|---|---|
| 400 | INVALID_REQUEST / INVALID_IDEMPOTENCY_KEY / INVALID_CUSTOMER_PROFILE; neznáme polia, neplatný formát, nepodporovaná platba |
| 401 / 403 | chýbajúca/neplatná session, neaktívny/neoverený účet, chýbajúca CUSTOMER rola alebo CSRF |
| 404 | CUSTOMER_NOT_FOUND, QUOTE_NOT_FOUND alebo BOOKING_NOT_FOUND; cudzie zdroje sa nezverejňujú |
| 409 | QUOTE_EXPIRED, QUOTE_ALREADY_USED, IDEMPOTENCY_CONFLICT, BOOKING_STATE_CONFLICT; BOOKING_CONFLICT ako posledná DB constraint poistka |
| 415 | nepodporovaný Content-Type |
| 503 | BOOKINGS_UNAVAILABLE pri chybe úložiska, bez SQL/PII detailov |

## Storno, expirácia a podklad pre Dispatch 3C

Cancel prijíma chýbajúce telo alebo `{}`, bez cieľového stavu/identity/voľného dôvodu. Zamyká
Account → Booking, zapisuje status a audit v jednej transakcii. CANCELLED replay je no-op;
EXPIRED a iné nepodporované stavy vracajú 409. Storno nemení dohodnutú cenu a nemá poplatok.
Creation idempotency stále vracia pôvodný SEARCHING výsledok aj po zmene stavu; GET vracia aktuálny stav.

Search politika aj scheduled worker sú predvolene vypnuté. Zapnutá politika vyžaduje explicitný timeout,
novému Booking uloží serverový deadline nezávislý od quote expiry. Historické NULL deadline sa nedopĺňajú.
Interné expireDueBatch používa Clock, limitovanú dávku a FOR UPDATE SKIP LOCKED; stav a SYSTEM audit
sa commitnú spolu. Cancel/expire môžu vykonať iba jeden skutočný odchod zo SEARCHING.
Prevádzková konfigurácia a presné pravidlá sú v [stavovom reporte](booking-state-machine.md).

`BookingService.dispatchContext(UUID)` je dôveryhodné interné read-only aplikačné rozhranie.
Vracia Optional s existenciou/Booking ID, stavom, kategóriou a trasou ako usporiadanými súradnicovými
zastávkami pickup/via/dropoff a nullable searchDeadline. Ready znamená SEARCHING + CASH + stále aktívny CUSTOMER
a neuplynutý neprázdny deadline; NULL deadline automatickú expiráciu neurčuje.
Nevracia kontakty ani cenu, nekontroluje dostupnosť vodičov a nevytvára rezerváciu.
Nemá HTTP endpoint ani oprávnenie meniť stav. Budúci Dispatch musí koordinovať prijatie vodiča
cez konkrétnu Bookings aplikačnú operáciu a jej audit, nie cez BookingRepository.
Detailná routing geometria sa v súčasnom Pricing kontrakte neuchováva; Dispatch dostáva overené vstupné body.

Otvorené rozhodnutia: atómové prijatie/odmietnutie vodiča a kapacitný model naprieč Bookings/Drivers,
produkčný timeout SEARCHING, storno po prijatí, audit ďalších prechodov, výber vodiča a prípadný outbox.
Online platby, billing/právne snapshoty a produkčná CASH politika vyžadujú samostatné schválenie rozsahu.
Reálny OSRM endpoint, coverage a pilotné sadzby sa touto etapou neaktivujú.

## Legacy rozhodnutia a hranice

Čítané iba ako text: `C:\Users\Sebastián Šatan\Desktop\taxido_schema1.sql` (jazdy,
objednavka_log, objednavka_stav_audit, objednavky a súvisiace snapshot/price-lock triggery)
a `C:\Users\Sebastián Šatan\source\repos\TAXIDO\deployment\subdomains_20261001\customer\order_flow_common.php`.
Ide o externé lokálne referencie, ktoré nie sú súčasťou nového repozitára ani buildu.

Legacy objednávka mieša NOVA/payment stavy, draft cenu, kontakty a následné driver/ride údaje;
log a stavový audit sú oddelené. Contact triggery dopĺňajú prázdne polia aj pri update,
price-lock chráni dohodnutú cenu/menu a compliance trigger kopíruje širšie supplier/billing údaje.
Nový Booking preberá princíp historickej dohodnutej ceny, ale tvorí autoritatívny snapshot z Pricing,
nemenné kontakty zo Customers a explicitný CREATE audit. Dodatočné dopĺňanie kontaktov podľa dnešného
profilu sa neprenáša. Nejasný právny rozsah compliance snapshotov sa neodhaduje a fiktívne billing,
terms acceptance, dodávateľ, vodič ani paid údaje sa nevytvárajú. Presnú právnu retenciu a budúce
supplier údaje treba rozhodnúť v samostatnej etape.

## Overenie

`BookingCreationIntegrationTest` pridáva 49 scenárov s reálnym PostgreSQL 17.11/Testcontainers,
testovacou tarifou a lokálnym OSRM HTTP mockom. Zahŕňa happy path, profil/role/IDOR/expiry,
nepovolené vstupy, historické snapshoty a poradie zastávok, kľúče/súbehy, rollback po chybe
root/čiastočných stops/auditu/idempotency zápisu, stratu HTTP odpovede po commite cez socket,
Bearer/cookie/CSRF, Dispatch read readiness, V9→V10 upgrade/opakovanie, DB constraints a runtime práva.
ModuleBoundaryTest pridáva dve kontroly hraníc; pôvodných 518 scenárov sa zachováva.
Žiadny test nepoužíva produkčný routing alebo skutočnú platbu.

Úplné Maven `verify` z 2026-10-24: **569 testov, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS**,
vrátane zabalenia Spring Boot JAR. Zachovaných 518 + 49 nových integračných + 2 hranice modulov.
Staršie migračné očakávania a checksum fixture sa aktualizovali na V10 bez odstraňovania scenárov.
SHA-256 V1–V9 a troch pôvodných architektonických dokumentov zostali zhodné s východiskovým stavom.
Log: `backend/target/bookings-verify.log`, XML/text reporty: `backend/target/surefire-reports/`.
Legacy, React, Android a trvalý Compose volume zostali nezmenené; bez produkčnej migrácie a Git commitu.

Reprodukcia z `backend`: `.\mvnw.cmd -B -ntp verify` s dostupným Docker enginom.
Na tomto Windows prostredí je potrebný existujúci Java NIO workaround opísaný v backend README.
Úplný výsledok a build log sú uvedené v [backend README](../../backend/README.md).

Etapa 3B.2, 2026-10-24: Maven `verify` **BUILD SUCCESS**, 626 testov, 0 failures/errors/skipped;
zachovaných všetkých 569 + 43 stavových integračných + 13 konfigurácia/matica + 1 architektonická kontrola.
Log: `backend/target/booking-state-verify.log`. V1–V10 ani pôvodné architektonické dokumenty sa nemenili.
Migračné očakávania/checksum fixture sú aktualizované na V11. Výsledky a prevádzkové rozhodnutia:
[Booking State Machine](booking-state-machine.md).
