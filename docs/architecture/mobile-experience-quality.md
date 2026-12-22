# Mobilná kvalita interakcií — Customer a Driver Android

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | NEEDS_REVIEW |
| owner | DA · Android maintainer |
| scope | Motion, scroll a refresh, spodná navigácia, stavy načítania a chýb v `mobile/customer-android` a `mobile/driver-android` |
| sources | Zdrojový kód oboch aplikácií, [design tokeny](../design/design-tokens.implementation.json), [Compose animácie](https://developer.android.com/develop/ui/compose/animation/quick-guide), [pull-to-refresh](https://developer.android.com/develop/ui/compose/components/pull-to-refresh), [Apple tab bars](https://developer.apple.com/design/human-interface-guidelines/tab-bars), [NN/g skeletony](https://www.nngroup.com/articles/skeleton-screens/) |
| checked_at | 2026-12-22 |
| checked_ref | `b0a3511a` na `codex/customer-ui-01` |

Vizuálne schválenie je **PENDING**. Výsledky overenia vlastní [STATUS](../STATUS.md#mobile-experience-quality-01-2026-12-22).

## Motion

| Rola | Hodnota |
|---|---|
| Stlačenie | 90 ms, škála 0,96 |
| Zmena stavu komponentu | 200 ms |
| Prechod obrazovky | 240 ms; hlavné sekcie fade, vnorená navigácia posun, späť opačne |
| Spodný panel | spring, tuhosť ~600, bez odrazu |
| Špendlík pri posune mapy | nadvihnutie 200 ms |

Zdroj: Customer `core/ui/design/TaxidoMotionTokens.kt` (generované), Driver `core/ui/DriverMotion.kt` (ručne).
Animácie sú prerušiteľné, nepodmieňujú business akciu a riadia sa systémovou mierkou animácií (0 = bez pohybu).
Počas vedenia jazdy Driver nepridáva dekoratívne ani nekonečné animácie. Haptika je len pri zmene sekcie, výbere
vozidla alebo hodnotenia a pri potvrdení potiahnutím; nesignalizuje úspech na serveri.

## Prvé zobrazenie mapy a poloha vodiča

- Obe mapy sa otvoria na uloženej systémovej polohe (iba na zacielenie kamery, neukladá sa), po čerstvej polohe sa
  plynulo posunú. Ak používateľ mapu medzitým posunie, kamera mu ju neprevezme. Bez polohy: Bratislava, zoom 12.
  Zoom: Customer 16 (približná poloha 12), Driver 15.
- Driver v prehliadacej mape kreslí vlastnú smerovú šípku (variant B, schválený 2026-12-22) namiesto modrej bodky
  SDK. Otáča sa podľa GPS kurzu od 1,5 m/s, inak drží posledný smer. `DriverPosition` počúva polohu len pri
  zobrazenej obrazovke, nič neukladá ani neodosiela. Počas navigácie zostáva ukazovateľ Navigation SDK.
- Uber, Bolt ani Lyft presné správanie mapy verejne nedokumentujú; pravidlá vychádzajú zo zaužívaného vzoru a
  Google príkladu s poslednou známou polohou.

## Scroll a obnovenie

- Iba natívny Android overscroll; stretch existuje od API 31, na API 26–30 je systémová žiara. Ak sa obsah zmestí
  na obrazovku, overscroll sa nemusí prejaviť. Nad mapou nie je žiadny zachytávač gest.
- Pull-to-refresh: Customer história, účet, profil; Driver história, zárobky, zoznam ponúk, účet.
  Nie je na mape, v editore trasy, checkoute, platbe, aktívnej jazde ani v detaile histórie vodiča.
- Opakované potiahnutie sa pripojí k prebiehajúcemu čítaniu alebo sa ignoruje. Pri chybe ostávajú predchádzajúce
  údaje; pri strate oprávnenia, zastaraní alebo zmene účtu sa zmažú.

## Spodná navigácia — viditeľnosť

Jeden vlastník na aplikáciu, rovnaký materiál na všetkých obrazovkách, bez blur efektu, neutrálny posuvný indikátor.

Customer (`app/CustomerNavigation.kt`):

| Destinácia | Panel |
|---|---|
| Domov, aktívne objednávky, história a jej detail, účet, profil, nastavenia, oznámenia | viditeľný |
| Pomoc | viditeľný; skrytý pri otvorení z aktívnej jazdy |
| Editor trasy, Places, mapový picker, výber vozidla, checkout, GoPay, overenie platby | skrytý |
| Detail aktívnej jazdy vrátane dokončenia a hodnotenia | skrytý |
| Prihlásenie, registrácia, expirovaná relácia, odhlásenie, otvorená klávesnica | skrytý |
| Opätovné overovanie tej istej relácie | viditeľný, neaktívny; údaje zákazníka skryté |

Nehodnotená jazda otvorená z histórie ukazuje hodnotenie aj panel.

Driver (`feature/driver/DriverNavigation.kt`); panel nahradil bočné menu:

| Stav | Sekcia |
|---|---|
| Domov, zoznam ponúk | Jazdiť |
| História | História |
| Zárobky | Zárobky |
| Profil, vozidlo, nastavenia, pomoc | Účet |
| Ponuka, aktívna alebo ukončená jazda, obnova príkazu, súhlasový dialóg, klávesnica, prvá kontrola pripravenosti | skrytý |
| Prebiehajúca operácia alebo prechod online | viditeľný, neaktívny |

## Stavy

- Skeleton iba pri prvom načítaní: Customer výber vozidla, história, detail, účet; Driver história, zárobky, ponuky, účet.
  Neobsahuje vymyslené ceny ani vodičov; pri vypnutých animáciách je statický.
- Vstupy: chyba po opustení poľa alebo po odoslaní, pri príslušnom poli; platný obsah ostáva.
- Customer chyby a hlásenia: `TaxidoFormFeedback`; vstupy `TaxidoTextField`.

## Známe obmedzenia

- Driver prihlásenie stále ukazuje jednu spoločnú chybu pri oboch poliach.
- Panel Driveru nemá potiahnutie medzi sekciami; nastavenia končia nad panelom.
- Rozbalený Customer panel trasy prekrýva mapu; logo Google sa dvíha nad panel. Overené bez kľúča, nie so živými dlaždicami.
- Blikanie pri prepínaní sekcií so skutočnou Google mapou vodiča nie je overené (test používal náhradnú mapu).
