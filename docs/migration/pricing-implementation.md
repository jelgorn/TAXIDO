# TAXIDO 1.0 – Pricing Engine & Price Quotes, etapy 3A a 3A.1

Dátum: **24. 10. 2026**. Projekt aj Git root: `C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0`.
Podklady: [architektúra](target-architecture.md), [domény](domain-modules.md),
[roadmap](implementation-roadmap.md), [Fleet](fleet-implementation.md) a existujúce application hranice.
Príkazy migrácií, štartu a API príklad sú v [backend README](../../backend/README.md).
Etapa 3A.1 dopĺňa [HTTP OSRM adaptér, zastávky a pilotnú administráciu](routing-implementation.md).
PriceCalculator, finančný algoritmus a V1–V9 sa nemenia. Nasledujúce legacy dôkazy a regresie zostávajú platné.

## Rozsah istoty a legacy zdroje

Legacy bolo iba čítané. Nespúšťal sa PHP endpoint, pôvodná DB, produkčný routing ani cenová služba.
Súbor `C:/Users/Sebastián Šatan/Desktop/taxido_schema1.sql` obsahuje štruktúru, nie schválené pilotné sadzby.
Dosiahnuteľná vetva lokálneho checkoutu nie je sama dôkazom aktuálne nasadenej produkčnej verzie.

| Zdroj | Potvrdenie zo statickej analýzy |
|---|---|
| [pricing_quote.php](../../../TAXIDO/api/pricing_quote.php):4, 168 | Endpoint volá pricing_engine.php a pricing_quote; v legacy vie aj persistovať do objednávky |
| [pricing_engine.php](../../../TAXIDO/api/pricing_engine.php):1021–1148 | Poradie cenníkov, class/city/default region, čítanie tariff parametrov |
| pricing_engine.php:1151–1195 | OSRM driving lon,lat; metre/1000, minúty zaokrúhlené na celé; pri zlyhaní haversine + odhad 30 km/h |
| pricing_engine.php:1243–1291 | Obce/Nominatim, 20 km outside fallback, city hint, Bratislava profil, promo minimum |
| pricing_engine.php:1322–1397 | Dosiahnuteľný km/minimum výpočet a DPH, entry/fixed/time 0; bez dynamických multiplikátorov |
| pricing_engine.php:196–197 | is_long_distance_trip vždy false; jeho neskoršia gross/km vetva sa nespustí |
| [pricing_engine_v2.php](../../../TAXIDO/api/pricing_engine_v2.php):1214 a ďalej | Podobný skorý return; nie je vstupný engine pricing_quote.php |
| [order_flow_common.php](../../../TAXIDO/deployment/subdomains_20261001/customer/order_flow_common.php):of_round1/of_price_for_distance, 321–361 | Web používa vlastnú class km/min cenu, floor na desatiny, draft cenu a locked order snapshot; nepreukazuje jednotný pricing API výpočet |
| [MySQL export](<C:/Users/Sebastián Šatan/Desktop/taxido_schema1.sql>):449/528/573/599 | cennik/cennik_default/cennik_pausal/cennik_priplatok |
| Export:3351/3375/3410/3501 | pricing_dynamic_config/events/weights a regiony |
| Export:2944/2985/3099 | pricing_events insert/update agregácia z objednávok a zákaz zmeny už locked ceny/meny |

### Zistené pravidlá a tarifná priorita legacy

1. Ak driver nepreferuje default, najprv aktívny driver/class cennik, potom driver bez class filtra.
2. Následne aktívny cennik danej triedy; táto vetva nie je obmedzená na globálneho vlastníka.
3. Potom regionálny city default, default region a globálny default danej triedy, s preferenciou mesta/latest ID.
4. City hint môže prísť od klienta. Bratislava hardcoded profil overrideuje km/minimum podľa triedy.
5. Odlišné obce alebo route ≥20 km aktivujú outside sadzbu na **celú** trasu. Tarifný input flag vie outside potlačiť.
6. Promo cena, ak >0, nahradí minimum. VAT sa číta z tarify a legacy ho clampuje do 0–100.
7. Aktívny výsledok je `rawNet=max(km*selectedKmRate,minimum)`, `net=round(rawNet,2)`,
   `gross=round(rawNet*(1+VAT/100),2)`. Entry, fixed a time sú 0.

