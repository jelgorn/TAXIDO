# DS-01-A — kanonická tokenová architektúra

29. 10. 2026. Izolovaný komponentový pilot; existujúce obrazovky zostávajú
testovacími prototypmi s rozhodnutím FULL_UI_REBUILD.

## Zdroj, integrita a autorita

Git baseline po fetch/fast-forward: `a3ec6970baf124b52d45932a7ec56ce0c3a1a7f4`.
Originály boli importované byte-for-byte z lokálneho používateľovho
`TAXIDO-05-Developer-Handoff-Pack.zip`. Názov `TAXIDO-DS00-Handoff-Ready.zip`
sa nenašiel; obsah pôvodného packu má presne oba SHA-256 požadované zadaním DS-01.
Žiadny handoff nebol rekonštruovaný zo zhrnutia.

| Zdroj | SHA-256 |
|---|---|
| ZIP | `50671e4d3ebbf9ad41dd9e166ec854af5e1e7b92daf88433596023a8823959aa` |
| [Originálny blueprint](05-developer-handoff.md) | `043bc04896f4c2b5183b62311fc338eb06ffb300ee0cf78360c2ae5b24b0a05b` |
| [Originálny JSON](design-tokens.reference.json) | `c0799ff3333d2cb2e1c41ce0ed39864d21ab73094aa9f13f8172210331a0832f` |

Oba zdroje sú strict UTF-8, bez obsahovej či newline zmeny; JSON je parsovateľný.
Blueprint opisuje aj historické task názvy a PR workflow. Aktuálne zadanie vlastníka
má prednosť: izolovaný pilot na dev, bez novej branche/worktree/PR/Actions.
DS-00 je dostupný v chate, nie ako verzovaný lokálny report.

## Tri vrstvy

1. **Approved reference / primitive:** presné palety light/dark, Lato a referenčné
   type/space/shape hodnoty z nemenného JSON.
2. **Implementation semantic:** [design-tokens.implementation.json](design-tokens.implementation.json)
   mapuje významy na referenčné kľúče a eviduje technické doplnenia.
3. **Component:** Button varianty a Surface používajú iba semantic roly.
   TextField/Card/feedback/sheet/map overlay majú nižšie zmluvu; ich plné
   implementácie nie sú súčasťou tohto pilotu.

Web a obe APK majú samostatný runtime. Nevznikol KMP ani spoločný Gradle UI modul.
Malý deterministický [generátor](generate_ds01.py) vytvára len CSS tokeny a dve
nezávislé Kotlin mapovania farieb/rozmerov/typografie. `--check` odmietne drift.
React a Compose komponenty sú samostatne implementované, nie generované.

| Semantic rola | Referenčný kľúč |
|---|---|
| background / surface / surfaceAlt / surfaceRaised | page / surface / alt / deeper |
| foreground / mutedForeground | text / muted |
| primary / onPrimary / primaryPressed | primary / onPrimary / pressed |
| selected / onSelected | soft / onSoft |
| border / divider / focus | muted / line / primary |
| success / successBackground | success / successBg |
| warning / warningBackground | warning / warningBg |
| danger / dangerBackground | danger / dangerBg |
| disabled / onDisabled | alt / muted |

### Odchýlky a technické doplnenia

- **Interakčný border:** `line` má voči surface iba 1,5318 light / 2,7140 dark
  (presné výsledky v evidencii); neprejde 3:1. Preto border aliasuje existujúci
  `muted`. `line` zostáva iba dekoratívny divider. Originál sa nemení.
- **Focus:** primary kruh/obrys 3 px/dp a surface medzera 4 px/dp.
  Rozmery sú technické doplnenie. Otestované hosty: page, surface, alt, selected.
  Na mape treba nepriehľadný surface host; priame použitie nad tiles nie je schválené.
- **Disabled:** nepriehľadný alt/muted, žiadna univerzálna opacity. Aj disabled
  text plní interný cieľ 4,5:1; nejde o tvrdenie, že WCAG túto hodnotu vyžaduje
  pre neaktívne komponenty.
- **Motion:** 160 ms v blueprint rozsahu 120–220 ms; web reduced-motion = 0 ms.
  Loading používa text bez nekonečnej vlastnej animácie.
