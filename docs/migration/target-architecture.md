# TAXIDO V2 – cieľová architektúra

Dátum: 23. 10. 2026. **Stav: návrh na potvrdenie, bez implementácie.** Súvisiace dokumenty: [domény a životný cyklus](domain-modules.md), [migračný plán](implementation-roadmap.md).

## 1. Podklady a hranice istoty

Analyzovaná bola lokálna pracovná kópia, existujúci [technický audit](../../../TAXIDO/docs/technical-audit/README.md) a vybrané implementácie. Produkcia, DB obsah, oprávnenia, cron, zálohy ani externé služby neboli skúšané. Deployment snapshot nie je dôkazom aktuálneho nasadenia. Chýbajú runtime merania, produkčný manifest, sanitizované dáta a potvrdené produktové pravidlá. Zdroj PHP, Kotlin a úplný štruktúrny export sú dostupné; nový Java backend sa v auditovanom inventári nepreukázal.

**Potvrdené fakty a dôkazy** (identifikátory E sa používajú aj v ďalších dokumentoch):

| ID | Zistenie | Konkrétny podklad |
|---|---|---|
| E01 | Android overuje heslo cez SQL, vytvára objednávku cez JDBC a po začatí transakcie volá schema ensure | [DatabaseHelper.kt](../../../TAXIDO/app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt), riadky 5140, 5177–5210; overené čítaním |
| E02 | Vodičský accept zamyká objednávku, ale obsadenosť vodiča kontroluje COUNT bez spoločného zámku vodiča | [vodic.php](../../../TAXIDO/deployment/subdomains_20261001/driver/vodic.php), riadky 708–782; overené čítaním. Riziko dvoch rôznych objednávok je hypotéza vyžadujúca súbežný test |
| E03 | Kotlin má deväť stavov, neznámy pôvodný stav povoľuje; PHP príchod a dokončenie používajú iné prechody | [OrderTransition.kt](../../../TAXIDO/app/src/main/java/eu/taxido/taxido/OrderTransition.kt), riadky 4–23; [audit procesov](../../../TAXIDO/docs/technical-audit/analysis/05-business-flows.md), sekcie Prijatie a Stavové automaty |
| E04 | GoPay app-auth pri prázdnom kľúči neodmieta; tracking spracúva order_id bez identity/tokenu | [gopay_common.php](../../../TAXIDO/api/gopay_common.php), riadok 76; [public_tracking_snapshot.php](../../../TAXIDO/api/public_tracking_snapshot.php), riadky 19 a ďalej; [audit API](../../../TAXIDO/docs/technical-audit/analysis/03-backend-api-analysis.md) |
| E05 | Aktívna pricing vetva počíta km/minimum a DPH, dynamická vetva je za return | [pricing_engine.php](../../../TAXIDO/api/pricing_engine.php), riadky 1229–1397; [nález F13](../../../TAXIDO/docs/technical-audit/analysis/06-technical-findings-roadmap.md) |
| E06 | Export má 132 tabuliek, 47 FK, 12 triggerov; jazdy.id_objednavka nemá FK ani UNIQUE, objednavky nemajú FK na vodiča/auto | [audit DB](../../../TAXIDO/docs/technical-audit/analysis/02-database-analysis.md), [slovník](../../../TAXIDO/docs/technical-audit/analysis/09-database-dictionary.md). Export taxido_schema1.sql: jazdy od 2415, objednavky od 2749; priamo overené |
| E07 | Triggery dopĺňajú kontakty/fakturačné snapshoty, chránia cenu a agregujú pricing_events; existuje haversine_km a cleanup_matching | [definície triggerov a routines](../../../TAXIDO/docs/technical-audit/analysis/12-dump-triggers.md); spúšťanie cleanup schedulerom nepreukázané |
| E08 | Web vytvorí NOVA pred GoPay create; stops a waiting field sa nezhodujú s exportom | [audit procesov](../../../TAXIDO/docs/technical-audit/analysis/05-business-flows.md), [nálezy F10/F12](../../../TAXIDO/docs/technical-audit/analysis/06-technical-findings-roadmap.md); zdroje order_flow_common.php:321/393/443 a sposob_platby.php:29 v deployment/customer |
| E09 | Mobil nesie DB/SMTP konfiguráciu, OTP overuje klient a DEV USER obchádza heslo | [nálezy F01/F02](../../../TAXIDO/docs/technical-audit/analysis/06-technical-findings-roadmap.md), [mobilná analýza](../../../TAXIDO/docs/technical-audit/analysis/04-frontend-mobile-analysis.md); app/build.gradle.kts:47, MainApp.kt:2021/2081 |
| E10 | Testy sú prevažne ukážkové, emulátory a smoke skript môžu zapisovať do externých systémov | [overenie auditu](../../../TAXIDO/docs/technical-audit/analysis/14-verification.md), [F18](../../../TAXIDO/docs/technical-audit/analysis/06-technical-findings-roadmap.md) |

