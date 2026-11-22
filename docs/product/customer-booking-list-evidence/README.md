# I08 — Backend/HTTP evidencia

Dátum 26. 10. 2026, vetva `dev`, základ `27f8248`. [Presný kontrakt a bezpečnostné hranice](../customer-booking-list-api.md).

## Cielené overenie

Java 21, PostgreSQL 17.11 Testcontainers, skutočný Spring random-port HTTP a nová DB `taxido_i08_discovery_test`. `sh mvnw -B -ntp -Dtest=BookingListQueryTest,BookingListIntegrationTest test`: **BUILD SUCCESS, 52 testov, 0 failures/errors/skipped, 1:06 min**.

| Sada | Výsledok |
| --- | --- |
| BookingListQueryTest | 24 PASS |
| BookingListIntegrationTest | 28 PASS |

Po aktualizácii historickej RBAC assertion pre teraz implementovaný GET `/bookings` prešiel aj rozšírený cielený beh `-Dtest=IdentityIntegrationTest,BookingListQueryTest,BookingListIntegrationTest`: **96 PASS, 0 failures/errors/skipped, BUILD SUCCESS, 1:19 min**; IdentityIntegrationTest má 44 úspešných testov. Pri prvom úplnom behu to bola jediná nezhoda (pôvodne očakávané 403 namiesto nového 200); ostatných 1519 testov prešlo. Finálny opakovaný úplný verify bez filtra už prešiel celý.

Podstatné dôkazy: default/1/20/50 limit, 55 záznamov so zhodnými timestampmi na viacerých stránkach bez duplicít, ACTIVE/HISTORY a WAITING_PAYMENT politika, minimalizované DTO, účet bez profilu/prázdny list, cudzí cursor a odmietnutý owner parameter, revoked/disabled account a DRIVER/ADMIN, read-only/no mutations/no N+1, aktuálny DB stav namiesto historického receiptu.

503 scenár skutočne odobral runtime SELECT na Booking tabuľke v disposable DB, overil `BOOKINGS_UNAVAILABLE` a no-store bez SQL/hesiel/tokenov, a právo obnovil vo finally. Nie je to simulovaná úspešná DB odpoveď ani zásah do pracovnej DB. Historické COMPLETED/ABORTED/WAITING_PAYMENT fixtures vznikli pred V16/V17 a prešli reálnymi migráciami; žiadny trigger sa nevypol a existujúce testy sa neoslabili.

## Skutočný HTTP E2E

`isolatedRealHttpLoginsCookieAndBearerDiscoverOnlyTheirOwnCurrentBookings` — PASS:

1. CUSTOMER A sa skutočne prihlásil cez `/web/auth/login` s existujúcim CSRF bootstrapom.
2. ACTIVE prešiel cez dve deterministické stránky a HISTORY bol prázdny.
3. CUSTOMER B sa samostatne prihlásil do iného cookie jar a nedostal objednávky A.
4. Platný serverový prechod na CANCELLED sa prejavil v novom HISTORY čítaní.
5. Pôvodný SEARCHING create receipt zostal nezmenený a neurčoval list status.
6. Skutočný Bearer login cez `/auth/login` následne objavil iba vlastnú zostávajúcu aktívnu objednávku.

Marker sa zapisuje len po úspechu scenára do ignored `backend/target/i08-targeted/i08-http-e2e.txt`. Dáta, účty, telefón a tarifa sú explicitne syntetické. Routing je DISABLED a delivery vypnutý; bez plateného Google alebo pracovnej DB. Toto je backend HTTP E2E, žiadne I09 React UI sa nepridávalo.

## EXPLAIN/index

[Skutočný query plan](query-plan.txt), s redigovanými syntetickými UUID, zachováva plán a namerané časy/buffery. Prvá aj cursor ACTIVE stránka použili `Index Scan Backward using booking_owner_created_idx`, vlastnícky Index Cond a pri pokračovaní aj tuple keyset Index Cond; bez ďalšieho Sort. Test nepoužíva `enable_seqscan=off` ani inú planner nápovedu.

Ide o malý izolovaný dataset a výsledok nie je produkčná latencia/SLA. Existujúci index postačil; žiadna nová migrácia, index ani write permission. Pri riedkych ACTIVE nad veľkou históriou treba neskôr merať status selectivity a rows removed by filter.

## Úplná regresia

Úplný `sh mvnw -B -ntp verify` bez test filtra alebo skip flagov nad tým istým checkoutom v čerstvom anonymnom Linux target volume: **BUILD SUCCESS, 1520 testov, 0 failures/errors/skipped, 11:54 min**, JAR repackage PASS. Zahŕňa existujúce Booking, Dispatch, receipt integrity, revoke, least-privilege aj ostatné integračné sady. [Strojovo spočítané JUnit výsledky a hash JAR](verification.json).

Surové logy, JVM properties/dependency classpath, tokeny a DB bootstrap metadata sa necommitujú. Úplné JUnit reporty, query plan/HTTP marker a úspešný výsledný JAR zostávajú v ignored `backend/target/i08-verify-final`. Runner, anonymný volume aj vlastné Testcontainers DB boli po skončení odstránené; žiadny global prune či stop pracovných služieb.

## Zmenené súbory a rozsah

- `backend/src/main/java/eu/taxido/backend/bookings/api/BookingController.java` — jeden list endpoint a striktné query parametre.
- `backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java`, `BookingListItem.java`, `BookingListPage.java`, `BookingListQuery.java` — read-only owner hranica, kompaktné DTO a cursor.
- `backend/src/main/java/eu/taxido/backend/bookings/repository/BookingRepository.java` — parameterized bounded keyset query.
- `backend/src/main/java/eu/taxido/backend/configuration/SecurityConfiguration.java` — existujúca CUSTOMER ochrana aj pre presný GET list.
- `backend/src/test/java/eu/taxido/backend/BookingListQueryTest.java`, `BookingListIntegrationTest.java` — nové cielené unit/PostgreSQL/HTTP assertions.
- `backend/src/test/java/eu/taxido/backend/IdentityIntegrationTest.java` — pôvodný CUSTOMER zákaz GET `/bookings` nahradený novým 200/empty/no-store kontraktom; ostatné pôvodné privilegované zákazy zachované.
- `docs/product/customer-booking-list-api.md`, táto evidencia, `docs/product/frontend-mvp-roadmap.md`, `docs/product/frontend-api-gap-analysis.md`, `backend/README.md` — kontrakt a výsledky.

Historické migrácie a reporty zostali zachované; UI sa nemenilo. Žiadny nový dispatch, GPS alebo platobný systém, žiadne Google Maps/Routes zmeny a žiadny automatický OSRM/MapLibre fallback. Nevznikol worktree ani PR a nebol spustený GitHub Actions workflow. Otvorené zostávajú I09 frontend a produkčné meranie pri reálnych objemoch; globálny snapshot medzi HTTP stránkami sa nezaručuje.
