# TAXIDO — register konzistencie webového UI

| Pole | Hodnota |
|---|---|
| type | EVIDENCE |
| checked_ref_web_ux_payment_03_final | 2026-12-16 · `60762a0241516de28c579eb96ce648c832ee3963` + rozpracovaný `codex/web-color-01`. [Overenie](../STATUS.md#web-ux-payment-03-final). |
| checked_ref_web_ux_payment_03 | 2026-12-16 · `60762a0241516de28c579eb96ce648c832ee3963` + rozpracovaný `codex/web-color-01`. [Overenie](../STATUS.md#web-ux-payment-03). |
| status | CURRENT |
| owner | Web maintainer |
| scope | Overené vizuálne zistenia a výnimky z farebného rozsahu podľa dodatku WEB-COLOR-01 |
| sources | [Brand Guide webu](web-color.md), [importy a poradie](../../web/src/app/layout.tsx), [Playwright UI regresie](../../web/tests/browser/ui.spec.ts), [stav overenia](../STATUS.md#web-color-01) |
| checked_at | 2026-12-15 |
| checked_ref | `60762a0241516de28c579eb96ce648c832ee3963` + pracovný diff WEB-COLOR-01. Vizuálny baseline pre opravy už zahŕňa farebnú migráciu. Samostatné overenie zmeny 404 uvádza [VIS-04](#vis-04--lost-route). |

## Zistenia a opravy

| ID a klasifikácia | Komponent, závažnosť | Zdroj a príčina | Pôvodný stav a očakávanie | Oprava a dôkaz |
|---|---|---|---|---|
| UI-01 · VERIFIED_VISUAL_DEFECT | Domovská navigácia · vysoká | [NavArt.css](../../web/src/styles/NavArt.css), [Refined.css](../../web/src/styles/Refined.css). Neskoršie pravidlo `.tx header` prepisovalo kompaktnú medzeru pri 320 px. Nemenná šírka skupiny autentifikačných odkazov zabrala zvyšok obalu. | Prepínač mal `x=288.06` a šírku 44 px, teda končil na `x=332.06`. Očakávaný je celý zásahový cieľ v obale. | Len do 360 px má hlavička účinnú medzeru 6 px a prihlasovacie odkazy odsadenie 3 px po stranách. Navigáciu, text, poradie a rozmery prepínača overuje [regresia 320 px](../../web/tests/browser/ui.spec.ts). |
| UI-02 · VERIFIED_COMPONENT_INCONSISTENCY | Domovské upozornenie v preview · stredná | [TaxidoFrame.tsx](../../web/src/components/layout/TaxidoFrame.tsx), [Refined.css](../../web/src/styles/Refined.css). Domov má vlastný `.tx` obal a `.tax .note` sa na samostatný prvok neaplikoval. | Holý 16 px text mal pri šírke 375 px obal 375 px a ľavý okraj 0, kým hlavička začínala pri 20 px. Upozornenie má mať existujúce bannerové pozadie, odsadenie a zarovnanie obalu. | Úvodný preview používa komponentový štýl `.demo-notice` a rovnaké šírky ako landing obal. Obsah a `role=status` sú pôvodné. Zarovnanie overuje [regresia 320 px](../../web/tests/browser/ui.spec.ts). |
| UI-03 · VERIFIED_VISUAL_DEFECT | Schematická mapa rezervácie, výberu a sledovania · stredná | [Taxido.css](../../web/src/styles/Taxido.css), [RouteMap.tsx](../../web/src/components/design/RouteMap.tsx). SVG vyplnilo úzky pevne vysoký kontajner režimom `slice` a rodič orezal obsah. | Pri 768 px na trase a sledovaní a pri 1280–1920 px na výbere zmizol cieľ alebo sa orezali popisy. Obe zastávky sa majú zmestiť do viditeľnej plochy s čitateľnými názvami. | Pri vnútornej šírke do 460 px na desktope má SVG 145 % šírky obalu a vlastný pomer strán, vycentrovaný na trasu. Dva názvy zastávok používajú v tomto režime 18 namiesto 12 jednotiek SVG. Tvar trasy, súradnice a rozmery obalu ostávajú. [Regresia meria značky a popisy voči viditeľnému obalu](../../web/tests/browser/ui.spec.ts). |
| UI-04 · CSS_ARCHITECTURE_DEBT | Sekundárne tlačidlo úvodu · nízka | [TAXIDOBratislava.css](../../web/src/styles/TAXIDOBratislava.css), [Refined.css](../../web/src/styles/Refined.css). Dva identické selektory `.tx .btn-light:hover` dávali tú istú hodnotu. | Jedna definícia stačí pre rovnaký výsledok kaskády. | Odstránená neskoršia identická deklarácia. Vlastníkom je základné pravidlo `.tx` a hodnota `--secondary-hover` ostáva v globálnej palete. |
| UI-05 · CSS_ARCHITECTURE_DEBT | Legacy vrstvy rezervácie · nízka | [layout.tsx](../../web/src/app/layout.tsx), [Taxido.css](../../web/src/styles/Taxido.css), [Refinements.css](../../web/src/styles/Refinements.css), [CustomerExperience.css](../../web/src/styles/CustomerExperience.css). Základné a rozšírené selektory upravujú rovnaké vlastnosti pri rôznych úlohách a šírkach. | Render ukazuje odlišné účelové rozloženia. Produkčná trasa má mapu 400 px pri 320 px a 760 px na desktope 1440 × 950. Schematický náhľad má samostatné rozmery. | Zachované rozdelenie. Beh kontroluje oba režimy vrátane rozsahu, ovládacích prvkov, stĺpcov a prekrytia rozbalenej mapy. |
| UI-06 · INTENTIONAL_DESIGN_VARIATION | Úvod a rezervačné kroky · informačná | [TaxidoLanding.tsx](../../web/src/components/design/TaxidoLanding.tsx), [TaxidoFrame.tsx](../../web/src/components/layout/TaxidoFrame.tsx). Marketingový `.tx` obal má iný obsah než `.tax`. | Úvod používa marketingové sadzby a akcie. Prevádzková rezervácia má samostatné rozloženie a výsledky zo serverového kontraktu. | Zachované rozdiely, vrátane kompaktných produkčných kariet a väčších ilustračných kariet. WEB-SINGLE-FLOW [#128](https://github.com/jelgorn/TAXIDO/issues/128) je samostatná architektonická úloha. |
| UI-07 · INTENTIONAL_DESIGN_VARIATION | Mobilné menu účtu a právnych informácií · informačná | [Taxido.css](../../web/src/styles/Taxido.css), `.sidemenu` s vlastným `overflow:auto` do 760 px. | Pri 320–430 px posledné položky presahujú vlastný obal. Posúva sa menu, šírka dokumentu ostáva v rámci viewportu. | Zachované lokálne posúvanie. Browser audit priradil všetky zostávajúce horizontálne presahy ovládaní k týmto posuvným obalom. |
| UI-08 · FUNCTIONAL_UI_DEFECT | Kontrast počas prechodu prihlasovacieho tlačidla v účte · stredná | [Taxido.css](../../web/src/styles/Taxido.css), [AccountScreen.tsx](../../web/src/features/screens/AccountScreen.tsx). Prechod interpoloval zároveň farbu písma a pozadia medzi stavmi disabled a enabled. | Axe počas prechodu nameral 3.65:1. Interný cieľ je aspoň 4.5:1 v oboch stavoch aj počas zmeny. | Opravené v dodatku Variant B. Obe farby sa menia naraz, kontrola sleduje vykreslené snímky v oboch témach. |
| UI-09 · NOT_VERIFIED | Externý Google podklad, reálne zariadenia a vizuálny súhlas · otvorené | [Brand Guide a Map ID](web-color.md#mapa), [stav overenia](../STATUS.md#web-color-01). | Potrebné sú schválené podklady Map ID a vizuálna kontrola v reálnom prostredí. | Google renderer má deterministické browser fixtures. Farebný podklad, skutočné Google widgety a výslovný vizuálny súhlas zostávajú otvorené. |

### WEB-UX-BOOKING-01

| Zistenie | Príčina a riešenie |
|---|---|
| BOOKING-UX-01 | Poloha a mapové akcie boli v spoločnej rozbaľovacej sekcii. Teraz patria k príslušnému poľu. Odchod je statická informácia a formulár pomenúva chýbajúci alebo rovnaký bod. |
| BOOKING-UX-02 | Výber bodu sa prekrýval s ovládaním prehľadu mapy. Nástup a cieľ otvárajú kontextový dialóg nad tou istou inštanciou mapy. Klik, presunutie vlastnej značky a stred mapy pripravia bod na potvrdenie, zrušenie zahodí iba rozpracovanú zmenu. |
| BOOKING-UX-03 | Vypnutá mapa opakovala hlásenie a zaberala pevnú výšku. Kompaktný stav uvádza dostupnú alternatívu. Pri vypnutí chýba opakovanie; chyby vyhľadávania, polohy a výpočtu trasy sú v kontexte príslušnej akcie. |
| BOOKING-UX-04 | Dlhé opisy súperili s cenou v jednom stĺpci a súhrn používal dve rozvinuté metriky. Karty majú tri zóny. Súhrn ukazuje vzdialenosť a približný čas jazdy, atribúcia zostáva pri metrikách. |
| BOOKING-UX-05 | Pokračovanie bolo až pod kartami. Akčný panel na mobile preberá výber z existujúceho stavu, zohľadňuje bezpečnú oblasť a uvoľní pevnú pozíciu pri cookie paneli a mapovom dialógu. Pri posúvaní ku kartám sa používa skutočná výška panela. |
| BOOKING-UX-06 | Absolútny čas odhadu sa čítal ťažko a návrat z checkoutu vyžiadal nový výpočet. Relatívny čas používa platnosť existujúceho odhadu. Odhad na rovnakej trase a v rovnakej relácii prežije návrat v rámci výberu. Po expirácii je dostupná iba výslovná obnova odhadu. |
| BOOKING-UX-07 | Zmena ceny bola rozptýlená medzi prečiarknutú sumu a poznámku. Panel vedľa seba uvádza odhad, novú sumu s DPH a kladný alebo záporný rozdiel. Osobitne zostáva súhlas s cenou a pokračovanie k autorizácii. |

[Identita kandidáta a merania](../STATUS.md#web-ux-booking-01).

### WEB-UX-PAYMENT-01

| Zistenie | Príčina a riešenie |
|---|---|
| PAYMENT-UX-01/02 | Mobilný checkout vrstvil vysoký súhrn trasy, popis vozidla a samostatné cenové panely. Kompaktné rozloženie združuje trasu, kategóriu a dostupné metriky. Overená suma s DPH má dominantnú typografiu. Zmenená cena má porovnanie s odhadom a vlastný súhlas. Timer zdieľa prezentáciu s odhadom a číta platnosť z existujúceho stavu ponuky. Po vypršaní ponuku obnovuje výslovná akcia. |
| PAYMENT-UX-03 | Riadok s logom neposkytoval výberovú sémantiku ani viditeľný stav dostupnosti. Natívna radio karta zobrazuje jedinú dostupnú metódu podľa serverovej capability. [Schválený dizajnový vzor](web-color.md#karta-spôsobu-platby). |
| PAYMENT-UX-04/05 | Návrat z brány môže prísť skôr ako overený výsledok. Potvrdenie zobrazuje platobný zámer zo servera obnovený z existujúceho záznamu príslušného účtu. Po strate záznamu vedie bezpečná cesta cez prihlásenie a Moje jazdy. Opakovanie používa pôvodný kľúč a stav s neznámou autorizáciou používa existujúce overenie. |
| PAYMENT-UX-06 | Potvrdenie zobrazovalo súčasne všeobecný nadpis, stav jazdy a viacero akcií na prečítanie stavu. Pri načítanej objednávke vedie hlavná akcia do detailu. Obnova platby obnoví iba finančný záznam. Rezervácia, zaúčtovanie, uvoľnenie a refund majú odlíšené texty. |
| PAYMENT-UX-07 | Obrázky využívajú viac zo šírky karty a akčný panel je na tablete zarovnaný s výberom. „Hotovosť“ v zábere čakajúcej jazdy pochádzala zo zdieľaného historického fixture. Scenár čakajúcej kartovej jazdy dnes vracia dvojicu `CARD` a `UNSETTLED`. Hlavná akcia čakajúcej jazdy obnovuje jej stav. Historické CASH sa zobrazí podľa skutočného záznamu. |

[Identita kandidáta, merania a brány](../STATUS.md#web-ux-payment-01).

### WEB-UX-PAYMENT-03-FINAL

Vlastník schválil centrálny indikátor, automatické overovanie a princíp animovaného hľadania. Finálne úpravy čakajú na vizuálne potvrdenie. Cena je v súhrne a v prístupnom popise CTA. Otváranie zachováva rozmery a paletu tlačidla. Pri hľadaní má navigácia aktívnu položku „Aktívna jazda“ a odkaz „Právne informácie“ vedie aj k súkromiu a cookies. Mapa vypĺňa zvyšok mobilného zobrazenia nad rolovateľným panelom. [Overenie](../STATUS.md#web-ux-payment-03-final).

### WEB-UX-ACTIVE-RIDE-01

**Budúca úloha · PLANNED.** Po pridelení vodiča sa používateľ vracia do bežného detailu. Stavy `ASSIGNED`, `ARRIVED` a `IN_PROGRESS` stále používajú rozloženie a navigáciu histórie. Pri chýbajúcich názvoch bodov je textová orientácia obmedzená. Web nepozná aktivitu konkrétneho dispatch workera.

- Zjednotiť pracovný panel, zvýraznenie navigácie a prioritné akcie od pridelenia po ukončenie. Oddeliť údaje o vodičovi a vozidle od finančných detailov.
- Overiť prechody SSE/REST, zastaranú polohu, výpadok siete, návrat do karty a obnovu stránky. Zachovať výslovné zapnutie sledovania vodiča a existujúce pravidlá ochrany súradníc.
- Overiť použiteľnosť panela na krátkych displejoch, pri dlhých adresách, zväčšenom texte a dostupnej aj nedostupnej mape. Zobraziť iba overené údaje. Pri ukončení obnoviť historický detail. Živý mapový test vyžaduje samostatné schválenie.

### WEB-UX-PAYMENT-03

Vizuálny návrh PAYMENT-02 používateľ neschválil. Nový kandidát ponecháva checkout, pri otváraní GoPay používa rotujúci indikátor v CTA a po návrate sústredí overovanie pod logom TAXIDO. Dlhšie overovanie mení text na rovnakom mieste. Samostatný panel hľadania vodiča je pod mapou do 899 px, od 900 px vedľa mapy. Chýbajúcu mapu nahradí kompaktná informácia. CSS rešpektuje obmedzenie pohybu, texty a živé oblasti ostávajú dostupné. [Overenie](../STATUS.md#web-ux-payment-03).

### WEB-UX-PAYMENT-02

Po kliknutí na platobnú akciu web počká na platnú GoPay adresu a otvorí bránu. Spoločný prechodový panel „Overujeme platbu“ používa existujúce tokeny a pri dlhšom čakaní vysvetlí, prečo platbu zatiaľ neopakovať. Overená objednávka sa otvorí priamo v existujúcom detaile. Finančne uzavretá neúspešná platba zobrazí správu v schválenom checkoute. [Tok a mapovanie](../architecture/web-payment-intent-lifecycle.md#web-ux-payment-02) · [Overenie](../STATUS.md#web-ux-payment-02).

### WEB-FINAL-POLISH-01

| Zistenie | Pozorovaná príčina a oprava |
|---|---|
| VIS-01 | Produkčná rezervácia mala kruhy vedľa názvov, kým spojnice vychádzali z geometrie kruhov nad názvami. Pri 320, 390 a 430 px druhá čiara pretínala text. Názvy sú pod kruhmi a konce spojníc vychádzajú zo skutočnej osi a odstupov. Ukážka priebehu jazdy má spojnice aj pri zvislom rozložení a stavový štítok mimo ich osi. |
| VIS-02 | Susediace riadkové odkazy a tlačidlá bez spoločného obalu mali medzi hranami 0 px. Obal rezervuje 16 px vodorovne a 8 px medzi riadkami a dovoľuje akciám zalomiť sa. |
| VIS-03 | Všeobecná trieda `.status` mala paletu úspechu aj pri neplatnom odkaze a odmietnutých pokusoch. Chyba preberá chybové tokeny, podmienené potvrdenie odoslania informačné tokeny a úspech vlastnú existujúcu paletu. |
| VIS-04 | Lost Route preberá nový wordmark zo spoločnej hlavičky. Responzívne rozloženie, SVG, obsah a návrat na úvod overujú existujúce testy 404. |
| VIS-05 | Stav jazdy SEARCHING bol v nadpise, poznámke aj rozbalených údajoch. Sandbox vyznačovali platobný zámer aj súhrn platby. Stav jazdy je v nadpise, stav platby je samostatný a upozornenie je viditeľné raz aj počas načítania platby. Suma, identifikátor, čas zaúčtovania a recovery akcie majú ďalej vlastné zobrazenie. |

[Výsledky, zdroje a vizuálny gate](../STATUS.md#web-final-polish-01).

### VIS-04 — Lost Route

WEB-404-01 nahrádza pôvodný panel 404 stránkou v aplikačnom obale TAXIDO. Desktop a tablet od 768 px majú text a návrat na úvod vľavo a ilustráciu vpravo. Pod touto šírkou je logo vycentrované a ilustrácia leží medzi vysvetlením a tlačidlom. Krátke obrazovky umožňujú vertikálny posun.

Jedno dekoratívne inline SVG s `viewBox` zachováva proporcie v oboch témach. Na jemnej sieti ulíc začína trasa kruhom, uprostred ju prerušuje malé X a prerušovaná čiara a na konci stojí žltý marker. Číslo 404, vysvetlenie a návrat na úvod zostávajú v HTML. [Komponent](../../web/src/app/not-found.tsx) · [Štýly](../../web/src/app/not-found.module.css).

Produkčný Playwright overil 14 kombinácií šírky a témy a dva samostatné navigačné scenáre. Šesť kandidátskych snímok a desktopové porovnanie pri rovnakom viewporte sú v existujúcej vizuálnej galérii. Vizuálny súhlas vlastníka zostáva **PENDING**. [Výsledky a identita behu](../STATUS.md#web-404-01).

## Dodatok k nadpisom a dekoratívnym štítkom

| Klasifikácia | Zmena a dôvod |
|---|---|
| NOISE_REMOVAL | Odstránený plošný pruh lokálneho dizajnového náhľadu. Nahrádza skoršiu opravu UI-02. Kontext náhľadu zostáva pri ukážkovej trase, autentifikácii, mape, jazde a platbe. Explicitne zapnutý režim `NEXT_PUBLIC_LOCAL_DEMO` má prevádzkové upozornenie na simulované platby. |
| NOISE_REMOVAL | `PageHeading` už nevykresľuje textové cesty TAXIDO, dekoratívne horné štítky ani štítok Bratislava. Navigácia, nadpisy a užitočné pokyny na zadanie trasy a spoluprácu s vodičmi zostali. Zo schematickej mapy zmizol prekrývajúci štítok mesta a text „Vaša trasa“. Zostali popisy bodov, metriky a označenie ukážkovej mapy. |
| NOISE_REMOVAL | Odstránené marketingové horné štítky z úvodu, autentifikácie a webového náboru, prebytočný štítok potvrdenia platby, opakovaný pokyn a duplicitný vonkajší nadpis výberu vozidla. Nadpis kroku, označenia krokov, ukážkovej účtenky a pokyny k overeniu účtu zostali. |
| BUG_FIX | „Kam vás odvezieme?“ a „Vyberte si jazdu“ mali po programatickom focusovaní natívny rámik `outline: auto 1px`. Prehliadač potvrdil transparentné pozadie a žiadny tieň. Nadpis ostáva cieľom focusu s `tabIndex=-1`. [Regresia overuje focus oboch krokov aj viditeľný focus tlačidla](../../web/tests/browser/ui.spec.ts). |
| STYLE_CONSISTENCY_FIX | Pravidlo pre programaticky fokusovaný nadpis trasy je spoločné pre preview a produkciu a je obmedzené na nadpisy v paneli rezervácie. Odstránené sú selektory patriace výhradne k zrušeným štítkom a pruhu preview. |

## Dodatok — Variant B a indikátory priebehu

| Klasifikácia | Zmena a dôkaz |
|---|---|
| NOISE_REMOVAL | Odstránené dekoratívne „Krok 1 z 3“, „Krok 2 z 3“, „Krok 3 z 3“, číslo ďalšieho kroku pri šípke a nadbytočné počítadlo „2/5“ v ukážke jazdy. Zostali interaktívne grafické kroky, ich popisy a prístupné označenie aktuálneho a dokončeného stavu. |
| BUG_FIX | Náhľad „Vodič na ceste“ už pôvodne správne označoval „Hľadanie vodiča“ ako dokončené. `.passed .trip-node` však dostával zvýšený neutrálny povrch a číslo ovládania odovzdávalo fajke tlmenú farbu. Chrome nameral výplň/fajku `#F5F5F5/#525252` na svetle a `#262626/#A3A3A3` v tme. Spoločná farebná deklarácia teraz dáva rovnakú plnú značku ako rezervácia. Poradie importov zachováva samostatné nastavenie šírky a štýlu hranice a neprepisuje farbu skratkou `border`. |
| BUG_FIX | Pri anonymnom prihlásení v účte je vypnutá interpolácia farieb na danom tlačidle. Samostatný produkčný test kontroluje pôvodné a nové dvojice po snímkach pri sprístupnení tlačidla. |
| STYLE_CONSISTENCY_FIX | Vozidlá používajú neutrálny povrch, normálny text, kontrastnú hranicu a existujúci malý žltý indikátor. Neutrálne zvýraznenie používajú aj navigácia a panely účtu, história jazdy, zvolené mapové ovládania a existujúce pravidlá platobnej voľby. Produkčný checkout zobrazuje jeden existujúci platobný panel. Produkčné sledovanie používa serverom riadenú históriu a detail jazdy. Päť interaktívnych stavov patrí ukážke. |

[Farebné mapovanie výberu a priebehu](web-color.md#variant-b--yellow-accent) · [Kontrast, párové snímky a overenie](../STATUS.md#dodatok--variant-b-a-priebeh-jazdy).

## Vlastníctvo kaskády

Importy a ich poradie vlastní `layout.tsx`. `globals.css` poskytuje sémantické farby a základné webové nastavenia.

| Poradie | Súbor | Rozsah |
|---:|---|---|
| 1 | `globals.css` | Tailwind vstup, sémantické farby, `:root` a `.dark`, globálne nastavenia prvkov |
| 2 | `NavArt.css` | Prihlasovacie odkazy úvodu, kompaktná hlavička, obrázok autentifikácie a odznak hodnotenia |
| 3 | `RouteContact.css` | Pracovné kroky, editor miest, rekapitulácia zastávok, kontakt |
| 4 | `RouteProvider.css` | Ovládanie výberu miest, obaly lokálnej a Google mapy, stav providera |
| 5 | `ConsentAuth.css` | Cookie oznam, informácie o úložisku, validácia a pravidlá hesla |
| 6 | `Taxido.css` | Základ `.tax`, Lato, aplikačný obal, komponenty a ich responzívne pravidlá |
| 7 | `Refinements.css` | Spresnenie komponentov rezervácie, navigácie a formulárov |
| 8 | `BookingFlow.css` | Kroky, výber vozidla, checkout a indikátory platby |
| 9 | `Polish.css` | Existujúce varianty `.polished`, priebeh jazdy, história a úvodné kroky |
| 10 | `TAXIDOBratislava.css` | Základ `.tx` pre úvod, marketing, menu a hero obsah |
| 11 | `Refined.css` | Úpravy úvodu, responzívne doladenie, optické a focus pravidlá |
| 12 | `CustomerExperience.css` | Kompaktné produkčné úlohy, checkout, karty histórie a sledovanie |

## Overenie v prehliadači

- **WEB-VISUAL-TESTING-01 · TEST_INFRASTRUCTURE_DEFECT.** Historický live filter započítal `GetPlaceWidgetMetadata` do rozpočtu detailov a zastavil požiadavky `GetPlace` pred odoslaním. V repozitári sa nenašiel opätovne použiteľný klasifikátor. Budúci harness má oddeliť metadáta widgetu od detailov a overiť ich deterministicky bez zvýšenia limitov. [Pôvodný živý beh](../STATUS.md#živý-beh-po-výnimke-vlastníka).
- **Výslovná výmena podkladov.** Economy, Business, First Class a XXL používajú štyri samostatné WebP obrázky dodané vlastníkom, každý 600 × 400 px s alfou. Testy kontrolujú priradenie, pomer strán, zarovnanie v pôvodnom obale a čitateľnosť výberu v oboch paletách. [Produkčné kontroly](../../web/tests/backend-contract/visual-critical.spec.ts).

Šírky 320, 375, 390, 430, 768, 1024, 1280, 1440 a 1920 px pri výške 950 px. Každá šírka má predvolenú svetlú schému a explicitne aplikovanú existujúcu triedu `.dark`. Matica zahŕňa preview a produkčný frontend s deterministickými API odpoveďami. Kontroluje skutočné rozmery, orezanie textu, šírku dokumentu, lokálny presah ovládaní a mapový viewport. Pokrýva úvod a menu, hlavné kroky rezervácie, platbu, históriu, sledovanie, účty, autentifikačné a právne stránky, consent, rozbalenú mapu, načítavanie ceny a prázdny a chybový stav.

Lokálne párové snímky dokumentujú výhradne testovacie dáta a špecifické opravy. Výsledky a verzia zdrojov sú v [STATUS](../STATUS.md#web-color-01).
