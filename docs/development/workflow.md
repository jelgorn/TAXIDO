# Každodenný vývoj TAXIDO 1.0

## Vetvy

- `dev` je hlavná pracovná vetva pre každodenné commity a push.
- `main` je stabilný checkpoint dokončených etáp. Zmeny doň prichádzajú cez PR z `dev`.

Príkazy spúšťajte z koreňa vlastného checkoutu TAXIDO1.0 (`<repo>`); konkrétna lokálna cesta nie je podmienkou workflow.
Po práci aj po synchronizácii nechávame checkout na `dev`.

## Bežný deň

Z koreňa repozitára, s čistým pracovným stromom pred aktualizáciou:

```powershell
git switch dev
git pull --ff-only origin dev
git status
```

Urob zmenu a spusti relevantné lokálne kontroly. Pridaj konkrétne súbory,
skontroluj pripravený diff a vytvor zrozumiteľný commit:

```powershell
git add -- cesta/k/zmenenemu/suboru
git diff --cached
git commit -m "Stručný popis zmeny"
git push origin dev
```

Push do `dev` ani do `main` nespúšťa Backend CI alebo Frontend CI.
Tieto workflowy nemajú `push` trigger ani `paths` filtre. Nespúšťajú produkčné nasadenie.

## Manuálne GitHub Actions

Po zlúčení jednorazového konfiguračného PR do `main` otvor
[Actions](https://github.com/jelgorn/TAXIDO/actions), vyber **Backend CI** alebo
**Frontend CI**, klikni **Run workflow** a vyber vetvu `dev`.
`workflow_dispatch` musí byť prítomný aj v predvolenej vetve `main`.

Alternatíva cez GitHub CLI z koreňa repozitára:

```powershell
gh workflow run backend-ci.yml --ref dev
gh workflow run frontend-ci.yml --ref dev
gh run list --branch dev --limit 10
```

Spúšťaj potrebný workflow podľa zmeny; pri overení celej etapy oba.
Úspešné existujúce behy netreba opakovať bez novej zmeny.

## Provenance a rozsah CI

Oba workflowy po checkout vypíšu do logu a job summary udalosť, PR head SHA, PR base SHA
a skutočný `tested_checkout` z `git rev-parse HEAD`. Pri PR môže ísť o merge commit;
výsledok patrí tomuto checkoutu. Pri manuálnom dispatch sú PR hodnoty `not-applicable`
a testuje sa checkout zvolenej vetvy/ref. Súhrn nevypisuje obsah environmentu ani secrets.

Názvy kontrol zostávajú `Backend verify (Java 21)` a `Frontend verify (Node 24)`.
Backend overí sanitizačný nástroj ešte pred Java/Docker setupom; Maven verify,
Testcontainers a podmienený upload iba úspešne sanitizovaných failure reportov zostávajú zachované.

Aj docs-only PR do `main` spustí oba joby. Nepridávajú sa workflow-level path filtre ani
podmienené preskakovanie testov. Výkon šetria existujúce cache, rušenie starších behov toho istého PR
a absencia duplicitných push triggerov. Neoverené required-check pravidlá sa nemenia.
Android JVM, browser/HTTPS integračné, fyzické zariadenia a live providery zostávajú samostatné
lokálne/manuálne gates; nový Android hosted job vyžaduje overený JDK/SDK/Gradle setup pre obe APK.

## Dokončená etapa a PR do main

Po dokončení väčšej ucelenej etapy pushni `dev`, skontroluj diff voči `main`
a vytvor PR `dev → main`. Samotný každodenný commit nepotrebuje nový PR.

```powershell
git fetch origin
git diff --stat origin/main...dev
gh pr create --base main --head dev
```

PR do `main` automaticky spustí oba CI workflowy. Aj ďalší push do `dev`,
keď je tento PR otvorený, spustí kontroly cez udalosť `pull_request`.
Pred manuálnym merge over výsledky CI a rozsah zmien. Push po merge do `main`
ďalší duplicitný beh nespustí. Tento postup nezavádza automatické produkčné nasadenie.

## Synchronizácia po merge

S čistým pracovným stromom aktualizuj `main`, začleň ho do existujúcej `dev`
a pushni synchronizáciu. `dev` zostáva zachovaná pre ďalšiu etapu:

```powershell
git switch main
git pull --ff-only origin main
git switch dev
git merge --no-edit main
git push origin dev
git status
```

Merge `main` do `dev` funguje aj po squash merge PR, keď majú rovnaké zmeny
odlišné commity a samotný fast-forward `dev` nie je možný. Ak Git oznámi konflikt,
vyrieš ho a dokonči merge pred pushom; nepoužívaj force push.
Túto synchronizáciu vykonaj aj po manuálnom merge jednorazového konfiguračného PR.

## Lokálne kontroly

Spúšťaj kontroly relevantné k zmene; pred dokončením etapy celý príslušný balík.

Backend vyžaduje JDK 21 a bežiaci Docker s Linux containers.
Testcontainers používa izolovanú testovaciu databázu. Z koreňa repozitára:

```powershell
Push-Location backend
.\mvnw.cmd --batch-mode --no-transfer-progress verify
Pop-Location
python -B -m unittest discover -s .github/scripts -p 'test_*.py'
```

Frontend vyžaduje Node 24 (minimálne 24.15.0) a npm 10 alebo 11:

```powershell
Push-Location web
npm ci
npm run typecheck
npm run lint
npm run test
npm run build
Pop-Location
```

Pri zmenách navigácie alebo vzhľadu možno spustiť z `web/` `npm run test:browser`.
Predvolená [Playwright konfigurácia](../../web/playwright.config.ts) používa nainštalovaný
Google Chrome (`chrome`) a sama spúšťa vlastný Next dev server v explicitnom preview režime;
produkčný build nie je predpokladom tohto preview gate. Browser testy nie sú súčasťou Frontend CI.

Podrobnosti prostredia: [backend](../../backend/README.md) a
[web vrátane lokálneho výberu Node na Windows](../../web/README.md).
