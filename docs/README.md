# Dokumentácia TAXIDO

| Pole | Hodnota |
|---|---|
| type | INDEX |
| checked_ref_data_design_01 | 2026-11-30 · `main` / `97423d246ea5cee2f4799a531e73af09588477a8` + zachovaný STATUS WIP. [Data governance návrh](audits/DATA-DESIGN-01.md), DRAFT; nemení implementáciu/aktiváciu. |
| status | CURRENT |
| owner | Maintainer repozitára |
| scope | Navigácia a register autority dokumentácie TAXIDO 1.0 |
| sources | [Zdrojový strom](../), [workflow](development/workflow.md), [governance](GOVERNANCE.md) |
| checked_at | 2026-11-26; DEMO-01 iba dokumentačné rozhodnutia, bez nového aplikačného PASS |
| checked_ref_demo01 | `dev` / `922305777777205a7f04eee7b667a8019c778ad7` + zachovaný WIP + dokumentácia DEMO-01; aktuálna identita a statický scope v STATUS#demo-01; nasledujúce referencie zachovávajú predchádzajúci scope |
| checked_ref_demo_rc01 | 2026-11-28 · `dev` / `922305777777205a7f04eee7b667a8019c778ad7` + lokálny V45 WIP. [Release candidate overenie](STATUS.md#demo-rc-01). |
| checked_ref | 922305777777205a7f04eee7b667a8019c778ad7 + AUTH-UX-01 WIP; aktuálna source identity a overenia v STATUS#auth-ux-01. Predchádzajúca referencia: 8a6a3cd8bcb59d34c8daef37125be57b137a530a + P6 documentation WIP; statická kontrola, bez nového aplikačného/live behu. Historické sekcie zachovávajú vlastnú revíziu. |
| checked_scope | AUTH-UX-01: Identity V42, Customer verification/recovery a web fallback; konfigurácia a overenie v STATUS#auth-ux-01. Predchádzajúci scope: CLEANUP-15: statická klasifikácia commitnutých P1–P5 a Full-App zdrojov; historické výsledky sú oddelené v STATUS. Predchádzajúce rozsahy: CLEANUP-01 (2026-11-20): iba verzionovaná postupnosť V1–V41 a tracked/WIP klasifikácia Driver README; staticky na dev a2ae5bedab202ef796ad073d95ada4e3cacdb981 + zachovaný WIP, bez nového aplikačného PASS. |

Toto je kanonický vstup do dokumentácie. [STATUS](STATUS.md) vlastní výsledky overení a readiness gates;
[FEATURE_MATRIX](FEATURE_MATRIX.md) vlastní rozsah schopností a navigáciu cez stacky;
[GOVERNANCE](GOVERNANCE.md) vlastní pravidlá údržby. Žiadny z týchto dokumentov nenahrádza kód,
migrácie alebo schválené produktové rozhodnutie.

Register ADR: [ADR-001 — jednotná shift poloha](architecture/adr-001-driver-shift-location.md),
DRAFT pre Driver Android privacy/lifecycle hranice; stav ADR nie je schválenie aktivácie alebo release.

[ADR-002 — lokálny Google mapový náhľad vodiča](architecture/adr-002-driver-demo-map.md), DRAFT.
[ADR-003 — povinný PostGIS a automatický dispatch](architecture/adr-003-postgis-automatic-dispatch.md), ACCEPTED.
[ADR-004 — CARD-only a durable GoPay](architecture/adr-004-card-only-gopay.md), ACCEPTED; aktivácia OFF.
[ADR-005 — transakčné realtime udalosti](architecture/adr-005-transactional-realtime.md), DRAFT. Zber a SSE OFF.
[ADR-006 — Google Routes a Matrix](architecture/adr-006-google-routing.md), ACCEPTED. Aktivácia OFF.
[Google Places v EEA — analýza súladu](architecture/google-places-eea-compliance.md), NEEDS_REVIEW.
[Mobilná kvalita interakcií](architecture/mobile-experience-quality.md), NEEDS_REVIEW.

`checked_ref` označuje staticky preskúmaný commit, nie úspešný test celého pracovného stromu.
Pôvodné DOC-02 WIP tvrdenia sú historické. P1–P5 a Full-App sú lokálne commitnuté; zostáva P6 dokumentačný WIP. [Aktuálny scope a gates](STATUS.md#cleanup-15).
Roly nižšie určujú zodpovednosť za údržbu. Menovité priradenie maintainerov zostáva NEEDS_REVIEW.

AUTH-UX-01 (2026-11-25) dopĺňa Identity V42 a Customer auth/recovery flow; [kontrakt a konfigurácia](product/android-customer-authentication.md), [overenie a otvorené gates](STATUS.md#auth-ux-01). Predchádzajúce meta a V41 checkpointy vyššie zachovávajú historickú provenance.

## Register autority podľa domény

CURRENT pri zdroji znamená autoritu v uvedenom rozsahu, nie produkčnú pripravenosť.
NEEDS_REVIEW označuje nejasnú alebo zastaranú textovú autoritu. Súvisiace dokumenty sú vysvetlenia
alebo historické podklady; ich pripojenie do indexu im neudeľuje nové schválenie.

| Doména | Kanonický existujúci zdroj | Rozsah autority | Maintainer rola | Istota / stav a súvisiace referencie |
|---|---|---|---|---|
| Systémová architektúra | [Prehľad súčasnej architektúry](architecture/overview.md) | Kontext C4 L1, kontajnery C4 L2, komunikačné a dátové hranice; bez náhrady API/DDL alebo aktivačnej matice | Architekt; vlastníci komponentov | CURRENT pre staticky skontrolovaný baseline; commitnutý Driver P4 a nepotvrdené deployment/provider cesty sú explicitne oddelené. Overenie a readiness naďalej vlastní STATUS. |
| Produkt a business požiadavky | [Android-first rozhodnutie](product/mobile-product-architecture.md), [design smer](design/README.md) | Zaznamenané produktové hranice a rozhodnutia; žiadne schválenie nového API | Produktový vlastník | NEEDS_REVIEW pre celkový aktuálny backlog: dokumenty miešajú checkpointy. [Frontend roadmap](product/frontend-mvp-roadmap.md) je plán; [matica](FEATURE_MATRIX.md) mapuje dnešnú implementáciu. |
| Farebná identita webu | [WEB-COLOR-01](branding/web-color.md) | Značková a sémantická paleta Next.js webu, rozmery existujúcich variantov a farebná špecifikácia mapy | Design System a Web maintainers | CURRENT pre web. [Register konzistencie UI](branding/web-ui-consistency.md). [Pôvodný Brand Kit v3](branding/BRAND_RULES.md) a jeho [integrácia](branding/INTEGRATION.md) majú historickú provenance. |
| Interné Android demo — DEMO-01 | [Existujúca produktová autorita, schválený demo baseline](product/mobile-product-architecture.md#demo-01) | Výslovne schválený CARD-only/GoPay Sandbox scope, register DEC-01 až DEC-09 a hranice otvorených rozhodnutí; bez implementačnej/prevádzkovej autority | Produktový vlastník; Android/Backend maintainers | CURRENT pre schválené časti; DEMO-01 PARTIAL / AC-01_OPEN. [DEMO-PLAN-01](product/DEMO-PLAN-01.md) je akceptovaný realizačný smer; [STATUS](STATUS.md#demo-01) vlastní gates, [FEATURE_MATRIX](FEATURE_MATRIX.md#android-demo-baseline) implementáciu/aktiváciu. |
| Databáza | [Flyway migrácie](../backend/src/main/resources/db/migration), [bootstrap rolí](../backend/docker/postgres/bootstrap.sql), [staging upgrade a restore](operations/staging-database.md), [konceptuálny dátový model a ERD](architecture/data-model.md) | SQL vlastní fyzickú schému, constraints, triggery a oprávnenia. Runbook vlastní staging údržbu a obnovu. | Backend/DB maintainer | Kandidát V1–V63, povinný [PostGIS](../backend/README.md#postgis-only). [Lokálne overenie](STATUS.md#data-fix-03i) a [V63 cutover](operations/staging-database.md#cutover-v62--v63-69). |
| Realtime | [ADR-005](architecture/adr-005-transactional-realtime.md) | Architektúra, katalóg, envelope, cursor, snapshot a podmienky RT-02. Implementáciu určujú V53–V54 a backend. | Backend/DB a prevádzkový maintainer | DRAFT. [Stav kandidáta](STATUS.md#rt-01-fix-02). |
| Data governance, privacy a retencia — návrh | [DATA-DESIGN-01](audits/DATA-DESIGN-01.md) | Inventár V1–V51, potvrdené zdrojové nálezy a PROPOSED retenčný/account lifecycle návrh; SQL a schválené produktové rozhodnutia majú naďalej prednosť | Backend/DB maintainer; produktový vlastník a prevádzkovateľ | DRAFT, DESIGN COMPLETE; implementácia WAITING_FOR_OWNER_APPROVAL. Nejde o schválenú retenčnú politiku, právne stanovisko ani nasadenie. [Overenie a limity](STATUS.md#data-design-01). |
| Backend a API | [Vnútorná architektúra backendu](architecture/backend.md); [Java moduly](../backend/src/main/java/eu/taxido/backend), [backend testy](../backend/src/test/java/eu/taxido/backend) | backend.md vlastní vnútornú architektúru; kód vlastní controllery, DTO, validáciu a application/domain pravidlá | Backend maintainer | CURRENT zdroje; CI výsledok v STATUS. OpenAPI súbor/generátor nebol nájdený. [ModuleBoundaryTest](../backend/src/test/java/eu/taxido/backend/ModuleBoundaryTest.java) overuje vybrané hranice. |
| Next.js web | [Architektúra Next.js webu](architecture/web.md); [Web zdroje](../web/src), [konfigurácia](../web/next.config.ts), [package/commands](../web/package.json) | web.md vlastní vnútornú web architektúru; kód vlastní App Router klienta, proxy cesty a režimy | Web maintainer | CURRENT kód; [web README](../web/README.md) NEEDS_REVIEW pre zmiešané historické tvrdenia. [Next integrácia](development/web-next-auth-integration.md), [novší ride tok](architecture/web-customer-full-ride-e2e.md). |
| Customer Android | [Architektúra Customer Android](architecture/customer-android.md), [samostatný projekt](../mobile/customer-android), [Gradle konfigurácia](../mobile/customer-android/app/build.gradle.kts) | customer-android.md vlastní vnútornú architektúru APK; kód vlastní klientské toky a konfiguráciu | Customer Android maintainer | CURRENT implementácia P3; predchádzajúce JVM/emulator overenia a otvorené physical/live gates sú v [STATUS](STATUS.md#cleanup-15). [Foundation](product/android-customer-foundation.md), [booking](product/android-customer-booking.md) a [tracking core](product/i26-customer-tracking-core.md) zachytávajú tematické checkpointy. |
| Driver Android | [Samostatný projekt](../mobile/driver-android), [Gradle konfigurácia](../mobile/driver-android/app/build.gradle.kts) | Driver APK a natívni owners pre session, GPS, push a navigáciu | Driver Android maintainer | CURRENT commitnuté P4 zdroje; [predchádzajúce lokálne overenia](STATUS.md#cleanup-15) neuzatvárajú physical/live/release gates. [Operations](product/android-driver-operations.md), [ride](product/android-driver-active-ride.md), [mapa presunu ciest](product/android-app-directory-migration.md). [Driver README](../mobile/driver-android/README.md) je tracked vstupný návod; niektoré staršie WIP/earn02 formulácie vyžadujú samostatné review mimo P6. Aktuálny stav vlastní STATUS, implementáciu kód. |
| Autentifikácia a autorizácia | [Identity](../backend/src/main/java/eu/taxido/backend/identity), [security konfigurácia](../backend/src/main/java/eu/taxido/backend/configuration/SecurityConfiguration.java) | Session, cookie/CSRF, bearer, roly a prístup; ownership kontroluje aj príslušná application služba | Backend maintainer; vlastníci klientov | CURRENT kód. [Web HTTPS hranica](development/web-next-https-deployment-gate.md), [Customer auth](product/android-customer-authentication.md), [Driver auth](product/android-authentication.md). Live OIDC je samostatný gate. |
| Booking lifecycle | [Bookings](../backend/src/main/java/eu/taxido/backend/bookings), [dispatch služby](../backend/src/main/java/eu/taxido/backend/dispatch/application) a [migrácie](../backend/src/main/resources/db/migration) | Stavové prechody, vlastníctvo, idempotency, capacity a recovery | Backend maintainer; vlastníci klientov | CURRENT implementácia. [Starší state machine](migration/booking-state-machine.md) je čiastkový historický opis; [web lifecycle](architecture/web-booking-lifecycle.md), [Customer ride](product/android-customer-ride-status.md), [T3](FEATURE_MATRIX.md#t3). |
| Automatický dispatch | [Orchestrátor](../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchOrchestrator.java), [PostGIS discovery](../backend/src/main/java/eu/taxido/backend/dispatch/repository/DispatchDiscoveryRepository.java) | Automatická koordinácia a eligibility podľa dnešných služieb a SQL | Backend/dispatch maintainer | [Kontrakt AD03](product/automatic-dispatch-orchestration.md), aktivácia v [matici](FEATURE_MATRIX.md) a overenie v [STATUS](STATUS.md#postgis-only). |
| Platby | [Payments modul](../backend/src/main/java/eu/taxido/backend/payments), [intent lifecycle](architecture/web-payment-intent-lifecycle.md) | Card-only durable GoPay v3 lifecycle a historické CASH/DEMO čítanie | Backend/payments maintainer; Web/Customer maintainer | CURRENT implementovaný lifecycle/OFF v [matici](FEATURE_MATRIX.md#t5); historické Sandbox A AUTH_CANCEL_VOID je oddelené od neovereného aktuálneho V41/provider runtime a B/capture gates. [Pôvodný demo záznam](architecture/web-demo-payment-system.md) je historický. |
| Sandbox prevádzka | [GoPay runbook](operations/gopay-sandbox.md), [ADR-004](architecture/adr-004-card-only-gopay.md) | Opt-in Sandbox gate, HTTPS callback a neznáme operácie | Backend/payments maintainer | [GOPAY-05B-PREP](STATUS.md#gopay05b-prep): Sandbox OAuth/merchant overené, živý B BLOCKED pokrytím/tarifou/Driver/runtime/tunel/finančnými súhlasmi; produkcia OFF. |
| Zárobky vodiča | [Earnings kontrakt](architecture/backend.md#sandbox-driver-earnings), [Earnings modul](../backend/src/main/java/eu/taxido/backend/earnings), [V31](../backend/src/main/resources/db/migration/V31__driver_demo_earnings_ledger.sql), [V43](../backend/src/main/resources/db/migration/V43__sandbox_driver_earnings.sql) | Historický DEMO a nevyplatiteľný Sandbox ledger. Owner reads, verzovaná provízia a overené receipt korekcie. | Backend/payments maintainer | [DEMO-04-E](STATUS.md#demo-04-e). Sandbox writer je predvolene vypnutý. |
| Tracking a navigácia | [Ride location služba](../backend/src/main/java/eu/taxido/backend/dispatch/application/RideLocationService.java), [API/privacy](product/i26-backend-contract.md), [navigation boundary](product/navigation-provider-boundary.md) | Autorizovaná poloha jazdy a oddelená hranica natívnej navigácie | Backend maintainer; obaja Android maintainers; Web maintainer | CURRENT zdroje; aktivácia v [matici](FEATURE_MATRIX.md), overenie v [STATUS](STATUS.md). [Customer core](product/i26-customer-tracking-core.md), [Driver UAT](product/drv-i26-02-active-ride-activation.md), [web mapa](architecture/web-active-driver-map.md). |
| Infraštruktúra a deployment | [Compose](../backend/compose.yaml), [backend config](../backend/src/main/resources/application.yaml), [staging zdroje](../ops/staging), [Next HTTPS runbook](development/web-next-https-deployment-gate.md) | Verzionovaná lokálna konfigurácia, preflight a deployment návrh | Prevádzkový maintainer | [D2 Android baseline V42](product/d2-staging-architecture.md) CONTROLLED_VERIFIED v rozsahu DEMO-02-PREP. Nasadenie UNKNOWN, [live gates](product/d2-live-validation.md) BLOCKED. |
| Architektonické rozhodnutia | [Pravidlá ADR](GOVERNANCE.md#adr); existujúce tematické rozhodnutia vyššie | Lifecycle rozhodnutí; nie nový register historicky schválených ADR | Architekt; vlastník príslušnej domény | NEEDS_REVIEW: samostatný formálny ADR proces zostáva NEEDS_REVIEW; existujúci register ADR je vyššie. Konceptuálny ERD vlastní [data-model](architecture/data-model.md), C4 context/container prehľad [overview](architecture/overview.md). [Pôvodná cieľová architektúra](migration/target-architecture.md) je návrh z 23. 10., nie dnešná architektúra. |
| Testovanie a overenie | [Agregovaná CI](../.github/workflows/ci.yml), [Git workflow](development/workflow.md), [testy webu](../web/tests), testy oboch APK v ich projektoch | YAML určuje výber a vykonanie kontrol. Konkrétny beh určuje výsledok. | Maintainer repozitára a vlastníci komponentov | Web job spúšťa browser preview. Párové emulator, fyzické a live gates sú samostatné. [Aktuálne overenie](STATUS.md#demo-rc-final). |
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

Auditný checkpoint: [DEMO-GAP-AUDIT-01 — Customer a Driver Android](audits/DEMO-GAP-AUDIT-01.md) (2026-11-26, konkrétny WIP a testovací scope; nie schválenie aktivácie alebo release).

Akceptovaný realizačný smer: [DEMO-PLAN-01 — realizačný plán Android dema](product/DEMO-PLAN-01.md) (2026-11-26). [Schválený produktový baseline a otvorené DEC](product/mobile-product-architecture.md#demo-01) vlastní existujúca produktová autorita; DEMO-01 PARTIAL, bez prevádzkového/finančného súhlasu. DEMO-10 pripravené iba na samostatné izolované zadanie.
