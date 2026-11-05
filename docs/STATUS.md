# Stav a overenie TAXIDO

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT |
| owner | Maintainer repozitára; výsledky potvrdzuje vlastník príslušného gate |
| scope | Baseline, rozpracovaná práca, register overení a readiness hranice |
| sources | [Backend CI](../.github/workflows/backend-ci.yml), [Frontend CI](../.github/workflows/frontend-ci.yml), [runtime config](../backend/src/main/resources/application.yaml), [governance](GOVERNANCE.md) |
| checked_at | 2026-11-05 |
| checked_ref | f896fef6085d1afdb6aeedf115e0221d3ed7d529 |

Toto je datovaný stav kontroly, nie živý monitoring. Funkčný rozsah a zdrojové cesty vlastní
[FEATURE_MATRIX](FEATURE_MATRIX.md), autoritu tém [index](README.md).
**Neexistuje tu globálny PASS pre aktuálny pracovný strom ani schválenie release.**

## Baseline a WIP

CI-VERIFY-01 (5. 11. 2026): publikovaný aplikačný baseline a remote `dev` pri overení boli
`f896fef6085d1afdb6aeedf115e0221d3ed7d529`. Hosted výsledky patria merge checkoutu uvedenému nižšie,
nie dirty stromu ani neskoršiemu dokumentačnému commitu. Pri uzavretí bol checkout na `dev`,
index prázdny a mimo rozsahu zostalo 28 upravených, 20 odstránených a 57 untracked súborov.

Historický checkpoint DOC-02:

- Vetva pri kontrole: `dev`; HEAD `b35ab45f49d15affd274d8e4844e3531e16598c2` (3. 11. 2026).
- Lokálny `origin/dev` zodpovedal HEAD; remote refs neboli aktualizované cez fetch. `main` je predvolená GitHub vetva, `dev` pracovná podľa [workflow](development/workflow.md).
- Pred DOC-02: 29 upravených, 20 odstránených tracked súborov a 57 jednotlivých untracked súborov; staging bol prázdny. Tieto počty neobsahujú novú dokumentáciu DOC-02.
- Rozpracovaná prestavba Driver Androidu zahŕňa zdroje, testy, assets a runnery. Untracked Driver README, QA report a pôvodný design ZIP sa nepovažujú za súčasť commitnutého baseline ani za novo overenú autoritu.
- Pred DOC-02-FIX lokálny diff root AGENTS odstraňoval Screenshot & Evidence Policy. AGENTS-01 podľa výslovného rozhodnutia používateľa obnovuje jej safeguards v stručných projektových inštrukciách a odstraňuje kopírované generické coding guidelines; Karpathy a Ponytail sú spravované samostatne. Lokálne zmeny dvoch design skriptov a generovaného webového súboru zostávajú mimo rozsahu.
- Pôvodný DOC-02 vytvoril štyri kanonické dokumenty a úzko upravil koreňový README. Neskoršie dokumentačné/CI kontroly nepreukazujú funkčnosť rozpracovaného Android stromu.

Implementáciu, aktiváciu a ich zdrojové odkazy vlastní [FEATURE_MATRIX](FEATURE_MATRIX.md).
Tento dokument eviduje výsledky, gates a blokátory; neopakuje konfiguračné defaults.
Lokálne súkromné ani nasadené env hodnoty neboli pri dokumentačnej kontrole čítané alebo menené.

<a id="overenie"></a>
## Register overení

Identifikátory nižšie používa matica. Výsledok platí iba pre uvedený rozsah a revíziu.
`CI-BE` a `CI-WEB` zostávajú historickými ID behov #56/#53; odkazy z FEATURE_MATRIX nemenia význam.
Nové hosted výsledky majú samostatné ID `CI-BE-57` a `CI-WEB-54`.

Historická provenance Backend CI #56 a Frontend CI #53 bola overená v checkout logoch:

| Rola revízie | SHA |
|---|---|
| PR #15 head | `b35ab45f49d15affd274d8e4844e3531e16598c2` |
| PR #15 base | `89a44064ffd2c27e7af51a64d517838eb71e973f` |
| Skutočne testovaný checkout (`refs/pull/15/merge`) | `e4fbdaec1083225fcf11dd4450aa7084d2c66b2e` |

