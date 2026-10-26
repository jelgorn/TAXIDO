# I13 — lokálna verifikačná evidencia

Dátum: 2026-10-26. Základ: `dev` / `1a7edc3`.

- Cielený Linux Maven beh: **BUILD SUCCESS**, 57 testov, 0 failures/errors/skipped.
  `AdminDispatchReadIntegrationTest`: 43; `DispatchReadQueryTest`: 1;
  nezmenený `ModuleBoundaryTest`: 13. Príkaz:
  `sh mvnw -B -ntp -Dtest=AdminDispatchReadIntegrationTest,DispatchReadQueryTest,ModuleBoundaryTest test`.
- [Skutočný HTTP scenár](http-e2e.txt): izolovaný Testcontainers PostgreSQL,
  syntetický Identity/session setup, ostatné produktové kroky cez HTTP a lokálny OSRM stub.
  Pred/po GET sa porovnávajú business tabuľky; po OFFLINE ďalší read kandidáta nevráti,
  trusted offer zlyhá a nevznikne offer ani rezervácia.
- [Úplné EXPLAIN ANALYZE/BUFFERS plány](query-plans.txt) pre presné SQL a runtime rolu.
  409 Bookingov, 3009 driver/vehicle/assignment dvojíc, 8 skutočných ACTIVE rezervácií.
  Queue first/cursor: **0.210 / 0.204 ms**, obe používajú `booking_searching_idx`.
  Candidates first/cursor: **7.497 / 5.317 ms**, obe používajú existujúce
  `dispatch_capacity_active_driver_idx` a `dispatch_capacity_active_vehicle_idx` cez anti joins.
  Planner na tomto malom datasete volí sekvenčné skeny časti driver/vehicle/assignment
  a top-N sort; do JVM sa vracia iba limit+1. Nejde o produkčné SLA ani dôkaz bounded DB práce
  pre ľubovoľný počet zdrojových riadkov. Nový index nemá nameraný dôvod.
- Migrácie/grants: **žiadne nové**, V1–V22 bez zmeny; runtime zostáva `taxido_app`.

Úplný Linux `sh mvnw -B -ntp verify`: **BUILD SUCCESS**, **1602 testov**, 0 failures,
0 errors, 0 skipped; čas **13:36 min**. Spring Boot **4.1.2 repackage SUCCESS**;
JAR má BOOT-INF/classes aj BOOT-INF/lib. [Súhrn všetkých 41 sád a SHA-256 JAR](verification.txt).
Nová HTTP sada znovu prešla v tomto celom behu (43 testov).
Prešli Driver onboarding/presence, Fleet, Booking lifecycle/list/integrity, Dispatch offers/acceptance,
ARRIVE/START/COMPLETE, ADMIN recovery/abort, kapacitné a least-privilege regresie.
Lokálne necommitované logy, Surefire reporty a JAR sú v ignored `backend/target/i13-linux-verify*`.

[Kontrakt a obmedzenia](../admin-dispatch-read-model.md).

[Úplný zoznam zmenených súborov](changed-files.md).
