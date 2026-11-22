# I05 — Interaktívny editor trasy

26. 10. 2026, vetva `dev`, nadväzuje na I04. Verejná `/jazda` nahrádza neaktívne placeholdery funkčným editorom mapových bodov a kategórie. Zachováva dvojstĺpcový desktop, mobilný formulár, Brand Kit v3, Inter/Inter Display a light/dark režim. Cenové ponuky a objednávanie zostávajú nedostupné.

## Mapa a konfigurácia podkladu

Použitá je presne pripnutá **MapLibre GL JS 6.16.0** s vlastnými TypeScript typmi a CSS, bez React mapového wrappera. [Oficiálna dokumentácia](https://maplibre.org/maplibre-gl-js/docs/) popisuje samostatný Vite worker import; worker sa bundluje a servuje z rovnakého originu. Samotná knižnica sa importuje dynamicky až po získaní platnej konfigurácie. Mapa má počiatočné bounds Slovenska `[16.8,47.6]–[22.7,49.7]`, pan/zoom, značky A/B a číslované zastávky, výber kliknutím a presun značiek. Nevytvára spojnice ani cestnú geometriu.

Runtime konfigurácia je obyčajný statický súbor **`/map-config.json`** (`web/public/map-config.json`, po builde `web/dist/map-config.json`):

```json
{"styleUrl":null}
```

- V produkčnom builde `null` znamená nenakonfigurovaný podklad. Manuálny editor zostáva plne použiteľný; nepoužije sa žiadny komunitný ani demo fallback.
- Pri `npm run dev` na loopback hoste `localhost`, `127.0.0.1` alebo `[::1]` tento default vytvorí lokálny OSM raster štýl. Mimo loopbacku sa tento vývojový fallback nepovolí.
- Pre produkciu nastavte `styleUrl` na skutočný schválený MapLibre Style JSON poskytovateľa cez HTTPS alebo na vlastnú same-origin cestu. Príklad **cesty, ktorú prevádzkovateľ musí skutočne hostovať**, je `{"styleUrl":"/maps/style.json"}`. Nie je to nový backendový endpoint a taký súbor sa teraz nevymýšľa ani nedodáva. Zmena poskytovateľa potrebuje iba aktualizáciu konfigurácie/štýlu, nie React komponentov.
- Štýl môže mať raster/vector sources, príslušné tiles, glyphs/sprites a povinné source attribution. Prevádzkovateľ zodpovedá aj za vnorené URL v štýle a jeho súlad s podmienkami poskytovateľa. Top-level konfigurácia odmieta credentials v URL, protokolové relatívne cesty, nebezpečné protokoly a OSM/MapLibre demo hosty.
- Kľúče publikované v browserovom štýle môžu byť iba poskytovateľom určené verejné a obmedzené kľúče. Serverové secrets do konfigurácie nepatria.

Konfigurácia sa načíta s `credentials: omit`, bez cache, aby sa dala prevádzkovo zmeniť. **Toto nastavenie platí iba pre konfiguračný JSON.** MapLibre pre štýly a dlaždice používa vlastný transport so štandardnou HTTP cache, nie business HTTP adapter s `cache: no-store`.

## Lokálny OpenStreetMap režim

Vývojový raster používa presnú adresu `https://tile.openstreetmap.org/{z}/{x}/{y}.png`, tileSize 256, maxzoom 19 a viditeľnú atribúciu `© OpenStreetMap contributors` s odkazom na licenciu. AttributionControl má `compact: false`; atribúcia sa neskrýva ani na mobile. HTML má explicitné `Referrer-Policy: strict-origin-when-cross-origin` cez meta referrer, browser posiela vlastný User-Agent a platný origin Referer. Aplikácia neprepisuje identifikáciu a neposiela tile requestom `no-cache` ani `no-store` hlavičky.

V súlade s [oficiálnou OSM Tile Usage Policy](https://operations.osmfoundation.org/policies/tiles/) sa ponecháva browserová HTTP cache rešpektujúca Cache-Control/Expires/ETag. Neimplementuje sa offline download, bulk scraping, pre-seeding, vlastný cache proxy ani prefetch oblastí/zoomov. Mapu používa iba aktuálny viewport. Automatické testy nikdy nesťahujú komunitné dlaždice. Tento vývojový režim nie je zvolený ani garantovaný produkčný provider. Pri manuálnom lokálnom použití smerujú požiadavky na dlaždice priamo k poskytovateľovi a zodpovedajú oblasti zobrazenej v mape.

## Jeden RouteDraft

`web/src/features/route/draft.ts` definuje čistý model a reducer bez závislosti od mapovej knižnice, session alebo HTTP:

- `RoutePoint`: `{latitude: number, longitude: number}` pre validné body.
- `PointInput`: `{latitude: string, longitude: string}` pre rozpracované polia vrátane prázdneho alebo neplatného vstupu. Nevzniká druhá kópia validných súradníc vo formulári alebo mape.
- `RouteDraft`: pickup/dropoff PointInput, najviac 8 stops so stabilnými UI ID a PointInput, `vehicleCategory` a zatiaľ vždy prázdna budúca `quoteId` referencia.
- Stabilné ID zastávky sa používa iba na výber, reorder a React key; neprechádza do API DTO. Poradie poľa stops je poradie cesty.

Mapa vždy odvodzuje značky z aktuálne validných draft bodov. Zmena manuálneho vstupu ihneď presunie značku; neplatný/rozpracovaný bod sa na mape nezobrazuje ako stará platná poloha. Klik alebo dragend zaokrúhli mapové čísla na 7 desatinných miest a zapíše ich do rovnakého reduceru. MapLibre drží iba prezentačnú kameru a odvodené značky, bez samostatného route store. Zmena trasy, poradia, počtu zastávok, kategórie aj reset zruší quote referenciu. Žiadny Redux, globálna server-state cache ani offline queue nevznikli.

## Validácia a UX

Kontrakt bol read-only overený proti `pricing/api/QuoteController.java`, `pricing/domain/RouteRequest.java`, API gap analýze a I05 roadmapy. Backend ani databáza sa nemenia.

| Pravidlo | Implementácia |
|---|---|
| Povinné pickup/dropoff a pridané stops | Každý bod musí mať obidve súradnice |
| Šírka −90…90, dĺžka −180…180 | Konečné čísla v uzavretých rozsahoch |
| Najviac 7 desatinných miest | Manuálny vstup vyžaduje desatinnú bodku; ôsme miesto sa odmietne, aj keď je nula. Mapové/GPS hodnoty sa pred zápisom zaokrúhlia |
| Najviac 8 zastávok | UI zakáže pridanie deviatej a reducer ju tiež odmietne; mapper kontroluje aj umelo nadmerný draft |
| Susedné rôzne body | Numerické porovnanie v poradí pickup → stops → dropoff, vrátane `48.1 == 48.1000` a signed zero. Nesusedné opakovanie je povolené podľa backendu |
| Kategória | Presné hodnoty ECONOMY/BUSINESS/FIRST_CLASS/XX7; názvy Economy/Business/First Class/XX7, bez tvrdenia o cene, kapacite alebo výbave |

Natívne radio inputs majú klávesnicové šípky, vybraný stav a focus. Každé súradnicové pole má label a naviazané chybové hlásenie. Kontrola trasy presunie focus na prvé neplatné pole. Výber bodu je zreteľný vo formulári aj v mape; mobilné tlačidlo výberu presunie focus a pohľad na mapu. Stops sa dajú posúvať tlačidlami a odstrániť bez drag-only ovládania. Ovládacie prvky majú aspoň 44 px, mapu dopĺňa plnohodnotná manuálna alternatíva.

Pri chybe konfigurácie, WebGL, štýlu alebo podkladu zostáva použiteľný manuálny editor. Konfiguračný request má 8-sekundový deadline, mapové načítanie 15-sekundový informačný timeout a výslovné tlačidlo opätovného načítania. Úspešná kontrola zobrazuje iba pripravenosť lokálneho návrhu a kategóriu. `Zistiť cenu` zostáva deaktivované s vysvetlením I06; jazda nie je potvrdená.

## Geolokácia a session lifecycle

`Použiť moju polohu` zavolá raz natívne `getCurrentPosition` až po výslovnej akcii. Používa browser permissions, `timeout: 10000`, `maximumAge: 0`, bez vyžiadania trvalého sledovania. Výsledok sa zapíše iba do bodu vybraného pri akcii. Odmietnutie, timeout, nedostupnosť a neplatný výsledok majú zrozumiteľnú správu; manuálny výber je stále dostupný.

Neskorý callback sa ignoruje po ďalšej úprave/výbere bodu, resete, odpojení editora alebo zmene účtu. Nie je tu `watchPosition`, odosielanie GPS do backendu, URL hash ani localStorage/sessionStorage pre polohové dáta.

`RideShellPage` používa existujúci stav AuthSession. Počas overovania/chyby/odhlasovania editor nepripája; pre anonymous aj authenticated je dostupný. Kľúč `generation:accountId` zruší starý draft pri zmene session. MapLibre inštancia, listenery, značky a requesty konfigurácie sa pri unmount vyčistia. Aj existujúci session bootstrap pri návrate do focus môže draft zahodiť. Refresh stránky alebo odchod z routy začína nový draft; bezpečné automatické obnovenie sa nesľubuje.

## Hranica budúceho I06

`toQuoteRequest(draft)` vráti `null` pri neplatnej trase, inak presne `{serviceType:"TAXI",vehicleCategory,pickup,dropoff,stops}` s číselnými súradnicami a správnym poradím. Neodosiela sa. I05 neobsahuje POST quotes/bookings, klientsky výpočet ceny, ETA, vzdialenosť, geocoding, vozidlá ani navigačnú geometriu.

Budúce I06 musí vytvoriť quote cez AuthSession a aktuálny CSRF, prevziať cenu/metriky/platnosť zo servera, vyradiť starú odpoveď po zmene draftu/session a vyžiadať používateľovo potvrdenie. I05 lokálna validácia nepreukazuje routing coverage, existenciu cesty, platnú tarifu ani pripravenosť profilu na objednávku. Zodpovednosť zostáva backendu.

## Testy a vizuálna evidencia

Node 24.19.0 + npm 10.9.0, podľa engines a postupu v `web/README.md`. Na tejto stanici sa npm spúšťa cez explicitný Node executable; systémový `npm.ps1` používa vlastný Node 22 aj po zmene PATH. MapLibre inštalácia má pripnutý lockfile a npm hlásil 0 vulnerabilities.

| Lokálny príkaz | Výsledok |
|---|---|
| `npm run typecheck` | PASS |
| `npm run lint` | PASS |
| `npm run test` | PASS, 170 testov |
| `npm run build` | PASS |
| `npm run test:browser` | PASS, 136 testov (22 nových + 114 existujúcich), 2,2 minúty |

Nové unit testy pokrývajú 0…8 stops, deviaty stop, add/remove/reorder, povinné body, susedné numerické duplicity, presnosť a rozsahy, kategórie, map/GPS zaokrúhlenie, invalidáciu quote a reset. Konfiguračné testy overujú produkciu bez fallbacku, dev-only OSM a odmietnutie neplatných/demo URL.

Finálny beh má 43 nových unit testov a všetky kontroly prešli bez retry alebo vynechaných testov. Diagnostický drag test pôvodne uvoľnil myš pod hranicou viewportu; opravený test vykonáva skutočný presun v rámci zobrazenej mapy a kontroluje spätnú zmenu súradníc. Dočasné diagnostické logovanie bolo odstránené. Pri vizuálnej kontrole sa opravilo aj naťahovanie výšky mapového panelu existujúcim grid pravidlom.

Browser testy bežia so **skutočným MapLibre/WebGL rendererom** a explicitnými lokálnymi HTTP fixtures. Zdieľaný fixture celej mock browser sady blokuje každú externú požiadavku a zároveň pri takom pokuse zlyhá test. Mapový fixture je vlastný lokálny štýl nad 10 krajinami z verejných [Natural Earth dát](https://www.naturalearthdata.com/about/terms-of-use/), s viditeľným `TEST MAP` označením. Nie sú v ňom externé dlaždice, glyphs ani štýly; nejde o produkčný mapový podklad. Dáta, pôvod a licencia sú v `web/e2e/fixtures/README.md`.

Overuje sa skutočný klik/drag/touch, pan/zoom, synchronizácia formulára a značiek, stops/reorder/reset/reload, geolocation success/deny/unavailable/timeout/late callback, zmena účtu, chýbajúci aj zlyhaný podklad a zákaz quote/booking requestov. Axe WCAG A/AA a 200 % text bez horizontálneho overflow bežia pri 320/375/768/1440 px, light/dark. Existujúce foundation testy teraz kontrolujú aj načítanú mapu; staré assertions neaktívneho placeholdera boli nahradené testom aktívneho editora s neaktívnym quote.

[Screenshoty desktop/mobile light/dark](web-route-editor-evidence/README.md) používajú lokálny geografický fixture a označené syntetické drafty. Vizuálna kontrola zahŕňa layout, atribúciu, odlišné A/B značky a čitateľnosť. Historické screenshoty I03/I04 sa neprepisujú regenerovanými súbormi.

## Otvorené rozhodnutia

- Vybrať produkčného mapového poskytovateľa, licenciu, attribúciu, kvóty/SLA, štýl, hosting a pravidlá verejných kľúčov. Bez toho je produkčný podklad zámerne nenakonfigurovaný; manuálny editor funguje.
- Build upozorňuje na veľký samostatný MapLibre chunk (~1,10 MB, gzip ~298 KB) a worker (~519 KB). Knižnica sa už načítava dynamicky; prah warningu sa nezvyšoval a ďalšia optimalizácia sa nepredstiera.
- Skutočný komerčný provider, fyzické mobilné zariadenie a manuálny screen reader audit neboli overené. Automatické testy úmyselne nepoužívajú živé OSM tiles. Address selection/reverse geocoding patrí I11, serverový quote I06.

Backend, Identity, migrácie, DB, Android a existujúce Google smoke reporty sú nezmenené. Maven, GitHub Actions, PR, nový worktree ani produkčné nasadenie sa nespúšťali.
