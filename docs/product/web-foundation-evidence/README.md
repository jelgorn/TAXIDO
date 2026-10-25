# TAXIDO · etapa 4B: výsledok a dôkazy

Historický záznam ukončenej etapy 4B. Novšie uloženie do Gitu a prípravu PR opisuje [integračný záznam](../web-foundation-integration.md); päť pôvodných vstupných dokumentov zostáva nezmenených.

Overené **25. 10. 2026, Europe/Bratislava**, na Windows, Node **24.19.0**, npm **10.9.0**, Microsoft Edge **156.0.4314.42** cez Playwright **1.64.1**. Screenshoty a browser testy pochádzajú zo skutočného **produkčného Vite buildu**, servovaného lokálne na 127.0.0.1:4173. Nie sú to mockupy.

## Výsledok etapy

Implementovaných šesť verejných stránok, osem neprístupných customer/driver/admin shellov a 404. Header, desktop navigácia, mobilné menu a footer používajú iba existujúce routy. Homepage má samostatne navrhnutý desktop a prirodzený mobilný tok; `/jazda` má neaktívne označené polia a mapový priestor bez podkladov/dát. Žiadne credentials formuláre, ceny, jazdy, vozidlá, ETA, používateľské identity ani falošné úspechy.

Presná štruktúra projektu, routy, komponenty, tokeny, dependency matrix, spustenie a HTTP kontrakt sú v [web README](../../../web/README.md). Schválených päť reportov sa nemenilo; tento index zaznamenáva novú implementáciu oddelene od ich historického stavu.

## Screenshoty

Všetky snímky sú full-page; viewport pri zachytení **375 × 960** alebo **1440 × 960 CSS px**, device scale 1. Motív vyberá OS media preference, reduced motion je aktívne. Mobilné menu má samostatný záber v svetlej téme.

| Stránka | Desktop 1440 px | Mobile 375 px |
|---|---|---|
| Homepage, svetlá | [home-1440-light.png](home-1440-light.png) | [home-375-light.png](home-375-light.png) |
| Homepage, tmavá | [home-1440-dark.png](home-1440-dark.png) | [home-375-dark.png](home-375-dark.png) |
| `/jazda`, svetlá | [ride-1440-light.png](ride-1440-light.png) | [ride-375-light.png](ride-375-light.png) |
| `/jazda`, tmavá | [ride-1440-dark.png](ride-1440-dark.png) | [ride-375-dark.png](ride-375-dark.png) |
| Otvorené menu na homepage | — | [menu-375-light.png](menu-375-light.png) |

## Finálne kontroly

| Príkaz / kontrola | Výsledok |
|---|---|
| `npm ci` | PASS; čistá reprodukovateľná inštalácia 240 packages, audit 241, 0 zistených vulnerabilities v čase behu |
| `npm ls --depth=0` | PASS; žiadne invalid peer dependencies |
| `npm run typecheck` | PASS |
| `npm run lint` | PASS |
| `npm run test` | **74/74 PASS**, 2 test files |
| `npm run build` | PASS; 113 modulov; JS 272.98 kB / 85.72 kB gzip, CSS 14.62 kB / 3.44 kB gzip |
| `npm run test:browser` | **15/15 PASS**, finálny beh 34.3 s |
| Prístupnosť | **60 axe auditov**, 0 violations pre WCAG 2 A/AA + 2.1 AA kontrolované pravidlá |
| Sieť pri renderovaní stránok | 0 API volaní, 0 externých requestov, 0 page errors; browser assertions |
| Backend Maven verify | Neopakovaný, žiadna backend zmena |

Pri prvotnom npm install použil systémový npm.ps1 svoj Node 22.11 a vypísal engine warnings. Finálne inštalácie a kontroly už používali explicitne Node 24.19 s npm 10.9; nejde o obídenie peer/engine požiadaviek. Pri jednom opakovaní npm ci vzniklo Windows EPERM na natívnom Rolldown module, ktorý držal vlastný dev server. Po zastavení tohto servera prešlo npm ci bez zásahu do lockfile alebo force prepínačov.

HTTP unit testy používajú výhradne syntetické fixtures. Overujú prefix a odmietnuté cesty, cookie/omit rozdelenie, zákaz bearer/cookie hlavičiek, explicitný CSRF, prázdne telo/204, error kontrakt statusov 400/401/403/404/409/422/429/503, HTML/neplatné JSON, network/abort a absenciu replay mutácie. UI testy overujú všetky routy, jednu H1 a main, title/focus, CTA, neaktívne polia, menu vrátane aktívneho odkazu, back/forward a absenciu falošných volaní.

## Responzívne merania a vizuálna kontrola

[responsive-checks.json](responsive-checks.json) obsahuje **174 meraní**:

- **150** = 15 rout × šírky **320, 375, 768, 1024, 1440 px** × svetlá/tmavá téma. Každý záznam uvádza route, viewport a document scrollWidth/clientWidth. Všetky viditeľné odkazy, tlačidlá a polia majú aspoň 44 × 44 CSS px.
- **6** = otvorené menu na homepage pri 320/375/768 px v oboch témach, bez overflow. Samostatný test overil Enter/Space, Tab, Escape, návrat focusu, zatvorenie po navigácii a desktop/mobile reset.
- **18** = homepage, `/jazda`, `/prihlasenie`, `/admin/dispecing`, 404 a `/pre-vodicov` pri 320/768/1440 px s **200 % veľkosťou textu**. Overené nulové motion trvanie a žiadny overflow.

