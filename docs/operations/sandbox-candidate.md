# SANDBOX-FIX-01-A1 · Uzavretý kandidát

| Pole | Hodnota |
|---|---|
| type | RUNBOOK |
| status | CURRENT |
| owner | TAXIDO maintainer |
| scope | Spoločný provider-OFF kandidát z GitHub CI, kontrola integrity a offline diagnostika |
| checked_at | 2026-12-07 |
| checked_ref | Základ `49ea4fc5581620e08dc8e2dac2ded3b305546269` + A1 |
| sources | [STATUS](../STATUS.md#sandbox-fix-01-a1), [aktuálny staging preflight](../../ops/staging/preflight.py), [CI](../../.github/workflows/ci.yml) |

## Vytvorenie a kontrola kandidáta

1. Zvoľ čistú, presnú revíziu z `jelgorn/TAXIDO`. Použi úspešný beh `CI` so všetkými štyrmi build jobmi. Na PR je to spravidla syntetický merge checkout. Zober jeho plný SHA z `tested_checkout` v CI a sprístupni objekt v existujúcom checkoute pomocou `git fetch origin refs/pull/<PR>/merge`. Pri manuálnom full CI zvoľ preverenú vetvu alebo `main`; vtedy checkout zodpovedá head SHA behu. Pred použitím skontroluj zmeny zdrojov aj workflowu.
2. Priprav súbor mimo repozitára podľa [backend.env.example](../../ops/staging/backend.env.example). Doplň iba cestu k verziovaným `application-staging.properties`, JDBC URL izolovanej DB s názvom obsahujúcim `staging` a TLS `verify-full`, heslo runtime roly a verifikačné HMAC tajomstvo. Použi lokálne obmedzené ACL alebo mód `0600`. Evidencia klasifikuje formát a prítomnosť. Oprávnenia Windows ACL a dostupnosť DB vyžadujú samostatnú kontrolu.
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

Aktuálny runner je `CURRENT_CLOSED_V1`. Reuse aktuálnych staging kontrol zachováva `ROUTING_PROVIDER` pre OSRM (A3). Uzavretý režim vyžaduje aj všetky hodnoty providerov, schedulerov, delivery a checkoutu podľa OFF šablóny. V40 scenáre A/B zostávajú viazané na pôvodné session artefakty a samostatné finančné oprávnenia. Preflight končí pri konfigurácii, integrite a dôkazoch. Nemá prepínač pre deployment ani pre Sandbox admission.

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

- `RUNTIME_IDENTITY_VERIFIED`, `DATABASE_SCHEMA_VERSION`, `FLYWAY_CHECKSUM_VALIDATION` a `RESTORE_COMPATIBILITY` v offline reporte ostávajú `NOT_VERIFIED`. Release-level DB test použije presný checkout, disposable PostGIS a `RuntimeLeastPrivilegeIntegrationTest#validatesCandidateMigrationsOnDisposableDatabaseReadOnly`. Overí read-only spojenie, `validate`, applied schema a prázdny pending zoznam. Produkčné alebo existujúce staging DB sa pri A1 nepoužívajú. Restore gate vlastní #66.
- Lokálny diagnostický scenár používa výlučne fixtures. Spusť z `backend/` Maven wrapper s `-Dtest=GoPayPaymentGatewayTest,GoPayLifecycleIntegrationTest test`, potom z `ops/staging/` vykonaj `python -B -m unittest -v test_candidate test_candidate_diagnostics`. Simulovaný token HTTP 401 predchádza CREATE. Samostatný STATUS timeout má HTTP status `null` a ponechá výsledok `UNKNOWN`. Porovnaj s lokálne vyvolaným `BOOKING_BIND` z fixture a s preflight odmietnutím OSRM.
- Pre jeden pozorovaný pokus vyber iba jeho riadky `A1_PAYMENT_BOUNDARY` a zodpovedajúce JSONL pozorovania z existujúcich HTTP, payment intent, operation, observation, callback, booking, dispatch a payment event záznamov. DB čítaj iba v schválenom disposable prostredí. Agregované worker metriky dopĺňajú kontext a samy nekorelujú konkrétny intent. Prenos vybraných záznamov je manuálny. Neimportuj celé logy ani raw PSP payloady.
- Pridaj `--observations <PRIVATE_JSONL>` k `verify`. Polia pozorovania sú `timestamp` v UTC, `phase` a `result`, voliteľne `code`, číselný `http_status`, `operation`, `state_before`, `state_after` a lokálne identity `correlation_id`, `operation_id`, `payment_intent_id`, `booking_id`, `provider_id`. Zdieľaný report obsahuje `candidate_id`, `diagnostic_run_id`, `events`, `unobserved_phases` a `first_observed_boundary`. Predplatobné udalosti bez identity priraď iba na základe zachovanej korelácie pokusu. Chýbajúce korelácie majú `null`, chýbajúce fázy ostávajú explicitné a dva identifikované intenty spôsobia `INVALID`.
- Export overuje slovníky fáz, stavov a kódov, vytvára neexportované náhodné HMAC tajomstvo na aliasovanie v rámci jedného reportu a ignoruje ďalšie polia. Tým sa do verejného reportu nedostane bearer, OAuth, cookie, checkout URL, karta, PII ani provider payload. Hash deklarácie zahŕňa výhradne necitlivé klasifikácie. Report uvádza pozorovaný prvý neúspešný krok. Pri dierach v evidencii môže byť skutočná prvá chyba skoršia.

Reálny GoPay Sandbox, OSRM a staging E2E vyžadujú samostatné gates. Súvisiace závislosti sú #25, #26, #27, #28, #66, #82 a #83-A3. [Sandbox audit](../audits/SANDBOX-AUDIT-01.md) · [GoPay runbook](gopay-sandbox.md).