`cennik` aj `cennik_default` majú id_fleet, ale uvedený selector nemá explicitný fleet scope filter.
Schéma a UI možnosti nie sú dôkazom jednoznačnej fleet tarifnej priority. Neskoré driver/class fallbacky
môžu vybrať širšiu tarifu; tieto nejednoznačnosti sa neprenášajú do nového globálneho quote API.
`cennik_priplatok` je katalóg, ktorý táto aktívna výpočtová vetva nepoužíva. Paušály sú samostatný model.
Dynamic config/weights sa síce načítajú pred return, ale night/weekend/holiday/weather/market výpočet
ceny je až za ním; samotná existencia tabuliek ani triggerov neznamená, že multiplikátory ovplyvňujú quote.

**Cenová parita s celým TAXIDO nie je overená.** Regresné očakávania sú odvodené staticky z pricing API
vetvy, nie vykonaním pôvodného PHP/DB alebo porovnaním produkčných quote. Web má odlišné zaokrúhlenie
a vrstvenie DPH; výber pilotnej politiky a porovnanie reprezentatívnej schválenej vzorky ostávajú otvorené.

## Nový modul a výpočet

`eu.taxido.backend.pricing` má api/application/domain/repository/infrastructure. PriceCalculator je čistý
deterministický BigDecimal výpočet bez DB, siete, hodín alebo aktuálneho cenníka. RoutingProvider je domain port,
TariffVersion/PriceQuote/PriceBreakdown a RouteRequest sú immutable records. Pricing používa iba verejnú
Identity.application hranicu pre živú session, CUSTOMER oprávnenie a target Account lock; žiadne cudzie repositories.
Customers/Drivers/Vehicles/Fleet nemajú spätnú Pricing závislosť. Quote vlastní Identity account s CUSTOMER
rolou; Customer profil nie je predpokladom odhadu. Budúci Booking overí profil vlastným use case.

Jediný algoritmus `LEGACY_KM_MIN_V1`:

```
outside = pickupMunicipality != dropoffMunicipality OR distanceMeters >= 20000
rate = outside ? outsidePerKmNet : perKmNet
rawDistanceNet = (distanceMeters / 1000) * rate
rawNet = max(rawDistanceNet, minimumNet)
netTotal = HALF_UP(rawNet, 2)
grossTotal = HALF_UP(rawNet * (1 + vatPercent / 100), 2)
vatTotal = grossTotal - netTotal
distanceChargeNet = HALF_UP(rawDistanceNet, 2)
minimumAdjustmentNet = netTotal - distanceChargeNet
```

Metre sa pred výpočtom nezaokrúhľujú na zobrazené kilometre. BigDecimal movePointLeft konvertuje jednotky
presne; všetky peniaze sa zaokrúhľujú explicitne HALF_UP na dve miesta. VAT sa počíta z rawNet, nie z už
zaokrúhleného netTotal. Preto sa hraničné výsledky môžu líšiť od `roundedNet * VAT`.
VAT je konfigurovaný tarifný parameter, nie implicitná právna sadzba alebo hardcoded produkčný default.
Breakdown sumy sa zhodujú: distance + minimum adjustment = net, net + VAT = gross.
Entry fee, fixed fee, time charge a surcharge sú 0. Nenulové entry/fixed/minute parametre sa odmietajú,
nie ignorujú a nie automaticky účtujú. Trvanie sa ukladá, ale nemení cenu v tomto algoritme.

Staticky odvodené izolované regresné príklady (nie pilotný cenník):

| Metre | Km net sadzba | Minimum net | VAT % | Net | Gross |
|---:|---:|---:|---:|---:|---:|
| 4000 | 1 | 6 | 23 | 6.00 | 7.38 |
| 7890 | 1 | 6 | 23 | 7.89 | 9.70 |
| 10000 | 1.5 | 9 | 23 | 15.00 | 18.45 |
| 12345.678 | 2 | 12 | 23 | 24.69 | 30.37 |
| 8000 | 2.5 | 15 | 23 | 20.00 | 24.60 |
| 1234.5 | 1 | 0 | 23 | 1.23 | 1.52 |

## Tariff Versioning a publikovanie

TariffService má iba interné ADMIN-only createDraft(Draft), activate(id), retire(id), s overenou živou
ADMIN session a aktuálnou rolou. Od 3A.1 ich sprístupňujú tri minimálne ADMIN-only POST endpointy
pod `/api/v1/admin/pricing/tariffs` (draft, activate, retire). Nevznikol rozsiahly editor, UI ani seed pilotných taríf.
createDraft uloží nový UUID a versionNumber, regionCode alebo NULL pre explicitný global default, TAXI,
presnú vehicleCategory, EUR, algoritmus, net parametre, VAT a `[validFrom,validUntil)`.

