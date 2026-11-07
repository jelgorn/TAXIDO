# Dokumentácia TAXIDO

| Pole | Hodnota |
|---|---|
| type | INDEX |
| status | CURRENT |
| owner | Maintainer repozitára |
| scope | Navigácia a register autority dokumentácie TAXIDO 1.0 |
| sources | [Zdrojový strom](../), [workflow](development/workflow.md), [governance](GOVERNANCE.md) |
| checked_at | 2026-11-07 |
| checked_ref | 1e1e64ed5bcf5fdd4039770bedb703801e4fb52a + WIP TAXIDO-GPS-SIM-01/02 a DRV-LOCATION-UX-01; historické overenia zachovávajú vlastnú revíziu |

Toto je kanonický vstup do dokumentácie. [STATUS](STATUS.md) vlastní výsledky overení a readiness gates;
[FEATURE_MATRIX](FEATURE_MATRIX.md) vlastní rozsah schopností a navigáciu cez stacky;
[GOVERNANCE](GOVERNANCE.md) vlastní pravidlá údržby. Žiadny z týchto dokumentov nenahrádza kód,
migrácie alebo schválené produktové rozhodnutie.

Register ADR: [ADR-001 — jednotná shift poloha](architecture/adr-001-driver-shift-location.md),
DRAFT pre Driver Android privacy/lifecycle hranice; stav ADR nie je schválenie aktivácie alebo release.

`checked_ref` označuje staticky preskúmaný commit, nie úspešný test celého pracovného stromu.
Pred DOC-02 existuje rozpracovaný Driver Android a zmenené inštrukcie; podrobnosti a hranice sú v STATUS.
Roly nižšie určujú zodpovednosť za údržbu. Menovité priradenie maintainerov zostáva NEEDS_REVIEW.

## Register autority podľa domény

CURRENT pri zdroji znamená autoritu v uvedenom rozsahu, nie produkčnú pripravenosť.
NEEDS_REVIEW označuje nejasnú alebo zastaranú textovú autoritu. Súvisiace dokumenty sú vysvetlenia
alebo historické podklady; ich pripojenie do indexu im neudeľuje nové schválenie.

