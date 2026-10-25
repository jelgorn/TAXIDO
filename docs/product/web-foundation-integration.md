# TAXIDO · frontend integration: odovzdanie pred merge

Dátum: 25. 10. 2026, Europe/Bratislava. Toto je integračný záznam fáz A–C požiadavky Repository Consolidation. Architektonický audit a cleanup sa vykonajú až po dokončení konsolidácie. I02 login nie je súčasťou práce.

## Git preflight a ochrana dokumentov

Hlavný checkout `TAXIDO1.0` zostáva na `ci/backend-validation`, HEAD `b0d2332953c8aa572439fffbfa494c834fb36e5b`. Má päť pôvodných nesledovaných product dokumentov a žiadne tracked úpravy. Frontend vznikol v samostatnom `TAXIDO-WEB` na `feature/web-foundation`; pred ukladaním obsahoval iba očakávané web zdroje, dokumentáciu a vizuálne dôkazy.

Overené statusy oboch checkoutov, tracked/untracked/ignored súbory, worktree list, branch -vv, remote a graf histórie. `git fetch origin` aktualizoval `origin/main` na `8d80b0a690c7c8088a0e95f553b2d11160403832`. [PR #3](https://github.com/jelgorn/TAXIDO/pull/3) je MERGED a [backend CI na tomto main](https://github.com/jelgorn/TAXIDO/actions/runs/40211954795) má SUCCESS.

Päť dokumentov bolo byte-for-byte zhodných v oboch checkoutoch. Záloha mimo oboch worktrees:

```text
C:/Users/Sebastián Šatan/source/repos/TAXIDO-consolidation-backup-20261025-175955/
  legacy-feature-inventory.md
  frontend-api-gap-analysis.md
  frontend-mvp-roadmap.md
  web-information-architecture.md
  web-design-foundation.md
  checksums.json
```

SHA-256 zálohy, oboch súprav aj pôvodných hashov z etapy 4B sú zhodné; presné hodnoty obsahuje manifest zálohy a [historický evidence index](web-foundation-evidence/README.md). Pred rebase sa kontrola zopakovala. Overenie Git blobov po stagingu navyše potvrdilo, že index nemení ani bajty týchto piatich dokumentov. Pôvodné tri reporty obsahujú prázdny riadok na EOF, ktorý `git diff --check` pri ich prvom pridaní označuje; zámerne nebol odstránený. Nové frontend zdroje a evidence prešli whitespace kontrolou samostatne.

## Uloženie foundation a aktualizácia vetvy

Foundation bola uložená commitom `feat(web): implement responsive TAXIDO foundation`. Ešte nepublikovaná a čistá vetva bola následne rebased na aktuálny `origin/main` bez konfliktov; foundation commit po rebase je **8c43b69**. Nepoužil sa cherry-pick CI commitov, force push, reset, clean ani stash. Výsledné backend zdroje, Flyway, Android, infra a backend workflow sú zhodné s aktuálnym main.

Zahrnuté: React/TypeScript/Vite/Router foundation, šesť verejných stránok, osem neprístupných shellov, 404, CSS tokeny, cookie/public-auth HTTP hranica, unit/browser testy, README, päť nezmenených reportov a relevantné vizuálne dôkazy. Deväť neosobných PNG screenshotov má spolu **815 066 bajtov**. Node modules, dist, build cache, .env, lokálne logy, Playwright reporty a browser traces sú ignorované a neboli pridané do commitu. Kontrola známych formátov privátnych kľúčov a access tokenov v nových zdrojoch/dokumentoch nenašla zhodu; nejde o univerzálny secret audit.

Nový samostatný `.github/workflows/frontend-ci.yml` používa Node 24, npm ci, typecheck, lint, unit testy a produkčný build. Má read-only permissions, checkout bez persistovaných credentials, npm cache viazanú na web lockfile a actions pripnuté na overené commit SHA. Existujúci backend CI sa nemení. Browser suite zostáva lokálne overená a nie je predstieraná ako súčasť nového jednoduchého CI jobu.

## Overenie pri konsolidácii

Lokálne Node **24.19.0**, npm **10.9.0**, Windows a dostupný Microsoft Edge **156.0.4314.42**:

| Kontrola | Výsledok |
|---|---|
| npm ci | PASS; 240 packages, audit 241; 0 zistených vulnerabilities v čase behu |
| typecheck | PASS |
| lint | PASS |
| unit a navigačné testy | **74/74 PASS**, 2 files |
| production build | PASS; rovnaké runtime JS/CSS artefakty ako v etape 4B |
| browser testy | **15/15 PASS**, nový beh 30.6 s |
| viewport merania | 174 záznamov: 150 bežných, 18 pri 200 % texte, 6 otvorených menu; 0 overflow |
| axe | 60 kontrolovaných auditov bez violations |

Rebase pridal iba zlúčené CI súbory; frontend runtime a dependency inputs sa nezmenili. Výsledok nového frontend workflow overí aj GitHub Linux runner. Backend Maven verify sa lokálne neopakoval, Java ani jej konfigurácia sa nemenila. Existujúci backend workflow na PR zostáva aktívny.

## Manuálna brána a ďalší postup

Zastaviť **pred merge frontend PR**. Neodstraňovať worktree ani duplicitné dokumenty v hlavnom checkoute. Záloha zostáva zachovaná.

Po používateľovom merge a úspešnom CI nového mainu pokračovať fázou D: fetch, porovnanie piatich lokálnych dokumentov a zálohy s commitnutým main; iba pri úplnej zhode odstrániť presne určené duplicitné untracked súbory; prepnúť hlavný checkout na main a pull --ff-only; potvrdiť kompletný web a ostatné moduly. Až po overení čistého a integrovaného frontend worktree ho odstrániť cez `git worktree remove`, bez automatického mazania vetiev.

Potom fázy E–F: audit skutočnej konsolidovanej štruktúry a dokument `docs/architecture/repository-hygiene-audit.md` s konkrétnymi dôkazmi, prioritami P0–P3, rozdelením SAFE CLEANUP / STRUCTURAL REFACTOR / KEEP AS IS a regresným plánom. Žiadne preventívne presuny Java packages alebo veľký refactoring. Na čisto dokumentačný audit sa Maven verify nespúšťa.
