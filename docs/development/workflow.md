# Každodenný vývoj TAXIDO 1.0

## GitHub Flow

GitHub je autoritatívny zdroj verziovaného kódu. Hlavný lokálny checkout `TAXIDO1.0`
je pracovné prostredie pre všetky sekvenčné implementačné úlohy. `main` je jediná
trvalá integračná vetva. Pre každú úlohu vytvor krátku pracovnú vetvu z aktuálneho
`main` v tom istom priečinku. Lokálne commity môžeš robiť priebežne. Pushni dokončenú
zmenu alebo zámernú zálohu.

### Bežný deň s Gitom a Codexom

Pred začatím úlohy skontroluj stav hlavného checkoutu. Prvý príkaz musí vrátiť
prázdny výstup. Pri rozpracovaných zmenách ich zachovaj a vyrieš ich s vlastníkom
pred pokračovaním. Samostatný worktree, klon ani kópiu projektu nevytváraj
automaticky. Izolovaný worktree použi iba pri preukázateľnej potrebe paralelného
vývoja alebo izolovaného testovania.

Po prepnutí na `main` povoľ iba fast-forward z `origin/main`. Vetvu vytvor až po
úspešnej aktualizácii a overení, že oba vypísané SHA sú rovnaké.

```powershell
git status --short
git switch main
git pull --ff-only origin main
git rev-parse HEAD origin/main
git switch -c feature/kratky-nazov
```

Codexu daj výsledok, rozsah a požadované kontroly. Po implementácii spusti relevantné
testy a daj diff aj výsledky na nezávislé review. Pred prevzatím zmeny skontroluj
`git status`, `git diff` a výsledky testov. Povolenie na commit, push alebo nasadenie
uveď samostatne. Do PR zahrň len súbory určené na integráciu.

```powershell
git add -- cesta/k/suboru
git diff --cached
git commit -m "Stručný popis zmeny"
git push -u origin HEAD
gh pr create --base main
gh pr checks --watch
```

Po nezávislom review a úspešnom **CI gate** na aktuálnom PR vykoná vývojár
**Squash and merge** manuálne.

### Overenie po squash merge

1. Na GitHube over stav PR `MERGED`, cieľovú vetvu `main` a SHA squash commitu
   (`mergeCommit.oid` z `gh pr view`). Po `git fetch origin main` over, že tento
   commit je súčasťou `origin/main`.
2. Na schválenom kandidátovi over úspešný **CI gate** a joby potrebné pre zmeny
   v squash commite. Zaznamenaj odkaz na beh, PR head SHA, PR base SHA a skutočný
   checkout SHA. Checkout over v riadku `tested_checkout` alebo v logu `actions/checkout`
   príslušných jobov. Pri dokumentačnom PR je zdrojom log jobu **CI scope**.
3. Porovnaj stromy príkazmi `git rev-parse '<checkout SHA>^{tree}'` a
   `git rev-parse '<squash SHA>^{tree}'`. Ak objekt testovaného checkoutu lokálne
   chýba, získaj ho z GitHubu a over jeho SHA pred porovnaním. Pri zhode stromov
   a dostatočnom pokrytí eviduj úspešný PR beh na checkoute s identickým stromom
   a hosted CI neopakuj. Výsledok behu patrí testovanému checkout SHA.
   Ak sa stromy líšia, pokrytie nestačí alebo chýba dôkaz o checkoute, označ
   integráciu `NEEDS_VERIFICATION` a vyžiadaj relevantné nové overenie.
4. S čistým pracovným stromom prepni hlavný checkout cez `git switch main`,
   synchronizuj ho cez `git pull --ff-only origin main` a over zhodu
   `git rev-parse HEAD origin/main`. Ak `main` medzitým pokročil, rozsah overenia
   stále patrí konkrétnemu squash commitu. Neskoršie integrácie majú vlastné overenie.
5. Dokončenú lokálnu pracovnú vetvu odstráň až po overení, že squash obsahuje
   celý očakávaný diff a lokálny tip neobsahuje ďalšiu neintegrovanú prácu.
   Použi `git branch -d`. Ak ho Git po squash merge odmietne pre neprítomnosť
   pôvodných commitov v histórii `main`, manuálne odstránenie cez `git branch -D`
   je prípustné len pre túto preukázateľne integrovanú vetvu.

