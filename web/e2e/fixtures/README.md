# Lokálny Google API stub

`google-maps.js` je testovací kontraktový stub pre MapsLibrary, AdvancedMarkerElement a BasicPlaceAutocompleteElement. Fixture zachytí bootstrap URL oficiálneho loadera a vráti lokálny JavaScript. Žiadne spojenie s Google, platené požiadavky ani geografické dáta nevznikajú. Každá iná externá požiadavka je blokovaná a zlyhá test.

Grid označený `GOOGLE API STUB · bez geografického podkladu` ukazuje iba interakcie a odvodené značky. Nie je to Google renderer ani živý Google Maps E2E. Adresy v stub inpute sú explicitné testovacie príkazy/ID (`slow`, `invalid`, `missing`, `denied`, `quota`), nie reálne Places výsledky. Stub zámerne vymaže pole po výbere a neposiela nedokumentované udalosti zmeny textu.

Pôvodný MapLibre/Natural Earth fixture bol odstránený. Historická I05 evidencia zostáva nezmenená.