Provenance Backend CI #57 a Frontend CI #54 (5. 11. 2026, event `pull_request`, attempt 1):

| Rola revízie | SHA |
|---|---|
| PR #15 head | `f896fef6085d1afdb6aeedf115e0221d3ed7d529` |
| PR #15 base | `89a44064ffd2c27e7af51a64d517838eb71e973f` |
| Skutočne testovaný checkout (`refs/pull/15/merge`) | `c32c1da0a78bd2a347291620de3190d71e7c9e45` |

Head ani dnešný dirty pracovný strom sa nesmú zameniť za testovaný merge checkout.

| ID | Výsledok a presná revízia | Prostredie / scope / dôkaz | Hranice |
|---|---|---|---|
| S | Statická kontrola zdrojov 5. 11. 2026 pri `b35ab45f49d15affd274d8e4844e3531e16598c2` | Versionované zdroje, konfigurácie a testové definície; dirty súbory osobitne označené | Nie vykonaný aplikačný test; existencia testu nie je jeho PASS |
| CI-BE | **FAIL**, testovaný merge SHA `e4fbdaec1083225fcf11dd4450aa7084d2c66b2e` | [Backend CI #56](https://github.com/jelgorn/TAXIDO/actions/runs/41665445392), job 126019389471; Ubuntu 24.04, Java 21, Docker/Testcontainers, Maven verify; 2 080 testov, 1 failure, 0 errors/skipped | `FcmHttpProviderTest.errorsNeverInferInvalidRoutingFromInvalidArgument:26`: očakávané QUOTA, skutočné UNAVAILABLE. Sanitizácia/upload reportov PASS. Oprava adaptéra nie je súčasťou DOC-02-FIX/CI-01. |
| CI-WEB | **PASS**, testovaný merge SHA `e4fbdaec1083225fcf11dd4450aa7084d2c66b2e` | [Frontend CI #53](https://github.com/jelgorn/TAXIDO/actions/runs/41665445400), job 126019390746; Ubuntu 24.04, Node 24, npm ci, typecheck, lint, unit testy, backend-enabled build | Workflow nespúšťa Playwright, Android, live Spring journey ani provider/device gates |
| CI-BE-57 | **PASS** (GitHub conclusion SUCCESS), testovaný merge SHA `c32c1da0a78bd2a347291620de3190d71e7c9e45` | [Backend CI #57](https://github.com/jelgorn/TAXIDO/actions/runs/41960719401), job 127026176326; Ubuntu 24.04, Java 21, Docker/Testcontainers, Maven verify BUILD SUCCESS; 2 098 testov, 0 failures, 0 errors, 0 skipped; navyše 3 testy sanitizácie reportov PASS | Obsahuje 18 vykonaní FcmAdmissionTest a 3 FcmHttpProviderTest; žiadny failed step. Syntetické provider fixtures nepreukazujú reálny Firebase ani fyzické zariadenie |
| CI-WEB-54 | **PASS** (GitHub conclusion SUCCESS), testovaný merge SHA `c32c1da0a78bd2a347291620de3190d71e7c9e45` | [Frontend CI #54](https://github.com/jelgorn/TAXIDO/actions/runs/41960719424), job 127026176201; Ubuntu 24.04, Node 24, npm ci, typecheck, lint a backend-enabled production build PASS; 200 testov, 0 failures, 0 cancelled/skipped | Žiadny failed step. Bez Playwright, Android, live Spring journey a provider/device gates. npm audit upozornenia sú samostatná review položka nižšie |
| H-05C | Historicky reportovaný **PASS**; dokument deklaruje baseline/tested production source `9838d4b70d77cabcf4535016c7c9d404cdf7309c`; delivery dokument je v `b35ab45f49d15affd274d8e4844e3531e16598c2` | [WEB-NEXT-05C](architecture/web-customer-full-ride-e2e.md): 3. 11. 2026, nginx/Next/Spring/PostgreSQL 17.11; dva CASH/CARD automatické toky; syntetické routing/Matrix vstupy a Driver HTTP klient | Report zahŕňa scoped fixture/UI zmeny delivery. Presný finálny testovaný strom sme nezávisle neprepojili; nie nový PASS celého HEAD. Žiadny fyzický Android ani live Google. |
| N | **NOT_RUN v DOC-02**; testovaná revízia neexistuje, keďže sa beh nevykonal | Aktuálny dirty strom: nové buildy, backend/web/browser/Android testy, device a live provider gates | CI ani historické reporty nemožno preniesť na tento strom |

Pri DOC-02 boli CI výsledky a kroky 5. 11. znovu prečítané cez GitHub; workflowy neboli spustené ani opakované.
Dostupný commit lookup vracia PR behy; tento register netvrdí, že vyčerpáva všetky manuálne behy,
required checks alebo branch protection. Lokálne build reporty môžu miešať viac revízií; nie sú novým overením.

CI-VERIFY-01 push štyroch commitov na `dev` automaticky spustil #57/#54 cez otvorený PR #15;
dispatch ani rerun nebol potrebný. Pri uzavretí boli prečítané existujúce dokončené behy a logy.
Krok provenance v oboch joboch úspešne zapísal event, PR head/base a `git rev-parse HEAD`
rovnakým výstupom cez `tee` do logu aj job summary; hodnoty zodpovedajú tabuľke vyššie.
**Overenie CI-VERIFY-01 je uzavreté v uvedenom hosted rozsahu.** Implementáciu a aktiváciu naďalej vlastní FEATURE_MATRIX;
tieto výsledky neuzatvárajú Android overenie, živých providerov, fyzické zariadenia, vizuálny súhlas ani release gate.

Staršie Android [cross-app](product/android-cross-app-e2e.md), [I25 evidencia](design/cust03-evidence/README.md),
[push evidencia](product/mobile-push-evidence/README.md) a [navigation evidencia](product/android-navigation-evidence/README.md)
zostávajú pôvodnými checkpointmi. Ich baseline/delivery provenance sa tu neprepisuje ani nevyhlasuje
za aktuálny WIP PASS. Podrobnosti a testy sú dohľadateľné cez maticu.

## Nezávislé readiness gates

| Gate | Stav a overený rozsah | Podmienka uzavretia / zodpovednosť |
|---|---|---|
| Automatická verifikácia commitnutého backendu | PASS: CI-BE-57, iba checkout `c32c1da0a78bd2a347291620de3190d71e7c9e45` | BE-FCM-01 opravené v head `f896fef6085d1afdb6aeedf115e0221d3ed7d529` a overené hosted behom; historický CI-BE FAIL zostáva zachovaný. Žiadny PASS dirty WIP ani live integrácií |
| Automatická verifikácia commitnutého webu | PASS iba v scope CI-WEB-54, checkout `c32c1da0a78bd2a347291620de3190d71e7c9e45` | Browser/live integrácie majú vlastné výsledky; tento PASS ich nepokrýva |
| Rozpracovaný Driver strom | NOT_RUN / NEEDS_REVIEW | Driver maintainer uzavrie implementačný scope a vykoná relevantné kontroly nad identifikovaným stromom |
| Live Google Routes/Matrix/Maps/Navigation, OIDC a Firebase/SMTP | Aktuálne overenie NOT_RUN; historický D2B/D2-LIVE BLOCKED | [D2 podmienky](product/d2-live-validation.md), [config/IAM](product/d2-provider-configuration.md), [nákladové hranice](product/d2-cost-controls.md); prevádzkový vlastník potvrdí aktuálne oprávnenia a obmedzený live scope |
| Fyzické Android zariadenia | NOT_RUN pre tento stav | Obaja Android maintainers: GPS, screen-off/OEM, notifikácie, TalkBack a release varianty; emulátor ani Driver HTTP nie sú náhradou |
| Vizuálne schválenie | PENDING; nový súhlas v DOC-02 nebol poskytnutý | Výslovný súhlas vlastníka pre konkrétny UI stav; [design hranice](design/README.md) |
| Release readiness | NEEDS_REVIEW, žiadne GO | Technické/live/device/visual gates, signing/distribúcia, operácie a právne/payment schválenia; [pilot gates](product/d1-pilot-gates.md) |
| KMP/iOS | ON HOLD podľa [produktového rozhodnutia](product/mobile-product-architecture.md) | Nové produktové rozhodnutie po Android gates; nejde o implementované platformy |

Chýbajúce schválenie nemožno odvodiť iba z repozitára. BLOCKED v historickom runbooku je jeho datovaný
stav; DOC-02 neoveroval dnešné cloud účty, billing, súkromné credentials ani produkčné prostredie.

<a id="dlh"></a>
## Nevyriešené konflikty a ďalšie etapy

| Položka | Konkrétny dôkaz / ďalší krok | Vlastník a etapa |
|---|---|---|
| Chýba current architektonický overview/C4/ERD a formálny ADR register | [Target architecture](migration/target-architecture.md) je historický návrh. Vytvoriť malé referencie z kódu, bez kópie DDL/API. | Architekt, DOC-03 |
| Zmiešané webové generácie | [Web README](../web/README.md) obsahuje pending booking/quote tvrdenia aj novšie implementované toky a pôvodné web1 formulácie. Konsolidovať aktuálnu referenciu, zachovať históriu. | Web maintainer, DOC-03 |
| Staršie produktové/design tvrdenia | AD03 [CASH-only opis](product/automatic-dispatch-orchestration.md), design Git režim a V26 predpoklady v D2 nezodpovedajú celému checked_ref. | Vlastníci domén, DOC-03 |
| D1 reprodukcia | [Run-D1](../backend/demo/Run-D1.ps1) odkazuje na chýbajúcu web Playwright D1 konfiguráciu. Runbook NEEDS_REVIEW; žiadny nový D1 PASS. | Web/Android maintainer; DOC-03 označí rozsah, oprava runnera samostatne |
| DS-01 webový drift | [Audit](design/audit_ds01.py) číta už odstránenú webovú tokenovú cestu. Generator ani screenshot runnery neboli spustené. | Design/Web maintainer; DOC-03 určí autoritu, oprava nástroja samostatne |
| Neprenosné/poškodené staré odkazy | [Brand integration](branding/INTEGRATION.md) má chýbajúci Inter NOTICE cieľ; [legacy referencie](migration/legacy-references.md) smerujú mimo checkoutu. Zachovať pôvod a jasne označiť externé podklady. | Vlastníci dokumentov, DOC-03 |
| Automatické docs kontroly a OpenAPI | Existujúce CI nemá docs link/metadata/drift gate a v baseline nebol nájdený OpenAPI producent. Najprv stanoviť rozsah a kompatibilitu, potom kontrolu. | Repo/Backend maintainer, DOC-04 |
| Backend CI a Android WIP | FCM blokátor uzavretý: [adaptér](../backend/src/main/java/eu/taxido/backend/notifications/infrastructure/FcmHttpProvider.java) opravený v BE-FCM-01, commit `f896fef6085d1afdb6aeedf115e0221d3ed7d529`, hosted regresia CI-BE-57 PASS. Historická diagnóza: SynchronousQueue mohla odmietnuť send po dokončení Future pred dostupnosťou workera; lokálny loopback probe potvrdil UNAVAILABLE bez HTTP requestu. Driver WIP zostáva neoverený. | Backend gate uzavretý v CI-VERIFY-01; Driver maintainer rieši WIP samostatne |
| npm dependency audit | Frontend CI #54 pri npm ci hlási 9 vulnerabilities: 1 low, 8 moderate. Ide o samostatný dependency/security review, nie test failure; 200 testov aj build prešli. V CI-VERIFY-01 sa závislosti nemenili. | Web maintainer; triage a prípadné opravy s relevantným overením v samostatnej úlohe |

STATUS aktualizovať pri novom relevantnom behu, zmene blokátora alebo schválení gate.
Zachovať scope a testovaný SHA; historický výsledok nenahrádza novší zlyhaný beh.
DOC-03 ani DOC-04 sa týmto dokumentom automaticky nespúšťajú.