Export je mimo projektu: `C:/Users/Sebastián Šatan/Desktop/taxido_schema1.sql`, 212 664 bajtov, SHA-256 `9007c064d68d97bf10621f124f550d728fad3e058f56e43d61e31d161088510c`; hash a počty tabuliek/FK/triggerov znovu overené. Export neobsahuje produkčné riadky. Historický `struktura_databazy.txt` nie je cieľový databázový kontrakt.

## 2. Architektonické rozhodnutia

Všetko nižšie je **odporúčaný návrh**, nie opis implementácie.

| Rozhodnutie | Odôvodnenie a alternatíva |
|---|---|
| Jeden Spring Boot proces, jeden build a PostgreSQL; moduly podľa domény | Malý tím potrebuje lokálne ACID transakcie a jednoduché vydávanie. Mikroservisy, Kubernetes, broker ani distribuované transakcie teraz nemajú doložený prínos |
| Samostatná nová aplikácia popri legacy, postupný presun celých tokov | Prestavba PHP/JDBC po jednotlivých tabuľkách zachová viacerých writerov. Jednorazový rewrite všetkých funkcií má vysoké riziko parity. Odporúčaná kombinácia: nový monolit a postupný cutover uzavretých kohort |
| Backend je jediný vlastník pravidiel a prístupu k novej DB | Klient posiela zámer operácie, backend overí identitu, vlastníctvo, cenu a stav. Zmena React UI sama neopraví E01/E03/E09 |
| MVC a synchronizačné služby s @Transactional | Doménové zmeny v jednom procese nepotrebujú reaktívny stack. Routing, bankové volania a email nesmú držať DB zámky |
| JPA/Hibernate pre agregáty, JDBC pre cielené locking/GPS/bulk operácie | Použiť jeden datasource a spoločnú transakčnú konfiguráciu; pri miešaní JDBC a JPA explicitne riešiť flush/refresh. Nevytvárať generický repository framework |
| Priame volanie verejných application služieb medzi modulmi | Kritické invarianty sa commitnú spolu. Trvalý DB outbox pre email a provider požiadavky; obyčajný after-commit listener nestačí pri páde procesu |
| Oddelené stavy objednávky, platby a ponuky; bez druhého paralelného ride automatu | E03/E08 ukazujú nejednotné významy. Jeden stav Bookings určuje priebeh, Rides vlastní vykonávacie fakty a doklady |
| Polling v prvej verzii, WebSocket až pri nameranej potrebe | Polling je už známy klientom. Push neskôr len oznamuje zmenu; klient si načíta autorizovaný snapshot, stratený event nepoškodí konzistenciu |

## 3. Komponenty a hranice dôvery

