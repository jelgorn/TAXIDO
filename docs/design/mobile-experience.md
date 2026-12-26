# Mobilná kvalita interakcií — Customer a Driver Android

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | NEEDS_REVIEW |
| owner | DA · Android maintainer |
| scope | Ikony, motion, scroll a refresh, spodná navigácia, stavy, objednávka, zárobky, dostupnosť, mapa a branding v `mobile/customer-android` a `mobile/driver-android` |
| sources | Zdrojový kód oboch aplikácií, [design tokeny](design-tokens.implementation.json), [Compose animácie](https://developer.android.com/develop/ui/compose/animation/quick-guide), [pull-to-refresh](https://developer.android.com/develop/ui/compose/components/pull-to-refresh), [Apple tab bars](https://developer.apple.com/design/human-interface-guidelines/tab-bars), [NN/g skeletony](https://www.nngroup.com/articles/skeleton-screens/), [Phosphor Icons](https://phosphoricons.com/), [Base Web markery](https://v10.baseweb.design/blog/introducing-base-map-markers), [Android splash](https://developer.android.com/develop/ui/views/launch/splash-screen), [Navigation SDK controls](https://developers.google.com/maps/documentation/navigation/android-sdk/controls), [Uber zárobky](https://www.uber.com/us/en/deliver/basics/earnings/tracking-your-earnings/) |

Vizuálne schválenie je **PENDING**. Výsledky overenia vlastní [STATUS](../STATUS.md).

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
Počas vedenia jazdy Driver nepridáva dekoratívne ani nekonečné animácie. Haptika je pri zmene sekcie, výbere vozidla, hodnotenia alebo
obdobia, potiahnutí na obnovenie, prijatí ponuky, zmene dostupnosti a potvrdeniach; riadi sa systémovým nastavením
a nesignalizuje úspech na serveri.

## Prvé zobrazenie mapy a poloha vodiča

- Obe mapy sa otvoria na uloženej systémovej polohe (iba na zacielenie kamery, neukladá sa), po čerstvej polohe sa
  plynulo posunú. Ak používateľ mapu medzitým posunie, kamera mu ju neprevezme. Bez polohy: Bratislava, zoom 12.
  Zoom: Customer 16 (približná poloha 12), Driver 15.
- Obe appky kreslia rovnaké vozidlo TAXIDO: Customer priradeného vodiča (44 dp), Driver vlastnú polohu v prehliadacej
  mape (48 dp) namiesto modrej bodky SDK. Je to render zhora ako `flat` marker so stredom v strede vozidla, takže ho
  mapa sama otáča a nakláňa s vozovkou. Naklonené rendery sa nepoužívajú: sú len pre jeden smer jazdy voči kamere a
  na `flat` markeri by sa perspektíva zdvojila. Zdroje a postup: `mobile/branding/generate_navigation_vehicle.py`.
- Vozidlo sa ukáže len pri známom smere (Driver od 2 m/s), inak neutrálna bodka (Driver) alebo odznak (Customer).
  Otáča sa kratšou cestou cez 0/360, státie a chvenie GPS smer nemenia. Driver: po 15 s bez GPS vybledne
  („Posledná známa poloha“), po 120 s zmizne. Kamera vodiča sleduje, kým mapu neposunie; vycentrovanie sledovanie obnoví.
- Počas navigácie zostáva ukazovateľ Navigation SDK. SDK 8.0.0 nemá API na zmenu jeho vzhľadu, iba zapnutie a
  vypnutie vrstvy polohy; vlastný marker by nešiel spolu s kamerou a prichytením na cestu, ktoré vlastní SDK.
- Tmavá mapa vodiča používa podporovaný nočný režim Navigation SDK (`setForceNightMode`, `mapColorScheme`);
  živé tmavé dlaždice počas vedenia nie sú overené.
- Uber, Bolt ani Lyft presné správanie mapy verejne nedokumentujú; pravidlá vychádzajú zo zaužívaného vzoru a
  Google príkladu s poslednou známou polohou.

## Scroll a obnovenie

- Iba natívny Android overscroll; stretch existuje od API 31, na API 26–30 je systémová žiara. Ak sa obsah zmestí
  na obrazovku, overscroll sa nemusí prejaviť. Nad mapou nie je žiadny zachytávač gest.
- Pull-to-refresh: Customer história, účet, profil; Driver história, zárobky, zoznam ponúk, účet. Driver história,
  zárobky a účet majú aj tlačidlo obnovenia ako alternatívu bez gesta.
  Nie je na mape, v editore trasy, checkoute, platbe, aktívnej jazde ani v detaile histórie vodiča.
- Opakované potiahnutie sa pripojí k prebiehajúcemu čítaniu alebo sa ignoruje. Pri chybe ostávajú predchádzajúce
  údaje; pri strate oprávnenia, zastaraní alebo zmene účtu sa zmažú.

## Spodná navigácia — viditeľnosť

Jeden panel na aplikáciu: nepriehľadná neutrálna pilulka s obrysom v svetlom a tmavom variante, bez blur efektu a
žltého pozadia. Aktívna sekcia má Phosphor Fill, ostatné Regular (28 dp). Zámerne nie je priesvitná: nad mapou musí
ostať čitateľná. Sekcie dostávajú nameranú výšku panela ako spodný odstup, takže posledná položka ostáva dostupná.

| Aplikácia | Panel viditeľný | Panel skrytý (jedna šípka späť) |
|---|---|---|
| Customer | Domov, Moje jazdy a história, Účet | editor trasy, Places a mapový picker, výber vozidla, checkout, GoPay, overenie platby, detail a aktívna jazda, profil, nastavenia, oznámenia, pomoc, prihlásenie a registrácia, klávesnica |
| Driver | Jazdiť, História, Zárobky, Účet (bez šípky späť) | vozidlo a vnorené stránky, detail histórie, zoznam ponúk, ponuka, aktívna jazda, obnova, dialógy, klávesnica |

## Ikony, značky bodov a branding

- Obe aplikácie používajú iba Phosphor Icons 2.1.1 (MIT), pôvodné vektory, z jedného katalógu: Customer
  `core/ui/design/TaxidoIcons.kt`, Driver `core/ui/DriverIcons.kt`. Regular je základ, Fill aktívna navigácia a
  značky bodov, Bold kritické akcie vodiča, Duotone stavy. Výnimky: logo, launcher, mapové markery a šípka vodiča,
  obrázky vozidiel a ilustrácie.
- Nástup je kruh s bodom, cieľ špendlík, medzi nimi prerušovaná neutrálna linka; rozlíšiteľné aj bez farby. Na mape
  je špendlík ukotvený hrotom. Porovnané varianty: A kruh + špendlík (použitý), B kruh + štvorec, C kruh + vlajka.
  Driver história a detail značky nemajú, lebo API nevracia adresy.
- Názvy kategórií: Economy, Business, First Class, XXL. Server používa `ECONOMY`, `BUSINESS`, `FIRST_CLASS`, `XXL`; iné kategórie neexistujú.
- Launcher: Customer biele auto na čiernej, Driver postavička so šiltovkou na žltej (dodané vlastníkom).
  Splash je jedno žmurknutie z dodaného videa na čiernom pozadí (Android 12+; staršie statický obrázok) a štart
  nezdržiava.
- Prázdne stavy majú ilustrácie dodané vlastníkom: história, zárobky, žiadny vodič, adresa sa nenašla, platba sa
  overuje, zlyhala, potvrdená. Potvrdená a zlyhaná platba sa zobrazia len pri serverom potvrdenom výsledku.

## Objednávka (Customer)

Checkout ukazuje jednu hlavnú akciu podľa priority: obnoviť cenu → skúsiť znova alebo doplniť profil → overiť
dostupnosť karty → pokračovať k platbe. Po uložení profilu sa vráti k rozpísanej objednávke. Neznámy výsledok platby
nikdy neponúka novú platbu. Editor trasy podporuje iba A→B; pridávanie zastávok sa neponúka. Voľba jazyka aplikácie
bola odstránená, lokalizačné zdroje a uložená preferencia ostali.

## Zárobky a dostupnosť (Driver)

API vracia súčty za celé obdobie a za jeden požadovaný deň; rozsah dátumov nemá. Dnes/Týždeň/Mesiac sčítavajú denné
serverové súčty a ukážu sumu iba vtedy, keď sa načítali všetky dni a zhodujú sa v celkovom súčte. Zo stránkovaného
zoznamu sa neodvodzuje nič. Mesiac znamená až 30 dopytov (najviac 4 naraz); odstránil by ich serverový súčet za
obdobie (návrh, neimplementovaný). Stará DEMO evidencia nemá filtre. „Začať jazdiť“ iba otvorí mapu a dostupnosť
nemení. Online sa ukazuje až po potvrdení; neúspešné alebo neočakávané vypnutie má vysvetlený dôvod.

## Stavy

- Skeleton iba pri prvom načítaní: Customer výber vozidla, história, detail, účet; Driver história, zárobky, ponuky, účet.
  Neobsahuje vymyslené ceny ani vodičov; pri vypnutých animáciách je statický.
- Vstupy v oboch aplikáciách: jednotná výška, typografia a 20 dp ikony; chyba po opustení poľa alebo po odoslaní, pri
  príslušnom poli; platný obsah ostáva.
- Tlačidlo počas práce má jeden prirodzený text (napr. „Načítavame ceny…“), drží veľkosť a neprijme druhé odoslanie.
- Prázdny stav sa neukáže po zlyhanom načítaní; neúspešné obnovenie ponechá posledné údaje.
- Customer chyby a hlásenia: `TaxidoFormFeedback`; vstupy `TaxidoTextField`.

## Známe obmedzenia

- Customer „Pridať zastávku“ potrebuje produktové a serverové rozhodnutie.
- Driver história a detail nemajú adresy; rozpis „Po dňoch“ a „Rozpis zárobkov“ zavretý vyzerá ako nadpis.
- Navigácia Google vyžaduje pri prvom použití súhlas s podmienkami, ktorý dáva vodič.
- Neoverené: fyzický telefón, pocit haptiky, manuálny TalkBack, splash na Androide 11 a starších, živá tmavá mapa a
  šípka so skutočným GPS.
- Splash má zdroj široký asi 246 px, preto je mierne mäkký.