Zistené problémy boli opravené: pri 200 % texte pretekal header a minimálna šírka ride gridu; teraz sa header zalamuje a grid deti majú nulovú minimálnu šírku. Focus pri navigácii zostáva na H1 bez dekoratívneho obrysu; všetky interaktívne prvky majú zachovaný viditeľný keyboard focus. Prvé chyby browser testov zahŕňali aj meniaci sa názov menu tlačidla a ekvivalentné CSS jednotky 0s/0ms; testy používajú stabilný ovládací vzťah a číselné porovnanie nulového trvania.

Vizuálne boli otvorené skutočné screenshoty desktop/mobile a oboch tém. Hierarchia a CTA sú čitateľné, desktop ride má formulár vľavo a mapovú oblasť vpravo, mobile ich ukladá pod seba. Vo finálne kontrolovanom rozsahu nezostal známy problém s prekrývaním alebo horizontálnym pretekaním. Dizajn je zámerne neutrálny, finálny brand a obrazové assety nie sú schválené.

Limity: ide o desktop Edge automatizáciu so zmenou viewportu; Safari/Firefox, skutočné mobilné zariadenia a manuálny screen reader audit neboli vykonané. Zväčšenie testu mení text na 200 %, nie fyzické browser chrome alebo OS škálovanie. axe nepreukazuje úplnú WCAG zhodu. Core Web Vitals ani Lighthouse skóre sa nemerali. Skutočný backend cookie/CSRF lifecycle patrí do I02 a nebol spúšťaný.

## Git a zachovanie pôvodných vstupov

Pred implementáciou overené Git root, origin, worktrees a OPEN PR #3; vykonaný `git fetch origin`. Nový worktree **C:/Users/Sebastián Šatan/source/repos/TAXIDO-WEB**, vetva **feature/web-foundation**, vznikol z **1cd67942f2db63e982d9a53d49ffc4909a72a873**. Pôvodný checkout **TAXIDO1.0** zostáva na **ci/backend-validation**, HEAD **b0d2332953c8aa572439fffbfa494c834fb36e5b**, bez tracked úprav a s pôvodným nesledovaným docs/product.

[PR #3](https://github.com/jelgorn/TAXIDO/pull/3) sa počas práce zmenil na **MERGED**, merge commit **8d80b0a690c7c8088a0e95f553b2d11160403832**; GitHub mergedAt **2026-10-25T16:29:54Z**. Read-only `git ls-remote` potvrdil rovnaký aktuálny remote main. Feature vetva sa podľa zadania automaticky neaktualizovala a CI commit sa necherry-pickoval. Pred budúcim PR zostáva aktualizácia na finálny main samostatným krokom.

Zmeny sú iba `web/` a `docs/product/` v novom worktree: frontend zdroje, testy, README, skopírované reporty a nové dôkazy. Pôvodný prázdny web/.gitkeep nahradil skutočný frontend; public/.gitkeep zachováva miesto pre neskoršie schválené assety. Java backend, migrácie, PostgreSQL, Android, legacy a CI sa nemenili. Bez stagingu, commitu, pushu, resetu, clean, stash, force pushu, Issues alebo PR.

Strojový záznam finálnej kontroly rozsahu, vetiev a reportov: [git-checks.json](git-checks.json). `git diff --check` a kontrola trailing whitespace nových frontend zdrojov prešli.

Päť súborov bolo čítaných z pôvodnej absolútnej cesty, skopírovaných bez prepísania existujúceho odlišného obsahu a opakovane overených SHA-256; originál aj kópia sa zhodujú s úvodným hashom:

| Súbor | SHA-256 |
|---|---|
| frontend-api-gap-analysis.md | 112711f44bae34b68e51b66850c43569fc8831e66433de578c7047dafb684927 |
| frontend-mvp-roadmap.md | c53dc2fb8956c5751ccbac2d33e437711086984f16ea4fc4e0aee9c7e1b28a1c |
| legacy-feature-inventory.md | f408c86163df208afa521c6a553ff412f60a733f8cd2d552d8e9027bdcea1975 |
| web-design-foundation.md | a13a227451a35cec3fd14014c7cf47b50e86cca461bbfdd570fb98e6cb7e84d2 |
| web-information-architecture.md | 7b51d207ece88ab4db2c3144a326c8eec7acdae14d5114bd56b4cd18cfd6cbf4 |

## Pripravenosť na I02 a stop bod

Router, layout hranice, stavové stránky, neutrálne tokeny a otestovaný transport sú pripravené. Ďalšia etapa musí pridať skutočný CSRF bootstrap, cookie login 204, rotáciu, `/me`, koordinovaný refresh, logout a guards podľa servera. Public register/verify ostávajú oddeleným omit transportom pre I03. Foundation neposkytuje náhradnú autentifikáciu.

Etapa 4B je ukončená. I02, booking, mapy, registrácia, dispatch ani ďalšie plánované funkcie sa automaticky nezačali.