Dočasný testovací worktree odstráň cez `git worktree remove` bez vynútenia až po
zachovaní unikátnej evidencie a overení, že v ňom nezostala neintegrovaná práca.
Nikdy automaticky nemaž neintegrované zmeny, záložné vetvy ani stash.

## CI a lokálne kontroly

**CI** sa spustí na PR do `main` a na explicitný dispatch. Push ani merge do `main`
nespúšťajú CI ani deployment. PR joby testujú checkout od GitHubu,
spravidla merge commit. PR head, base a testovaný checkout rozlišuj v logoch. Manuálny dispatch
testuje checkout zvolenej vetvy a spúšťa všetky štyri domény.

| Zmena | Vybrané joby |
| --- | --- |
| Web, Customer Android alebo Driver Android | Dotknuté klienty |
| Backend, DB migračná evidencia, infra, CI a ostatné spoločné cesty | Backend, Web a obidva Android joby |
| Bežná dokumentácia | Scope a **CI gate** |
| Manuálny dispatch | Všetky joby |

**CI gate** má stabilný názov. Kontroluje úspech scope a každého vybraného jobu, aj keď iný job zlyhá.
CI ruší zastarané behy toho istého PR, používa cache závislostí a token s `contents: read`.
Verifikácia PR nepoužíva staging credentials ani živých providerov.

Úplné CI na `main` spusti manuálne podľa potreby cez **Run workflow** alebo
`gh workflow run ci.yml --ref main`, napríklad po skupine implementačných úloh,
pred prípravou DEMO buildu, pred stagingom alebo release, alebo pri potrebe úplného
integračného overenia. Pred nasadením vyžaduj úspešný beh na presnom release SHA
a over provenienciu nasadzovaných artefaktov. Pre staging platia požiadavky
[staging workflowu](../../.github/workflows/staging-deploy.yml) na manuálny full CI
na `main`, SHA checkoutu a SHA-256 artefaktu.