| Doména | Kanonický existujúci zdroj | Rozsah autority | Maintainer rola | Istota / stav a súvisiace referencie |
|---|---|---|---|---|
| Systémová architektúra | [Prehľad súčasnej architektúry](architecture/overview.md) | Kontext C4 L1, kontajnery C4 L2, komunikačné a dátové hranice; bez náhrady API/DDL alebo aktivačnej matice | Architekt; vlastníci komponentov | CURRENT pre staticky skontrolovaný baseline; Driver WIP a nepotvrdené deployment/provider cesty sú explicitne oddelené. Overenie a readiness naďalej vlastní STATUS. |
| Produkt a business požiadavky | [Android-first rozhodnutie](product/mobile-product-architecture.md), [design smer](design/README.md) | Zaznamenané produktové hranice a rozhodnutia; žiadne schválenie nového API | Produktový vlastník | NEEDS_REVIEW pre celkový aktuálny backlog: dokumenty miešajú checkpointy. [Frontend roadmap](product/frontend-mvp-roadmap.md) je plán; [matica](FEATURE_MATRIX.md) mapuje dnešnú implementáciu. |
| Databáza | [Flyway migrácie](../backend/src/main/resources/db/migration), [bootstrap rolí](../backend/docker/postgres/bootstrap.sql); [konceptuálny dátový model a ERD](architecture/data-model.md) | SQL vlastní fyzickú schému, constraints, triggery a oprávnenia; data-model vlastní konceptuálne vysvetlenie vzťahov a dátového vlastníctva | Backend/DB maintainer | CURRENT, V1–V30 v checked_ref; živá schéma nebola kontrolovaná, stav nasadenej DB UNKNOWN. [DB runbook](../backend/README.md) obsahuje aj staršie etapy. |
| Backend a API | [Vnútorná architektúra backendu](architecture/backend.md); [Java moduly](../backend/src/main/java/eu/taxido/backend), [backend testy](../backend/src/test/java/eu/taxido/backend) | backend.md vlastní vnútornú architektúru; kód vlastní controllery, DTO, validáciu a application/domain pravidlá | Backend maintainer | CURRENT zdroje; CI výsledok v STATUS. OpenAPI súbor/generátor nebol nájdený. [ModuleBoundaryTest](../backend/src/test/java/eu/taxido/backend/ModuleBoundaryTest.java) overuje vybrané hranice. |
| Next.js web | [Architektúra Next.js webu](architecture/web.md); [Web zdroje](../web/src), [konfigurácia](../web/next.config.ts), [package/commands](../web/package.json) | web.md vlastní vnútornú web architektúru; kód vlastní App Router klienta, proxy cesty a režimy | Web maintainer | CURRENT kód; [web README](../web/README.md) NEEDS_REVIEW pre zmiešané historické tvrdenia. [Next integrácia](development/web-next-auth-integration.md), [novší ride tok](architecture/web-customer-full-ride-e2e.md). |
| Customer Android | [Architektúra Customer Android](architecture/customer-android.md), [samostatný projekt](../mobile/customer-android), [Gradle konfigurácia](../mobile/customer-android/app/build.gradle.kts) | customer-android.md vlastní vnútornú architektúru APK; kód vlastní klientské toky a konfiguráciu | Customer Android maintainer | CURRENT pre staticky skontrolovaný baseline; aktuálne device overenie NOT_RUN. [Foundation](product/android-customer-foundation.md), [booking](product/android-customer-booking.md) a [tracking core](product/i26-customer-tracking-core.md) zachytávajú tematické checkpointy. |
| Driver Android | [Samostatný projekt](../mobile/driver-android), [Gradle konfigurácia](../mobile/driver-android/app/build.gradle.kts) | Driver APK a natívni owners pre session, GPS, push a navigáciu | Driver Android maintainer | NEEDS_REVIEW pre aktuálnu prezentáciu: rozsiahly necommitnutý WIP. [Operations](product/android-driver-operations.md), [ride](product/android-driver-active-ride.md), [mapa presunu ciest](product/android-app-directory-migration.md). Untracked Driver README nie je baseline autorita. |
| Autentifikácia a autorizácia | [Identity](../backend/src/main/java/eu/taxido/backend/identity), [security konfigurácia](../backend/src/main/java/eu/taxido/backend/configuration/SecurityConfiguration.java) | Session, cookie/CSRF, bearer, roly a prístup; ownership kontroluje aj príslušná application služba | Backend maintainer; vlastníci klientov | CURRENT kód. [Web HTTPS hranica](development/web-next-https-deployment-gate.md), [Customer auth](product/android-customer-authentication.md), [Driver auth](product/android-authentication.md). Live OIDC je samostatný gate. |
| Booking lifecycle | [Bookings](../backend/src/main/java/eu/taxido/backend/bookings), [dispatch služby](../backend/src/main/java/eu/taxido/backend/dispatch/application) a [migrácie](../backend/src/main/resources/db/migration) | Stavové prechody, vlastníctvo, idempotency, capacity a recovery | Backend maintainer; vlastníci klientov | CURRENT implementácia. [Starší state machine](migration/booking-state-machine.md) je čiastkový historický opis; [web lifecycle](architecture/web-booking-lifecycle.md), [Customer ride](product/android-customer-ride-status.md), [T3](FEATURE_MATRIX.md#t3). |
| Automatický dispatch | [Orchestrátor](../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchOrchestrator.java), [discovery eligibility](../backend/src/main/java/eu/taxido/backend/bookings/repository/BookingRepository.java) | Automatická koordinácia a eligibility podľa dnešných služieb/SQL | Backend/dispatch maintainer | CURRENT zdroj; aktivácia v [matici](FEATURE_MATRIX.md). [AD03 opis](product/automatic-dispatch-orchestration.md) NEEDS_REVIEW pre staré CASH-only tvrdenie; spresnenie v [novšom toku](architecture/web-customer-full-ride-e2e.md). |
| Platby | [Payments modul](../backend/src/main/java/eu/taxido/backend/payments), [intent lifecycle](architecture/web-payment-intent-lifecycle.md) | Interné demo platby, intent pred CARD bookingom, audit a recovery | Backend/payments maintainer; Web maintainer | CURRENT referencia v demo rozsahu; podpora a aktivácia v [matici](FEATURE_MATRIX.md). [Pôvodný demo záznam](architecture/web-demo-payment-system.md) má nahradené pravidlo CARD creation. |
| Zárobky vodiča | [Earnings kontrakt](architecture/backend.md#17-taxido-earn-01-interný-demo-ledger-vodiča), [Earnings modul](../backend/src/main/java/eu/taxido/backend/earnings), [V31](../backend/src/main/resources/db/migration/V31__driver_demo_earnings_ledger.sql) | Nemenný interný DEMO ledger, provízia a owner read API; bez payouts | Backend/payments maintainer | EARN-01; default OFF, explicitná syntetická policy len v izolovanom DEMO/UAT. Overenie v [STATUS](STATUS.md#earn01); Android integrácia zostáva samostatná. |
| Tracking a navigácia | [Ride location služba](../backend/src/main/java/eu/taxido/backend/dispatch/application/RideLocationService.java), [API/privacy](product/i26-backend-contract.md), [navigation boundary](product/navigation-provider-boundary.md) | Autorizovaná poloha jazdy a oddelená hranica natívnej navigácie | Backend maintainer; obaja Android maintainers; Web maintainer | CURRENT zdroje; aktivácia v [matici](FEATURE_MATRIX.md), overenie v [STATUS](STATUS.md). [Customer core](product/i26-customer-tracking-core.md), [Driver UAT](product/drv-i26-02-active-ride-activation.md), [web mapa](architecture/web-active-driver-map.md). |
| Infraštruktúra a deployment | [Compose](../backend/compose.yaml), [backend config](../backend/src/main/resources/application.yaml), [staging zdroje](../ops/staging), [Next HTTPS runbook](development/web-next-https-deployment-gate.md) | Verzionovaná lokálna konfigurácia, preflight a deployment návrh | Prevádzkový maintainer | CURRENT zdroje, nasadenie UNKNOWN. [D2 runbook](product/d2-staging-architecture.md) NEEDS_REVIEW pre backend V26 predpoklady; [live gates](product/d2-live-validation.md) nenahrádzajú schválenie prevádzky. |
| Architektonické rozhodnutia | [Pravidlá ADR](GOVERNANCE.md#adr); existujúce tematické rozhodnutia vyššie | Lifecycle rozhodnutí; nie nový register historicky schválených ADR | Architekt; vlastník príslušnej domény | NEEDS_REVIEW: formálny ADR register zatiaľ chýba; konceptuálny ERD vlastní [data-model](architecture/data-model.md), C4 context/container prehľad [overview](architecture/overview.md). [Pôvodná cieľová architektúra](migration/target-architecture.md) je návrh z 23. 10., nie dnešná architektúra. |
| Testovanie a overenie | [Backend CI](../.github/workflows/backend-ci.yml), [Frontend CI](../.github/workflows/frontend-ci.yml), [testy webu](../web/tests), testy oboch APK v ich projektoch | YAML určuje vykonávané kontroly; konkrétny beh určuje výsledok | Maintainer repozitára; vlastníci komponentov | CURRENT konfigurácia, výsledky iba v [STATUS](STATUS.md#overenie). [Git workflow](development/workflow.md) je autorita vetiev/CI; browser/device suite nie je súčasťou každého CI behu. |
| Historická evidencia | [Migration záznamy](migration), [produktové checkpointy a evidencia](product), [design evidencia](design) | Pôvodný rozsah, dátum a provenance konkrétneho checkpointu | Autor/vlastník checkpointu; maintainer príslušnej domény | HISTORICAL ako dôkaz minulého behu; nie všetky súbory v týchto adresároch sú historické referencie. [Legacy hranice](migration/legacy-references.md), [legacy web testy](../web/docs/legacy-test-inventory.md). |

## Ako nájsť odpoveď

- „Čo je implementované a kde?“ → [FEATURE_MATRIX](FEATURE_MATRIX.md), potom konkrétne zdroje a testy.
- „Čo bolo naozaj overené?“ → [STATUS](STATUS.md), konkrétny beh, testovaná revízia a prostredie.
- „Prečo bolo rozhodnutie prijaté?“ → príslušné produktové/architektonické rozhodnutie; pri chýbajúcej autorite NEEDS_REVIEW.
- „Ako to spustiť?“ → [backend README](../backend/README.md), [web README](../web/README.md), [Customer foundation](product/android-customer-foundation.md), [Driver operations](product/android-driver-operations.md); rešpektovať ich uvedené checkpointy a limity.
- „Ako dokumentáciu meniť?“ → [GOVERNANCE](GOVERNANCE.md). Inštrukcie agenta zostávajú v [root AGENTS](../AGENTS.md) a [web AGENTS](../web/AGENTS.md).

## Údržba indexu

Maintainer aktualizuje tento register pri zmene autority, vlastníka alebo kanonickej cesty.
Nepripája sem výsledok každej úlohy ani kópie API, feature statusov alebo testových počtov.
Existujúce názvy a cesty sa menia až po kontrole jedinečného obsahu a vstupných odkazov.
Nevyriešené konflikty a ďalšie etapy sú evidované v [STATUS](STATUS.md#dlh).
