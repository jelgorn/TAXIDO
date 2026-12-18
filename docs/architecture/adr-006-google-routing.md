# ADR-006 — Google Routes a Matrix

| Pole | Hodnota |
|---|---|
| type | ADR |
| status | CURRENT |
| decision | ACCEPTED |
| owner | Vlastník TAXIDO |
| scope | Cestné metriky, ETA, geografická kontrola príchodu, hranice testovania |
| checked_at | 2026-12-18 |
| checked_ref | af09f2a32307f73c1e2e90862c04d7bc57453f68 + lokálny WIP |
| sources | [Rozhodnutie vlastníka z 16. 12. 2026](https://github.com/jelgorn/TAXIDO/issues/127), [poradie brán](https://github.com/jelgorn/TAXIDO/issues/126) |

## Problém

Testy potrebujú opakovateľné odpovede bez spotreby platených služieb. Druhý
routing vyžadoval vlastný graf a prevádzku. Ručné meranie menilo pôvod ceny.

## Rozhodnutie a dôsledky

Google Routes poskytuje cestné metriky. Cenu počíta TAXIDO podľa [tarify](../product/google-routes-pricing.md).
[PostGIS](adr-003-postgis-automatic-dispatch.md) vyberá kandidátov pred Matrix.
Pri výpadku sa nenahrádzajú metriky ani ETA. Nedostupnosť môže zabrániť ponuke.
Predvolená aktivácia zostáva vypnutá. Živý OWNED quote je obmedzený na profil `local` s loopback väzbou.
Historické snapshoty a migrácie ostávajú zachované.

[Offline CARD](../product/full-ride-integration.md#offline-ride-83a) používa lokálne odpovede
Routes, Matrix a GoPay iba z testovacích zdrojov. Výsledok nepreukazuje kvalitu
živých dát, oprávnenia, kapacitu ani pripravenosť na nasadenie.

## Celoštátny vývojový režim

Rozhodnutie vlastníka ARCHITECTURE-SIMPLIFICATION-02 rozširuje vývojový trh na celé Slovensko.
Google Routes kontroluje metriky, počet a poradie úsekov, snap vzdialenosť a geometriu.
Pricing vyberie aktívnu globálnu sadu a použije štandardnú sadzbu za kilometer aj pri trase nad 20 km.
Hostovaný profil pokračuje v už schválenom prechodnom scope s pôvodnou politikou pokrytia.
Komerčné pravidlá vrátane cezhraničných jázd majú samostatný rozsah.
[Tarify a ADMIN postup](pilot-pricing.md).

V oboch existujúcich pricing endpointoch je poradie `labels` zhodné s poradím nástup, VIA, cieľ.
`PLACES` s `placeId` používa v Routes identitu objektu a súradnicu klienta na kontrolu vzdialenosti
od cestného konca. Spring po existujúcej snap kontrole používa pre nástup `legs[0].startLocation`
a pre cieľ posledné `endLocation`. Pri VIA použije koniec prichádzajúceho úseku a validuje aj začiatok
odchádzajúceho úseku. Pri rozdiele sa `operationalRequest` vráti spolu s pôvodným `request`.
Checkout zobrazuje dohodnutý bod a booking uloží do `booking_stop` jeho súradnice. PostGIS,
Matrix, Driver Navigation a kontrola ARRIVE používajú tento uložený bod. Driver SDK môže pri výpočte vybrať
vlastnú prístupovú cestu.

Ručná korekcia pôvodného Places bodu posiela `PLACES` bez ID a zachová jeho dočasnú retenciu.
Routes pri korekcii, nezávislom výbere `MAP` aj polohe `GPS` dostane potvrdené súradnice.
Príliš veľké prichytenie k ceste odmietne existujúca snap kontrola. Place ID je vstup pre Routes
a v aktuálnom kontrakte sa po quote neukladá.
[Konce úsekov Routes](https://developers.google.com/maps/documentation/routes/reference/rest/v2/TopLevel/computeRoutes#RouteLeg) ·
[Routes waypoints](https://developers.google.com/maps/documentation/routes/specify_location) ·
[Matrix kontrakt](https://developers.google.com/maps/documentation/routes/reference/rest/v2/TopLevel/computeRouteMatrix).

## DRIVER-ARRIVAL-GEOFENCE-01

Vlastník schválil geografickú kontrolu s manuálnou výnimkou. Driver potrebuje výslovné
potvrdenie v oboch režimoch. Spring pre prideleného vodiča vyhodnotí najnovšiu GPS vzorku
z dispatch ingestu alebo z autorizovaného trackingu tej istej rezervácie voči uloženému
`booking_stop` pre nástup. `ST_Distance` pracuje v metroch
nad `geography` v SRID 4326. Hranica rádiusu, maximálny vek aj nepresnosť sú inkluzívne.
[PostGIS ST_Distance](https://postgis.net/docs/ST_Distance.html).

Predvolené hodnoty `TAXIDO_DISPATCH_ARRIVAL_RADIUS_METERS`,
`TAXIDO_DISPATCH_ARRIVAL_MAX_AGE_SECONDS` a `TAXIDO_DISPATCH_ARRIVAL_MAX_ACCURACY_METERS` sú
100 m, 30 s a 50 m. Backend povoľuje rádius 50–150 m. Existujúci pohľad aktívnej jazdy
poskytuje výsledok aj rádius v `arrival`. Pri `POST .../arrive` server kontrolu zopakuje
pod zámkom rezervácie a bookingu. Ak odmietne `STANDARD`, Driver potrebuje nové potvrdenie
režimu `MANUAL`. Prázdne pôvodné telo má význam `STANDARD`. Starší Driver potrebuje pre
manuálnu výnimku aktualizáciu. APK, ktorá posiela režim `mode`, potrebuje backend s týmto kontraktom.

V69 do existujúceho auditu zapisuje režim, výsledok kontroly a rádius. Záznam používa
pôvodnú transakciu a oprávnenia. V69 tiež synchronizuje dávkovú expiráciu bodu nástupu so
zámkom bookingu. Pri expirácii sa použije `PICKUP_UNAVAILABLE` a zostáva dostupné manuálne
potvrdenie. Súradnice a navigácia zostávajú v existujúcom retenčnom režime. Miestna
geografická kontrola používa existujúci GPS ingest a nečerpá kvótu Routes, Matrix ani Navigation SDK.
Oprávnenia pre živé použitie údajov z Google ostávajú v rozsahu [#69](https://github.com/jelgorn/TAXIDO/issues/69).

## Google Places dáta a náklady

Na webe Basic Autocomplete používa `includedRegionCodes: ["sk"]`. Ide o limit výsledkov autocomplete.
Kompaktný detail deklaruje adresu, používa atribúciu widgetu a poskytuje klientsku polohu pre mapu
a snap validáciu. Web checkout odkazuje na potvrdené súradnice v Mapách Google bez ďalšieho detail widgetu.
Customer Android zobrazuje vybraný text existujúcej predikcie v pamäti počas objednávky.
Google účtuje Basic Autocomplete podľa relácie a kompaktné detaily ako Places UI Kit Query.
Ak by bol potrebný samostatný Places API (New) detail, `location,formattedAddress` je Essentials.
Počet interných GetPlace/GetPhotoMedia sa zisťuje sieťovým meraním a vyúčtovanie podľa SKU v Cloud Billing.
[Basic Autocomplete](https://developers.google.com/maps/documentation/javascript/places-ui-kit/basic-autocomplete) ·
[Detail a atribúcia](https://developers.google.com/maps/documentation/javascript/places-ui-kit/place-details) ·
[Pole a SKU](https://developers.google.com/maps/documentation/places/web-service/place-details) ·
[Cenník](https://developers.google.com/maps/billing-and-pricing/pricing).

EEA podmienky obmedzujú export a odvodzovanie údajov a výslovne uvádzajú point-in-polygon z Places API.
Samostatné články 15.4, 16.2 a 20.2 upravujú dočasnú cache súradníc Places API, Places UI Kit a Routes.
Google z caching obmedzení vynecháva Place ID. TAXIDO ponecháva V65–V67. Pri terminálnom stave sa súradnice
PLACES vymažú triggerom. Quote ukladá prípadný `operationalRequest` do rovnakého dočasného JSON
ako pôvodné vstupy, s rovnakou expiráciou. Zmiešaná história môže mať po vymazaní iba časť súradníc.
Body v jazdách starších ako 24 h odstraňuje existujúci dávkový cleanup aj pri aktívnej jazde.
Driver v takom stave načíta identitu a stav jazdy. Navigáciu sprístupní pri úplnej trase.
Správanie jázd otvorených cez limit a zdieľanie koncov Routes s PostGIS, Matrix a Navigation SDK
zostáva otvorenou prevádzkovou a licenčnou bránou. Polygonová konfigurácia
vylučuje PLACES nástup už pri prijatí a aj pri dispatch revalidácii pre dáta existujúcej jazdy.
Pred živou aktiváciou potrebuje vlastník potvrdiť aplikovateľné podmienky svojho účtu pre prenos súradníc
z Places UI Kit alebo Android Places do Springu, výpočet `ST_DWithin` a rankingu, odovzdanie nástupu do
Routes Matrix a Driver Navigation SDK, validáciu ARRIVE a obnovu aktívneho toku z databázy.
[EEA §3.3.2](https://cloud.google.com/terms/maps-platform/eea) ·
[EEA špecifické podmienky §13, §15, §16 a §20](https://cloud.google.com/terms/maps-platform/eea/maps-service-terms) ·
[Places API policies](https://developers.google.com/maps/documentation/places/web-service/policies) ·
[Routes API policies](https://developers.google.com/maps/documentation/routes/policies).