- **Backend** · JDK 21, Maven wrapper, Docker/Testcontainers PostgreSQL/PostGIS a úplný
  `verify`. JAR sa ukladá s presným checkoutom, SHA-256 a kontrolou balených migrácií podľa staging preflight.
  Pri zmene verzie schémy aktualizuj release kontrakt aj staging preflight. [Testovacia evidencia](#backendová-testovacia-evidencia)
  sa exportuje aj pri úspechu. Lokálne z `backend/` spusti `.\mvnw.cmd --batch-mode --no-transfer-progress verify`.
- **Web** · Node 24.15.0, `npm ci`, typecheck, lint, unit testy, production build a Playwright
  preview s Google Chrome. Browser testy spúšťajú vlastný Next dev server s controlled režimom,
  so screenshotmi vypnutými. Z `web/` zopakuj `npm run typecheck`, `npm run lint`, `npm run test`,
  `npm run build` a `npm run test:browser`. [Podrobnosti](../../web/README.md).
- **Android** · Nezávislé joby používajú vlastné wrappery, compile SDK a JDK 21. V koreňoch
  aplikácií spusti `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest`.
  CI uloží APK, výstup signer kontroly a digesty. Ide o debug CI artefakty. Staging buildy
  majú vlastnú HTTPS konfiguráciu a evidované podpisy. [Ubuntu runner a jeho SDK](https://github.com/actions/runner-images/blob/main/images/ubuntu/Ubuntu2404-Readme.md#android).
- **Manuálny emulátor** · Párové heavy E2E spúšťaj na existujúcom controlled hoste s dvoma AVD
  cez [Customer runner](../../mobile/customer-android/scripts/run_cust03_cross_app.py) a
  [Driver runner](../../mobile/driver-android/scripts/run_integration_gate.py).
  Fixture, emulátory a oddelené APK musia byť pripravené vopred. Hosted CI kompiluje test APK.
  Samostatný hosted emulátor potrebuje overenú reprodukovateľnosť a spoľahlivý lifecycle oboch AVD.

## Backendová testovacia evidencia

Workflow [Backend CI](../../.github/workflows/backend-ci.yml) publikuje `telemetry.json` ako
`backend-test-telemetry-v1-<run_id>-<run_attempt>` na 7 dní. Pri zlyhaní Maven verify
zachováva `backend-surefire-<run_id>-<run_attempt>` na 7 dní so sanitizovanými
`surefire-NNN.xml` a vysvetlením v `README.txt`. Balíky obsahujú iba explicitne povolené polia.
Pred verify sa overí čistý checkout a neprítomnosť starej reportovej zložky. Export kontroluje
identitu pripnutú pred verify a vytvára novú výstupnú zložku pre daný pokus.

| Pole schémy v1 | Obsah |
| --- | --- |
| `schema_version`, `source` | Verzia, repozitár, volajúci workflow, job, udalosť, run/attempt, PR head/base, skutočný checkout a jeho Git tree |
| `toolchain`, `cache` | Verzie Java, Maven a Docker servera, image a distribúcia JDK, Maven dependency cache hit/miss/unknown |
| `test_configuration` | Overený predvolený Surefire 3.5.6 lifecycle, selektory, forky, reruns, skip, paralelizmus a stav geo a realtime opt-in. Pri nepodporovanej konfigurácii je blok `null` a evidencia neúplná. |
| `maven_verify`, `evidence` | Výsledok kroku, stav testov, počty zo súhrnu Surefire, úplnosť reportov a strojovo čitateľné dôvody |
| `observed` | Počet suites a invokácií, časy v sekundách a počty passed/failed/error/skipped za beh, suite a metódu |

`evidence.status=complete` znamená, že platné reporty súhlasia so súčtom Surefire z dokončeného
Maven kroku a ich identity boli rozpoznané. `expected_discovery=not_measured` platí aj pri kompletnej
evidencii. Na porovnanie behov použi množinu `(suite.class, method.class, method.method)`
a multiplicitu podľa jednotlivých stavov. Triedy vrátane vnorených a metódy overuje export
voči skompilovaným zdrojom testov. Číslovanie v kompatibilnom XML je pozičné. Parametrizované,
opakované a preťažené metódy majú spoločnú identitu bez argumentov. Dynamické a vlastné mená
sa nedajú vždy priradiť k deklarácii. Nerozpoznaná identita je `null` a rovnako ako duplicitný
Surefire label znamená neúplnú evidenciu. Časy skupín sú súčty nameraných invokácií a súčet
časov suites nemusí zodpovedať času celého jobu.

Effective POM overuje pripnutý Maven Help Plugin s limitom 180 sekúnd.
Export rozlišuje `configuration_timeout`, `configuration_maven_error`,
`configuration_xml_error` a `configuration_unsupported`. Pri zlyhaní Maven sondy log
obsahuje fázu, trvanie a návratový kód s povolenými signatúrami, prípadne časový limit
alebo číslo chyby spustenia. `unclassified` znamená, že výstup nemal rozpoznanú signatúru.
Maven výstup, URL, lokálne cesty a hodnoty prostredia sa zo sondy nepublikujú.
Benchmark vyžaduje overenú konfiguráciu aj rovnakú verziu hosted runner image.

Export rozlišuje zlyhanie pred Surefire, assertion failure, test error, skip, neúplné a poškodené
reporty a zrušený krok, ak GitHub dovolí export. Tvrdý timeout alebo zrušenie môže zastaviť
záverečné kroky. Chýbajúci artefakt znamená chýbajúcu evidenciu. Artefakt je doplnkový dôkaz
pre review. Publikovanie sériového JAR vyžaduje úspešný verify, kompletnú exportovanú
a nahranú evidenciu a úspešné kontroly balíka.

Na reprodukciu použi čistý checkout uvedený v `source.checkout_sha`, over `git rev-parse 'HEAD^{tree}'`
a z `backend/` spusti `./mvnw --batch-mode --no-transfer-progress verify` s provider režimom OFF
a bez geo a realtime opt-in. Pre hosted artefakt použi
`gh run download <run_id> -n backend-test-telemetry-v1-<run_id>-<run_attempt>` a over zhodu identity
s daným PR alebo dispatchom. Rollback je revert DEVOPS-01 cez PR. Obnoví sa pôvodný
failure sanitizer a Maven verify a balenie JAR používajú rovnaké vstupy.

### Experimentálne backendové shardy

PR a manuálny dispatch na `main` používajú autoritatívny sériový `verify` aj pôvodný formát artefaktu.
Na pracovnej vetve možno spustiť úplné CI s `backend_mode=benchmark-serial` alebo
`backend_mode=benchmark-sharded` a s `backend_cache=cold` alebo `warm`.

```powershell
gh workflow run ci.yml --ref devops/devops-02-backend-sharding -f backend_mode=benchmark-sharded -f backend_cache=cold
```

Sériový backend job aj sharded discovery povinne overujú RT-INGRESS cez Nginx a HTTPS
na loopbacku. V sharded režime táto kontrola prebehne raz pred oboma shardmi.

Discovery kompiluje testy a použije Surefire 3.5.6 scanner s overenou predvolenou effective
konfiguráciou a JUnit Platform discovery. Manifest v1 viaže Git checkout/tree, run/attempt,
konfiguráciu, toolchain, hash classpath, discovery a partition. Metódy vlastní vyberateľná
vonkajšia trieda vrátane vnorených a zdedených metód. Pri dynamických a parametrizovaných
metódach discovery zistí deklaráciu. Ich konkrétne invokácie vznikajú pri teste a evidencia
overuje nepretržité poradové indexy. Nepodporovaný descriptor, nerozpoznateľný report alebo
zmenená konfigurácia blokujú proof.

Partition používa medián per-suite časov v milisekundách z piatich warm shadow behov na verejných
runneroch zo vzorky v [PR #101](https://github.com/jelgorn/TAXIDO/pull/101). Obe skupiny musia
obsahovať triedu. Ďalšiu najdlhšiu triedu dostane shard s menším odhadovaným súčtom vrátane
prirážky štyroch sekúnd pre shard A za upload JAR-u. Pri zhode rozhoduje názov triedy a potom ID
shardu. Nová trieda dostane medián uložených časov. Každý shard beží
sériovo vo vlastnom Ubuntu runneri s lokálnym Linux Dockerom a existujúcimi Testcontainers fixturemi.
A vykoná `verify` a uloží interný JAR. B vykoná `test`.

Telemetria v2 je určená pre shardy. Zachováva sanitizované `observed.suites` a počty v1,
pridáva poradové indexy, `shard` s presným selektorom a väzbou na manifest a `maven_execution`
s lifecycle. Export vychádza z effective POM overeného pred spustením shardu a vyžaduje zhodu
Surefire verzie z reálneho behu. Diagnostické časovanie vypisuje súčty rozpoznaných časov štartu
Testcontainers a Springu a vykonania migrácií Flyway. Tieto časy sa môžu prekrývať.
Porovnanie multiplicity s v1 používa kľúč (suite, trieda, metóda) a počty po
stavoch. V1 ostáva formátom sériového behu. Export vynecháva hodnoty argumentov, raw reporty,
výstup testov a názvy podmienených skip dôvodov.

Proof vyžaduje úspech discovery a oboch shardov, oba reporty a candidate z rovnakého run/attempt.
Preverí disjunktnosť, očakávané triedy a metódy, multiplicitu, jedinú schválenú dvojicu opt-in
skipov, package guard, SHA-256 a provenance. Potom povýši rovnaké bytes pod existujúci názov
`backend-jar-<checkout>-<run>-<attempt>` s retenciou 14 dní. V tomto režime staging artefakt
neprevezme, pretože staging vyžaduje úspešný presný dispatch z vetvy `main`. Pri opakovaní
použi **Re-run all jobs**. Pokus s chýbajúcim manifestom, telemetriou alebo JAR-om z aktuálneho
attemptu zlyhá.

Benchmark porovnáva dispatch páry z rovnakého SHA bez súbežného prepisovania vetvy.
Cold backend použije nový runner bez obnovenia Maven cache. Warm backend používa izolované
kľúče podľa roly a build vstupov. Prvý miss pre danú rolu slúži na prehriatie a do warm vzorky
nepatrí. Striedaj serial a sharded. Z GitHub attempt metadát zaznamenaj čas od prvého backend
jobu po koniec jeho posledného povinného jobu, súčet wall časov backend jobov pre obsadenosť,
čas discovery/proof, čakanie jobov a dĺžku úplného CI. Porovnaj nájdené metódy, multiplicitu,
skips, nástroje a cache stav. Pred rozšírením vzorky skontroluj spotrebu a rozpočet. Na aktiváciu
treba aspoň 3 platné cold a 5 platných warm párov, najmenej 30 % úspory warm backend
mediánu a najviac +25 % warm runner occupancy. Vlastník schválil nový limit 4. 12. 2026.
Vyžaduje sa vyriešenie flaky testov, zachovanie coverage, assertions, proveniencie artefaktov
a CI trust a úspešné quality/release kontroly.

Rollback experimentu je dispatch v režime `serial`. Odstránenie experimentu sprav revertom
DEVOPS-02 cez PR. Sériový workflow ponecháva DEVOPS-01 telemetriu, testy, fixture aj staging trust.

## GitHub nastavenia pre jedného vývojára

Repo je private s default vetvou `main`. V GITHUB-FLOW-01 boli v **Settings → General → Pull Requests**
overené squash merge ako jediná povolená metóda a automatické odstránenie pracovných vetiev po merge.
API pre ochranu `main` a rulesets odpovedalo 403 s požiadavkou na vyšší plán alebo public repo.
Zoznam Environments je prázdny. Aktuálny plán ponechávame.

1. Každú zmenu do `main` integruj cez PR. Pred squash merge manuálne over úspešný `CI gate`
   a príslušné joby na aktuálnom PR head. Do `main` nepushuj priamo a nepoužívaj force push.
2. Ak sa ochrana sprístupní, podľa samostatného súhlasu nastav v **Settings →
   Branches → Add branch protection rule** pravidlo `main`. Zapni **Require a pull request
   before merging** s nulou povinných schválení, **Require status checks to pass before merging**
   a vyber skutočne vykázaný check **CI gate** z GitHub Actions. Zapni aktuálnosť vetvy pred
   merge a vynútenie pravidla pre administrátorov, ak je dostupné. Force push a mazanie
   `main` nechaj zakázané. Kým ochrana chýba, pred squash merge vývojár ručne overí úspech
   checku na aktuálnom PR a nevykoná priamy push do `main`. [Branch protection](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-protected-branches/about-protected-branches).
3. V **Settings → Environments → New environment** vytvor `staging` so zvolenou deployment
   branch `main`. Pridaj environment secrets podľa runbooku. `STAGING_CD_ENABLED` nastav na `true`
   až pre schválené okno. Ak plán aj vlastnícky model podporuje reviewers, povol manuálne
   schválenie bez nastavenia, ktoré jedinému vlastníkovi zakáže vlastný dispatch schváliť.
   Na private repozitároch je dostupnosť Environments, secrets a reviewers závislá od plánu.
   Ak environment secrets nie sú dostupné, CD nechaj neaktívne. Schválený operátor môže použiť
   rovnaký host príkaz manuálne s identickým overením artefaktu a privátnou autorizáciou.
   [GitHub Environments](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments).

## Vyradenie dev po schválení

Lokálne `main`, `dev`, `origin/main`, `origin/dev` a overený vzdialený stav mali
`6488d1fdd2046097b51141ec60cf0936de0d418c`. `main...dev` bolo **0/0**. DEMO-RC-02,
V46 a DEMO-DEC-01 boli lokálny dirty WIP na tomto základe. Pracovná vetva
`chore/ci-staging-readiness` prevzala WIP. Pred integráciou sú na GitHube aktívne samostatné Backend CI
a Frontend CI pre PR do `main` a manuálne spustenie. Merge ani v pôvodnom stave nespúšťa deployment.
Po prechodovom PR ukazuje nová verzionovaná CI aj CD na `main`.
Historické záznamy si ponechávajú pôvodné označenie `dev`.

1. Najprv lokálne skontroluj a osobitne autorizuj konsolidovaný diff vrátane V46 a RC-02.
   Cez PR integruj jeho zvolený rozsah do `main` a použi [overenie po squash merge](#overenie-po-squash-merge).
   Aktualizuj prípadné externé bookmarky a deployment odkazy.
2. Bezprostredne pred vyradením obnov remote tracking pomocou `git fetch origin --prune`
   a znovu skontroluj históriu cez `git log --oneline origin/main..origin/dev` aj
   `git log --oneline main..dev`. Over PR s base aj head `dev`, aktívne workflows,
   env branch policy, externé joby/skripty a všetky worktreey. Pri unikátnom commite alebo závislosti
   najprv urob zálohu, posúď jeho integráciu a do vyriešenia vetvu ponechaj.
3. Až po samostatnom výslovnom súhlase vyraď lokálnu vetvu cez `git branch -d dev`
   a vzdialenú `git push origin --delete dev`. Over `main` ako default a hlásenia GitHubu.
