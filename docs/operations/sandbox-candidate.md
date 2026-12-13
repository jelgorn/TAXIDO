# SANDBOX-FIX-01 · Uzavretý kandidát a izolovaný OSRM

| Pole | Hodnota |
|---|---|
| type | RUNBOOK |
| status | CURRENT |
| owner | TAXIDO maintainer |
| scope | Spoločný provider-OFF kandidát z GitHub CI, kontrola integrity, diagnostika a opt-in izolovaný OSRM probe |
| checked_at | 2026-12-07 |
| checked_ref | Identita kandidáta podľa PR #117. Izolovaný routing check podľa SANDBOX-FIX-01-A3. |
| sources | [STATUS](../STATUS.md#sandbox-fix-01-a1), [aktuálny staging preflight](../../ops/staging/preflight.py), [CI](../../.github/workflows/ci.yml) |

## Vytvorenie a kontrola kandidáta

1. Zvoľ čistú, presnú revíziu z `jelgorn/TAXIDO`. Použi úspešný beh `CI` so všetkými štyrmi build jobmi. Na PR je to spravidla syntetický merge checkout. Zober jeho plný SHA z `tested_checkout` v CI a sprístupni objekt v existujúcom checkoute pomocou `git fetch origin refs/pull/<PR>/merge`. Pri manuálnom full CI zvoľ preverenú vetvu alebo `main`; vtedy checkout zodpovedá head SHA behu. Pred použitím skontroluj zmeny zdrojov aj workflowu.
2. Priprav súbor mimo repozitára podľa [backend.env.example](../../ops/staging/backend.env.example). Doplň iba cestu k verziovaným `application-staging.properties`, JDBC URL izolovanej DB s názvom obsahujúcim `staging` a TLS `verify-full`, heslo runtime roly a verifikačné HMAC tajomstvo. Použi súbor s oprávneniami uvedenými nižšie. Dostupnosť DB vyžaduje samostatnú kontrolu.
3. Použi Python 3.11+ a GitHub CLI s prístupom na čítanie Actions. Príkaz `generate` vyžaduje novú výstupnú zložku. Výstup JSON presmeruj mimo stromu, ak ho chceš uchovať. Pri zlyhaní sťahovania použi novú zložku.

```powershell
python -B ops/staging/candidate.py generate --run <RUN_ID> --source <CHECKOUT_SHA> --bundle <NEW_DIRECTORY> --env-file <PRIVATE_ENV>
python -B ops/staging/candidate.py verify --run <RUN_ID> --source <CHECKOUT_SHA> --bundle <DIRECTORY> --env-file <PRIVATE_ENV>
```

`generate` overí GitHub CI, stiahne štyri pôvodné ZIPy, skontroluje SHA-256 podľa API, previaže receipt každého buildu s jeho checkoutom a konkrétnym payloadom a uloží `manifest.json`. `verify` kontroluje tie isté pôvodné ZIPy voči GitHubu, prepočíta inventár aj konfiguráciu a porovná obsah celého manifestu. Kým sú artefakty dostupné, môžeš kontrolu zopakovať. Vypršanie artefaktu, chýbajúci starší receipt, ručne vytvorený receipt a neoverený Actions beh neprejdú bránou. Dôvera vychádza z autentizovaného GitHub CI a prevereného workflowu daného checkoutu. Opakované buildy môžu mať odlišné bajty.

| Payload v ZIPe | Identita |
|---|---|
| `backend.jar` | Spring Boot JAR, `TaxidoApplication`, verzia z Maven a kontrola balených SQL migrácií |
| `customer-debug.apk` | Podpísaný debug APK `eu.taxido.customer.debug`, verzia z baleného manifestu, staging Firebase profil s prázdnymi údajmi a vypnutými Google a SSE cestami |
| `driver-debug.apk` | Podpísaný debug APK `eu.taxido.mobile.debug`, rovnaký staging origin, samostatná app identita a vypnuté provider/realtime flagy |
| `web-build.tar.gz` | Next.js production výstup pre `next start` s `.next`, `public`, Next konfiguráciou a zamknutými závislosťami. Po rozbalení mimo checkoutu použi `npm ci`, `NEXT_PUBLIC_BACKEND_ENABLED=true`, `TAXIDO_BACKEND_ORIGIN=https://taxido-candidate.test` a `npm start`. |

Provider-OFF klienti používajú `https://taxido-candidate.test`. Pri lokálnom runtime nastav tento rezervovaný názov v izolovanej sieti a použi legitímne dôveryhodný TLS certifikát pre každý klientsky runtime. Zachovaj oddelené úložiská relácií a podpisy. Pre Web zachovaj mapový súbor z verified balíka. Pri vybratí payloadu z overeného ZIPu porovnaj jeho SHA-256 s manifestom pred ďalším použitím.

Aktuálny runner je `CURRENT_CLOSED_V1`. Uzavretý artefaktový režim vyžaduje hodnoty providerov, schedulerov, delivery a checkoutu podľa OFF šablóny. `TAXIDO_ROUTING_PROVIDER=OSRM` priamo v nej vyvolá `BLOCKED / ROUTING_PROVIDER`. Izolovaná kontrola OSRM sa spúšťa samostatným opt-in pri overení toho istého kandidáta. V40 scenáre A/B zostávajú viazané na pôvodné session artefakty a samostatné finančné oprávnenia.

## Izolovaná kontrola OSRM

1. Na izolovanom Docker hoste použi [existujúci OSRM Compose](../../ops/staging/compose.gopay-osrm.yaml). Pre lokálny Bratislava dataset použi nový vyhradený adresár a [verziovaný Geofabrik výrez a prípravu MLD/car](gopay-sandbox.md#gopay-04a-isolated-local-osrm-proposal-and-scenario-a-approval-gates). Over zdroj, verziu a digest PBF pred prípravou. Spusti postupne služby `extract`, `partition`, `customize` cez profil `prepare`. V profile `serve` proxy čaká na štart routera. `docker compose -f ops/staging/compose.gopay-osrm.yaml --profile serve up -d --wait --wait-timeout 30` ohraničí čakanie na kontajnery. Route probe rozhodne o pripravenosti grafu. Router má internú sieť, proxy počúva iba na `127.0.0.1:15000`.
2. Priprav samostatný privátny súbor mimo repozitára. Coverage JSON musí mať privátne ACL a schválené bunky pokrývajúce verejné body `17.1112,48.1486` a `17.1170,48.1465` v poradí lon,lat. Pre lokálnu kontrolu použi čisté prostredie bez odlišných Spring/TAXIDO/Google override.

```dotenv
TAXIDO_ROUTING_PROVIDER=OSRM
TAXIDO_OSRM_BASE_URL=http://127.0.0.1:15000
TAXIDO_OSRM_ALLOWED_ADDRESSES=127.0.0.1
TAXIDO_OSRM_ALLOW_LOOPBACK=true
TAXIDO_OSRM_RETRIES=0
TAXIDO_OSRM_COVERAGE_FILE=<ABSOLUTE_PRIVATE_COVERAGE_JSON>
```

```powershell
python -B ops/staging/candidate.py verify --run <RUN_ID> --source <CHECKOUT_SHA> --bundle <DIRECTORY> --env-file <PRIVATE_ENV> --osrm-env-file <PRIVATE_OSRM_ENV>
```

Port môže byť iný explicitný lokálny port. Host musí byť doslovný `127.0.0.1`; DNS má stav `NOT_APPLICABLE`. Preflight najprv skontroluje profil `staging`, provider-OFF konfiguráciu, provenienciu, všetky štyri artefakty a manifest. Potom overí OSRM overlay a vykoná najviac jeden GET bez proxy, redirectov alebo retry. Pripojenie má limit 1 s, socket po pripojení 3 s a celý probe 4 s vrátane čítania. Limit tela je 256 KiB. Kontroluje `Ok`, jednu driving trasu, legs, kladné metre a sekundy, poradie a snap do 100 m aj zhodu tarifných buniek. Graph profil určuje `car.lua` pri extracte. Odpoveď Route API sama nepotvrdzuje pôvod datasetu.

| Výsledok | Diagnostika |
|---|---|
| `OSRM_CONFIGURATION / BLOCKED` | Over privátne ACL, presný provider-only overlay, numerický loopback a pokrytie. Neautorizované flags kontroluje aj pôvodný OFF preflight. |
| `OSRM_CONNECT`, `OSRM_CONNECT_TIMEOUT`, `OSRM_GATEWAY_UNAVAILABLE / BLOCKED` | Over port a stav proxy/routera cez `docker compose ps` a `docker compose logs --tail 40 router`. Chýbajúci alebo nekompatibilný graf spôsobí chybu štartu routera. Použi image a MLD/car pipeline z rovnakého Compose pinu. |
| `OSRM_TRANSPORT`, `OSRM_DEADLINE / FAIL` | Over prerušený HTTP tok a dobu odpovede. Po obnove zopakuj rovnaký príkaz. |
| `OSRM_HTTP_ERROR`, `OSRM_NO_ROUTE`, `OSRM_RESPONSE / FAIL` | Over API cestu, profil, cestné prepojenie, hranice datasetu a štruktúru Route odpovede. |
| `OSRM_ROUTE / PASS` | Izolovaný lokálny Route check pre identifikovaný kandidát. `effective_runtime`, staging a DB dôkazy ostávajú `NOT_VERIFIED`. |
| `routing_probe.status=NOT_RUN` | Skoršia brána alebo konfigurácia zabránila odoslaniu. Pri pôvodnom offline príkaze sa blok `routing_probe` neexportuje. |

`provider_calls` pri opt-in počíta pokus aj pri nedostupnom listenere. `unauthorized_google_calls` je 0 pre tento probe. Report obsahuje pevné kódy a kandidátsku identitu, bez URL, súradníc, response body a tajomstiev. Kontrola iba číta artefakty, konfiguráciu a Route odpoveď. `verify` nikdy neupraví manifest ani aplikačné dáta.

### Overenie cez CI

- `python -B -m unittest -v test_candidate_osrm test_candidate` z `ops/staging` používa lokálne HTTP fixtures a kontrolované CI metadata.
- `python -B -m unittest -v test_osrm_real` z `ops/staging` vyžaduje Docker s Linux amd64 kontajnermi a stiahne tú istú pripnutú image v26.11.0. Verziovaný [minimálny OSM XML graf](../../ops/staging/fixtures/osrm-a3.osm) je vytvorený pre test. Hosta sprístupní iba náhodný loopback port. Car/MLD extract, partition a customize prebehnú bez siete a bez sťahovania celého PBF. Test kontroluje metre a sekundy, jednosmerku, chýbajúci dataset, zastavenie a obnovu routera. CI vyžaduje tento krok v lane Infra and policy.

## Archívy a limity

Vonkajší GitHub Actions ZIP musí obsahovať presne payload, receipt a sprievodné súbory upload kroku príslušnej komponenty. JAR a oba debug APK majú ZIP štruktúru bez pevného zoznamu interných ciest. Povinné sú súbory určujúce ich identitu. Web balík je TAR.GZ a validátor číta vybrané metadata bez rozbaľovania ciest do súborového systému. Inventár všetkých archívov povoľuje iba bežné súbory a adresáre s jednoznačnou relatívnou cestou. Odmieta odkazy, špeciálne typy, konflikty súbor/adresár, duplicity a kolízie pri zjednotení Unicode a veľkosti písmen. ZIP kontroluje aj CRC čítaných položiek.

Limity vychádzajú zo všetkých štyroch artefaktov behu [47719557229/1](https://github.com/jelgorn/TAXIDO/actions/runs/47719557229). Hodnoty v MiB sú zaokrúhlené. Rezerva kryje rast buildov a súčasne ohraničuje spotrebu pamäte, disku a práce pri chybnom vstupe.

| Formát | Nameraný vstup a rozbalený inventár | Limity |
|---|---|---|
| Vonkajší Actions ZIP | 4,94–60,93 MiB, 2–7 položiek, najväčší payload 72,43 MiB | 128 MiB vstup, 16 položiek, 96 MiB položka, 256 MiB súčet |
| Backend JAR | 68,07 MiB, 947 položiek, súčet 69,70 MiB, maximum 14,63 MiB | 128 MiB vstup, 8 192 položiek, 96 MiB položka, 256 MiB súčet |
| Customer a Driver APK | 25,27 a 72,43 MiB, 1 148 a 2 887 položiek, súčet 54,36 a 110,40 MiB, maximum 17,12 MiB | Rovnaké limity ako JAR |
| Web TAR.GZ | 4,95 MiB, 742 položiek, súčet 12,70 MiB, maximum 1,79 MiB | 32 MiB vstup, 64 MiB surový TAR vrátane hlavičiek, 4 096 položiek, 16 MiB položka, 48 MiB súčet |

ZIP centrálny adresár má limit 2 MiB pri nameranom maxime približne 260 KiB. Receipt a pomocné textové súbory majú limit 16 KiB, Android test APK v pomocnej položke 8 MiB a čítané vnútorné metadata a manifest 1 MiB. Validátor ohraničuje aj skutočné čítanie, hashovanie a kopírovanie. Rozbalený TAR sa uloží do ohraničeného dočasného súboru pred parsovaním. `ARCHIVE_INVALID` označuje poškodený alebo štrukturálne nevyhovujúci archív. `ARCHIVE_LIMIT` označuje prekročený limit. Pri oboch vznikne `FAIL` bez platného manifestu z daného vstupu. Overenie digestov GitHubu a payloadu platí samostatne.

Backend CI kopíruje regulárny vstupný JAR do dočasného adresára vedľa upload adresára. Limit 128 MiB platí pre veľkosť otvoreného súboru aj pre skutočný tok bajtov. Finálny `backend.jar` sprístupní po overení tej istej kópie a zhody jej Flyway inventára s CI checkoutom. Chyba kopírovania alebo validácie odstráni dočasnú kópiu a zastaví tvorbu receiptu a upload. Existujúci cieľový adresár packaging odmietne.

## Súkromný konfiguračný súbor

`PRIVATE_EXTERNAL_ENV_FILE=PASS` znamená, že validátor overil skutočný súbor ešte pred čítaním. Použije ten istý otvorený deskriptor na kontrolu aj čítanie. Cieľ musí byť jednoznačný regulárny súbor mimo repozitára s jediným hardlinkom. Odkaz alebo junction na lokálnu cestu sa posudzuje podľa skutočného cieľa a otvoreného súboru. Sieťové cesty Windows a alternate data streams sa odmietajú.

- **POSIX** vyžaduje vlastníctvo efektívnym UID a nulové group/other oprávnenia. Bežný mód je `0600`.
- **Windows** číta vlastníka a DACL otvoreného súboru cez Windows Security API. Vlastníkom a príjemcom explicitných aj zdedených allow ACE môže byť efektívny používateľ, LocalSystem alebo vstavaná skupina Administrators. Identitu určuje SID. Deny ACE môžu prístup zúžiť a otvorenie súboru súčasne overuje čitateľnosť pre efektívny token. Širšie allow ACE vrátane neznámych príjemcov blokujú kontrolu. Nepodporované typy ACE a zlyhania čítania deskriptora zostávajú neoverené.

`BLOCKED` znamená rozpor s policy. Použi lokálny súbor s vyhovujúcim vlastníctvom a oprávneniami. `NOT_VERIFIED` znamená neoveriteľný výsledok. Skontroluj prístup k súboru a použi ACL so štandardnými allow/deny ACE. Ani jeden výsledok nepovolí kandidáta. Výstup obsahuje iba stav, bez ACL, identity používateľa a lokálnej cesty.

## Kontrakt manifestu v1

Všetky top-level polia a štyri artefakty sú povinné. Dátumy sú UTC, hashe majú malé hexadecimálne znaky. Git SHA a tree sú plné 40-znakové identity. `candidate_id` je prefixed SHA-256 kanonicky zoradeného JSON bez poľa `candidate_id`. `built_at` je posledný UTC čas vytvorenia build receiptu zo štvorice.

| Pole | Kontrakt |
|---|---|
| `schema_version`, `candidate_id`, `runner_contract`, `environment` | `1`, `taxido-<sha256>`, `CURRENT_CLOSED_V1`, `CLOSED_STAGING` |
| `source`, `build_provenance`, `built_at` | Repo, full checkout SHA, tree. GitHub Actions run ID a attempt. Čas UTC. |
| `artifacts.*` | `file`, `sha256`, `size` v bajtoch, `source_sha`, `built_at`, `tools`, `identity`, `ci_artifact_id`, `ci_archive_sha256` |
| `identity` | Backend verzia a SQL inventár s názvom, normalizovanou verziou a SHA-256. Repeatable SQL má `version: null`. Android app ID, variant, verzia, prostredie a provider OFF. Web verzia, Next verzia, Build ID, klasifikácia originu a formát. |
| `runtime_requirements` | Deklarovaná allowlist konfigurácia, jej SHA-256, referenčná šablóna, profil a režimy, API `/api/v1`, zhoda SQL inventárov. |

Ilustračný výrez sanitizovaného manifestu. Hodnoty v lomených zátvorkách a vynechaný inventár označujú šablónu.

```json
{
  "schema_version": 1,
  "candidate_id": "taxido-<sha256>",
  "runner_contract": "CURRENT_CLOSED_V1",
  "environment": "CLOSED_STAGING",
  "built_at": "2026-12-07T08:00:00Z",
  "source": {"repository": "jelgorn/TAXIDO", "sha": "<full-checkout-sha>", "tree": "<git-tree>"},
  "build_provenance": {"kind": "GITHUB_ACTIONS", "run_id": 0, "attempt": 0},
  "runtime_requirements": {
    "api_contract": "/api/v1",
    "schema": "EXACT_SOURCE_AND_PACKAGED_INVENTORY",
    "configuration": {"kind": "DECLARED_CONFIGURATION", "profile": "staging", "provider_mode": "OFF"}
  }
}
```

## Výsledok, databáza a prvá hranica

Preflight vracia JSON a exit code `0` pre `PASS`, inak `2`. `FAIL` označuje nezhodu dôkazov, `BLOCKED` nevyhovujúci režim alebo nečitateľný vstup a `NOT_VERIFIED` chýbajúci dôkaz. Strojové kódy zahŕňajú `MANIFEST_SCHEMA`, `SOURCE_IDENTITY_VERIFIED`, `BUILD_PROVENANCE`, `RUNNER_CONTRACT`, `PACKAGED_FLYWAY_INVENTORY`, `CLOSED_FLAGS`, `ROUTING_PROVIDER`, `ARTIFACT_INTEGRITY_VERIFIED` a komponentové `*_ARTIFACT_IDENTITY`, `*_ARCHIVE_INTEGRITY` a `*_ARTIFACT_MISSING`.

- `RUNTIME_IDENTITY_VERIFIED`, `DATABASE_SCHEMA_VERSION`, `FLYWAY_CHECKSUM_VALIDATION` a `RESTORE_COMPATIBILITY` v offline reporte ostávajú `NOT_VERIFIED`. Test `RuntimeLeastPrivilegeIntegrationTest#validatesCandidateMigrationsOnDisposableDatabaseReadOnly` overuje read-only `validate`, applied schema a prázdny pending zoznam. Release restore a TLS granty overuje [databázový runbook #66](staging-database.md) s JAR-om z totožného checkoutu.
- Lokálny platobný diagnostický scenár používa výlučne fixtures. Spusť z `backend/` Maven wrapper s `-Dtest=GoPayPaymentGatewayTest,GoPayLifecycleIntegrationTest test`, potom z `ops/staging/` vykonaj `python -B -m unittest -v test_candidate test_candidate_diagnostics`. Simulovaný token HTTP 401 predchádza CREATE. Samostatný STATUS timeout má HTTP status `null` a ponechá výsledok `UNKNOWN`. Porovnaj s lokálne vyvolaným `BOOKING_BIND` z fixture.
- Pre jeden pozorovaný pokus vyber iba jeho riadky `A1_PAYMENT_BOUNDARY` a zodpovedajúce JSONL pozorovania z existujúcich HTTP, payment intent, operation, observation, callback, booking, dispatch a payment event záznamov. DB čítaj iba v schválenom disposable prostredí. Agregované worker metriky dopĺňajú kontext a samy nekorelujú konkrétny intent. Prenos vybraných záznamov je manuálny. Neimportuj celé logy ani raw PSP payloady.
- Pridaj `--observations <PRIVATE_JSONL>` k `verify`. Polia pozorovania sú `timestamp`, `phase` a `result`, voliteľne `code`, číselný `http_status`, `operation`, `state_before`, `state_after` a lokálne identity `correlation_id`, `operation_id`, `payment_intent_id`, `booking_id`, `provider_id`. JSON aj Spring log prijímajú ISO 8601 s `Z` alebo explicitným `±HH:MM` a až deviatimi desatinnými miestami sekundy. Export normalizuje na UTC s milisekundami a `Z`. Poradie importovaných udalostí používa okamih s presnosťou vstupu a preflight ostáva prvým záznamom. Chýbajúca zóna, neplatný dátum, posun alebo neurčený posun `-00:00` znamenajú `INVALID`. Zdieľaný report obsahuje `candidate_id`, `diagnostic_run_id`, `events`, `unobserved_phases` a `first_observed_boundary`. Predplatobné udalosti bez identity priraď iba na základe zachovanej korelácie pokusu. Chýbajúce korelácie majú `null`, chýbajúce fázy ostávajú explicitné a dva identifikované intenty spôsobia `INVALID`.
- Export overuje slovníky fáz, stavov a kódov, vytvára neexportované náhodné HMAC tajomstvo na aliasovanie v rámci jedného reportu a ignoruje ďalšie polia. Tým sa do verejného reportu nedostane bearer, OAuth, cookie, checkout URL, karta, PII ani provider payload. Hash deklarácie zahŕňa výhradne necitlivé klasifikácie. Report uvádza pozorovaný prvý neúspešný krok. Pri dierach v evidencii môže byť skutočná prvá chyba skoršia.

Reálny GoPay Sandbox, OSRM a staging E2E vyžadujú samostatné gates. Súvisiace závislosti sú #25, #26, #27, #28, #66, #82 a #83-A3. [Sandbox audit](../audits/SANDBOX-AUDIT-01.md) · [GoPay runbook](gopay-sandbox.md).

#83-A používa disposable PostGIS a loopback HTTP fixtures. Pre hosted overenie treba konkrétny artefakt, schválené provider nastavenia a podporovanú klientsku zostavu podľa release kontraktu. [Offline konfigurácia a evidencia](../product/full-ride-integration.md#offline-ride-83a).
