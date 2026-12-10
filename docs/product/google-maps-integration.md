# I05.1 — Google Maps & Places

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT |
| owner | Web maintainer |
| scope | Webový výber miesta, mapa a podmienky aktivácie |
| sources | [Feature matica](../FEATURE_MATRIX.md), [PLACES-OPT-01](../STATUS.md#places-opt-01), [test webového kontraktu](../../web/tests/backend-contract/route.spec.ts) |
| checked_at | 2026-12-10 |
| checked_ref | b452701f98088e7f28e38b45d95935b1bac07639 (PR #124) + GOOGLE-ROUTING-01-FIX-01 |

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

## Mapa, konfigurácia a chyby

Commitnutý `web/public/map-config.json` má `enabled: false`. Na schválený Google režim potrebuje
web `enabled: true`, vlastné JavaScript Map ID a samostatný browser API kľúč s presným zoznamom
HTTP referrerov. Nastavte **Maps JavaScript API** a **Places UI Kit API** v Cloud projekte aj v
API obmedzeniach kľúča. Android má vlastný Places SDK tok a vlastnú konfiguráciu. Serverový
Routes kľúč a OAuth prihlasovacie údaje patria výhradne príslušnému serveru.
[Cloud nastavenie UI Kit](https://developers.google.com/maps/documentation/javascript/places-ui-kit/get-started) ·
[Obmedzenia kľúčov](https://developers.google.com/maps/api-security-best-practices) ·
[Android Places](android-customer-places.md)

Loader načíta konfiguráciu až pri otvorení editora. Pri zlyhaní inicializácie mapy ostáva
dostupná jednorazová poloha zariadenia. Ak sa načítal Places UI Kit, dostupné je aj vyhľadávanie
adresného náhľadu. Výber na fungujúcej mape alebo poloha zariadenia potvrdí bod pre odhad.
Presné podmienky použitia Google obsahu závisia od zmluvy a billing jurisdikcie.
[EEA podmienky](https://cloud.google.com/terms/maps-platform/eea/maps-service-terms) ·
[Brána #69](https://github.com/jelgorn/TAXIDO/issues/69)

Pri samostatne schválenom smoke vopred skontrolujte zostatok SKU na účte a kvóty. Otvorte jednu
lokálnu reláciu, vyhľadajte a vyberte jednu verejnú testovaciu adresu a ukončite reláciu po
zobrazení detailu. Náhľad neodosiela quote ani booking. Pre serverový routing platí vlastný
[lokálny runbook](../demo/README.md#google-routing-01).

## Overenie

Playwright kontrakt `web/tests/backend-contract/route.spec.ts` nahrádza Google skript
kontrolovanou fixture, blokuje ďalšie externé požiadavky a overuje konfiguráciu, kompaktný
detail a odmietnutie oneskorenej odpovede. Regresia pre chybu inicializácie overuje text a GPS
fallback. Výsledky staršieho I05.1 patria jeho vlastnej revízii.
[PLACES-OPT-01](../STATUS.md#places-opt-01) ·
[Historická evidencia I05.1](google-maps-evidence/README.md)
