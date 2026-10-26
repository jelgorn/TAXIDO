# I18 — Driver Active Ride: evidencia

Dátum: 26. 10. 2026. Vetva `dev`, základ I17 `c15b3f0`. Žiadne historické dôkazy I15/I16/I17 sa nemenia. Zdrojový kontrakt a rozhodnutia: [implementácia I18](../web-driver-active-ride.md).

## Gate

Node 24.19.0 / npm 10.9.0, lokálny Edge/Chromium. Mock backend sa nepovažuje za reálny integračný dôkaz.

| Kontrola | Výsledok | PASS | FAIL | SKIP |
|---|---|---:|---:|---:|
| `npm run typecheck` | PASS | 1 | 0 | 0 |
| `npm run lint` | PASS | 1 | 0 | 0 |
| `npm run test` — Vitest/RTL | PASS | 541 | 0 | 0 |
| `npm run build` | PASS | 1 | 0 | 0 |
| `npm run test:browser` — explicitný mock backend | PASS | 314 | 0 | 0 |
| I18 skutočný Spring/PostgreSQL/browser | PASS | 4 | 0 | 0 |
| `sh mvnw -B -ntp verify` — celý Linux runner vrátane JAR | PASS | 1714 | 0 | 0 |

Nové I18 browser scenáre: 11 PASS. Počas prvého úplného mock behu zlyhala zastaraná I17 placeholder assertion a dodatočný súbežne spustený browser pokus kolidoval s priečinkom trace artefaktov. Placeholder/fixture sú aktualizované pre I18; celý opakovaný beh prešiel samostatne 314/314. Žiadne security assertions sa neoslabili. Historické obrázky/JSON prepísané pôvodnými testami boli po behu obnovené, nie zahrnuté do I18 commitu.

Prvý reálny beh: A PASS, B/C FAIL pre predčasnú testovú kontrolu active 404 ešte počas odosielaného POST; ďalšie dva serial testy sa nespustili. Test teraz explicitne čaká na route.fetch 200, SQL commit aj zahodenie response a ukončenie command flight. Nový celý beh na novej DB: **4 PASS, 0 FAIL, 0 SKIP**. Výsledky vyššie sú finálny úspešný gate; prvý beh sa neskrýva ani nevydáva za PASS.

## Reálny izolovaný fixture

`DriverActiveRideBrowserFixture` má explicitný opt-in TAXIDO_I18_BROWSER_FIXTURE=yes. Vytvorí nový PostgreSQL 17.11 `taxido-i18-postgres-<suffix>` / databázu `taxido_i18_browser_<suffix>`, vykoná nezmenené V1–V23, používa runtime taxido_app, syntetické CUSTOMER/ADMIN/dvoch DRIVER a lokálny GoogleRoutesMock. Nevolá produkčný Google ani existujúcu DB. Offline bootstrap vytvorí iba testovacie identity; tarifa, customer profil/quote/CASH booking, onboarding/approval/vehicle/assignment, ADMIN I14 offer, DRIVER accept/arrive/start/complete aj ADMIN abort používajú existujúce HTTP.

Spring `local,test` počúva iba 127.0.0.1:18117 s existujúcim development-cookie guardom. Testovací TCP hop 18116 je publikovaný iba na host loopback 127.0.0.1:18116. Node proxy 127.0.0.1:4188 odmieta iný backend. Browser odmieta externé originy. Credentials/ready JSON sú iba v ignored backend/target; trace/video/automatické failure screenshoty sú vypnuté.

Reálne scenáre v `web/e2e-real/active-ride.spec.ts`:

- **A:** CASH CUSTOMER → ADMIN offer → skutočný DRIVER UI accept → ASSIGNED → ARRIVED → IN_PROGRESS → COMPLETED. OFFLINE po accept neukončí jazdu. Cookie HttpOnly/CSRF/no-store, prázdny POST bez bearer/key, presné pickup/via/dropoff, odstránenie kontaktu a receipt. SQL `status|ACTIVE|RELEASED|ARRIVE|START|COMPLETE|release audit` musí skončiť `COMPLETED|0|1|1|1|1|1`; poradie časov a releasedAt sa zhoduje, vodič nemá ACTIVE kapacitu.
- **B/C:** intercept najprv route.fetch do skutočného Springu, 200 a SQL committed completion; až potom abort browser response. UI nesmie potvrdiť COMPLETE z active 404. Reload neodošle POST. Vlastná DRIVER HTTP session predstavujúca druhú kartu prijme novú B. Explicitný UI replay pôvodného A vráti rovnaký completion receipt, bez druhého auditu/release a bez zmeny ACTIVE B.
- **D:** CUSTOMER/ADMIN-only contact a arrive 403, foreign DRIVER 404. Suspension cez ADMIN HTTP blokuje kontakt 404 a arrive 409. Skutočný contact response A sa zadrží, A sa HTTP dokončí, B sa prijme s odlišným syntetickým menom/telefónom; stará odpoveď sa nevykreslí do B. ADMIN abort B odstráni aktívny kontakt pri ďalšom reade.
- **START loss:** skutočný START commit/SQL audit, následná strata odpovede. Izolovaný simulovaný GET outage zabráni okamžitej read reconciliation. Reload nič neodošle; explicitný replay zachová startedAt a jediný START audit. Samotná lifecycle mutácia aj replay používajú skutočný backend.

