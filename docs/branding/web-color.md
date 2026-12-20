# TAXIDO — farebná identita webu

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT |
| owner | Design System a Web maintainers |
| scope | Schválený farebný smer WEB-COLOR-01 a zavedené pravidlá zákazníckeho Next.js webu |
| sources | Zadanie WEB-COLOR-01, [globálne CSS](../../web/src/app/globals.css), [poradie importov](../../web/src/app/layout.tsx), [overenie](../STATUS.md#web-color-01) |
| checked_at | 2026-12-15 |
| checked_ref | `60762a0241516de28c579eb96ce648c832ee3963` + pracovný diff WEB-COLOR-01 |

## Identita a palety

TAXIDO používa neutrálne plochy a selektívny žltý akcent. Značkové farby sú **TAXIDO Yellow `#FFD200`**, **TAXIDO Black `#111111`** a **White `#FFFFFF`**. Značková žltá sa používa na malých akcentoch, napríklad na existujúcich značkách potvrdenia na úvode a v cookie oznámení. Čierna je primárna akcia vo svetlej palete a žltá v tmavej.

| Neutral | Hex | Neutral | Hex |
|---|---|---|---|
| 0 | `#FFFFFF` | 600 | `#525252` |
| 50 | `#FAFAFA` | 700 | `#404040` |
| 100 | `#F5F5F5` | 800 | `#262626` |
| 200 | `#E5E5E5` | 850 | `#1C1C1C` |
| 300 | `#D4D4D4` | 950 | `#111111` |
| 400 | `#A3A3A3` | 1000 | `#000000` |
| 500 | `#737373` | | |

Referenčná žltá škála, od najsvetlejšej. OKLCH je odvodené z hex v sRGB a zaokrúhlené na päť desatinných miest.

| Hex | L | C | H (°) |
|---|---:|---:|---:|
| `#FFFEFB` | 0.99696 | 0.00409 | 91.44512 |
| `#FFE9A3` | 0.93596 | 0.09126 | 92.68565 |
| `#FFD200` | 0.87692 | 0.17958 | 93.12994 |
| `#E8BF00` | 0.81672 | 0.16726 | 93.20482 |
| `#D2AC00` | 0.75639 | 0.15485 | 92.84537 |
| `#BC9A00` | 0.69692 | 0.14270 | 93.00612 |
| `#A68800` | 0.63615 | 0.13028 | 93.20557 |
| `#917700` | 0.57714 | 0.11825 | 93.58362 |
| `#7D6600` | 0.51770 | 0.10604 | 93.35067 |
| `#695500` | 0.45650 | 0.09347 | 93.03803 |
| `#564500` | 0.39674 | 0.08122 | 92.80493 |
| `#433600` | 0.33714 | 0.06911 | 93.94797 |
| `#322700` | 0.27734 | 0.05676 | 92.58010 |

Sémantické žlté `#FFF8C2`, `#FFE64D`, `#D9B200`, `#756100` a `#443900` majú vlastné kontrastné páry. Pri výmene odtieňa treba tieto páry premerať.

## Sémantické mapovanie v aplikácii

Primitíva v `globals.css` napájajú existujúce sémantické premenné. Tailwind aliasy, štýly `.tx` a `.tax` a pravidlá *.css importované cez `layout.tsx` používajú rovnaké roly. Svetlá paleta je predvolená. Existujúci selektor `.dark` obsahuje kompatibilnú paletu pre komponenty a schematickú mapu. Aplikácia aktuálne sama nepridáva triedu `.dark`.

| Rola | CSS | Svetlá | Tmavá |
|---|---|---|---|
| Brand / onBrand | `--brand` / `--on-brand` | `#FFD200` / `#111111` | `#FFD200` / `#111111` |
| Background | `--background` | `#FAFAFA` | `#111111` |
| Surface / raised | `--card` / `--surface-raised` | `#FFFFFF` / `#F5F5F5` | `#1C1C1C` / `#262626` |
| Text primary / secondary | `--foreground` / `--muted-foreground` | `#111111` / `#525252` | `#FAFAFA` / `#A3A3A3` |
| Border subtle / interactive | `--border` / `--input` | `#D4D4D4` / `#737373` | `#404040` / `#808080` |
| Action primary / onPrimary | `--primary` / `--primary-foreground` | `#111111` / `#FFFFFF` | `#FFD200` / `#111111` |
| Primary hover / pressed | `--primary-hover` / `--primary-pressed` | `#262626` / `#404040` | `#FFE64D` / `#D9B200` |
| Action secondary / onSecondary | `--secondary` / `--secondary-foreground` | `#F5F5F5` / `#111111` | `#262626` / `#FAFAFA` |
| Secondary hover | `--secondary-hover` | `#E5E5E5` | `#303030` |
| Action disabled / onDisabled | `--disabled` / `--disabled-foreground` | `#E5E5E5` / `#525252` | `#262626` / `#A3A3A3` |
| Tonal background / text | `--accent` / `--accent-foreground` | `#FFF8C2` / `#443900` | `#443900` / `#FFE64D` |
| Selected boundary | `--selected-indicator` | `#111111` | `#FFD200` |
| Selection mark / checkmark | `--selection-mark` / `--selection-mark-foreground` | `#FFD200` / `#111111` | `#FFD200` / `#111111` |
| Focus outline | `--ring` → `--focus-color` | `#756100` | `#FFD200` |
| Success text / background | `--success` / `--success-background` | `#166534` / `#DCFCE7` | `#86EFAC` / `#052E16` |
| Warning text / background | `--warning` / `--warning-background` | `#92400E` / `#FFF7ED` | `#FDBA74` / `#431407` |
| Error text / background | `--error` / `--error-background` | `#B91C1C` / `#FEE2E2` | `#FCA5A5` / `#450A0A` |
| Info text / background | `--info` / `--info-background` | `#1D4ED8` / `#DBEAFE` | `#93C5FD` / `#172554` |
| Destructive / onAction | `--destructive` / `--destructive-foreground` | `#B91C1C` / `#FFFFFF` | `#991B1B` / `#FFFFFF` |
| Destructive hover / pressed | `--destructive-hover` | `#991B1B` | `#B91C1C` |

Tmavý sekundárny hover `#303030` dáva hranici `#808080` kontrast 3.34:1. Voľba `#404040` by dala 2.63:1.

### Pravidlá pre komponenty

- Primárne tlačidlá používajú párovú farbu textu a ikon aj počas hover, pressed a načítavania. Na `#FFD200` patrí text a ikona `#111111`. Potvrdenie storna používa deštruktívny pár so samostatným foreground.
- Sekundárne a existujúce obrysové tlačidlá používajú neutrálne alebo transparentné povrchy. Kompaktné tónované odznaky majú vlastný pár farieb. Navigácia, karty histórie a prepínače používajú neutrálne zvýraznenie, kontrastnú hranicu alebo existujúce podčiarknutie podľa typu ovládania.
- Vstupy používajú interaktívnu hranicu, sekundárny text pre placeholder a kontrastný focus prstenec alebo hranicu. Hranice deliacich čiar sú subtílne. Priesvitný okraj tieňa dopĺňa nepriesvitný focus indikátor.
- Karty, dialógy, navigácia, checkout, história a formuláre ležia na neutrálnych povrchoch. Funkčné stavy používajú text, symboly a vlastné párové farby. Pri stavoch bez interakcie používaj explicitný kontrastný text so sivou plochou tam, kde existuje výplň.
- Malé značkové akcenty používaj striedmo. Zmysel ovládania nesmie závisieť od žltej na bielom. Na funkčné stavy patria vlastné sémantické farby. Registračné tabuľky si zachovávajú svoju funkčnú farebnosť.

### Wordmark TAXIDO

| Povrch | Produkčný súbor | Vzhľad |
|---|---|---|
| Svetlé pozadie | [taxido-wordmark-light.webp](../../web/public/assets/taxido-wordmark-light.webp) | Tmavé písmo `#111111` a žlté akcenty `#FFD200` |
| Tmavé pozadie | [taxido-wordmark-dark.webp](../../web/public/assets/taxido-wordmark-dark.webp) | Svetlé písmo `#FFFFFF` a žlté akcenty `#FFD200` |

Oba schválené varianty majú priehľadné pozadie a pomer strán 923 : 232. Zachovaj celý obraz vrátane značiek na okrajoch, priehľadnosť aj pôvodné farby. Nepoužívaj orez, deformáciu ani farebné filtre. Vyber variant podľa skutočného povrchu. Aktuálna hlavička a pätička úvodu preberajú svetlú paletu alebo existujúcu triedu `.dark` spolu so svojimi povrchmi. [Spoločný komponent](../../web/src/components/layout/BrandWordmark.tsx).

Wordmark patrí do pôvodných pozícií na webe. Favicon a samostatná aplikačná ikona majú vlastné podklady. Rozlíšenie, pôvod a overenie konverzie eviduje [WEB-FINAL-POLISH-01](../STATUS.md#web-final-polish-01).

### Variant B — Yellow Accent

Variant B nahrádza povoľovanie veľkej žlto tónovanej plochy pri výbere vozidla. Každá karta má `--card` a názov, cena aj opis používajú bežnú primárnu alebo sekundárnu farbu textu. Nevybratá karta má hranicu `--input` a prázdny kruh. Výber používa `--selected-indicator`, vnútorné zosilnenie hranice a malý žltý kruh s tmavou hranicou a fajkou. Rovnaká šírka CSS hranice zachováva rozmery a zarovnanie. Hover zachováva čitateľnosť výberu, zakázané možnosti používajú disabled farby a klávesnicový focus má samostatný odsadený obrys.

Produkčné kontroly Variant B overujú farby a geometriu v svetlej palete a pri vynútenej triede `.dark`. Galéria kandidáta a schválené pixelové referencie majú samostatný postup. [Webové testy a vizuálny súhlas](../../web/README.md#production-visual-regression-and-review-gallery).

#### Karta spôsobu platby

Vlastník schválil Variant B aj pre výber platobnej metódy. Celá karta tvorí popis natívneho radio ovládania v skupine „Spôsob platby“. Ikona a názov sú vľavo, stručný opis pod názvom, oficiálne logo GoPay a kruhový indikátor vpravo. V tmavej téme má originálne logo svetlý neutrálny podklad. Výber zvýrazňuje hranica podľa palety a kruh `#FFD200` s tmavou fajkou. Hover mení neutrálnu plochu a focus pridáva samostatný obrys bez zmeny rozmerov. Pri nedostupnej metóde je indikátor prázdny a ovládanie zakázané.

Jediná podporovaná karta „Platba kartou“ sa predvolí po potvrdení dostupnosti serverom. Karta iba zobrazuje výber. Pokračovanie k autorizácii má samostatné tlačidlo s overenou sumou a na mobile vyplní šírku panela. [Checkout](../../web/src/components/design/Checkout.tsx) · [Overenie](../STATUS.md#web-ux-payment-01).

### Objednávanie jazdy

Formulár zobrazuje stav nástupu a cieľa pri príslušnom poli. Mapa je doplnok k formuláru. Dialóg má názov a potvrdzovaciu akciu podľa bodu, ktorý zákazník upravuje. Pri nedostupnej mape zobrazuje kompaktné hlásenie. Potvrdený bod z mapy alebo polohy zariadenia má odlišný stav od náhľadu adresy Places.

Produkčné karty zobrazujú originálne WebP vozidla vľavo, názov a opis uprostred a cenu s indikátorom výberu vpravo. Mobilný akčný panel zobrazuje výber a platnosť odhadu aj počas posúvania. Výber naďalej používa Variant B a spoločné pravidlá klávesnicového focusu. Odhad má relatívnu platnosť a vyžaduje samostatné overenie ceny. Pri zmene zobrazuje checkout predchádzajúci odhad, novú cenu s DPH a rozdiel. [WEB-UX-BOOKING-01](../STATUS.md#web-ux-booking-01).

### Priebeh rezervácie a jazdy

| Stav | Svetlá téma | Tmavá téma |
|---|---|---|
| Dokončený | Výplň a hranica `#111111`, fajka `#FFFFFF` | Výplň a hranica `#FFD200`, fajka `#111111` |
| Aktuálny | Povrch `#FFFFFF`, číslo a hranica 2 px `#111111` | Povrch `#1C1C1C`, číslo a hranica 2 px `#FFD200` |
| Nasledujúci | Povrch `#FFFFFF`, hranica `#737373`, číslo `#525252` | Povrch `#1C1C1C`, hranica `#808080`, číslo `#A3A3A3` |
| Spojnice | Dokončená `#111111`, nasledujúca `#737373` | Dokončená `#FFD200`, nasledujúca `#808080` |

Spoločné pravidlá využívajú `--card`, `--primary`, `--primary-foreground`, `--input` a `--muted-foreground`. Fajka, poradie krokov a prístupné popisy komunikujú stav aj bez farby. Aktuálny krok má `aria-current="step"`. Tri grafické kroky rezervácie a päť krokov ukážky jazdy majú vlastné rozloženie a stavovú logiku.

### Rozmery, typografia a zarovnanie

| Oblasť | Existujúce pravidlá webu |
|---|---|
| Úvod `.tx` | Obal má max. 1200 px, bočné odsadenie 40 px na desktope a 20 px pri šírke do 760 px. Hlavička má 84 px na desktope a 76 px na mobile. |
| Aplikačný obal `.tax` | Bežný obsah má max. 1280 px. Odsadenie obalu je na širokých obrazovkách 40 px, do 1000 px 20 px a do 760 px 16 px. Stránky s `.customer-experience` používajú max. 1440 px, 24 px odsadenie a do 767 px 16 px. |
| Medzery a panely | Krok rezervácie v `.customer-experience` používa medzeru medzi panelmi 24 px. Panel trasy má vnútorné odsadenie 24 px, polomer 18 px a na mobile odsadenie 20/16 px (zvislo/vodorovne) s polomerom 14 px. Panely checkoutu používajú odsadenie 28 px, na mobile 20/16 px, s polomerom 18 px. |
| Typografia | Lokálne Lato s rezmi 400, 700 a 900. Základný text `.tax` má 16 px a riadkovanie 1.5. Nadpis úvodu má 64 px na desktope, 42 px do 760 px a 38 px do 360 px. Sekundárne informácie a popisy metrík používajú existujúce menšie veľkosti podľa komponentu. |
| Tlačidlá a vstupy | Základné plné tlačidlo má min. 48 px a polomer 9 px. Pracovné tlačidlá v `.customer-experience` majú min. 44 px. Domovské prihlasovacie tlačidlá majú min. 44 px a polomer 10 px. Prepínač domovského menu zachováva zásahovú plochu 44 × 44 px aj pri šírke 320 px. Predvolená textová plocha poľa má polomer 9 px. |
| Zarovnanie a adaptácia | Na desktope má formulár trasy ľavý a mapu pravý stĺpec. Na menších obrazovkách majú živé kroky rezervácie najskôr formulár, zlom stĺpcov trasy je do 1023 px. V stiesnenom desktopovom paneli schematickej mapy sa do existujúcej plochy zmestia oba body aj popisy. Horizontálne posuvné menu účtu a právnych informácií ostáva samostatným ovládaním. |

Rozmery patria konkrétnej variante a šírke. Náhľadové karty a kompaktné produkčné riadky majú rôzne rozmery podľa svojho obsahu. [Handoff webu](../design/05-developer-handoff.md) · [Register zistení z prehliadača](web-ui-consistency.md).

Hlavný nadpis a skutočná navigácia určujú polohu používateľa. Kroky rezervácie majú vlastné indikátory. Pri zmene kroku dostane programatický focus nadpis bez rámika. Ovládacie prvky si zachovávajú viditeľný focus pri navigácii klávesnicou.

## Mapa

| Rola | Svetlá | Tmavá |
|---|---|---|
| Krajina | `#E9E9E7` | `#23262A` |
| Cesty | `#FFFFFF` | `#3A3E44` |
| Hranice ciest | `#C6C7C4` | `#4B5056` |
| Parky | `#DFE5DC` | `#2A342E` |
| Voda | `#D7E0E4` | `#283942` |
| Popisy mapy | `#4F534F` | `#BCC3C9` |
| Trasa | `#111111` | `#F5F5F5` |
| Obrys trasy | `#FFFFFF` | `#23262A` |
| Značky / kontrast | `#111111` / `#FFFFFF` | `#F5F5F5` / `#111111` |

Svetlé popisy používajú `#4F534F` kvôli kontrastu na hranici cesty `#C6C7C4`. Pôvodný návrh `#545854` na tomto pozadí dosiahol len 4.26:1.

Schematická mapa používa obe palety vrátane existujúceho obrysu trasy. Rozlišuje nástup a cieľ kruhom a štvorcom. Živý zákaznícky renderer používa svetlý čierny ťah bez nového obrysu a kontrastné inverzné značky. Plánovanie trasy zachováva A/B. V sledovaní jazdy zostávajú pôvodné tvary a predvolený symbol Google Pin. Nástup a cieľ majú existujúce názvy značiek a textové zastávky mimo mapy. Tlačidlá, atribúcia, vrstva dopravy a indikátor polohy ostávajú pod pôvodným vlastníctvom.

Aktivácia podkladu je samostatná externá úloha. Pri existujúcom Map ID sa farby podkladu konfigurujú v Google Cloud. Tabuľka udáva ciele pre náhľad štýlu a audit kontrastu skutočných máp. Aktuálna Google inštancia používa svetlú schému. Nasadenie tmavého podkladu a prepnutie farby SDK trasy vyžadujú spoločné overenie pri inicializácii mapy. V tmavom režime webu preto aktívna SDK mapa ponecháva svetlé overlay farby. Samostatný `/driver-demo-map` je opt-in podklad debug WebView Driver Android a patrí do migrácie tejto aplikácie. [Obmedzenie Map ID a lokálnych štýlov](https://developers.google.com/maps/documentation/javascript/cloud-customization/troubleshoot) · [Farebná schéma Google Maps](https://developers.google.com/maps/documentation/javascript/mapcolorscheme).

### Nastavenie Neutral Minimal v Google Cloud

Najprv skontroluj priradenie publikovaného štýlu k vyhradenému JavaScript Map ID v testovacom projekte. Živý lokálny beh s ukážkovým Google Map ID zobrazil modrosivé hlavné cesty, sýtejšiu modrú vodu a zelenú vegetáciu. Tento vykreslený podklad sa farebne odlišuje od nižšie uvedeného cieľa. Priradenie štýlu k schválenému testovaciemu Map ID zostáva NOT_VERIFIED. Rozsah, farby a limity behu sú v [STATUS](../STATUS.md#živý-beh-po-výnimke-vlastníka).

| Google Cloud Map Styles | Svetlý návrh | Tmavý návrh |
|---|---|---|
| Natural → Land · výplň | `#E9E9E7` | `#23262A` |
| Infrastructure → Road network → Road · výplň a obrys | `#FFFFFF` / `#C6C7C4` | `#3A3E44` / `#4B5056` |
| Point of interest → Recreation → Park · výplň | `#DFE5DC` | `#2A342E` |
| Natural → Water · výplň | `#D7E0E4` | `#283942` |
| Popisy ciest a viditeľných prvkov · farba textu | `#4F534F` | `#BCC3C9` |

Hodnoty najprv skontroluj v náhľade editora pri viacerých úrovniach priblíženia. Funkčnú dopravu, atribúciu a značku Google ponechaj podľa SDK. Vytvorenie alebo priradenie publikovanej verzie patrí do samostatne schváleného okna pre testovací Map ID. Nastavenie triedy `.dark` mení aplikáciu, kým farbu podkladu vyberá Google pri inicializácii mapy. [Hierarchia prvkov](https://developers.google.com/maps/documentation/javascript/cloud-customization/json-reference) · [Priradenie a publikovanie štýlu](https://developers.google.com/maps/documentation/javascript/cloud-customization/map-styles).

## Prístupnosť a ďalšie platformy

Pre bežný text vrátane placeholderov platí aspoň 4.5:1 a pre veľký text aspoň 3:1. Použiteľné grafické indikátory, focus, hranice nutné pre ovládanie a podstatné značky vyžadujú aspoň 3:1. Interný cieľ pre text disabled je 4.5:1. Výsledky porovnávaj po kompozícii s vykresleným pozadím. Simulácie protanopie, deuteranopie, tritanopie a odtieňov sivej kontrolujú rozlíšiteľnosť, formálne hodnotenie WCAG má vlastné kritériá. [WCAG 2.2](https://www.w3.org/TR/WCAG22/) · [Machado, Oliveira a Fernandes](https://pubmed.ncbi.nlm.nih.gov/19834201/) · [Playwright kontroly](../../web/tests/browser/colors.spec.ts).

Anonymné prihlasovacie tlačidlo v účte mení farbu textu a pozadia naraz. Produkčný fixture drží odpoveď relácie a kontroluje dvojicu farieb po snímkach pri prechode z načítavania. Výsledky sú v [registri zistení](web-ui-consistency.md).

Táto referencia vlastní aktuálne farby webu. Importovaný [Brand Kit v3](BRAND_RULES.md) a jeho [integrácia](INTEGRATION.md) dokumentujú historický zdroj a existujúcu geometriu. [DS-01](../design/ds01-token-architecture.md) naďalej vlastní generované Customer tokeny.

- **Customer Android** má samostatnú budúcu migráciu. Premietnuť sémantické roly do jeho DS-01 mapovania, potom overiť Compose light/dark, systémové nastavenia, stavové prvky rezervácie a checkoutu aj mapu na zariadení.
- **Driver Android** používa schválené roly WEB-COLOR-01 v existujúcej Compose téme a sleduje
  svetlé alebo tmavé nastavenie systému. Primárna akcia, stav načítavania a stlačenie používajú
  kontrastné páry príslušnej palety. Wordmarky v aplikácii sú priamo prevzaté z dvoch schválených
  WebP súborov a zobrazujú sa s pomerom 923 : 232. Launcher, splash a mapový SDK podklad majú
  vlastné zdroje. [Overenie Driver Android](../STATUS.md#driver-experience-01).
