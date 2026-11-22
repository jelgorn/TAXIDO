# I06 — Google Routes a quotes: evidencia

26. 10. 2026, Europe/Bratislava. Kontraktové web obrázky používajú lokálne Google Maps/Places aj quote stuby a syntetickú cenu **6,15 EUR**; nejde o živý Google výsledok ani schválený pilotný cenník. Skutočný Spring/browser test je oddelený a používa Google Routes HTTP stub + jednorazovú PostgreSQL + syntetickú tarifu.

| Screenshot | Kontext |
|---|---|
| [Desktop light](quote-1440-light.png) | 1440 px, server quote DTO stub |
| [Desktop dark](quote-1440-dark.png) | 1440 px, dark |
| [Mobile light](quote-375-light.png) | 375 px, light |
| [Mobile dark](quote-375-dark.png) | 375 px, dark |
| [Reálny Spring desktop](real-spring-quote-1440.png) | HTTP/PostgreSQL + Google Routes stub, izolovaná tarifa 1,23 EUR; mapa nenakonfigurovaná |
| [Reálny Spring mobile](real-spring-quote-375.png) | Rovnaký serverový E2E, 375 px |

| Kontrola | Výsledok |
|---|---|
| Backend `sh mvnw -B -ntp verify` | BUILD SUCCESS — 1468 testov, 0 failures/errors/skipped, 12:43 min |
| Web typecheck / lint | PASS |
| Web unit tests | PASS — 217 testov / 10 súborov |
| Web production build | PASS |
| Web browser suite | PASS — 192 testov, 2,9 minúty, bez retry/skipped |
| Spring HTTP/PostgreSQL/browser E2E | PASS — 1 test, 3,7 s celkom, bez mockovania TAXIDO API |

Finálny backend verify prebehol bez filtrov/skip flags v Linux Maven/Temurin 21 runneri s čerstvým anonymným Linux target volume. Zahŕňa 54 Google adaptér testov, 20 Google HTTP/PostgreSQL integračných testov, 11 pricing configuration testov a všetkých 36 pôvodných OSRM testov. Prvý úplný beh mal tiež všetkých 1468 testov úspešných, ale zlyhal až pri Windows bind-mount rename `.jar.original`; neopisuje sa ako úspešný build. Finálny celý beh už prešiel vrátane jar/repackage. Produkčný JAR má ~64,25 MB, obsahuje Google adaptér a neobsahuje GoogleRoutesMock/GoogleRoutesBrowserFixture/OsrmMock. Postup je v technickom zázname; log/reporty/JAR sú lokálne ignored v `backend/target/i06-linux-verify*`.

Bez nových npm alebo Maven závislostí. Kontrola celého npm stromu, source a web buildu potvrdila neprítomnosť MapLibre/workeru. Serverový Routes key ani jeho hlavička sa nenachádzajú v produkčnom webe. PriceCalculator, všetky historické Flyway migrácie, produkčný Booking/Payments a Android sú nezmenené. Zmeny existujúcich doménových integračných fixtures iba explicitne volia OSRM; neimplementujú nový Booking.

Historické I05/I05.1 a registračné screenshoty regenerované počas regresnej sady boli obnovené; do I06 odovzdania patria iba nové obrázky vyššie. Pomenovaný samostatný browser fixture runner bol zastavený a jeho ready súbor/dočasná DB sa upratali. Produkčné/development Compose dáta sa nepoužili.

Reálny browser test používa skutočný React build, cookie autentifikáciu/CSRF, Spring security/controller, Google Routes HTTP klient, PriceCalculator a jednorazovú PostgreSQL. POST vrátil 201 a fixture cenu 1,23 EUR z 1000 m/60 s; vlastný GET vrátil presne ten istý immutable snapshot. Zlý CSRF bol 403. Google/Booking sieťové požiadavky sú zakázané. Mapa v tomto teste zostáva vypnutá podľa commitnutej konfigurácie. Samostatná fixture zachováva produkčný loopback cookie invariant cez test-only kontajnerový TCP hop, bez úpravy WebCookiePolicy.

