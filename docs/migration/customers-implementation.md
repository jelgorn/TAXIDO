# TAXIDO 1.0 – Customers, etapa 2B.1

Dátum: **24. 10. 2026**. Modul `eu.taxido.backend.customers` pridáva zákaznícky profil vedľa existujúceho
Identity. Vodiči, vozidlá, objednávky, billing a platby sa v tejto etape neimplementujú.
Nadväzuje na [cieľovú architektúru](target-architecture.md), [doménové hranice](domain-modules.md),
[migračný plán](implementation-roadmap.md) a [Identity](identity-implementation.md).

## Podklad z legacy a zámerné zúženie

Read-only preštudovaná tabuľka `zakaznik` v štruktúrnom exporte
`C:/Users/Sebastián Šatan/Desktop/taxido_schema1.sql`, od riadku 4223, a jej
[legacy slovník](../../../TAXIDO/docs/technical-audit/analysis/09-database-dictionary.md#zakaznik).
Obsahuje meno/priezvisko/telefón, jazyk aplikácie (default en), ale aj email/heslo, FO/PO, fakturáciu,
platobné údaje, fleet, stav overenia dokladov, sociálny status, marketing, fotografie a GPS.
Žiadne produkčné riadky, credentials alebo iné legacy dáta sa neimportovali.

Vybraný rez: meno, priezvisko, telefón a jazyk. Jazyk sk/en je explicitný MVP zoznam, nie portovanie
celého legacy katalógu prekladov; iba ukladá preferenciu, nevytvára frontend ani lokalizačný systém.
Default en zachováva význam doloženého legacy defaultu. Meno/telefón sú používateľom deklarovaný kontakt,
nie overenie právnej identity alebo vlastníctva čísla. Telefón nie je UNIQUE: viac profilov môže mať
rovnaký kontaktný telefón. Login email sa neduplikuje do Customers.

FO/PO a fakturačné údaje potrebujú samostatné produktové pravidlá. Neprenášajú sa dátum narodenia,
sociálne zľavy, marketingový súhlas, kartové/bankové údaje, GPS ani ďalšie stĺpce bez konkrétneho use case.

## Doménový model a lifecycle

- `domain.Customer`: JPA agregát s UUID customerId, nemenným accountId/createdAt, kontaktnými poľami,
  preferredLanguage a updatedAt. JPA entity sa neposielajú cez HTTP ani medzi modulmi.
- `application.CustomerService`: profilové use cases a verejné čítacie rozhranie pre budúce Bookings.
- `repository.CustomerRepository`: Spring Data JPA, iba interná persistence modulu.
- `api.CustomerController`: explicitné DTO, Bean Validation, mapovanie HTTP a overeného security principalu.

Po registrácii, overení e-mailu a login sa profil ešte nevytvorí. Klient odošle explicitný POST me
s kontaktnými údajmi. GET nikdy nezakladá profil. Bez profilu vráti GET aj PATCH 404 CUSTOMER_NOT_FOUND.
POST prvýkrát vráti 201 + Location `/api/v1/customers/me`; opakovaný validný POST vráti 200 s aktuálnym
profilom a nič neprepíše, aj keď pošle iné hodnoty. Na úpravu slúži výhradne PATCH.
Validácia DTO platí aj pre opakovaný POST. Nepoužíva sa všeobecný Idempotency-Key framework.

Aktívny zákazník znamená existujúci profil + ACTIVE/verified Identity account s rolou CUSTOMER.
Nie je pridaný druhý aktivačný stav ani samostatná zákaznícka blokácia. Odstránenie roly alebo deaktivácia
účtu profil nezmaže, ale zastaví jeho použitie. Profil nemení heslo, email, roly ani sessions.

## Identity hranica a súbežnosť

Customers referencuje iba verejné `identity.application.IdentityAccountAccess`, nie Identity repository,
API, infrastructure ani domain. Controller získa accountId pomocou `@AuthenticationPrincipal(expression="accountId()")`
zo serverom overeného principalu; klientský body/query parameter nie je zdroj vlastníctva.
Identity → Customers spätná závislosť neexistuje a kontrolujú ju testy hraníc modulov.

IdentityAccountAccess poskytuje čítaciu kontrolu aktívneho CUSTOMER a pri mutácii `lockActiveCustomer`.
Táto operácia vyžaduje existujúcu transakciu (MANDATORY), zamkne účet a opäť overí stav/aktuálne roly.
Vlastníctvo samotného profilu vždy určuje vyhľadanie podľa accountId, nie klientské customerId.

Create/PATCH bežia v jednej JPA transakcii a používajú ten istý datasource/transaction manager ako
Identity JDBC. Poradie je účet → profil. Dve paralelné vytvorenia sa serializujú na stabilnom account
riadku a UNIQUE account_id je ďalšia poistka. Výsledok je jeden 201/jeden 200 a jediný profil.
PATCH načíta profil až po account locku, takže dve úpravy rôznych polí nezahodia navzájom svoje zmeny.
Pri úprave rovnakého poľa platí posledný serializovaný zápis; zatiaľ nie je ETag/verzia pre stale formulár.
Prázdny PATCH alebo odoslanie rovnakých hodnôt nemení updatedAt. Časy sa tvoria serverom a ukladajú
s mikrosekundovou presnosťou PostgreSQL, aby sa create/retry/read reprezentácie nelíšili zaokrúhlením.

Spoločná transakcia JPA/JDBC nad tým istým datasource je štandardný
[Spring JPA transaction model](https://docs.spring.io/spring-framework/reference/data-access/orm/jpa.html).
Integračný rollback test overuje, že profil aj Identity JDBC zmena sa vrátia späť spolu.

## PostgreSQL a oprávnenia

[V5__create_customers.sql](../../backend/src/main/resources/db/migration/V5__create_customers.sql)
pridáva jedinú tabuľku `taxido.customer_profile`:

| Stĺpec | Pravidlo |
|---|---|
| id | UUID PK, serverové ID budúceho customer vzťahu v Bookings |
| account_id | NOT NULL, UNIQUE, FK na identity_account ON DELETE RESTRICT |
| first_name / last_name | NOT NULL varchar(100), neprázdne, bez okrajových ASCII medzier a control znakov |
| phone_number | NOT NULL varchar(16), `+` a 7–15 číslic, prvá nenulová |
| preferred_language | NOT NULL, CHECK sk/en, default en |
| created_at / updated_at | timestamptz, NOT NULL, updated >= created |

UNIQUE account_id zároveň poskytuje potrebný lookup index; nepridáva sa duplicitný index ani unikátnosť
telefónu. FK bráni osirelému profilu a automatickému vytváraniu účtov. RESTRICT zámerne bráni náhodnému
vymazaniu účtu pod profilom; anonymizáciu/retenciu treba neskôr navrhnúť s Booking snapshotmi.
Role/aktivitu overuje Identity application hranica, nejde o statický FK invariant.

Runtime má SELECT/INSERT a iba column UPDATE(first_name,last_name,phone_number,preferred_language,updated_at).
Nemá DELETE ani UPDATE id/account_id/created_at, DDL, TRUNCATE, Flyway históriu ani vlastníctvo schémy.
Migration účet vlastní nové objekty. V1–V4 sa nemenili; runtime Flyway ostáva vypnutý a Hibernate validate
teraz kontroluje aj Customer entitu. Existujúci lokálny Compose volume sa automaticky nemigroval.

## HTTP kontrakty

Všetky tri endpointy sú spoločné pre Bearer aj cookie klienta a vyžadujú CUSTOMER rolu.
ADMIN/DRIVER bez CUSTOMER nemajú implicitný prístup, ani administrátorské API na cudzí profil nevzniklo.
Účet s viacerými rolami vrátane CUSTOMER používa stále iba svoj profil.

| Endpoint | Vstup / výsledok |
|---|---|
| GET `/api/v1/customers/me` | 200 profil, alebo 404 bez vedľajšieho zápisu |
| POST `/api/v1/customers/me` | application/json firstName, lastName, phoneNumber; voliteľný preferredLanguage; 201 alebo idempotentné 200 |
| PATCH `/api/v1/customers/me` | application/json s podmnožinou tých istých štyroch profilových polí; 200 |

Odpoveď je DTO: customerId, accountId, firstName, lastName, phoneNumber, preferredLanguage, createdAt, updatedAt.
Žiadny email, password hash, credential, rola alebo session údaj. Všetky profilové odpovede majú no-store.
400 INVALID_REQUEST, 401 chýbajúca/neplatná session, 403 rola/CSRF, 404 CUSTOMER_NOT_FOUND,
415 UNSUPPORTED_MEDIA_TYPE, 503 CUSTOMERS_UNAVAILABLE. Chyby majú existujúci tvar status/code/message,
bez rejected values, SQL, kontaktov či stacktrace. Anonymnú mutáciu môže CSRF odmietnuť 403 ešte pred RBAC.

Mená sú povinné, najviac 100 znakov podľa Bean Validation, po stripovaní, bez control znakov;
neobmedzujú sa na ASCII mená. Telefón sa oreže, ale neprekladá z národného formátu: API vyžaduje uvedený
medzinárodný tvar. Regex validuje syntax, nepreukazuje existenciu/ownership čísla. Jazyk sk/en je case-sensitive.
POST pri chýbajúcom/null preferredLanguage používa en. PATCH vynechané pole zachová, explicitné null
odmietne; prázdny objekt je no-op. Použitý je natívny
[Jackson JsonSetter nulls](https://javadoc.io/static/com.fasterxml.jackson.core/jackson-annotations/2.21/com/fasterxml/jackson/annotation/JsonSetter.html).

Unknown body properties vrátane accountId/customerId/id/email/password/roles/active/createdAt/updatedAt
sa odmietnu 400 cez strict DTO, nie prekopírujú do entity. Query parametre neurčujú cieľ operácie:
aj `?accountId=...` stále pracuje iba s autentifikovaným vlastníkom. Cesty na ľubovoľné customer ID zostávajú denyAll.

Bearer používa už overenú session a existujúcu CSRF výnimku pre validovaný Bearer. Cookie mutácie vždy
vyžadujú natívny SPA CSRF header; Customers nemá novú CSRF výnimku. GET stačí auth cookie.
Authorization + access/refresh cookie ostáva 400 pred operáciou. CORS/cookie atribúty, refresh, reset a limity
Identity sa nemenia. Samostatný profilový write limiter sa teraz nepridáva; edge limity treba riešiť pred nasadením.

## Verejné rozhranie pre budúce Bookings

CustomerService poskytuje pre dôveryhodné interné volania:

- `exists(UUID accountId)`: existencia profilu, bez vytvárania a bez záruky aktivity.
- `isActive(UUID accountId)`: existencia + aktuálna Identity spôsobilosť CUSTOMER.
- `requireActiveCustomer(UUID accountId)`: vracia immutable BookingCustomerDetails
  s customerId, accountId, menom, priezviskom, telefónom a jazykovou preferenciou.

Pri chýbajúcom profile vyhadzuje CustomerException, pri nesplnenej Identity spôsobilosti IdentityException;
Customers HTTP vrstva ich mapuje na 404/403. Budúci volajúci ich musí zahrnúť do vlastného kontraktu.
Nejde o HTTP rozhranie na ľubovoľné UUID. Budúci Booking musí accountId odvodiť od oprávneného aktéra
a pri vytváraní znovu koordinovať autorizáciu/stav v transakcii; samotný eligibility read nie je rezervácia
ani záruka budúcej aktivity. Žiadna Booking entita/tabuľka/API sa nevytvorila.

DTO obsahuje oddelené hodnoty, nie JPA referenciu. Budúci Booking ich má uložiť do vlastného historického
snapshotu. Zmena profilu potom nesmie prepisovať uzavreté objednávky. Fakturačné snapshoty sa doplnia až
po návrhu billing/FO/PO údajov a požadovaných pravidiel; aktuálny Customer profil ich nepredstiera.

## Otvorené rozhodnutia a riziká

Pred Booking implementáciou určiť overovanie telefónu, minimálny kontakt pre objednávku, billing/FO/PO,
samostatný operational customer status, anonymizáciu/retenciu a snapshot schému. Aktuálne aktívny profil
znamená iba vyššie uvedenú Identity spôsobilosť, nie kontrolu dokladov alebo nárok na zľavu.
Pri súbežných úpravách rovnakého poľa chýba optimistic stale-form detekcia; budúci ETag zaviesť až s požiadavkou.
Kontaktné texty treba v budúcom UI vykresľovať ako text. Browser HTTPS/proxy a produkčné nasadenie sa netestovali.
Žiadna produkčná DB/služba, Android ani React sa v tejto etape nemenili.

## Overenie

`mvnw.cmd -B -ntp verify`: **BUILD SUCCESS; 231 testov, 0 failures, 0 errors, 0 skipped**.
Pôvodných 178 scenárov zostalo zachovaných: 22 Bootstrap, 39 Identity, 39 password reset,
31 refresh, 30 web auth a 17 konfigurácia/cookie policy. Migračné assertions a checksum fixture sú
rozšírené na V5; bezpečnostné scenáre sa neodstraňovali ani nepreskakovali.
Pribudlo 51 Customer integračných scenárov a 2 kontroly hraníc modulov.
Testcontainers používajú PostgreSQL 17.11, skutočný HTTP server a izolované migration/runtime účty.
Customer scenáre pokrývajú CRUD, validáciu, mass assignment, roly/vlastníctvo, súbehy, Bearer/cookie/CSRF,
JPA/JDBC rollback, V4→V5 upgrade, constraints/práva, Booking DTO izoláciu, logy a safe store chyby.
Testy hraníc modulov zakazujú Customer odkazy na interné Identity balíky a spätnú Identity závislosť.
Log je `backend/target/customers-verify.log`, surefire XML v `backend/target/surefire-reports/`.
Použitý Windows JVM socket-directory workaround je v [README](../../backend/README.md#windows-chyba-java-nio-loopback-socketu).

Read-only legacy štruktúra nebola zmenená, V1–V4 a štyri pôvodné architektonické dokumenty boli hashmi
overené ako nezmenené. Identity implementačný dokument ostal historickým reportom etáp 2A.
Testcontainers sa po teste odstránili, lokálny Compose volume ostal nezmenený; pred runtime štartom
treba explicitne spustiť Flyway migrate/validate vrátane V5. Git commit sa nevykonal.
Ďalší odporúčaný krok: samostatne potvrdiť Booking kontakt/snapshot kontrakt a otvorené produktové pravidlá.
Drivers ani Vehicles sa automaticky nezačínajú.
