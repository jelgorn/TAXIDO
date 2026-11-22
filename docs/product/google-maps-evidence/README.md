# I05.1 — Lokálna evidencia Google Maps + Places

26. 10. 2026 (Europe/Bratislava). Microsoft Edge headless, Vite production preview. **Všetky mapové screenshoty a testy používajú lokálny Google API stub. Nie je to živý Google Maps E2E ani skutočný geografický podklad.** Mriežka je výslovne označená; ukazuje layout a synchronizáciu značiek, nie vzhľad reálnych Google dlaždíc. Súradnice sú syntetické testovacie vstupy.

| Screenshot | Kontext |
|---|---|
| [Desktop light](route-1440-light.png) | 1440 px, formulár vľavo, API stub vpravo, A/B |
| [Desktop dark](route-1440-dark.png) | 1440 px, dark Brand Kit |
| [Mobile light](route-375-light.png) | 375 px, formulár a mapa v toku stránky |
| [Mobile dark](route-375-dark.png) | 375 px, dark Brand Kit |
| [Places mobile light](places-375-light.png) | Otvorený Basic UI Kit kontraktový stub, nie Google návrhy |
| [Places mobile dark](places-375-dark.png) | Otvorený Basic UI Kit kontraktový stub, dark |

Finálny úplný beh: Node 24.19.0, npm 10.9.0, bez retry/vynechaných testov.

| Kontrola | Výsledok |
|---|---|
| `npm run typecheck` | PASS |
| `npm run lint` | PASS |
| `npm run test` | PASS — 193 testov / 9 súborov |
| `npm run build` | PASS |
| `npm run test:browser` | PASS — 164 testov, 2,3 minúty |
| `npm ls --all` + source/lockfile/build scan | Bez MapLibre/workeru |
| `npm audit --omit=dev` | 0 vulnerabilities |

Po úprave screenshot kamery cez existujúce tlačidlo fit bounds a pridaní záberov otvoreného Places stubu prešiel aj opakovaný beh všetkých 50 dotknutých mapových browser testov (28 Google + 22 editor) za 28 s; typecheck/lint tiež PASS. Historické I05 screenshoty a výstupy predchádzajúcich etáp zostávajú zachované; výstupy regenerované staršími testami sa necommitujú.

Prvý diagnostický úplný beh odhalil race v staršom keyboard menu teste: session bootstrap ešte presúval focus pri Enter. Test teraz čaká na overenú session a dokončený focus. Menu komponent sa nemenil. Prvý adresný logout test mal chybný predpoklad o umiestnení logout tlačidla; opravený scenár prechádza existujúcou stránkou účtu. Finálna sada nemá tieto zlyhania.

Produkčné assety: CSS ~23,22 kB, hlavný JS ~333,20 kB (gzip ~103,22 kB), lazy loader chunk ~2,31 kB (gzip ~1,21 kB). Externý Google runtime sa pri konfigurácii sťahuje osobitne a tieto veľkosti ho nezahŕňajú. Žiadny MapLibre chunk ani worker nevzniká.

## Závislosti

Odstránená priama závislosť `maplibre-gl@6.16.0` a 22 nepotrebných transitívnych balíkov. npm uninstall/install zachoval lockfile v3, 0 vulnerabilities. Pridaný `@googlemaps/js-api-loader@2.1.3` a typy `@types/google.maps@3.66.7`.

Odstránené transitívne balíky: `@mapbox/jsonlint-lines-primitives`, `@mapbox/point-geometry`, `@mapbox/tiny-sdf`, `@mapbox/unitbezier`, `@mapbox/vector-tile`, `@maplibre/geojson-vt`, `@maplibre/maplibre-gl-style-spec`, `@maplibre/mlt`, `@maplibre/vt-pbf`, `@types/geojson`, `earcut`, `gl-matrix`, `json-stringify-pretty-compact`, `kdbush`, `minimist`, `murmurhash-js`, `pbf`, `potpack`, `protocol-buffers-schema`, `quickselect`, `resolve-protobuf-schema`, `tinyqueue`.

Živý Google smoke: **nevykonaný**, chýba prevádzková konfigurácia browser key a Map ID. Postup a otvorené body sú v [technickom zázname](../google-maps-integration.md).

## Zmenené súbory

- docs/product/frontend-mvp-roadmap.md
- docs/product/google-maps-evidence/places-375-dark.png
- docs/product/google-maps-evidence/places-375-light.png
- docs/product/google-maps-evidence/README.md
- docs/product/google-maps-evidence/route-1440-dark.png
- docs/product/google-maps-evidence/route-1440-light.png
- docs/product/google-maps-evidence/route-375-dark.png
- docs/product/google-maps-evidence/route-375-light.png
- docs/product/google-maps-integration.md
- web/e2e/fixtures.ts
- web/e2e/fixtures/countries.geojson
- web/e2e/fixtures/google-maps.js
- web/e2e/fixtures/README.md
- web/e2e/foundation.spec.ts
- web/e2e/google-maps.spec.ts
- web/e2e/route-editor.spec.ts
- web/package-lock.json
- web/package.json
- web/public/map-config.json
- web/README.md
- web/src/features/route/draft.test.ts
- web/src/features/route/draft.ts
- web/src/features/route/google-maps.ts
- web/src/features/route/map-config.test.ts
- web/src/features/route/map-config.ts
- web/src/features/route/places.test.ts
- web/src/features/route/places.ts
- web/src/features/route/PlaceSearch.tsx
- web/src/features/route/route.css
- web/src/features/route/RouteEditor.tsx
- web/src/features/route/RouteMap.tsx
- web/src/features/route/useGoogleMaps.ts
- web/tsconfig.json
