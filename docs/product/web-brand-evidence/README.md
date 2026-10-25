# TAXIDO brand integration: overenie

Dátum: 25. 10. 2026, Europe/Bratislava. Repo `TAXIDO1.0`, vetva `dev`, základ `5bd9e75`. Dizajnový a integračný záznam: [INTEGRATION.md](../../branding/INTEGRATION.md).

## Lokálne kontroly

Node 24.19.0, npm 10.9.0; inštalácia cez existujúci lockfile (`npm ci`), bez zmeny závislostí. `npm ci` hlásilo 0 vulnerabilities.

| Kontrola | Výsledok |
|---|---|
| `npm run typecheck` | PASS |
| `npm run lint` | PASS |
| `npm run test` | PASS, 74 testov v 2 súboroch |
| `npm run build` | PASS, Vite 8.3.5 |
| `npm run test:browser` | PASS, 21 testov, 42.9 s |
| `git diff --check` | PASS |

Playwright používal headless Microsoft Edge 156.0.4314.42 a produkčný Vite preview. Existujúca foundation sada sa rozšírila o obe témy pri 200 % texte a čakanie na lokálne fonty; dôkazy sa ukladajú sem, pôvodná foundation evidencia sa neprepisuje.

- Všetkých 15 routov × 5 šírok (320, 375, 768, 1024, 1440 px) × 2 témy: **150 kontrol**, bez horizontálneho pretekania, s jedným main/H1 a focusom na nadpise; interaktívne ciele aspoň 44 × 44 px.
- 15 routov × 375/1440 px × 2 témy: **60 axe auditov**, 0 WCAG 2 A/AA a 2.1 AA porušení hlásených použitou sadou pravidiel.
- 15 routov × 320/768/1440 px × 2 témy: **90 kontrol pri 200 % texte**, bez horizontálneho pretekania, s reduced motion.
- Menu: otvorenie klávesnicou, poradie Tab, Escape a vrátenie focusu, zatvorenie po navigácii aj aktívnom odkaze, reset pri desktop šírke; skip link, focus indikátor a browser history.
- Žiadne produktové API ani externé požiadavky, žiadne page errors v matici routov. Disabled formulár a cenová akcia ostávajú neaktívne.
- Nové brand kontroly: názov homepage odkazu, prázdny alt bez duplicitného čítania, načítanie správneho SVG v oboch témach pri všetkých piatich šírkach, originálny pomer strán, načítanie fontov, kontrast textových párov, okrajov a focus tokenov, existujúce MIME/cesty ikon/fontov/OG assetu, pravdivý manifest a žiadna registrácia service workera.

Úplná matica: [responsive-checks.json](responsive-checks.json). Kontrast textu, hover/focus CTA a disabled poľa: [contrast-checks.json](contrast-checks.json). Obe témy prešli s CTA kontrastom 5.80:1.

Lighthouse 13.5.0, desktop profil, lokálny produkčný preview: performance **100**, accessibility **100**, best practices **100**, SEO **92**. LCP približne **0.77 s**, CLS **0**, TBT **0 ms**. SEO nález je existujúci SPA fallback pre chýbajúci `robots.txt`; indexačná politika patrí k budúcemu nasadeniu. [Súhrn merania](lighthouse-summary.json). Ide o laboratórne meranie jedného lokálneho načítania, nie terénne Core Web Vitals; INP nebol meraný.

## Nové screenshoty

Výška viewportu 960 px, full-page PNG, načítané lokálne fonty. Všetkých osem screenshotov bolo vizuálne prezretých; navyše sa prezreli informačné stránky, shell a 404 pri 1024 px. Logá nie sú filtrované ani naťahované. Testy overujú všetky routy aj pri menších šírkach.

| Stránka / viewport | Light | Dark |
|---|---|---|
| Homepage, desktop 1440 px | [home-1440-light.png](home-1440-light.png) | [home-1440-dark.png](home-1440-dark.png) |
| Homepage, mobile 375 px | [home-375-light.png](home-375-light.png) | [home-375-dark.png](home-375-dark.png) |
| `/jazda`, desktop 1440 px | [ride-1440-light.png](ride-1440-light.png) | [ride-1440-dark.png](ride-1440-dark.png) |
| `/jazda`, mobile 375 px | [ride-375-light.png](ride-375-light.png) | [ride-375-dark.png](ride-375-dark.png) |

Ďalšie dôkazy: [otvorené menu 375 px](menu-375-light.png), [pôvodná homepage desktop](before-home-1440-light.png), [pôvodná homepage mobile](before-home-375-light.png).

## Rozsah a limity

Bez zmien backendu, databázy, Androidu či autentifikácie. Bez Maven verify, manuálnych GitHub Actions, nového worktree a PR do main. Účty, mapy, ceny a objednávanie zostávajú pripravované. Produkčný origin a finálne OG URL nie sú vymyslené; postup doplnenia je v integračnom zázname. Automatizácia Edge nenahrádza reálne iOS/Android zariadenie ani manuálne overenie screen readerom.