SQL je read-only overenie, nie writer lifecycle. Strojové sanitizované výsledky po úspešnom behu: [real-results.json](real-results.json).

## Reprodukcia

Najprv celý [Linux Maven verify runner](../google-routes-pricing.md#testy-evidencia-a-reprodukcia), `sh mvnw -B -ntp verify`, bez skip flags/filtrov, s vlastným anonymným target volume a Testcontainers/Ryuk. Nepoužívať súbežný Maven nad tým istým target.

Z koreňa checkoutu potom spustite nový fixture:

```powershell
$taxidoRoot = (Get-Location).Path
docker run --rm --name taxido-i18-browser-runner `
  --env TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal `
  --env TAXIDO_I18_BROWSER_FIXTURE=yes `
  -p 127.0.0.1:18116:18116 `
  --mount type=bind,source=/var/run/docker.sock,target=/var/run/docker.sock `
  --mount "type=bind,source=$taxidoRoot,target=/workspace" `
  --mount "type=bind,source=$taxidoRoot/backend/target,target=/host-results" `
  --mount type=volume,target=/workspace/backend/target `
  --mount "type=bind,source=$env:USERPROFILE/.m2,target=/root/.m2" `
  --workdir /workspace/backend maven:3.9.9-eclipse-temurin-21 `
  sh /workspace/web/e2e-real/active-ride-fixture.sh
```

Po `ISOLATED_I18_BROWSER_FIXTURE_READY`, v druhom termináli s Node 24.19.0/npm 10.9.0:

```powershell
Set-Location web
npm run typecheck
npm run lint
npm run test
npm run build
npm run test:browser
$env:TAXIDO_REAL_ACTIVE_RIDE_E2E = 'yes'
node node_modules/@playwright/test/cli.js test --config=playwright.active-ride-real.config.ts
```

Každý celý real beh potrebuje čerstvý fixture. Bez opt-in real config zlyhá, nič nepreskočí ako falošný PASS. Cleanup iba vlastného runnera: `docker stop taxido-i18-browser-runner`; Testcontainers/Ryuk odstráni vlastný PostgreSQL. Žiadny global prune/down ani cudzie DB/volumes. Fixture má najviac 30 minút a ready súbor obsahuje iba izolované testovacie credentials.

## Screenshoty a súbory

Reálny test ukladá explicitné syntetické screenshoty ASSIGNED, ARRIVED, IN_PROGRESS a COMPLETED v 375/1440 px a light/dark. Kontrola nesmie považovať mock obrázok za reálny dôkaz. [Zmenené súbory](changed-files.md). Logy, runtime artefakty, SQL dumps a credentials sa necommitujú.

| Serverový stav | Desktop light | Desktop dark | Mobil light | Mobil dark |
|---|---|---|---|---|
| ASSIGNED | [1440](real-assigned-1440-light.png) | [1440](real-assigned-1440-dark.png) | [375](real-assigned-375-light.png) | [375](real-assigned-375-dark.png) |
| ARRIVED | [1440](real-arrived-1440-light.png) | [1440](real-arrived-1440-dark.png) | [375](real-arrived-375-light.png) | [375](real-arrived-375-dark.png) |
| IN_PROGRESS | [1440](real-in-progress-1440-light.png) | [1440](real-in-progress-1440-dark.png) | [375](real-in-progress-375-light.png) | [375](real-in-progress-375-dark.png) |
| COMPLETED | [1440](real-completed-1440-light.png) | [1440](real-completed-1440-dark.png) | [375](real-completed-375-light.png) | [375](real-completed-375-dark.png) |

Vizuálna kontrola desktop/mobile light/dark potvrdila čitateľné body a UUID, dostupné potvrdenia, telefónny odkaz, samostatný receipt a absenciu kontaktu po completion. Automatická mock sada navyše overuje 320/375/768/1440 px, keyboard, axe a 200 % text.

Fyzický screen reader, produkčný prevádzkový pilot, automatický matching a celý I19 gate nie sú overené touto etapou. Vymazaný recovery hint nemožno rekonštruovať. Overený serverový snapshot nie je záruka, že medzitým nevznikol externý abort.
