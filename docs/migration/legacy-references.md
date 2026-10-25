# Legacy referencie migračnej dokumentácie

Dátum presunu: 23. 10. 2026.

**Hlavný projekt:** `C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0`.
**Legacy referencia iba na čítanie:** `C:/Users/Sebastián Šatan/source/repos/TAXIDO`.

Tri návrhové dokumenty boli prenesené so zachovaným technickým obsahom. Zmenili sa iba overené lokálne Markdown odkazy smerujúce na pôvodné zdroje a audit. Vzájomné odkazy medzi tromi dokumentmi zostali lokálne.

Relatívny prefix `../../../TAXIDO/` smeruje z docs/migration/ do susedného legacy projektu. Tieto podklady nie sú súčasťou nového repozitára; ich odkazy fungujú pri zachovaní uvedeného rozloženia priečinkov. Legacy zdroje, audit ani databázový export sa nekopírovali. Pri samostatnom checkout nového projektu budú legacy referencie vyžadovať osobitné sprístupnenie pôvodných podkladov.

Názvy TAXIDO V2 a pôvodný dátum v prenesených dokumentoch ostali ako historický kontext architektonického návrhu. Opis pôvodnej pracovnej kópie a jej Git stavu sa vzťahuje na legacy, nie na nový samostatný repozitár TAXIDO1.0. Cesty app/, api/, deployment/, tools/ a názvy starých SQL súborov v dôkazoch označujú legacy; navrhované backend/, web/ a mobile/ patria novému projektu.

## Overené odkazy mimo nového repozitára

| Cieľ | Dokumenty | Stav pri presune |
|---|---|---|
| [api/gopay_common.php](../../../TAXIDO/api/gopay_common.php) | target-architecture.md | Existuje; odkaz presmerovaný do legacy |
| [api/pricing_engine.php](../../../TAXIDO/api/pricing_engine.php) | target-architecture.md | Existuje; odkaz presmerovaný do legacy |
| [api/public_tracking_snapshot.php](../../../TAXIDO/api/public_tracking_snapshot.php) | target-architecture.md | Existuje; odkaz presmerovaný do legacy |
| [app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt](../../../TAXIDO/app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt) | target-architecture.md | Existuje; odkaz presmerovaný do legacy |
| [app/src/main/java/eu/taxido/taxido/OrderTransition.kt](../../../TAXIDO/app/src/main/java/eu/taxido/taxido/OrderTransition.kt) | target-architecture.md | Existuje; odkaz presmerovaný do legacy |
| [deployment/subdomains_20261001/driver/vodic.php](../../../TAXIDO/deployment/subdomains_20261001/driver/vodic.php) | target-architecture.md | Existuje; odkaz presmerovaný do legacy |
| [docs/technical-audit/analysis/02-database-analysis.md](../../../TAXIDO/docs/technical-audit/analysis/02-database-analysis.md) | target-architecture.md | Existuje; odkaz presmerovaný do legacy |
| [docs/technical-audit/analysis/03-backend-api-analysis.md](../../../TAXIDO/docs/technical-audit/analysis/03-backend-api-analysis.md) | target-architecture.md | Existuje; odkaz presmerovaný do legacy |
| [docs/technical-audit/analysis/04-frontend-mobile-analysis.md](../../../TAXIDO/docs/technical-audit/analysis/04-frontend-mobile-analysis.md) | target-architecture.md | Existuje; odkaz presmerovaný do legacy |
| [docs/technical-audit/analysis/05-business-flows.md](../../../TAXIDO/docs/technical-audit/analysis/05-business-flows.md) | target-architecture.md | Existuje; odkaz presmerovaný do legacy |
| [docs/technical-audit/analysis/06-technical-findings-roadmap.md](../../../TAXIDO/docs/technical-audit/analysis/06-technical-findings-roadmap.md) | target-architecture.md | Existuje; odkaz presmerovaný do legacy |
| [docs/technical-audit/analysis/09-database-dictionary.md](../../../TAXIDO/docs/technical-audit/analysis/09-database-dictionary.md) | target-architecture.md | Existuje; odkaz presmerovaný do legacy |
| [docs/technical-audit/analysis/11-screen-route-catalog.md](../../../TAXIDO/docs/technical-audit/analysis/11-screen-route-catalog.md) | implementation-roadmap.md | Existuje; odkaz presmerovaný do legacy |
| [docs/technical-audit/analysis/12-dump-triggers.md](../../../TAXIDO/docs/technical-audit/analysis/12-dump-triggers.md) | target-architecture.md | Existuje; odkaz presmerovaný do legacy |
| [docs/technical-audit/analysis/14-verification.md](../../../TAXIDO/docs/technical-audit/analysis/14-verification.md) | target-architecture.md | Existuje; odkaz presmerovaný do legacy |
| [docs/technical-audit/README.md](../../../TAXIDO/docs/technical-audit/README.md) | target-architecture.md | Existuje; odkaz presmerovaný do legacy |
| [docs/web-app-order-flow-parity.md](../../../TAXIDO/docs/web-app-order-flow-parity.md) | implementation-roadmap.md | Existuje; odkaz presmerovaný do legacy |

## Ďalšie externé referencie

- Štruktúrny export uvedený v architektúre: `C:/Users/Sebastián Šatan/Desktop/taxido_schema1.sql`. Nie je súčasťou ani jedného prenášaného adresára; nekopíroval sa. Stav pri presune: súbor existuje.
- HTTPS odkazy na dokumentáciu Spring Boot, springdoc a PostgreSQL zostali zachované. Tento presun kontroluje lokálne ciele; dostupnosť webových stránok sa opätovne netestovala.

## Integrita pôvodných dokumentov

| Súbor v legacy | SHA-256 pred presunom |
|---|---|
| target-architecture.md | 0FC5C2164B84D8D92515CB661E74189FCD1C0302580FFF88FCAFCD7F87011962 |
| domain-modules.md | D0F32AEBE5358EFBFCE508C34202005F9B9A7D4BA81B916F0994C492CBB0BDD7 |
| implementation-roadmap.md | 29C445DEB718F1B2488C2665EDFB3D5920361478CBE89D020AFEB85C723A8A1E |

Po presune sa porovnali hashe troch pôvodných dokumentov aj všetkých odkazovaných lokálnych súborov, ktoré sa pri kontrole čítali. V legacy sa nevykonal žiadny zápis. Technický obsah troch nových dokumentov sa porovnáva s originálom po odhliadnutí od cieľov Markdown odkazov.
