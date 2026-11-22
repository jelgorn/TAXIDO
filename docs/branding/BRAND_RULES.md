# TAXIDO — schválený smer / opravená geometria

## Základ identity
- **Záväzným masterom je `01_MASTER_LOGO/taxido-primary.svg`.** Hlavný symbol, logotyp TAXI/DO a slogan pochádzajú priamo z rasterovej schválenej predlohy, bez nahradenia písma alebo zmeny proporcií.
- Schválený referenčný originál je v `10_SOURCE/`.
- Zachovávať pomer strán loga. **Nikdy neťahať iba do šírky/výšky**, vždy zachovať viewBox.
- Svetlý variant: ink petrol `#15262D` + coral `#F97848` na ivory `#F7F6F2` / bielej.
- Tmavý variant: biela `#FFFFFF` + coral `#F97848` na petrol `#15262D`.
- Monochromatické varianty používať iba tam, kde nemožno použiť dve farby.

## Veľkosti / kvalita
- Na web uprednostniť **SVG**, PNG použiť do náhľadov a marketingu.
- Slogan je drobný a v redukovaných verziách môže zaniknúť: v hlavičkách menších než cca 260px šírky použiť `*-no-tagline.svg`.
- Pre malé favicony použiť samostatný symbol, nie celé slovo TAXIDO.
- Ikony aplikácií sú zámerne **1024×1024 bez zaoblenia rohov**. iOS/Android maskuje aplikáciu sám.
- Android adaptive foreground/background je dodaný oddelene. Platformové build nástroje spracujú vrstvy podľa projektu.

## Ochranný priestor
- Minimálna voľná plocha: aspoň 1/4 výšky symbolu zo všetkých strán, ak to layout dovolí.
- Žiadne filtre, tieňovanie, nové oranžové odtiene, zmena písmena X alebo pridanie navigačného pinu.

## Typografia
- Logo **neprepísať fontom**, písmená sú fixované v krivkách.
- Pre text webu: Inter, pre nadpisy Inter Display. Súbory písiem nie sú súčasťou balíka.

## Dokumentačná presnosť
Schválená predloha je raster generovaný pre prezentáciu. Geometria mastera je presne odvodená z jej viditeľných obrysov, nie z pôvodného neexistujúceho vektorového zdroja. Krivky sú preto digitálnou rekonštrukciou, nie pôvodným autorským vektorom. Marketingové bannery sú nové šablóny, nie pixelové kópie predchádzajúcich vizualizácií. Pred produkčným nasadením overiť ochranné známky, podobné symboly, texty a odkazy na obchodoch s aplikáciami.