Tarifné parametre sú nemenné aj v DRAFT; zmena znamená novú verziu. DRAFT → ACTIVE → RETIRED,
retired sa nereaktivuje. Aktéri/časy created/activated/retired zostávajú uložené. Activate/retire sa
serializujú krátkym transaction advisory lockom a znovu overujú ADMIN. Jedna ACTIVE verzia na scope
región/služba/kategória/mena; na výmenu treba explicitne retire starú a activate novú. Toto MVP nemá
plánovač bezvýpadkovej výmeny budúcich taríf ani komplexný tarifný editor.

Selector používa iba ACTIVE verziu platnú v čase vytvorenia quote, presnú kategóriu, TAXI a EUR:
serverom overený pickup región pred schváleným global defaultom rovnakej kategórie. Bez zhody je 409
TARIFF_UNAVAILABLE. Neexistuje economy fallback pre chýbajúci BUSINESS ani driver/fleet scope fallback.
Bratislava profil možno vyjadriť iba schválenou regionálnou verziou; hardcoded sadzby sa nekopírujú.
Regionálne kódy/obce dodáva routing adaptér, nie klient. Neznáma geografia je routing chyba.

## Routing a hranica transakcie

RoutingProvider.route prijíma iba dva odlišné validované body. VerifiedRoute musí obsahovať tie isté
body, kladné presné metre/sekundy, pickup región, pickup/dropoff municipality a identitu providera.
Validátor odmietne prázdnu klasifikáciu, zamenené body, záporné/ nulové metriky a údaje nad technické
limity: metre ≤10 000 000, sekundy ≤604800, najviac 3 desatinné miesta; súradnice ±90/±180 so 7 miestami.
Tieto limity ohraničujú reprezentáciu MVP, nie schválené regionálne/sadzbové pravidlá alebo dĺžku služby.

Bez explicitnej konfigurácie ostáva produkčný bean fail-closed: 503 ROUTING_UNAVAILABLE. V 3A.1 je
implementovaný skutočný HTTP OSRM driving adaptér s timeoutmi, bounded retry/body/concurrency/rate limitmi,
bez redirect/proxy a s allowlistovanou privátnou IPv4. Nevolá public demo ani Nominatim a nepreberá
haversine/30 km/h fallback. PilotCoverage klasifikuje body zo schválených konzervatívnych buniek na serveri;
žiadne reálne hranice ani endpoint sa bez podkladov neaktivovali. Lokálny OSRM mock overuje HTTP kontrakt,
nie dostupnosť a dátovú kvalitu budúcej produkčnej inštancie. Detaily v [routing reporte](routing-implementation.md).
Pôvodný deterministický adaptér aj HTTP mock sú len v src/test a nepatria do produkčného JAR.

QuoteService.create má NEVER propagáciu: routing nesmie bežať v DB transakcii volajúceho.
Najprv overí živého zákazníka a vstup, zavolá routing, overí jeho výsledok. Až potom TransactionTemplate
otvorí krátku transakciu, znovu overí session/CUSTOMER, cez `lockActiveCustomerForQuote` zamkne aktívny
target Account **FOR NO KEY UPDATE**, získa aktívnu tarifu **FOR SHARE** a po prípadnom čakaní znovu
overí živú session/CUSTOMER aj časovú platnosť zamknutej tarify. Až potom vypočíta a vloží quote.
Routing chyba, neplatný výsledok, chýbajúca tarifa alebo
DB chyba nevytvoria cenu. FOR SHARE nedovolí retirement vybranej tarify pred commitom quote.
Zmena Account počas routingu sa revalidáciou zachytí; sieťové volanie nedrží account/tariff lock.

Etapa 3S.2B odstraňuje F01: NO KEY UPDATE ostáva konfliktný s Account writermi (reset, refresh/logout,
deaktivácia), ale neblokuje KEY SHARE implicitného tariff actor FK. Bežný `lockActiveCustomer` používaný
Customers/Booking zostáva FOR UPDATE; Dispatch používa pôvodný NO KEY UPDATE režim bez zmeny správania.
Rozhodovacia hranica Quote je finálna revalidácia pod Account a Tariff zámkami; výsledok je viditeľný
až po commite immutable quote. Dôkazy, oba poradia súbehov a hranice záruk: [oprava F01](stabilization-f01-fix.md).

## PriceQuote, REST a bezpečnosť

