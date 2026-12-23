# I24 — Places (New), adresy a session

`com.google.android.libraries.places:places:6.0.2`, overené 28. 10. 2026 v
[oficiálnych release notes](https://developers.google.com/maps/documentation/places/android-sdk/release-notes)
a skutočnom stiahnutom AAR/API. `initializeWithNewPlacesApiEnabled(..., Locale("sk"))` je lazy;
produkčný klient sa bez Customer opt-in/key nevytvorí. [Konfigurácia](android-customer-google-maps.md).

Programmatic [Autocomplete (New)](https://developers.google.com/maps/documentation/places/android-sdk/place-autocomplete)
je za `PlaceSearchProvider`. `PlaceSearchController` dostáva input udalosti, nie recomposition:
min. 3 normalizované znaky, max. 160 znakov, debounce 400 ms, timeout 10 s, max. 5 návrhov. Search má Slovakia country filter
a geografický bias 47.6–49.7 /16.8–22.7 podľa existujúceho webu. **Nie je to schválená server coverage**;
PilotCoverage zostáva jediná autorita. Slovenský jazyk sa nastavuje pri inicializácii klienta.

Nový `AutocompleteSessionToken` na session; viacero debounce query zdieľa token. Ten istý token ide
do jediného výberu Details, potom sa vyradí aj pri chybe. Normalizované duplicity zdieľajú
výsledok iba v živej relácii. Dopyt, ktorý už odišiel a bol zrušený, sa pri návrate k rovnakému
textu automaticky neodosiela opäť. Cancel, zmena upravovaného bodu, odchod,
logout a account switch session zahodia. Po3 min je potrebná nová session; starý návrh nemožno
potvrdiť po idle expirácii. Zrušenie signalizuje SDK cancellation a generácia zabráni stale callbacku;
cancellation neznamená garanciu, že Google už nespracoval spoplatnený request.

Details požaduje výlučne `Place.Field.ID` a `LOCATION`; názov adresy pochádza z už vybraného
prediction. Bez photos/reviews/hours/display-name detail fields. Overí zhodu place ID, konečné
súradnice a rozsahy, potom zaokrúhli na wire precision7. Text bez výsledku alebo chybný Details
nikdy nepotvrdí bod. Žiadne fake Google adresy ani produkčný fallback provider.

`NOT_CONFIGURED`, empty, loading, network, timeout, quota a invalid details majú vlastné pravdivé
správy. Rozpracovaná trasa sa pri chybách nezmaže; iba upravovaný bod čaká na platné potvrdenie.
Textové označenie Google Maps sa zobrazuje pri výsledkoch aj bez mapy. Neexistuje disková Places
cache; údaje sú iba v pamäti route flow. Rešpektovať
[attribution/caching/EEA pravidlá](https://developers.google.com/maps/documentation/places/android-sdk/policies).
Pri potvrdených Google miestach zostáva atribúcia v lokálnom náhľade. Test adapter sa nikdy
neoznačuje ako Google obsah. Google náhľad sa neposiela do coverage/cenového toku do rozhodnutia
[#69](https://github.com/jelgorn/TAXIDO/issues/69). Na výpočet ceny sú k dispozícii samostatné
mapové body a poloha zariadenia. Ručný editor už nie je súčasťou zákazníckych obrazoviek.

## Billing

Basic UI Kit pre Android vracia z celoobrazovkového výberu iba ID. Začiatok dopytov stojí jednu
jednotku UI Kit Autocomplete per Session. Zobrazenie UI Kit detailu je samostatný UI Kit Query.
Existujúci Android controller ponecháva inline výber pre nástup, cieľ aj VIA a pri jedinom dopyte
a výbere využíva lacnejšiu dvojicu Autocomplete Requests (`4EF4-B17C-B31A`) a Place Details
Essentials (`6E05-E1C3-8D85`). Rovnaký kľúč už je obmedzený na Places API (New) a Maps SDK.
[Android Basic UI Kit](https://developers.google.com/maps/documentation/places/android-sdk/basic-place-autocomplete-ui-kit) ·
[Cenník a SKU](https://developers.google.com/maps/billing-and-pricing/pricing).


Autocomplete Requests, Autocomplete Session Usage a Place Details Essentials sú samostatné
New SKU; výber ID+LOCATION nevyžaduje drahšie Pro/Enterprise fields. Session s neukončeným výberom
alebo nesprávne znovupoužitým tokenom môže byť fakturovaná po requestoch. Token nie je bezplatný
budget ani autentifikačný credential. Billing musí owner potvrdiť v Console pre schválený projekt,
vrátane účinku aktuálneho modelu pri Essentials/IDs-only ukončení. Dokumentácia:
[usage/billing](https://developers.google.com/maps/documentation/places/android-sdk/usage-and-billing),
[session pricing](https://developers.google.com/maps/documentation/places/web-service/session-pricing).
Žiadne live call sa neopakuje automaticky pri chybe. Alerts/allowance negarantujú nulovú fakturáciu.

Model overený28.10.2026: pri ukončení cez Details Essentials sa prvých12 autocomplete requestov
účtuje jednotlivo cez Autocomplete Requests, od13. sa používa Autocomplete Session Usage bez
poplatku za tieto autocomplete requesty; samotný Details Essentials sa účtuje osobitne.
LOCATION patrí do Essentials, preto tento flow nepoužíva iba bezplatné IDs-only ukončenie.
Pri IDs-only ukončení alebo opustenej session sa všetky autocomplete requesty vracajú na
per-request model. Nepridávať drahšie fields iba pre zmenu billing modelu.

Unit tests používajú virtual time a test-only fake; device test jasne označuje syntetickú adresu.
Autocomplete a Details cez živé Google, restrictions a SKU observation zostávajú NEOVERENÉ/BLOCKED
bez projektu, key, SHA-1, billing a schváleného opt-in. [Evidencia](android-customer-route-evidence/README.md).

Minimálny live smoke po bránach fakturácie a licencie používa lokálny debug opt-in
`taxido.debug.google.enabled=true` v ignorovanom `local.properties` (`./dev.ps1 -DeviceSerial`). Namiesto série editácií zadajte jednu verejnú testovaciu adresu,
vyberte jeden výsledok a potvrďte jeden koncept trasy v pamäti. Neodosielajte quote ani rezerváciu.
Ak Google odpovie chybou alebo limitom, ukončite smoke a zaznamenajte stav.