- **Font weights:** iba skutočné Regular 400 a Bold 700, bez syntetických váh.
- **Button radius:** option 14; Surface/Card 20; future Input 12 a Sheet 28
  podľa konkrétneho JSON, nie približného rozsahu v blueprint texte.
- Žiadna farba nebola odvodená náhodným zosvetľovaním/stmavovaním.

## Platformy a izolácia

Web: `web/src/shared/ui/design-system/`, nový `--tx-*` namespace iba pod
`.tx-theme[data-tx-theme]`. Legacy tokens.css/global.css/importy/router ostávajú
nezmenené. Showcase je samostatná Vite HTML fixture, nie produkčná route.
Bežný production entry fixture ani nový CSS neimportuje.

Android: každá APK má vlastné `core/ui/design/` s `TaxidoDesignTheme`,
`TaxidoColors`, `TaxidoType`, `TaxidoSpacing`, `TaxidoDimensions`,
`TaxidoButton` a `TaxidoSurface`. Legacy CustomerTheme/TaxidoTheme a screen
composition ostávajú nezmenené. ColorScheme roly sú explicitne namapované aj
pre dark paletu; žiadny dynamic color. Žiadna zmena applicationId alebo services.

## Typografia a assets

Web body 16/24, supporting 14/20, price 26/32, stepHeading 30/38 v rem.
Android body 16/24, supporting 14/20, price 28/34, stepHeading 24/30 v sp.
Button Android 16/20 a sectionHeading 20/26 pochádzajú z blueprintu.
Všetky Material typography roly v novom wrapperi používajú Lato.
Žiadny pevný button height/maxLines nezrezáva 200 % text.

Lato Regular/Bold sú nezmenené TTF z google/fonts, pripnutý commit
`6157dfaa640ca5738b4d1a7070fe389c3036d7fc`.
SIL OFL 1.1 vrátane copyright a reserved name je pri každej redistribúcii.
Web self-hostuje TTF; obe APK majú vlastné res/font a assets/licenses/Lato-OFL.txt.
Originálne TTF neboli subsetované ani konvertované.
OFL payloady majú explicitný binary Git atribút, rovnako ako existujúce upstream
Navigation licencie: zachovávajú aj pôvodný trailing whitespace bez normalizácie.
Hash, pôvod a glyph test sú v [font-provenance.json](ds01-evidence/font-provenance.json).
Web fallback je presne Lato, Segoe UI, Arial, sans-serif; Android má systémový
fallback pre glyphy mimo fontu. Fyzické Slovak/EUR glyphy overuje cmap audit.

## Budúce komponentové aliasy

| Komponent | Zmluva tokenov | Implementácia v DS-01-A |
|---|---|---|
| Button | primary/onPrimary/pressed; selected/onSelected; danger; focus; disabled | Áno, všetky tri UI |
| Surface | surface/foreground, base padding, card radius | Minimálny host |
| TextField | surface/foreground/mutedForeground, border, focus, danger, input radius | Iba kontrakt |
| Card | surface/foreground, card radius, lg spacing | Iba kontrakt |
| Status feedback | success/warning/danger + príslušný background, textový význam | Tokeny; web fixture ich meria |
| BottomSheet | surface/foreground, sheet radius, IME/insets, focus | Budúci screen rez |
| Map overlay | nepriehľadný surface + foreground, SDK atribúcia mimo overlaya | Budúci screen rez |

Referenčné map/road/park/river/route/halo primitíva sú zachované v mapovaní.
Pilot ich nepoužíva na fake mapu ani nesľubuje kontrast nad reálnymi tiles.

## Reprodukcia a rollback

`python -B docs/design/generate_ds01.py --check`
a `python -B docs/design/audit_ds01.py` čítajú lokálne dáta, bez provider requestov.
Pri vedomej zmene implementation mapovania generovať bez `--check`, nikdy neupravovať
originálny JSON. Kontrastný audit sa musí následne zopakovať.

Rollback druhého implementačného commitu odstráni iba nové primitives/fixtures/assets
a vráti dokumentačné statusy. Importný commit môže zostať. Žiadny zásah do DB,
credentials, pending intentov či app identity; bez reset/force push.

Celé obrazovky čakajú na CUST/DRV/WEB rebuild. VISUAL_REFERENCE_MISSING:
03M, 03N, 03O, 04A–04C. D2B/D2-LIVE BLOCKED; I25 TODO; KMP/iOS ON HOLD.
