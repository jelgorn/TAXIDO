# Google Places v EEA — súlad objednávkového toku

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | NEEDS_REVIEW |
| owner | Maintainer repozitára |
| scope | Android Places → backend → Google Routes pre slovenský billing účet; bez schválenia aktivácie |
| sources | [ADR-006](adr-006-google-routing.md), [EEA Terms](https://cloud.google.com/terms/maps-platform/eea), [Service Terms](https://cloud.google.com/terms/maps-platform/eea/maps-service-terms), [Permitted Uses](https://cloud.google.com/terms/maps-platform/eea-places-api-permitted-uses), [EEA Places](https://developers.google.com/maps/comms/eea/places) |
| checked_at | 2026-12-22 |
| checked_ref | 545836f26671622ff1a018c06923fa6caa577a4c + necommitnutý WIP v Customer Android |

Toto je inžinierske čítanie podmienok, nie právne poradenstvo. **Hostovaná a produkčná aktivácia Places zostáva blokovaná**
do odpovede Google a rozhodnutia vlastníka ([#69](https://github.com/jelgorn/TAXIDO/issues/69)).

## Overený tok

Cesty: `C/` = `mobile/customer-android/app/src/main/java/eu/taxido/customer/`, `B/` = `backend/src/main/java/eu/taxido/backend/`, `V` = Flyway migrácie.

- O mieste klient posiela iba súradnice, `source` a `placeId` (`C/feature/route/RouteDraft.kt:74-88`).
- Backend odmietne Places názov aj adresu (`B/pricing/application/PlaceLabel.java:24`). Place ID použije v Routes a pred uložením ho odstráni (`B/pricing/application/QuoteService.java:54`).
- Body `PLACES` sú dočasné: quote sa čistí po expirácii (`V65:39-58`), jazda pri terminálnom stave (`V65:22-34`), najneskôr dávkou po 24 h (`V67:1-12`).
- Brána vyžaduje profil `local`, `TAXIDO_LOCAL_PLACES_BOOKING_APPROVED`, rozpočty Routes aj Matrix a vypnuté dispatch zóny (`B/pricing/infrastructure/PricingConfiguration.java:44-47`). Izolovaný test má výnimku.
- Lokálna celoštátna cena nepoužíva polygón. Hostovaný profil overuje body voči obdĺžnikovým bunkám (`B/pricing/infrastructure/PilotCoverage.java:47,69`), Places v ňom však brána nepovolí.
- Android po výbere zahodí text Places a bod pomenuje cez `android.location.Geocoder` (`C/feature/route/RouteViewModel.kt:152,232-238`; `C/core/location/AddressResolver.kt:28-41`).

## Povolené

| Použitie | Opora |
|---|---|
| Našepkávanie adries | Permitted Uses, bod 1: „address lookup and autocompletion“. Výsledky sa zobrazujú bez mapy (`C/feature/route/LocationPicker.kt:27-31`). |
| Súradnice a Place ID pri mape | §15.1: „Other than latitude, longitude, and place_id“ |
| Dočasné uloženie súradníc | §15.4 a §20.2: najviac „30 consecutive calendar days“; TAXIDO má kratší limit. Zálohy treba posúdiť samostatne. |

Tieto povolenia samy nepotvrdzujú ďalšie spracovanie súradníc.

## Zakázané

| Použitie | Opora a dôsledok |
|---|---|
| Názov alebo adresa z Places pri mape | §15.1. „With any Map“ zahŕňa aj „next to“ a prepojenie s mapou. |
| Places súradnice v point-in-polygon | §3.3.2(c)(iv): „as an input for point-in-polygon analysis“. Platí pre dispatch zóny; bunky PilotCoverage považujeme za rovnaký prípad. |
| Ukladanie názvov a adries | §3.3.2(a)(iii): „copy and save business names, addresses“ |
| `description` a `steps` z Routes pri mape | §20.1 |

## Nejasné

| Použitie | Otvorený bod |
|---|---|
| `ST_DWithin` pri hľadaní vodičov | Vzdialenosť, nie polygón (`B/dispatch/repository/DispatchDiscoveryRepository.java:21,29`). §3.3.2(c) však všeobecne zakazuje „create content based on Google Maps Content“ a príklady nie sú úplný zoznam. |
| Kontrola ARRIVE | `ST_Distance` voči uloženému nástupu (`B/dispatch/application/GeographicDriverDiscovery.java:50`); rovnaká otázka. |
| Route Matrix | Uložený nástup je cieľom výpočtu (`B/dispatch/infrastructure/GoogleRouteMatrixEtaProvider.java:108-109`). §20 Matrix výslovne nespomína. |
| Súradnice v rezervácii | Lehota vyhovuje §15.4. Nepotvrdené je, či je prevádzkový záznam jazdy „temporary cache“ a či ho možno odovzdať vodičovi a Navigation SDK. |
| Platformový Geocoder pri mape | **Najvyššie riziko.** §3.1 pre „Android Geocoder SDK (Restricted GA)“ zakazuje pri mape všetko okrem súradníc a Place ID. Nenašli sme potvrdenie, či ide o `android.location.Geocoder`. Ak áno, súčasná náhrada textu porušuje §3.1. |

Opatrnejšia možnosť do odpovede je neutrálny názov „Vyhľadané miesto“ bez Geocodera. Lokálny kandidát zatiaľ adresu
z platformového `Geocoder` zobrazuje (zadanie žiada zrozumiteľnú adresu; ide o inú triedu než „Android Geocoder SDK“,
čo je však neoverený výklad). Pred hostovanou aktiváciou to musí potvrdiť otázka 7 alebo rozhodnutie vlastníka.

## Lokálne overenie brány (2026-12-22)

Ocenenie dvoch Places miest prešlo iba po dočasnom nastavení env premenných procesu: `TAXIDO_LOCAL_PLACES_BOOKING_APPROVED`,
`TAXIDO_GOOGLE_USAGE_*` z `backend/.env.routes-dev.local` a Matrix limit 0 (žiadne Matrix volanie). Súbory sa nemenili.

## Zastarané tvrdenia

- [ADR-006](adr-006-google-routing.md), r. 85: Android vraj zobrazuje text predikcie počas objednávky. WIP ho po výbere zahodí.
- [Demo](../demo/README.md), r. 175: priamy tok vraj blokuje klasifikácia voči bunkám. Lokálny režim ju nepoužíva; pre hostovaný profil dôvod platí.
- Demo, r. 220: Places je vraj iba náhľad. Za lokálnou bránou je objednateľný, čo uvádza aj r. 164.
- Demo, r. 233: živý uložený quote je vraj lokálne blokovaný. ADR-006 aj kód ho v profile `local` povoľujú.
- [Dátový model](data-model.md), r. 552: zápis z Places je vraj blokovaný pre bunky. Platí len mimo lokálneho režimu.
- Dátový model, r. 570: server vraj odmieta každé Place ID. Pri otvorenej bráne ho prijme; odporuje tomu aj r. 519.

## Otázky pre Google Maps Platform Support

> Subject: EEA terms – Places coordinates in a taxi booking flow
>
> Our billing address is in Slovakia (EEA). Our Android app uses Places API (New) Autocomplete and Place Details (ID and location only). It sends latitude, longitude and place_id to our backend. We pass the place_id to Compute Routes, do not store it, and delete Places coordinates when the ride ends or by a cleanup job after 24 hours. We do not store Places names or addresses.
>
> 1. Is this flow permitted under EEA Service Specific Terms §15.1, §15.2 and §15.4?
> 2. May we use Places coordinates to find drivers within a radius and rank them by straight-line distance, without polygons? Does §3.3.2(c) prohibit this?
> 3. May we compare the driver's GPS position with the pickup coordinates to confirm arrival within 50–150 m?
> 4. May we send the same coordinates to Compute Route Matrix and Navigation SDK?
> 5. May we keep the coordinates in an active booking record and show them to the assigned driver? Do the same rules apply to leg start and end locations returned by Compute Routes?
> 6. Is checking coordinates against rectangular service areas "point-in-polygon analysis" under §3.3.2(c)(iv)? Would it be permitted for coordinates from Compute Routes?
> 7. Does "Android Geocoder SDK" in §3 include the platform class `android.location.Geocoder`? If so, may its address text appear next to a Google map? If not, which terms apply?
> 8. If any step is not permitted, which product or data flow do you recommend? Please cite the applicable clauses.