POST `/api/v1/quotes`: pickup/dropoff `{latitude,longitude}`, serviceType TAXI a vehicleCategory
ECONOMY/BUSINESS/FIRST_CLASS/XX7. Od 3A.1 optional stops obsahuje najviac 8 validovaných usporiadaných bodov;
poradie je súčasťou RouteRequest snapshotu aj Booking porovnania. Susedné body musia byť odlišné.
Žiadne klientské price/rate/tariff ID, metre/sekundy, owner/region hint, promo, scheduledAt alebo driver/fleet
cenové polia. Neznáme polia a nepodporované režimy sú 400.
GET `/api/v1/quotes/{id}` načíta iba vlastný snapshot; absent/cudzí quote dá rovnakú 404 QUOTE_NOT_FOUND.
Obe cesty vyžadujú aktívny overený CUSTOMER účet a živú opaque session. ADMIN/DRIVER bez CUSTOMER
nemá bypass. Bearer/cookie používajú existujúce chainy, CSRF zostáva povinný pre cookie POST a mixed
credentials sú 400. Nevzniká CSRF ani CORS výnimka. Odpovede/chyby majú no-store, bez SQL/secret detailov.

201 + Location vracia nemenný PriceQuote: quoteId, ownerAccountId, VerifiedRoute, celý snapshot použitej
TariffVersion, currency, PriceBreakdown a createdAt/expiresAt. Stav ACTIVE v tarifnom snapshote označuje
stav pri vystavení; nie je to live status tarify. GET nejoinuje aktuálny cenník a neprepočítava peniaze.
Expirovaný quote zostáva čitateľný ako história; validačný Booking krok ho odmietne.
TTL default PT5M cez TAXIDO_QUOTE_TTL, >0 a ≤P1D s mikrosekundovou presnosťou. Expirácia je `now>=expiresAt`.
Tariff retirement alebo koniec tariff validity nezruší už vydaný platný quote pred jeho vlastnou expiráciou.

Chyby: 400 INVALID_REQUEST, 401 session, 403 role/CSRF, 404 QUOTE_NOT_FOUND, 409 TARIFF_UNAVAILABLE,
PRICE_UNAVAILABLE, QUOTE_EXPIRED alebo QUOTE_MISMATCH, 422 ROUTE_NOT_FOUND pre dôveryhodne zistenú
neexistujúcu trasu, 503 ROUTING_UNAVAILABLE/ROUTING_INVALID/PRICING_UNAVAILABLE.
V bežnom prostredí bez adaptéra je prvá chyba 503 routing; tarifný nedostatok sa preveruje až po úspešnej trase.
Logy neobsahujú súradnice, credentials alebo kompletné quote snapshoty. Samotný append-only quote
je trvalý záznam výpočtu; nevytvára sa ďalší event-sourcing/audit framework.

## PostgreSQL V9

[V9](../../backend/src/main/resources/db/migration/V9__create_pricing.sql) vytvára dve tabuľky, bez dátového seedu:

| Tabuľka | Integrita | Runtime |
|---|---|---|
| pricing_tariff_version | UUID PK, UNIQUE scope/version, partial UNIQUE ACTIVE scope, TAXI/EUR/kategória/algoritmus CHECK, ceny/DPH/validita/lifecycle CHECK, actor FK RESTRICT | SELECT/INSERT, UPDATE iba status a activated/retired actor/čas |
| pricing_quote | UUID PK, owner Account a Tariff FK RESTRICT, expiry>created, kladný gross, net+VAT=gross, EUR; JSONB snapshot má zhodné ID/owner/tariff/časy/menu/sumy s relačnými stĺpcami | SELECT/INSERT; žiadne UPDATE/DELETE |

Net sadzby majú numeric(12,4), VAT numeric(7,4) 0–100, totals numeric(18,2). CHECK odmieta záporné ceny,
NaN, nenulové nepodporované fees a all-zero km/minimum politiku. Owner/created index zodpovedá budúcemu
vlastnému čítaniu; primárny UUID + owner filter obsluhuje GET. JSONB neobsahuje credentials ani kontakty,
ale obsahuje citlivú trasu a vyžaduje budúcu retenčnú politiku. Nemennosť chráni runtime grant model;
privilegovaný migration vlastník môže dáta opravovať, nejde o kryptograficky nezmeniteľný ledger.

V1–V8 sa nemenia. Flyway runtime ostáva vypnutý, migrácia je explicitná pod DDL účtom pred runtime.
Žiadny DELETE, DDL/TRUNCATE alebo prepis parametrov/snapshotov nie je runtime povolený.

