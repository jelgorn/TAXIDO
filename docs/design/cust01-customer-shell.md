# CUST-01 — Customer shell a map-first Home

Implementačný rez nad `cc3b414fca3ae23ff75e60953109b44422ca8b2f`, priamo na `dev`.
Runtime rozsah je výlučne `mobile/customer-android/`. Táto etapa neprestavia celú aplikáciu.
Technický výsledok a počty sú v [aktuálnej evidencii](cust01-evidence/README.md).
Vizuálny verdikt je **VISUAL_APPROVAL_PENDING**; I25 TODO, D2B/D2-LIVE BLOCKED, KMP/iOS ON HOLD.

## Zdroje a rozhodnutia

Základom sú nemenený [05 handoff](05-developer-handoff.md), DS-01 semantic contract,
03M interaction specification, 04B2 C2 Customer PNG a 04C component specification.
Počas CUST-01 boli 03M/04B2/04C nájdené v Downloads archíve
`TAXIDO-ALL-IN-ONE-DEMO-BUNDLE.zip`; pôvodná DS-01 evidencia sa spätne nemení.
[Proveniencia a presné SHA-256](cust01-evidence/reference-provenance.json).
Originálny samostatný 04A podklad v tomto archíve chýba; typografiu a spacing poskytuje 05/DS-01.
Modelové autá/ceny/ETA ani mapová ilustrácia z PNG sa neprenášajú do runtime.
PNG ukazuje najmä výber jazdy po zadaní trasy, nie presnú dnešnú prázdnu Home; vyžaduje sa dizajnérska validácia tejto kompozície.

## Staré → nové

| Pôvodná prezentácia | CUST-01 |
|---|---|
| Jedna hlavná scrollovateľná Column | `CustomerAppShell`, samostatné viewporty |
| Dva saveable booleany showRoute/showProfile | Typovaný `CustomerDestination` HOME/ROUTE/PROFILE |
| Home s e-mailom a account kartou | Diskrétny TAXIDO header, Profil, hlavná plocha mapy/fallbacku, CTA Kam cestujete? |
| Žiadny trvalý sheet | `CustomerHomeSheet` cez Material 3 `BottomSheetScaffold` |
| Generické loading/session texty | C2/Lato `CustomerSessionPanel`, DS-01 Button/Surface |
| Account/Profile/Route formuláre | Funkčne zachované v označenom `LegacyPresentation` pod pôvodnou CustomerTheme |
| Google Route mapa 220 dp | Zachovaná v Route; Home používa nový dostupný `HomeViewport(Modifier)` |

`MainActivity` vlastní pôvodné Account/Profile/Route ViewModely; pribudol iba prezentačný
`CustomerShellViewModel` bez repository či SavedStateHandle. Žiadny nový navigačný framework,
backend controller, migrácia, Driver/web runtime ani dependency.
AuthRepository, bearer transport, Keystore, permission epoch a Places cancellation ostali nezmenené.

## Home a panel

Home nemá dashboard ani falošné dáta. Profil vedie k účtu a bezpečnému logoutu v dočasnej obrazovke.
Kam cestujete? otvorí pôvodný RouteScreen. Cenová ponuka sa žiada výlučne explicitným existujúcim tlačidlom v Route.
Zbalený panel ukazuje ovládanie a primárne CTA; rozbalený vysvetľuje prípravu trasy a nezáväznosť quote.
Skrytá rozšírená časť nemá v zbalenom stave prístupné semantické uzly.

Použité je API **Material 3 1.4.0**, overené z oficiálneho sources JAR pre pripnutú dependency
([Google Maven source](https://dl.google.com/dl/android/maven2/androidx/compose/material3/material3-android/1.4.0/material3-android-1.4.0-sources.jar)).
`sheetSwipeEnabled=false` vypína globálne drag/nested-scroll ovládanie M3. Vlastný textový úchyt
Rozbaliť/Zbaliť panel má natívne button semantics, 48 dp minimum a gesto iba vo svojich hraniciach.
Potiahnutie cez prah tokenu sm prejde na najbližší z dvoch stavov; obsahové/mapové gestá nevykonajú business command.
Tap, klávesnica a TalkBack click action sú alternatívy ku gestu.

Peek sa meria zo skutočnej výšky úchytu a CTA pri aktuálnom fonte. Maximum je dostupná výška
mínus touchMin, aby ostal mapový kontext. Zmenšené okno/font 200 môže oba vizuálne snap body
priblížiť; obsah stále roluje. Neprenášajú sa 29/56/67/82 % z HTML prototypu.
Sheet používa safeDrawing/IME priestor shellu, plnú dostupnú šírku a DS-01 sheet radius cez M3 tému.
Žiadna nová farba/spacing token ani univerzálna výška panela. Po zbalení sa scroll vráti hore.

## Map lifecycle a billing

`CustomerMapAdapter` má spätne kompatibilný prezentačný vstup HomeViewport; starý Content kontrakt
ostáva rovnaký. Test adapter deklaruje Home viewport explicitne a označuje ho ako test.
Google Home má práve jednu composable mapu/kameru, iba ak používateľ stlačí Zobraziť Google mapu.
Rekompozícia, sheet ani otvorenie Home neaktivujú platený provider. Pamäťové `remember` namiesto
SDK saveable camera drží polohu mimo Bundle. Zmena identity/epoch alebo odchod zo screen odstráni kameru.
Návrat na Home vyžaduje nové explicitné načítanie; nejde o tichý background map load.
Žiadne location permission, GPS, markery ani polylines sa na Home nepridávajú.

Skutočná výška SDK viewportu končí nad aktuálnym sheet offsetom; panel neleží cez jeho atribúciu.
Pri chýbajúcom kľúči sa zobrazí pravdivý NOT_CONFIGURED na neutrálnej ploche, nie syntetická mapa.
Pri veľmi nízkom viewporte ostáva iba stručný textový stav; load tlačidlo sa vráti po zbalení panela. Prah vychádza z touchMin a skutočnej výšky riadka, nie z univerzálnej výšky zariadenia. Timeout 15 s končí fallbackom; zadanie adresy cez Route ostáva dostupné. Live attribution/SDK render
vyžaduje samostatný Google live gate; lokálne screenshots ho nedokazujú.

## Prístupnosť a limity

Header Profil a CTA majú native click/focus semantics a DS-01 viditeľný focus, panel stavový popis,
paneTitle a heading; recovery oznámenie je polite live region. Minimum 48 dp sa testuje.
Automatizované kontroly pokrývajú obe šírky, témy/fonty, skutočnú landscape konfiguráciu,
scroll, gestá úchytu, klávesnicový focus, Back a zobrazenie IME. Nie sú náhradou fyzického TalkBack,
OEM klávesnice, Switch Access, predictive-back animácie ani živého Google overenia.
Profil/Route/Account sú úmyselne prechodné a nemajú vizuálny PASS.

## CUST-02

Nahradiť legacy Route screen krokmi trasa → kategória/quote → rekapitulácia podľa 03M/04C,
pri zachovaní serverového pricing, revízií, TTL, epoch a explicitného POST. Doriešiť presnú
Home kompozíciu a sheet gesture/motion s dizajnérom na fyzickom zariadení. Booking a durable
idempotency/recovery patria až do CUST-03/I25; nevznikli v tomto reze.
