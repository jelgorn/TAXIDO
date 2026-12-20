# TAXIDO — Developer Handoff

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT |
| owner | UI/Android maintainer (menovité priradenie nepotvrdené) |
| scope | Schválený UI smer, architektonické a bezpečnostné hranice klientov. Nevlastní API kontrakt, implementačný stav ani readiness. |
| sources | [docs/README](../README.md), [FEATURE_MATRIX](../FEATURE_MATRIX.md), [STATUS](../STATUS.md), [workflow](../development/workflow.md), [Customer zdroje](../../mobile/customer-android/app/src/main/java/eu/taxido/customer) |
| checked_at | 2026-12-20 |
| checked_ref | 66078c6e5f029b0545e0a8b81d1a55568b74c7bd (plus necommitnuté zmeny INT-02) |

Verzia 2.0 nahrádza text z 2026-10-29. Pri rozpore majú prednosť controller, DTO, migrácia a
test. Historické tvrdenia z verzie 1.0 (slivková paleta C2 `#664B68`, neschválené logo, pôvodná
React štruktúra, objednávka iba CASH, chýbajúca karta GoPay, chýbajúci tracking a verejný náhľad
ceny, git tok cez `dev`) **už neplatia**. Pôvodné znenie je nezmenené v [05-developer-handoff-v1-original](05-developer-handoff-v1-original.md) (historický hashovaný zdroj DS-01).

## 1. Schválený vizuálny smer

- **Písmo:** Lato, lokálne assety. **Logo:** schválené TAXIDO wordmarky `taxido_wordmark_light` / `_dark`; iný symbol nevymýšľať. Obrázky vozidiel a Glass Pill navigácia zostávajú.
- **Pozor:** generátor `generate_ds01.py` ešte mapuje starú paletu a `--check` hlási drift (stav už od INT-01). Nespúšťajte ho bez `--check`, prepísal by neutrálne farby.
- **Neutrálna paleta + brand accent `#FFD200`.** Jediný zdroj hodnôt na Androide je [`TaxidoTokens.kt`](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/ui/design/TaxidoTokens.kt).

| Rola | Light | Dark |
|---|---|---|
| primary (hlavné CTA) | `#111111` | `#FFD200` |
| onPrimary | `#FFFFFF` | `#111111` |
| page / surface | biele, neutrálne sivé plochy | neutrálne tmavé `#111111` / `#1C1C1C` |
| brandAccent | `#FFD200` | `#FFD200` |

V Light téme žltá **nenahrádza** čierne primárne CTA; slúži ako akcent (logo, jemný výber).
`success`, `warning`, `danger` sú sémantické a nezávislé od značky. Dotykové ciele najmenej
48 × 48 dp, čitateľnosť pri 200 % písme, klávesnica a safe insets sú podmienkou.

Vizuálny súhlas konkrétnej obrazovky je `PENDING`, kým ho vlastník produktu výslovne nedá.

## 2. Customer Android — produkčné zapojenie (INT-02)

| Obrazovka | Vlastník stavu | Poznámka |
|---|---|---|
| Prihlásenie, registrácia, overenie, obnova hesla | `AccountViewModel` → `AuthRepository` / `AccountRepository` | auth-first; po overení samostatná stránka „E-mail je overený“ |
| Domov | `CustomerShellViewModel`, `RouteViewModel.homeLocation`, `RideViewModel` | map-first; bez nakonfigurovanej mapy textový fallback; žiadne ukážkové skratky ani posledné ciele |
| Editor trasy | `RouteViewModel` | existujúci produkčný editor, v INT-02 neprerábaný |
| Účet, profil, nastavenia, pomoc | `ProfileViewModel`, `GET/POST/PATCH /api/v1/customers/me` | „Platby za jazdy“ vedie do histórie; uložené karty, právne dokumenty ani fiktívne nastavenia neexistujú |
| Navigácia | `CustomerShellViewModel` + `CustomerAppShell` | jeden stack; Glass Pill len v hlavných sekciách a bez IME |

