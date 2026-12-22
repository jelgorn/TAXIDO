# DS-01-A — kanonická tokenová architektúra

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT |
| owner | Design System maintainer; Customer Android maintainer |
| scope | Aktuálny rozsah DS-01 nástrojov; pôvodný trojplatformový pilot nižšie je historický |
| sources | [Generátor](generate_ds01.py), [audit](audit_ds01.py), [regresie](test_ds01.py), [referencia](design-tokens.reference.json), [mapovanie](design-tokens.implementation.json) |
| checked_at | 2026-11-25 |
| checked_ref | 22cc02157703266eda28432f5e1bdf12f8443cc2 + ANDROID-INPUT-IME-20261125 WIP; source identity a overenia v STATUS#android-input-ime-20261125. Predchádzajúca referencia: 22cc02157703266eda28432f5e1bdf12f8443cc2 + lokálny CUST-UI-02 WIP; source identity a vykonané kontroly v STATUS#cust-ui-02. Staršie sekcie zachovávajú pôvodnú provenance. |

## CUST-UI-02 — Customer overrides (2026-11-24)

Implementation mapovanie dopĺňa `customerPaletteOverrides` a `customerShapeOverrides` podľa
schváleného CUST-UI-02 zadania / MagicPath revízie `470407397555445760`. Generátor ich aplikuje
iba na Customer; nemení hash ani obsah importovanej reference a nevytvára Web/Driver výstupy.
Audit naďalej meria reálne generované Kotlin hodnoty, nie iba referenčnú paletu.
Validácia a testovaná source identity: [STATUS](../STATUS.md#cust-ui-02).

## Aktuálny rozsah — CLEANUP-02

DS-01 už nie je spoločný generátor aktuálneho vzhľadu troch produktov. Historické
referenčné palety, blueprint a font provenance zostávajú nemenné. Dnešní vlastníci:

| Oblasť | Aktívny vlastník | Čo overujú DS-01 nástroje |
|---|---|---|
| Customer farby, spacing a radius | [TaxidoTokens.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/ui/design/TaxidoTokens.kt), generovaný z pôvodnej referencie a implementation mapovania | Presná bajtová zhoda generovania; kontrast reálnych Kotlin paliet a aliasov |
| Customer typografia a light/dark | [TaxidoType.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/ui/design/TaxidoType.kt) a ručne udržiavaný [TaxidoDesignTheme.kt](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/ui/design/TaxidoDesignTheme.kt) | Generovaná typografia, 58 pôvodných kontrastových párov oboch paliet; nie úplné obrazovky alebo MaterialTheme wrapper |
| Driver farby, typografia a rozmery | [DriverComponents.kt / DriverStyle](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/ui/DriverComponents.kt) a [TaxidoTheme.kt](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/ui/TaxidoTheme.kt) | Žiadne generovanie Driver témy; súčasná natívna téma používa darkColorScheme, nie DS-01 light/dark mapping |
| Next.js CSS premenné, typography, spacing/radius a témy | Importná kaskáda v [layout.tsx](../../web/src/app/layout.tsx), [globals.css](../../web/src/app/globals.css), [Taxido.css](../../web/src/styles/Taxido.css) a ďalších importovaných CSS. Farby určuje [WEB-COLOR-01](../branding/web-color.md). | DS-01 negeneruje ani neoveruje webové CSS. Webový farebný gate používa [Playwright](../../web/tests/browser/colors.spec.ts). |
| Font provenance | [Pôvodný manifest](ds01-evidence/font-provenance.json) pre Android Lato Regular/Bold a OFL; dnešné webové fontové assety v [assets.json](../../web/docs/assets.json) a Taxido.css | Naďalej SHA-256 všetkých šiestich Android font/license kópií a Slovak/EUR cmap pokrytie Regular/Bold. Driver Black ani dnešné webové fonty tento historický manifest necertifikuje |

Generátor vlastní iba dva Customer výstupy `TaxidoTokens.kt` a `TaxidoType.kt`.
Neobnovuje odstránené webové ani Driver DS-01 adresáre. `--check` porovnáva presné
bajty a pri chýbajúcom alebo odlišnom výstupe zlyhá bez zápisu. Režim bez `--check`
generuje iba tieto dva súbory; zhodné súbory znovu nezapisuje. V pracovnom strome
ho použiť iba pri osobitne schválenej zmene Customer tokenov, ktorá môže meniť UI.

Audit číta skutočný Customer Kotlin mapping, nie chýbajúci webový CSS ani druhú
ručnú paletu. Zachováva SHA-256 blueprintu/referencie, presnú integritu generovaných
výstupov, pôvodné prahy 4,5:1/3:1, osem posúdení referenčného dekoratívneho borderu
a fontové kontroly vyššie. Tri odstránené `web/public/fonts/lato/` cesty sú explicitne
uvedené v `retiredWebFontPaths`; nejde o overenie dnešných webových fontov.
Neočakávané obnovenie týchto ciest zlyhá s požiadavkou na review vlastníctva.

### Súčasné príkazy

Z koreňa repozitára, bez siete, providerov, SDK procesov alebo screenshotov:

```powershell
python -B docs/design/generate_ds01.py --check
python -B docs/design/audit_ds01.py
python -B -m unittest discover -s docs/design -p test_ds01.py
```

Regresie generujú iba v jednorazovej kópii mimo repozitára; overujú opakovateľnosť,
read-only check a odmietnutie driftu, porušenej referencie/fontu či nízkeho kontrastu.
`audit_ds01.py --write` je vyradený a zlyhá: pôvodný
[contrast-results.json](ds01-evidence/contrast-results.json) sa nesmie prepísať novým rozsahom.
Historické výsledky a snímky zostávajú zachované. PASS týchto nástrojov nie je
PASS dnešného webového/Driver kontrastu, fyzickej accessibility ani vizuálny súhlas.

## Historický DS-01-A baseline

Nasledujúci pôvodný opis vrátane webových ciest, trojplatformového rozsahu,
reprodukcie a vtedajších gates platí pre checkpoint z 29. 10. 2026.
Aktuálne použitie nástrojov určuje výhradne sekcia CLEANUP-02 vyššie.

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
| [Originálny blueprint](05-developer-handoff-v1-original.md) | `043bc04896f4c2b5183b62311fc338eb06ffb300ee0cf78360c2ae5b24b0a05b` |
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
  Android vstupné polia podľa zadania z 2026-11-25 používajú jediný stavový rámik
  (default neutrálny, focused primary, error danger, disabled utlmený); vonkajší
  focus kruh sa ku vstupnému rámiku nepridáva. Ostatné komponenty zachovávajú pôvodný focus kontrakt.
  Implementácia a overenie: [STATUS](../STATUS.md#android-input-ime-20261125).
- **Disabled:** nepriehľadný alt/muted, žiadna univerzálna opacity. Aj disabled
  text plní interný cieľ 4,5:1; nejde o tvrdenie, že WCAG túto hodnotu vyžaduje
  pre neaktívne komponenty.
- **Motion:** pôvodný blueprint 160 ms (rozsah 120–220 ms); Android stlačenie 90 ms, stav 200 ms, obrazovka 240 ms
  ([mobilné pravidlá](../architecture/mobile-experience-quality.md#motion)); web reduced-motion = 0 ms.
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
