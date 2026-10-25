# I05 — Evidencia editora trasy

26. 10. 2026, vetva `dev`. Produkčný Vite build v Edge/Playwright, skutočný MapLibre/WebGL renderer, výhradne lokálny geografický fixture a syntetický draft. **TEST MAP** zobrazuje verejné Natural Earth hranice, nie produkčný podklad ani vypočítanú cestu. Automatizovaná sada nemá povolené externé mapové requesty.

| Zobrazenie | Screenshot |
|---|---|
| Desktop 1440 px, light | [PNG](route-1440-light.png) |
| Desktop 1440 px, dark | [PNG](route-1440-dark.png) |
| Mobil 375 px, light | [PNG](route-375-light.png) |
| Mobil 375 px, dark | [PNG](route-375-dark.png) |

Všetky štyri obrázky boli vizuálne skontrolované. Axe/200 % text/overflow sa automaticky kontrolujú aj pri 320 a 768 px v oboch témach. Dotykový scenár používa mobilný viewport s `hasTouch` a skutočný touchscreen tap. Výsledky, konfigurácia, bezpečnostné hranice a otvorené produkčné rozhodnutia sú v [implementačnom reporte](../web-route-editor.md).
