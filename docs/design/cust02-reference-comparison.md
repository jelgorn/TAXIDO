# CUST-02 — porovnanie skutočných referencií a renderov

**VISUAL_REFERENCE_REVIEWED; VISUAL_APPROVAL_PENDING.** Archív aj päť konkrétnych súborov
boli znovu overené SHA-256, špecifikácie prečítané a obe PNG skutočne otvorené pred implementáciou.
[Pôvod a hash hodnoty](cust02-evidence/reference-provenance.json). Žiadny vizuálny sign-off sa nepredpokladá.

## Čo referencie skutočne ukazujú

- `03M-Interaction-Specification.md`: jeden mapový kontext, jedna úloha panela, rukoväť/scroll/IME/Back,
  bezpečné serverové stavy; percentuálne snap points sú len HTML simulácia.
- `04B2-C2-customer-select-light.png`: mapa nad rounded sheetom, výrazný nadpis, jemné neutrálne plochy,
  selected fill + outline, slabšie sekundárne texty a jedna dominantná spodná CTA.
- `04B2-C2-customer-search-light.png`: napriek názvu **hľadanie vodiča po objednávke**, nie vyhľadávanie adresy.
  Tlačidlo simulácie assignmentu ani SEARCHING booking state do CUST-02 nepatria.
- `04B2-Design-Review-and-Handoff.md`: C2 má zvýrazniť funkciu, nie farbiť celý produkt.
- `04C-Component-Specification.md`: PickupDestination, TextField, SelectableRow/RideOptionCard,
  PriceQuoteSummary a CustomerBookingSheet. Chýbajúce polia sa nesmú vydávať za runtime pravdu.

## Zhoda a úmyselné rozdiely

| Oblasť | Render CUST-02 | Verdikt / dôvod |
|---|---|---|
| Kompozícia | Mapový viewport nad spoločným rounded route panelom, diskrétny TAXIDO header | Nadväzuje na 03M/04B2; nový route host namiesto pôvodného formulára |
| Farby a typografia | C2 semantic light/dark, originálne Lato 400/700, DS-01 spacing a radius | Token contract zachovaný; contrast audit a device checks osobitne |
| Kategórie | Neutrálne celé aktivovateľné radio rows, selected text/fill/outline, explicitná CTA | 04C pattern; štyri skutočné backend enumy namiesto troch modelových kategórií |
| Mapa | Pravdivý NOT_CONFIGURED/fallback; test mapa iba v test source sete | PNG ilustračná mapa nie je runtime podklad; live tiles zostávajú BLOCKED |
| Geometria | Len serverom potvrdené vstupné body; žiadna road polyline | Quote API nemá cestnú geometriu |
| Ceny | GrossTotal zo servera, net/VAT, doba jazdy a expiresAt | 5,80/7,20/9,50 z PNG sa nekopírujú. Syntetická suma na test capture pochádza len z test adaptera |
| Vozidlá/ETA | Žiadne obrázky dostupných áut, kapacity, počty vodičov ani driver ETA | Chýbajú autoritatívne údaje; kategória je iba parameter Pricing |
| Panel | Obsahovo merané výšky, textová rukoväť s click aj drag; hlavná akcia oddelená od obsahu pri dostatku výšky | A11y odchýlka od drobného vizuálneho úchytu; 03M nepovoľuje mechanicky prevziať HTML percentá |
| 200 % / landscape / IME | Zalamovanie headera/adresy, scroll; pri nízkom okne roluje celý panel | Dostupnosť obsahu má prednosť pred pixelovým kopírovaním referencie |
| AddressPicker | Explicitne označené pole s focus obrysom, stavom provideru a bounded suggestions | Odvodené z 03M/04C; samostatná AddressPicker PNG referencia chýba |
| Konečná rekapitulácia | Edit, GET recovery, explicitná nová cena, Home; oznam o neprístupnom objednávaní | Budúce CUST-03/I25; nie simulované potvrdenie objednávky |

## Otvorené rozhodnutia dizajnéra

Samostatný originálny 04A nie je v archíve. Dark/font200/landscape, prázdna trasa, AddressPicker,
quote failure/TTL/recovery nemajú samostatné schválené PNG; používajú DS-01 a komponentové kontrakty.
Dizajnér musí schváliť konkrétnu hustotu štyroch kategórií, textový úchyt, snap výšky a pravdivé fallbacky,
finálne Account/Profile pokračovanie a živý mapový kontrast/atribúciu na fyzickom zariadení.
Screenshot porovnanie nie je produktové schválenie. Fyzický TalkBack/OEM/Switch Access a live Google
sú samostatné otvorené gates. D2B/D2-LIVE zostáva BLOCKED.

Konkrétne renderované PNG a ich hash hodnoty sú v [novej evidencii](cust02-evidence/README.md).
Historické DS-01/CUST-01/I24 výsledky sa spätne neprepisujú.

## Skutočne otvorené nové rendery

Po implementácii boli otvorené a vizuálne porovnané najmä 384 dp category-selected,
384 dp quote dark/font200, 800×384 empty light/font200 a 360 dp address-search/IME.
Kategórie používajú rovnaký princíp jemného výberu a dominantnej CTA ako select PNG;
štyri enumy a rozsiahlejšie texty vyžadujú dostupný scroll. Dark review zachováva gross hierarchiu,
veľký text a dostupnú CTA. Landscape zámerne používa celý scroll panela. Fallback zostáva neutrálna
plocha s pravdivou správou. IME gate vyžaduje zapnutú softvérovú klávesnicu aj pri hardware keyboard;
WindowInsets flag samotný nie je screenshot dôkaz. Finálne IME PNG zachytáva celý display cez
UiAutomation, ostatné PNG zachytávajú Compose root. Žiadny Google renderer ani vizuálny approval
sa z týchto snímok nevyvodzuje.
