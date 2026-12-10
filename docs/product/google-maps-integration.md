# I05.1 — Google Maps & Places

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT |
| owner | Web maintainer |
| scope | Aktuálny Next.js route editor a historický I05.1 checkpoint |
| sources | [Feature matica](../FEATURE_MATRIX.md), [overenie](../STATUS.md#google01), [lokálny runbook](../demo/README.md#voliteľný-google-režim-taxido-google-01) |
| checked_at | 2026-11-07 |
| checked_ref | 56a912e1db7434bd04697e6a95830e8587fa82fd + WIP TAXIDO-GOOGLE-01 |

## Aktuálny Web — PLACES-OPT-01

Route editor používa dva stabilné prvky `BasicPlaceAutocompleteElement` pre nástup a cieľ.
Widget spravuje predikcie a vlastnú reláciu. Nastavujeme slovenčinu, filter SK, 30 km bias okolo
Bratislavy a maximálne 160 znakov cez dokumentované `maxlength`. Aplikácia nepoužíva vlastný
debounce ani nečíta interné vstupy widgetu.

Výslovný `gmp-select` vracia ID. Vytvorí jeden `PlaceDetailsCompactElement` s názvom a adresou.
Po `gmp-load` sa čítajú ID a poloha zo zverejneného API detailu. Aplikácia neposiela
`Place.fetchFields()`. Obsahové prvky pre fotografie, recenzie, hodnotenia, hodiny, telefóny
a web nie sú pridané. UI Kit zobrazuje vlastnú atribúciu. Opakovaná udalosť rovnakého výberu
nevytvára druhý detail, timeout je 10 s a revízia draftu odmieta neskorý výsledok.

| Použitie | SKU |
|---|---|
| Načítanie mapy | Dynamic Maps |
| Basic Autocomplete s dopytom | Places UI Kit – Autocomplete per Session, `924B-2797-26F1` |
| Potvrdený výber | Places UI Kit Query, `0678-4F72-DA7C` |

Predchádzajúci widget pri úspešnej relácii končil v Place Details Enterprise + Atmosphere
kvôli `displayName`. Nový tok používa jeden detail Essentials UI Kit bez samostatného dopytu
Places API. [Basic Autocomplete](https://developers.google.com/maps/documentation/javascript/places-ui-kit/basic-autocomplete) ·
[Detail a obsah](https://developers.google.com/maps/documentation/javascript/places-ui-kit/place-details) ·
[SKU](https://developers.google.com/maps/billing-and-pricing/sku-details/places).

Výber Places je klientsky náhľad v pamäti. Pri ukážke sa neposiela do odhadu, cenovej ponuky
ani rezervácie. Mapový bod a poloha zariadenia zostávajú samostatným potvrdeným vstupom.
Náhľad Places sa nedá zmeniť na mapový vstup pretiahnutím značky ani automatickým zacielením kamery.
Voľný text bod nepotvrdí. [#122](https://github.com/jelgorn/TAXIDO/issues/122) nahrádza ručný
fallback z historickej požiadavky [#7](https://github.com/jelgorn/TAXIDO/issues/7). Web editor má
existujúci dvojbodový tok. VIA zostávajú v Customer Android a v serverovom kontrakte.

Google OFF platí pre commitnutý config a bežné testy. Po potvrdení zostatku a licencie
otvorte jediný lokálny opt-in, vyhľadajte a vyberte jednu verejnú testovaciu adresu.
Potvrďte jeden Basic autocomplete a jeden detail bez odoslania cenovej ponuky alebo rezervácie.
Zavrite opt-in po jednej relácii. [EEA §15–16](https://cloud.google.com/terms/maps-platform/eea/maps-service-terms) ·
[Brána #69](https://github.com/jelgorn/TAXIDO/issues/69).

## Historický checkpoint I05.1

26. 10. 2026, `dev`. Produktové rozhodnutie: Google Maps Platform je cieľový provider mapy, adresného výberu a budúceho routingu. MapLibre GL JS 6.16.0, jeho worker/CSS, runtime style URL, lokálny OSM fallback a geografický testovací fixture boli odstránené. [Historický I05 záznam](web-route-editor.md) a jeho screenshoty zostávajú zachované.

## Architektúra

`RideShellPage` zachováva existujúci session key `generation:accountId`. `RouteEditor` vlastní jediný `RouteDraft`, active point a dočasne otvorené vyhľadávanie. Žiadny druhý route model, uložené adresy, localStorage alebo globálny draft nevzniká.

`useGoogleMaps` načíta `/map-config.json` s `credentials: omit`, `cache: no-store` a 8 s deadline. Až po validácii importuje samostatný chunk `google-maps.ts`, ktorý používa oficiálny **@googlemaps/js-api-loader 2.1.3**, funkcie `setOptions` a `importLibrary`. Knižnice `maps`, `marker` a `places` sa vyžiadajú paralelne. Jazyk je `sk`, región `SK`, kanál `weekly`. Typy **@types/google.maps 3.66.7** sú iba vývojová závislosť. [Oficiálny loader](https://developers.google.com/maps/documentation/javascript/load-maps-js-api).

`RouteMap` je prezentačná vrstva: Google Map s počiatočnými bounds Slovenska, ovládaním kamery a odvodenými `AdvancedMarkerElement` A/B/číslované stops. Klik a dragend zapisujú čísla do existujúceho reduceru, ktorý zaokrúhli na najviac 7 desatinných miest. Ručná úprava bodu aktualizuje značku; neplatný bod ju odstráni. Zobraziť všetky body používa `fitBounds`. Kamera nie je obchodná trasa. Google ovláda myš, dotyk a klávesnicu; súradnicový formulár je plná keyboard alternatíva. [Advanced markers](https://developers.google.com/maps/documentation/javascript/advanced-markers/start).

Desktop zostáva formulár vľavo/mapa vpravo; pod 1024 px je mapa pod formulárom a výber bodu na ňu presunie focus/pohľad. Brand Kit v3 petrol/coral/ivory a existujúce theme tokens zostávajú. Google mapa používa `FOLLOW_SYSTEM`, Places dokumentované CSS vlastnosti a `::part(input)`. Google logo, atribúciu a provider controls aplikácia neprekrýva ani neskrýva.

## EHP a adresný výber

Podľa [EHP Places pravidiel](https://developers.google.com/maps/comms/eea/places) účinných od 8. 7. 2025 sú pri mape obmedzené Places API údaje okrem latitude, longitude a place_id. Uvedené obmedzenia sa nevzťahujú na Places UI Kit. Implementácia z tohto rozdielu vychádza; záväzná zostáva konkrétna zmluva a billing kontext prevádzkovateľa.

`PlaceSearch` vytvára **BasicPlaceAutocompleteElement** s výsledkami pre `sk`, bez filtra typov: mestá, ulice, adresy/čísla domov, prevádzky a významné miesta podľa dát Google. Text návrhov a atribúcia zostávajú vo widgete. Nezískavame `displayName`, `formattedAddress`, address components, fotografie ani viewport a nekopírujeme ich vedľa mapy. Prípadné budúce zobrazovanie detailov musí použiť povolený UI Kit alebo nový preskúmaný návrh. [Basic Autocomplete](https://developers.google.com/maps/documentation/javascript/places-ui-kit/basic-autocomplete).

Dokumentované udalosti Basic widgetu sú `gmp-select` (`event.place.id`) a nebublajúce `gmp-error`. Widget po výbere vymaže vstup. Nemá dokumentovanú udalosť zmeny adresného textu; aplikácia sa nespolieha na interné input udalosti, čítanie Shadow DOM ani DOM hacky. Používa tento explicitný lifecycle:

1. Používateľ zvolí **Vyhľadať / zmeniť adresu** konkrétneho bodu. Reducer okamžite vymaže obe pôvodné súradnice a quote referenciu; otvorí sa nový widget.
2. Neoverený text nemá platné súradnice. Pri `gmp-select` sa overí neprázdne opaque ID bez whitespace; nepredpokladá sa prefix `ChIJ` ani pevná dĺžka.
3. Počas overenia je widget cez dokumentované `disabled` zamknutý. `new Place({id}).fetchFields({fields:['location']})` vyžiada iba polohu. Basic widget sám nepotrebuje Places API; tento následný `Place.fetchFields` ho potrebuje.
4. Iba konečné lat/lng v rozsahoch ±90/±180 sa zapíšu do toho istého draftu. Vyhľadávanie sa zavrie a bod sa zobrazí v súradniciach a na mape. Žiadny vlastný text potvrdenej Google adresy sa neuchováva.
5. Zrušenie vyhľadávania, ručné/mapové/GPS úpravy, iný aktívny bod, kategória, reorder/remove/reset, logout alebo zmena identity odpoja starý widget. Lokálne request ID, zdieľaná revision a disposed guard odmietnu neskorý výsledok vrátane odpovede po novej voľbe. Serverový request nemožno cez `fetchFields` abortovať, iba ignorovať jeho výsledok.

Tento postup zámerne uprednostňuje overený výber pred voľne editovateľným potvrdeným labelom. [Udalosti, options a podporované CSS parts](https://developers.google.com/maps/documentation/javascript/reference/places-widget#BasicPlaceAutocompleteElement), [Place class](https://developers.google.com/maps/documentation/javascript/place).

## Runtime kontrakt a Google Cloud

Commitnutý `web/public/map-config.json`:

```json
{"enabled":false,"provider":"google","browserApiKey":"","mapId":"","language":"sk","region":"SK"}
```

Pre zapnutie nastavte pri nasadení `enabled: true`, skutočný **browserApiKey** a vlastný **mapId**. Kľúč musí byť neprázdny identifikátor, Map ID hexadecimálny identifikátor 16–32 znakov. Chýbajúce/neplatné hodnoty sú chyba, `enabled:false` je vypnutie. `DEMO_MAP_ID` sa odmietne. Žiadne demo/OSM fallbacky ani výnimky pre localhost neexistujú. Zmena kľúča, jazyka alebo Map ID po inicializácii loadera vyžaduje reload celej stránky; opakované načítanie knižnice s iným kľúčom sa nepokúša potichu prepísať existujúci Google runtime.

1. V samostatnom Google Cloud projekte pripojte billing a povoľte **Maps JavaScript API**, **Places UI Kit API** a **Places API (New)**. Posledné API slúži iba na následné získanie `location`. [UI Kit setup](https://developers.google.com/maps/documentation/javascript/places-ui-kit/get-started).
2. V Maps Management vytvorte vlastné **JavaScript Map ID** (vector alebo raster podľa schváleného nasadenia); pridajte ho do runtime JSON. Produkčne nepoužívajte Google demo Map ID. Cloud styling možno priradiť k tomuto ID; aplikácia lokálne nemení mapový štýl.
3. Vytvorte samostatný browser API key. Application restrictions = **Websites / HTTP referrers**, iba schválené produkčné originy a oddelené lokálne/staging originy. Používame `authReferrerPolicy: origin`, preto nastavte origin restrictions bez závislosti od konkrétnej cesty; uvádzajte správnu schému/host/port. Nedovoľte ľubovoľné weby. API restrictions obmedzte na uvedené tri API; nepovoľujte Routes API tomuto kľúču. [Bezpečnostné odporúčania](https://developers.google.com/maps/api-security-best-practices).
4. Browser key je verejný identifikátor viditeľný v JSON aj script URL, jeho ochranu tvoria restrictions/kvóty. Skutočné hodnoty necommitujte; upravte servovaný súbor prostredníctvom deploy konfigurácie. OAuth Client ID/Secret slúži inému prihlasovaciemu toku a nenahrádza Maps API key.
5. Nastavte rozpočty a upozornenia na billing, realistické API kvóty a monitoring chýb/usage. Budget alert nie je tvrdý limit výdavkov; kvóty nastavte osobitne pre dostupné metódy/SKU. Basic autocomplete a následné Place Details majú samostatné účtovanie; aktuálne sadzby overte v Console pred pilotom. Nepredpokladajte jeden spoločný autocomplete/Place Details session token.

Žiadny serverový Google Routes key, OAuth secret alebo backend credential nepatrí do web buildu/JSON. Ak nasadenie používa CSP, povoľte Google Maps/Places zdroje podľa aktuálnej oficiálnej CSP dokumentácie a overte konkrétnu politiku pri živom smoke; aplikácia žiadnu bezpečnostnú politiku automaticky neuvoľňuje.

## Chyby a cleanup

Bez konfigurácie sa Google loader ani skripty nenačítajú. UI pravdivo vysvetlí nedostupnosť a manuálny editor funguje. Neplatný JSON/HTTP, import rejection a Google `gm_authFailure` vedú k zrozumiteľnému error stavu; podporovaný callback sa pri unmount obnoví na predchádzajúcu hodnotu. Google import má 15 s deadline, mapa čaká na `idle` najviac 15 s; nedostupné Advanced Marker capabilities ani zlyhanie vytvorenia mapy nesmú zablokovať súradnice. Knižnica Places môže zlyhať samostatne a mapa zostane dostupná.

`gmp-error`, odmietnutý `fetchFields` (vrátane authorization/quota), neplatná alebo chýbajúca poloha a 10 s timeout ponechajú bod nevyplnený a umožnia ďalšiu voľbu/ručný vstup. Provider error objekty, ID, súradnice ani kľúče sa nelogujú do vlastnej telemetrie. Native Google chybové overlaye zostávajú viditeľné; aplikácia nepredstiera rozlíšenie každého interného tile/network zlyhania.

Unmount ruší konfiguračný fetch/timery, Google Maps listenery a DOM event listenery, nastaví `marker.map = null`, odstráni marker/widget DOM a vyčistí kontajner. Google Map nemá verejné `destroy()`; clearInstanceListeners a odstránenie aplikačných referencií ukončuje vlastníctvo editora. Google script zostáva page-global podľa loader kontraktu, neodstraňuje sa pri každom prepnutí bodu/session. GPS zostáva explicitné jednorazové getCurrentPosition bez watchPosition.

## Backend hranica a I06

Read-only audit: `RouteRequest`, `QuoteController` a `RoutingProvider` potvrdzujú body/max 8 stops/precision/enum kontrakt. Backend, Pricing, OSRM, DB a Android sú nezmenené. Výber adresy nepotvrdzuje cestnú dostupnosť, coverage ani tarifu. Frontend nevytvára polyline a nepočíta vzdialenosť, cenu ani ETA. Žiadny POST quotes/bookings nevzniká.

I06 pridá serverový Google Routes adaptér cez existujúci Java `RoutingProvider.route(RouteRequest)` a jeho `VerifiedRoute` validáciu. Server naďalej vlastní metriky, geografiu, Pricing a quote. Browser request zostáva v existujúcom `{serviceType,vehicleCategory,pickup,dropoff,stops}` kontrakte; Place ID/adresný text nepatrí do pricing DTO. Existujúca OSRM implementácia je použiteľná bez úprav z tejto etapy. Budúci quote musí viazať odpoveď na draft/session a vyžiadať potvrdenie ceny.

## Overenie a evidencia

Node 24.19.0, npm 10.9.0, Edge headless, produkčný Vite preview. Presné výsledky finálneho behu a [screenshoty desktop/mobile light/dark](google-maps-evidence/README.md) sú v evidencii. Spustenie z `web/`:

```text
npm run typecheck
npm run lint
npm run test
npm run build
npm run test:browser
```

Browser fixture zachytí výhradne Google bootstrap URL a vráti lokálny stub. Každá iná externá požiadavka je blokovaná a zlyhá test. Žiadne reálne platené Google požiadavky sa neodosielajú; nejde o živý Google Maps E2E. Stub zachováva public API tvar a zámerne neposiela text-change udalosti. Kontroly pokrývajú konfiguráciu/lazy loader, A/B/stops, klik/drag/pan/zoom/fit, ID/location, neplatné polohy, zmenu voľby, out-of-order results, logout/identity, quota/authorization/network, keyboard/touch/light/dark/200 % text/axe a nulové business mutácie. Unit testy overujú aj quote invalidáciu reducerom.

Dependency kontrola: `npm ls --all`, vyhľadanie starého rendereru v `web/src`, `web/dist`, `package.json`/lockfile a inventár výsledných assetov. MapLibre ani worker nesmú zostať v produkcii. Vite už nemá veľký MapLibre chunk/worker.

## Otvorené body a živý smoke

- **Živý Google test nebol vykonaný:** v repozitári nie je poskytnutý nakonfigurovaný Maps browser key/Map ID. Default zostáva vypnutý; úspech mockov nepotvrdzuje oprávnenia/billing/reálny renderer ani návrhy.
- Prevádzkovateľ musí dodať obmedzený key, Map ID, schválené originy, billing/quotas a vybrať cloud map styling. Reálne kľúče sa neposielajú do Git.
- Po konfigurácii manuálne overiť mapu Slovenska, logo/atribúciu, drag/keyboard marker, pan/zoom/fit, živé návrhy mesta/ulice/čísla domu/prevádzky a iba `location` detail, network/authorization/quota chyby. Overiť fyzický mobil, screen reader, light/dark a 200 % text vrátane skutočného widgetu a provider controls. Toto lokálny stub nedokáže potvrdiť.
- Zmluvný EHP billing kontext, privacy notice a poskytovateľské podmienky musí pred pilotom potvrdiť prevádzkovateľ. Live Google smoke/produkčné nasadenie ani I06 sa výsledkami tejto etapy nepredstierajú.

Práca a odovzdanie iba na `dev`; bez nového worktree, PR do main, GitHub Actions, Maven alebo deploy.