Pravidlá: Compose komponenty nedržia business stav, tokeny ani nevolajú API; produkčný kód
nezávisí od `src/debug`; jeden vlastník GPS; žiadny druhý repository/ViewModel. `MainActivity`
zachováva `FLAG_SECURE`.

## 3. Zdieľané klientské hranice

- Android a web sú samostatné implementácie; zdieľajú sa pravidlá a tokeny, nie UI kód. KMP je pozastavené.
- Customer (`eu.taxido.customer`) a Driver (`eu.taxido.mobile`) majú oddelené identity, relácie a Keystore úložiská.
- Cenu, status, priradenie vodiča a platbu určuje server. Klient ich nesyntetizuje; `request.success` neznamená dokončenú jazdu ani stiahnutú platbu.
- Neznámy výsledok mutácie sa neoznačuje ako úspech a neopakuje sa naslepo; booking/payment idempotencia a durable recovery ostávajú.
- Žiadne PII, GPS ani secrets do logov, úložísk či snímok mimo schváleného testovacieho scope.
- Web auth: same-origin cookies + CSRF; bearer iba v Androide. Zmena účtu odpojí starý strom a cache.

## 4. Web a backend — aktuálny smer

- Web je **Next.js 16 / React 19** (`web/src/app`, `components`, `features`); pravidlá v [web/AGENTS.md](../../web/AGENTS.md) a [web/README](../../web/README.md). Spring vlastní auth, ceny a lifecycle.
- **Verejný náhľad ceny:** `POST /api/v1/public/ride-options` (štyri odhady kategórií). Záväzná cena je owner-scoped `POST /api/v1/quotes` iba pre vybranú kategóriu; zmena ceny vyžaduje nové potvrdenie.
- **Platba:** nové objednávky sú iba `CARD` cez GoPay (preautorizácia → capture); `CASH` zostáva len v historických záznamoch. Transport, worker a checkout sú predvolene **OFF**.
- **Realtime a tracking:** existuje SSE `/api/v1/realtime/customer/stream`, `GET /bookings/{id}/assignment` a `/driver-location`. Zákaznícke ETA príchodu vodiča ani produkčný daňový doklad neexistujú. Zrušenie zákazníkom je možné iba v `SEARCHING`.
- **Kategórie:** `ECONOMY`, `BUSINESS`, `FIRST_CLASS`, `XX7`.

## 5. Existuje vs. otvorené release gates

Existencia kódu nie je aktivácia ani overenie. Release Customer build má `CUSTOMER_SSE`,
tracking SSE a push vypnuté; live GoPay, hostované Google quotes, fyzické zariadenia, TalkBack
a produkčné nasadenie sú otvorené gates. Aktuálny stav vlastní [STATUS](../STATUS.md) a
[FEATURE_MATRIX](../FEATURE_MATRIX.md).

## 6. Git a overenie

Podľa [workflow](../development/workflow.md): `main` je jediná trvalá vetva, krátke vetvy, PR,
CI gate, manuálny squash merge. Vetva `dev` sa nepoužíva.

- Web: `npm ci`, `typecheck`, `lint`, `test`, `build`, `test:browser` (Node 24).
- Android: `testDebugUnitTest`, `lintDebug`, `assembleDebug`, `assembleRelease`, `assembleDebugAndroidTest`; instrumentácia na izolovanom emulátore. Reálny auth/profil tok: `CustomerE2eDeviceTest` s `AndroidCustomerDeviceFixture`.
- `assemble` ani syntetický test nie je živé E2E.

**STOP:** ak kontrakt nemožno doložiť controllerom/DTO/testom; ak vzniká lokálny pricing alebo
matching; ak sa obchádza auth/recovery; ak sa do logov alebo úložiska dostane PII/GPS/secret.