```mermaid
flowchart TB
  Android[Android Kotlin / Compose] -->|HTTPS REST| Edge[Reverse proxy / TLS]
  Web[React / TypeScript / Vite] -->|HTTPS REST| Edge
  PHP[Prechodný PHP adaptér] -->|Overená používateľská identita| Edge
  Edge --> API[Spring Security + REST API]
  subgraph Monolit[Java 21 / Spring Boot modularny monolit]
    API --> Identity[Identity]
    API --> Profiles[Customers / Drivers / Fleet]
    API --> Booking[Bookings - koordinácia životného cyklu]
    Booking --> Dispatch
    Booking --> Pricing
    Booking --> Rides
    Booking --> Payments
    API --> Tracking
    Dispatch --> Tracking
    Worker[Outbox worker / plánované úlohy] --> Notifications
    Worker --> Payments
  end
  Monolit -->|JPA / JDBC| PG[(PostgreSQL)]
  Pricing --> Maps[Routing / geocoding provider]
  Payments --> PSP[GoPay / Fio adaptéry]
  Notifications --> Mail[SMTP]
  PSP -->|Callback cez TLS / overenie providera| Edge
  Legacy[Legacy PHP / starý Android] --> Maria[(Legacy MariaDB)]
```

PHP adaptér je iba dočasná možnosť: v migrovanom toku smie volať rovnaké API, nesmie zapisovať SQL. Nevytvára identitu iba z customer_id ani zo spoločného app kľúča. Legacy časť je samostatná hranica pre ešte neprepnuté toky; žiadny klient nemá prístup k PostgreSQL. Diagram nepredpokladá už existujúci adaptér.

## 4. Package štruktúra a závislosti

Navrhovaný samostatný adresár `backend/`, Maven Wrapper; nemení existujúci Android Gradle build. Jeden Maven modul je na začiatku dostatočný.

```text
backend/src/main/java/eu/taxido/backend/
  TaxidoApplication.java
  identity/   customers/   drivers/   fleet/
  bookings/  dispatch/    pricing/   rides/
  payments/  tracking/    notifications/
  configuration/
  shared/                         # len technické typy: Clock, chyby, correlation
  bookings/
    api/                          # controller a request/response DTO
    application/                  # use cases, verejná modulová fasáda, transakcie
    domain/                       # Booking, pravidlá prechodov
    repository/                   # konkrétne JPA repository
    infrastructure/               # iba ak vznikne konkrétny adaptér
backend/src/main/resources/db/migration/
backend/src/test/java/eu/taxido/backend/
```

Ukážka rozbaľuje `bookings/` zo zoznamu, nejde o druhý balík. Rovnaké podbalíky sa vytvárajú iba tam, kde majú obsah. Entity môžu mať JPA anotácie, bez duplicitného persistence modelu. Žiadne všeobecné BaseService, povinné interface ku každej triede ani CQRS/event sourcing.

Modul zapisuje len svoje tabuľky. Cudzí agregát odkazuje ID a číta cez fasádu, bez medzimodulových JPA kolekcií či prístupu k cudziemu repository. DB FK medzi modulmi sú prípustné. Bookings koordinuje transakciu; ostatné moduly nevolajú Bookings späť. Výsledky Payments spracuje use case v Bookings volaný outbox workerom. Architektonický test kontroluje cykly a zakázané repository importy. Spring Modulith je možná neskoršia pomôcka, nie podmienka prvej úlohy.

## 5. Technológie a bezpečnostná hranica