**Živý Google Routes smoke nebol vykonaný.** Reálne kľúče, schválené pilotné tarify ani coverage sa necommitujú. Žiadny screenshot nedokazuje produkčnú cenu alebo pripravený pilot.

[Architektúra, prevádzková konfigurácia a hranice istoty](../google-routes-pricing.md).

## Zmenené súbory

- backend/README.md
- backend/src/main/java/eu/taxido/backend/identity/infrastructure/GoogleOidcFlow.java
- backend/src/main/java/eu/taxido/backend/pricing/infrastructure/GoogleRoutesRoutingProvider.java
- backend/src/main/java/eu/taxido/backend/pricing/infrastructure/GoogleRoutesSettings.java
- backend/src/main/java/eu/taxido/backend/pricing/infrastructure/PilotCoverage.java
- backend/src/main/java/eu/taxido/backend/pricing/infrastructure/PricingConfiguration.java
- backend/src/main/java/eu/taxido/backend/pricing/infrastructure/RoutingSettings.java
- backend/src/main/resources/application.yaml
- backend/src/test/java/eu/taxido/backend/BackendDemoIntegrationTest.java
- backend/src/test/java/eu/taxido/backend/BookingCreationIntegrationTest.java
- backend/src/test/java/eu/taxido/backend/BookingStateIntegrationTest.java
- backend/src/test/java/eu/taxido/backend/DispatchAcceptanceIntegrationTest.java
- backend/src/test/java/eu/taxido/backend/DispatchOffersIntegrationTest.java
- backend/src/test/java/eu/taxido/backend/DriverArrivalIntegrationTest.java
- backend/src/test/java/eu/taxido/backend/GoogleOidcIntegrationTest.java
- backend/src/test/java/eu/taxido/backend/GoogleRoutesBrowserFixture.java
- backend/src/test/java/eu/taxido/backend/GoogleRoutesMock.java
- backend/src/test/java/eu/taxido/backend/GoogleRoutesQuoteIntegrationTest.java
- backend/src/test/java/eu/taxido/backend/GoogleRoutesRoutingTest.java
- backend/src/test/java/eu/taxido/backend/PricingConfigurationTest.java
- backend/src/test/java/eu/taxido/backend/RideCompletionIntegrationTest.java
- backend/src/test/java/eu/taxido/backend/RideRecoveryIntegrationTest.java
- backend/src/test/java/eu/taxido/backend/RideStartIntegrationTest.java
- backend/src/test/java/eu/taxido/backend/RoutingQuoteIntegrationTest.java
- docs/product/frontend-mvp-roadmap.md
- docs/product/google-routes-evidence/README.md
- docs/product/google-routes-evidence/quote-1440-dark.png
- docs/product/google-routes-evidence/quote-1440-light.png
- docs/product/google-routes-evidence/quote-375-dark.png
- docs/product/google-routes-evidence/quote-375-light.png
- docs/product/google-routes-evidence/real-spring-quote-1440.png
- docs/product/google-routes-evidence/real-spring-quote-375.png
- docs/product/google-routes-pricing.md
- web/README.md
- web/e2e-real/quote-server.mjs
- web/e2e-real/quotes.spec.ts
- web/e2e/helpers/quotes.ts
- web/e2e/quotes.spec.ts
- web/playwright.quotes-real.config.ts
- web/src/features/auth/GoogleLoginButton.tsx
- web/src/features/quote/QuotePanel.tsx
- web/src/features/quote/api.test.ts
- web/src/features/quote/api.ts
- web/src/features/quote/quote.css
- web/src/features/route/RouteEditor.tsx
- web/src/features/route/RouteMap.tsx
- web/src/features/route/draft.test.ts
- web/src/features/route/draft.ts
- web/src/pages/LoginPage.tsx
- web/src/pages/RideShellPage.tsx
- web/tsconfig.json