## Pripravenosť na Booking

QuoteService.get načíta vlastný immutable snapshot. validateForBooking(id,Expectation) navyše overí
expiráciu a presnú zhodu RouteRequest, služby, kategórie, meny a gross sumy. BigDecimal sumu porovnáva
číselne, súradnice sú kanonizované; rozdielna trasa alebo kategória nie je opravovaná na starý quote.
lockAndValidateForBooking vyžaduje MANDATORY caller transakciu a quote transaction advisory lock,
potom validuje aj čas/session po prípadnom čakaní. Nepotrebuje UPDATE grant na quote.

**Použitie ponuky sa zatiaľ neeviduje ani nerezervuje.** Tento krok nevracia falošné unused/available
potvrdenie. Budúci Booking musí pod tým istým zámkom skontrolovať vlastnú evidenciu použitia, uložiť
immutable snapshot do objednávky a v tej istej transakcii INSERT s FK + UNIQUE booking.quote_id.
Tým vznikne atómová jednorazová spotreba; samotný preflight validačný read ju nezaručuje.
Neexistujú Booking entity/tabuľky, dispatch rezervácie ani Pricing → Booking závislosť.

## Overenie a otvorené rozhodnutia

PriceCalculatorTest obsahuje staticky odvodené prípady km/minimum/DPH/HALF_UP, nulové entry/time fees,
outside 20 km a deterministickosť. PricingIntegrationTest používa skutočný PostgreSQL 17.11, HTTP,
test-only routing a clock: snapshot/V8→V9, vlastníctvo, expiry hranicu, chýbajúce/future/expired tarify,
verzie/region/category prioritu, tarifné publikovanie, routing failure/invalid response/no transaction,
Account zmenu počas routingu, klientské override pokusy, paralelné quotes, Booking validačné hranice,
cookie/CSRF a runtime nemennosť. PricingConfigurationTest overuje TTL a produkčný fail-closed provider.
ModuleBoundaryTest dopĺňa Pricing/no reverse dependency kontroly. Pôvodné testy sa neodstraňujú;
menia sa len migračné očakávania/current version a checksum fixture pre V9.
`mvnw.cmd -B -ntp verify`: **BUILD SUCCESS; 462 testov, 0 failures, 0 errors, 0 skipped**.
Všetkých pôvodných 380 scenárov je zachovaných; pribudlo 62 Pricing integračných, 12 calculator,
6 configuration a 2 module-boundary scenáre. Log: `backend/target/pricing-verify.log`;
JUnit XML: `backend/target/surefire-reports/`; zabalený JAR: `backend/target/taxido-backend-0.1.0-SNAPSHOT.jar`.
Použitý bol existujúci Windows socket-directory workaround z README. Testcontainers odstránil vlastné
dočasné kontajnery. V1–V8 a tri pôvodné architektonické dokumenty sú SHA-256 nezmenené.
Legacy ostal read-only, React/Android sa nemenili a Git commit nevznikol. Trvalý Compose volume sa
automaticky nemigroval: pred jeho runtime použitím vykonať explicitný migrate/validate V1–V9.

Pred pilotom rozhodnúť a overiť:

- Schválené regionálne/global sadzby, VAT politika, Bratislava override ako versioned dáta a rozpor web/API rounding.
- Produkčné OSRM dáta/coverage a schválené pilotné bunky, SLA a privacy. Adaptér/limity sú implementované,
  ale reálne dáta/endpoint nie sú overené; pred širším pilotom doplniť fair per-account quota podľa prevádzky.
- Driver/fleet špecifické tarify a priority, plánované jazdy a stop-specific príplatky, čakacie/cancel/poplatky,
  promo/paušály a dynamika sú nepodporované, nie implicitne nahradené základnou cenou.
- Schválené pilotné hodnoty sa zadávajú cez nové ADMIN endpointy; automatický import/seed ani UI neexistuje.
- Booking UNIQUE spotreba, snapshot ceny/meny/trasy, idempotencia, rezervácia kapacity a pravidlá final fare.
- Retencia/anonymizácia quote trás a FK, browser HTTPS/proxy a parity nácvik na schválených vzorkách.

Odporúčaný ďalší krok: schváliť pilotnú cenovú politiku a overiť routing; potom samostatne navrhnúť
atómové vytvorenie Booking s jednorazovou spotrebou quote. Booking, Dispatch, Payments ani frontend
sa v tejto etape neimplementujú a legacy sa nemení.