| Technológia | Použitie a rozhodnutie |
|---|---|
| Java 21 + Spring Boot 4.1.x | LTS jazykový základ podľa zadania; konkrétny stabilný patch pripnúť pri bootstrape. Java 21 je v podporovanom rozsahu podľa [oficiálnych požiadaviek Boot](https://docs.spring.io/spring-boot/system-requirements.html) |
| PostgreSQL + Flyway | Relačná integrita, transakcie a verzovaný model; presný podporovaný major/patch a Flyway PostgreSQL modul pripnúť a overiť spolu v prvej úlohe |
| PostGIS podmienene | Pri rádiusovom výbere taxíkov/zónach geography(Point,4326), metre a GiST. Aktivovať pri implementácii týchto dotazov; PostGIS nenahrádza cestný routing. Inak stačia validované súradnice |
| Spring Security | Serverové účty, heslá, sessions/tokeny, práva a vlastníctvo objektov; žiadne auth rozhodnutia z mobilného ID |
| REST + OpenAPI | `/api/v1`, DTO, Bean Validation, Problem Details; [springdoc kompatibilita](https://springdoc.org/) sa overí voči pripnutému Boot patchu, nie náhodnou verziou z Boot 3 príkladu |
| React + TypeScript + Vite; Kotlin + Compose | Klienti toho istého API; zachovať použiteľné obrazovky, navigáciu a mapové zobrazenie, presunúť pravidlá na server |
| Docker/Compose | Lokálny backend, DB a testovací mail; samostatné volumes a konfigurácia. V produkcii TLS proxy, neverejná DB, zálohovanie a riadený release |
| JUnit + Testcontainers | Testy stavov/ceny a integrácia s reálnym PostgreSQL; H2 nie je dôkaz rovnakého locking/constraint správania |

**Odporúčaný jednoduchý auth variant:** serverové náhodné opaque tokeny, ich hash a expirácia v Identity; web cez HttpOnly/Secure/SameSite cookie a CSRF token, Android cez bearer token uložený v Android Keystore podporovanom úložisku. Rotácia obnovovacieho tokenu, revokácia pri logout/zmene hesla, limity pokusov. Externý OIDC je rozumná alternatíva, ak tím už má prevádzkovaného poskytovateľa; potvrdiť pred implementáciou Identity. Spring Security sám nie je hotový issuer.

Backend vykonáva serverovú OTP verifikáciu, neprijíma DEV USER. Migrované bcrypt hashe sa použijú len po teste kompatibility vrátane $2y$; nekompatibilné účty prejdú resetom hesla. Žiadne plaintext heslá. Zjednotenie zákazníckeho/vodičského/interného účtu vyžaduje mapovanie, rovnaký email ešte neznamená rovnakú osobu.

Každá operácia kontroluje role aj vlastníctvo/fleet scope. CORS povoľuje konkrétne originy; cookie mutácie vyžadujú CSRF. API a background účty nemajú DDL práva. Fail-closed konfigurácia, žiadne DB/SMTP/provider secrets v APK alebo JS. Tracking len vlastnej/pridelenej objednávky; zdieľanie má náhodný odvolateľný expirovateľný token s minimálnym payloadom. Logy bez tokenov, hesiel, plných callback hlavičiek a bežného GPS payloadu.

## 6. Databázové rozhodnutia

**Jadro prvého kompletného toku:** Customer → Booking (adresy, zoradené stops a immutable quote snapshot) → priradený Driver + Vehicle → najviac jeden Ride → dokončenie a settlement/doklad. Booking má históriu prechodov, Dispatch ponuky; technické záznamy idempotencie/outboxu patria konkrétnemu use case. Nejde o úplný SQL model.

| Pôvodné dáta | Odporúčanie |
|---|---|
| zakaznik, vodic, auto, vodic_auto | Zachovať význam profilov a oprávnení; oddeliť prihlasovacie údaje, zosúladiť ID a časovú platnosť väzieb |
| objednavky + jazdy | Zachovať dve odlišné zodpovednosti, nepremeniť na synonymá. FK Ride→Booking a UNIQUE booking_id pre jednu jazdu; kandidátneho vodiča oddeliť od akceptovaného priradenia |
| order_offer, audit/log/cesta | Dispatch vlastní ponuky; Bookings históriu prechodov. Zlúčiť len preukázané duplicitné udalosti; zachovať pôvod a čas |
| cennik*, regiony, promo*, zakaznik_pausal | Preniesť overený aktívny režim, pravidlá spotreby a snapshoty. Paušál/promo odložiť z pilotu, ak je to produktovo prípustné |
| gps_logy, jazda_trasa, jazda_priebeh_full, polohové tabuľky | Navrhnúť latest-position a históriu trasy; neodstrániť zastávkové udalosti ako údajnú duplicitu GPS |
| gopay_*, ride_qr_payments, platba, zakaznik_payment_* a podobné názvy | Zachovať provider ID a finančnú históriu; mapovať autoritatívny význam po jednotlivých tokoch. Podobný názov nie je dôvod na slepé zlúčenie |
| faktura, doklady, invoice_dispatch_log | Zachovať čísla a historické snapshoty; doklady neprepočítať aktuálnym cenníkom/profilom. Rides obsahuje na začiatku podbalík billing |
| sessions, active_sessions, remember_tokens a alternatívy | Nové session záznamy; legacy sessions automaticky neimportovať |
| planovana_jazda, rezervacia_jazdy, rezervacie_vodic | Samostatné mapovanie rezervácie/plánovania; odložiť z prvého okamžitého toku |
| fleet*, reklamacie/chat, ext_bolt_*, gtfs_*, ML/dynamic | Zachovať v legacy/archíve podľa potreby; migrovať až s konkrétnym use case, neblokovať jadro. Fleet scope jadra sa neodkladá |

Constraints: NOT NULL zákazník objednávky, FK vodiča/vozidla a jazdy, UNIQUE provider payment ID v rámci providera, deduplikačný kľúč udalosti a idempotency scope. Driver/vehicle active assignment má unikátnosť podľa [pravidiel domény](domain-modules.md). Validovať súradnice, nezáporné sumy a známe stavy cez CHECK. Referenčná integrita zostáva aj v DB, obchodné pravidlá vlastní server. Namiesto kaskádového zmazania histórie použiť riadenú anonymizáciu po potvrdení retenčných pravidiel.

Prenos typov: unsigned → overený rozsah bigint; AUTO_INCREMENT → identity a nastavenie sekvencií po importe; tinyint flag → boolean; enum → text + CHECK; decimal → numeric/BigDecimal s explicitným zaokrúhľovaním a menou. Naivný DATETIME vyžaduje určenie pôvodného pásma vrátane nejednoznačných DST časov; cieľ Instant/timestamptz, plánovaná lokálna jazda navyše ZoneId. Collation/case-insensitive porovnávanie emailov musí mať stanovenú normalizáciu a kontrolu kolízií pred UNIQUE. MySQL ON DUPLICATE KEY, JSON funkcie, backticks, ON UPDATE timestamp, SIGNAL a DDL sa prepisujú cielene, neimportujú sa priamo.

Triggery E07 sa nesmú stratiť bez náhrady: kontaktné/fakturačné snapshoty → Bookings/Rides; zamknutie ceny → Bookings; pricing_events agregácia → Pricing podľa skutočného použitia; zachovanie fotografie → Drivers. cleanup_matching → idempotentný Dispatch job; haversine nie je cestná vzdialenosť. Presné numerické a snapshot regresie overiť na sanitizovaných prípadoch. DB má constraints, nie ďalší skrytý prechodový automat.

Flyway: nové `V1__...sql` pre minimálne jadro v prázdnej PG, potom malé dopredné verzované migrácie. Žiadny baseline import 132 legacy tabuliek ani upravovanie aplikovanej migrácie; `ddl-auto=validate`. Samostatný migračný účet, release vykoná migrácie pred aplikáciou. Expand/contract pri zmene kontraktu. Business dátový import bude samostatný opakovateľný nástroj s batch manifestom a legacy-ID mapou, nie boot-time SQL. Zatiaľ sa nevytvára ani nespúšťa.

Pred importom merať orphan referencie, duplicity Ride/Booking, email kolízie, nulové ID, invalidné sumy/stavy/čas a nesúlad stops/promo. Konflikty karantenizovať do reportu, nevymýšľať chýbajúce záznamy. Zachovať legacy ID aj pôvod systému v mapovaní s UNIQUE; rovnaké číslo v inom zdroji nie je rovnaká entita.

## 7. Prevádzka a praktické hranice škálovania

Najprv jeden aplikačný proces, connection pool a indexované dotazy. Outbox/job leasing musí fungovať aj pri druhom procese bez duplicitného efektu. Sledovať accept konflikty, expirované ponuky, oneskorenie polohy, outbox lag, PSP timeouty a DB latenciu. Correlation ID spojí request, audit a provider operáciu.

Pred produkciou zmerať špičku objednávok, online vodičov, GPS interval a polling; cieľové limity určí prevádzka, tu sa nevymýšľa kapacita pre celé Slovensko. Test obnovy DB, limitov a retry je podmienkou vydania. Pridávať cache, partitioning alebo WebSocket až podľa meraní. Viac krajín pripravujú mena, timezone a verzované pravidlá; zahraničné sadzby ani právo nie sú súčasťou tohto návrhu.
