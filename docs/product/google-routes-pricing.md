# I06 — Google Routes, Pricing a webové quotes

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| checked_ref_google_routing_01 | 2026-12-09. Kandidát nad `c8980364e69f9e0b8292edcf52c276f8e50b9c89`. [GOOGLE-ROUTING-01](../STATUS.md#google-routing-01). |
| checked_ref_finops_02 | 2026-11-29. V50 v lokálnom WIP nad `592a959f6cac416d76dc12ad5856d209da7f3485`. [Rozsah a overenie](../STATUS.md#finops-02). |
| checked_ref_finops_01c | 2026-11-28. FINOPS-DEC-01, V49 admission a globálne SKU. [Rozsah a zdrojový stav](../STATUS.md#finops-01c). |
| checked_ref_finops_01b | 2026-11-28. Pracovný strom nad `beb4fbef1a6d87f859ef8afe7308de9948cab963`. [Overenie](../STATUS.md#finops-01b). |
| status | CURRENT |
| owner | Backend/pricing maintainer; Web maintainer |
| scope | Google Routes metriky, geometria, quote kontrakt a historický I06 |
| sources | [Feature matica](../FEATURE_MATRIX.md), [overenie](../STATUS.md#google01), [lokálny runbook](../demo/README.md#voliteľný-google-režim-taxido-google-01) |
| checked_at | 2026-11-07 |
| checked_ref | 56a912e1db7434bd04697e6a95830e8587fa82fd + WIP TAXIDO-GOOGLE-01 |

## Aktuálny kontrakt V2

Cenové a booking snapshoty vo V63 používajú výlučne V2. Potvrdené vstupy uložené pod ID
ponuky a skopírované do bookingu majú životný cyklus oddelený od výsledku routingu.
Živý Google Routes pre ukladanú ponuku je zablokovaný pred rezerváciou
a HTTP pokusom do rozhodnutia #69. Označený loopback stub overuje kompletný V2 tok.
Opätovné čítanie quote podľa ID používa existujúci snapshot bez ďalšieho routingu.
Samostatný POST vytvorí novú ponuku, preto klient pri neistom výsledku neopakuje POST automaticky.

Vstupné `pickup`, `stops`, `dropoff` a voliteľné `labels` majú rovnaký význam pre Web aj Customer
Android. GPS a samostatne zvolený bod ostávajú prípustné. `source` je klientom deklarovaný pôvod
a prípadný opis ostáva neoverený. Places/Places UI Kit a Place ID ostávajú v náhľade.
Checkout potrebuje úplnú platnú ponuku a chýbajúce uložené vstupy alebo výsledok končia
existujúcim `QUOTE_NOT_FOUND`. Opakovanie už vykonanej operácie používa pôvodný výsledok.

Pre [#31](https://github.com/jelgorn/TAXIDO/issues/31) sa nemení tvar, jednotky ani poradie polí.
Customer detail toleruje neprítomnú plánovanú `routeGeometry`. Driver aktívna navigácia používa
zoradené stop body, história môže dostať null metriky. Starší podporovaný klient môže použiť ten istý API
kontrakt. Koordinovať treba nasadenie databázy V63 a nového backendu, pretože writer V62 používa
odstránený stĺpec. Nový backend očakáva V63.

[Dátový tok V63](../architecture/data-model.md#data-fix-03i--miesta-výsledok-routingu-a-finančný-dôkaz) ·
[Lokálny smoke](../demo/README.md#google-routing-01)

## Historický TAXIDO-GOOGLE-01 — geometria v existujúcom routingu (2026-11-07, WIP)

GoogleRoutesRoutingProvider dopĺňa `routes.polyline.encodedPolyline` k existujúcemu field masku
pre metriky a legs; žiada HIGH_QUALITY encoded polyline bez traffic extras. Zostáva jediný
computeRoutes výpočet pre daný odhad/quote. [Oficiálny kontrakt](https://developers.google.com/maps/documentation/routes/reference/rest/v2/TopLevel/computeRoutes).
Validácia obmedzí dĺžku na 100 000 znakov, dekóduje varinty, odmietne truncation/overflow,
neplatné lat/lng a menej než dva body. Konce sa overia existujúcim snap/coverage pravidlom;
medzizastávky sa musia objaviť v pôvodnom poradí v tolerancii snap + 2 m. Metriky a legs
ďalej podliehajú všetkým pôvodným kontrolám. Žiadny geometrický cenový fallback nevzniká.

`VerifiedRoute.encodedPolyline` je nullable rozšírenie existujúceho serverového kontraktu;
public ride-options ho spolu s provider tagom vracia v route. Autentifikovaný PriceQuote
obsahuje geometriu zo svojho vlastného overeného RouteRequest a uloží ju v existujúcom JSON
snapshot mechanizme. Staršie snapshoty bez poľa sa naďalej načítajú; žiadna migrácia,
prepis histórie, zmena PriceCalculator, ownership, audit alebo provízie nevznikla.
Web prenáša geometriu ako prezentáciu, peniaze preberá iba zo servera.

Timeouty, response-size/concurrency limity, GoogleCallBudget, authenticated reserve a najviac
jeden existujúci transient retry ostávajú. 429 sa automaticky neopakuje. Live výsledok nebol
vykonaný; [STATUS](../STATUS.md#google01) odlišuje offline HTTP stub od Google providera.
[Lokálny Google runbook](../demo/README.md#voliteľný-google-režim-taxido-google-01) používa výslovné
DEMO coverage kódy a existujúce interné DEMO tarify, nie komerčné Bratislava ceny.

## Historický checkpoint I06

26. 10. 2026, `dev`, nad I05.1 `637aedb`. Google Maps Platform zostáva cieľový provider. MapLibre sa nevracia. Google Routes API v2 poskytuje overené cestné metriky, TAXIDO Java Pricing vlastní sadzby, minimum, outsideMunicipality, DPH a cenu. Booking, Payments, Android ani Flyway migrácie sa v tejto etape nemenia.

## Audit a transakčná hranica

Overené existujúce `RouteRequest`, `RoutingProvider.VerifiedRoute`, `PilotCoverage`, OSRM adaptér, `PricingConfiguration`, `QuoteService`, `QuoteController`, `PriceQuote`, `PriceBreakdown`, repository, identity/session a web `toQuoteRequest`/HTTP transport. Historické [routing](../migration/routing-implementation.md), [pricing](../migration/pricing-implementation.md), [I05](web-route-editor.md) a [I05.1](google-maps-integration.md) zostávajú referenciou svojich etáp.

`QuoteService.create` má naďalej `Propagation.NEVER`: autorizácia a HTTP routing prebehnú bez DB transakcie. Až po úspešnej validácii `VerifiedRoute` sa otvorí existujúca krátka `TransactionTemplate` transakcia, znovu overí účet/CUSTOMER/session, uzamkne aktívny účet a tarifnú verziu, skontroluje platnosť tarify a uloží immutable quote. Žiadne HTTP pod account/tariff lockom nepribudlo. Runtime DB účet zostáva `taxido_app`, migrácie a izolované fixture seedy používajú oddelenú rolu.

**PriceCalculator sa nemení.** Cena je z cestných metrov: kilometre × schválená net km sadzba, najmenej minimum; pôvodné serverové HALF_UP net/gross a VAT z nezaokrúhleného základu. Outside sadzba platí na celú trasu pri rozdielnych koncových obciach alebo vzdialenosti ≥20 km. Obec medzizastávky finančné pravidlo nemení. Google nevyberá sadzbu ani DPH. Chýbajúca schválená tarifa končí `409 TARIFF_UNAVAILABLE`; neaktivuje sa fiktívny seed.

## Jeden explicitný RoutingProvider

`taxido.pricing.routing.provider` / **TAXIDO_ROUTING_PROVIDER**:

| Hodnota | Správanie |
|---|---|
| DISABLED | Default. Bez HTTP volania; `503 ROUTING_UNAVAILABLE` |
| GOOGLE | `GoogleRoutesRoutingProvider` s explicitným režimom izolovaného stubu alebo schváleného lokálneho DEMO |
| OSRM | Existujúci adaptér pre izolovaný lokálny vývoj a testy |

Bežná Spring konfigurácia vytvorí jeden bean. Existujúce test-only overrides cez `ConditionalOnMissingBean` zostávajú podporované. Staré `TAXIDO_OSRM_ENABLED=true` už samo neaktivuje adaptér; všetky existujúce OSRM integračné fixtures teraz explicitne volia OSRM. OSRM implementácia a jej testy zostávajú. **Neexistuje Google → OSRM, Haversine, syntetická cena ani automatická zmena providera.** Neplatná aktívna konfigurácia zlyhá pri štarte.

## Google Routes request a overenie

### FINOPS-DEC-01 — Free-tier-only

Vlastník TAXIDO schválil 28. 11. 2026 rozpočet Google Maps Platform **0 EUR mesačne**.
DEV primárne používa OSRM a syntetické providery. STAGING môže čerpať overenú bezplatnú
alokáciu po samostatnom aktivačnom schválení. PROD je OFF. Po vyčerpaní príslušnej alokácie
aplikácia zamietne nové Google operácie. Automatické zvýšenie limitov a prechod do platenej
spotreby sú zakázané. Pred komerčným pilotom je povinná brána
[FINOPS-PROD-REVIEW](d1-pilot-gates.md#finops-prod-review).

Globálne limity boli overené v oficiálnom cenníku 28. 11. 2026. Hodnoty pri STAGING
sú ilustračné, s rezervou 10 %. Pri účte zdieľanom s inými projektmi sa najprv odpočíta
ich spotreba a vyhradí rezerva na neistú alebo oneskorenú evidenciu. [Cenník Google](https://developers.google.com/maps/billing-and-pricing/pricing) · [Agregácia a reset](https://developers.google.com/maps/billing-and-pricing/overview)

| SKU | Bezplatne za mesiac | Ilustračných 90 % |
|---|---:|---:|
| Compute Routes Essentials | 10 000 pokusov | 9 000 |
| Compute Route Matrix Pro | 5 000 elementov | 4 500 |
| Navigation Request | 1 000 | 900 |
| Autocomplete Requests | 10 000 | 9 000 |
| Place Details Essentials | 10 000 | 9 000 |
| Place Details Pro | 5 000 | 4 500 |
| Place Details Enterprise + Atmosphere | 1 000 | 900 |
| Dynamic Maps | 10 000 načítaní | 9 000 |
| Štandardný Maps SDK | Bez poplatku podľa cenníka | — |

Súčasný Compute Routes používa DRIVE, `TRAFFIC_UNAWARE` a najviac osem medzizastávok.
Pred aktiváciou sa musí overiť Essentials proti skutočnému payloadu. Matrix s
`TRAFFIC_AWARE` používa Pro a účtuje sa po elementoch. V48 pokrýva dva serverové adaptéry.
Web Dynamic Maps a klientské Maps, Places a Navigation SDK majú vlastný CLOUD-01 gate.
[Pravidlá účtovania Routes](https://developers.google.com/maps/documentation/routes/usage-and-billing) · [Prevádzkový postup](d2-staging-architecture.md#google-free-tier)

FINOPS-01B rezervuje jednu Routes jednotku v PostgreSQL pred každým HTTP pokusom vrátane retry.
Iba serverový vstup autorizovaného customer quote používa účel OWNED. Public odhad používa PUBLIC
a jeden výpočet pre štyri kategórie. Demo a generický routing používajú DEMO. Public a demo
zdieľajú strop vo výške celkového limitu zníženého o owned rezervu. Vyčerpanie kapacity je 429.
Chyba DB alebo nezhoda politiky znamená nedostupnosť a žiadne ďalšie HTTP.

FINOPS-01C používa V49 a existujúci Identity rate limiter pre overený účet. Predvolená admission
je 5 pôvodných Google owned quote požiadaviek za 60 sekúnd. Retry spotrebuje ďalšiu jednotku V48.
Prekročenie account limitu vracia 429 `ROUTING_RATE_LIMITED`. Porucha admission vracia 503
`ROUTING_UNAVAILABLE`. Centrálna politika má default OFF. Živý transport má samostatný
lokálny opt-in a aktivačné brány v [DEMO runbooku](../demo/README.md#google-routing-01).

FINOPS-02 používa vo V50 UTC deň a pacifický mesiac, jeden DB scope a kontrolu obdobia po commite
pred každým odoslaním. V50 zachová V49 admission aj historické usage riadky. Pri nezrovnalosti scope,
neistom commite alebo uzavretej hranici mesiaca adaptér neodošle HTTP.
[Migrácia, OFF a recovery](d2-staging-architecture.md#google-free-tier) · [Overenie](../STATUS.md#finops-02)
[Konfigurácia](../../backend/README.md#serverový-google-usage-budget) · [Overenie](../STATUS.md#finops-01c)

Serverový `POST https://routes.googleapis.com/directions/v2:computeRoutes` používa iba validovaný RouteRequest: origin, destination a 0–8 intermediates v pôvodnom poradí. Každý bod je location.latLng; `via:false` zachová stopover legs. DRIVE, TRAFFIC_UNAWARE, computeAlternativeRoutes=false, optimizeWaypointOrder=false. Neposielajú sa avoid-toll/highway modifiers, departure time, traffic či navigation extras. [Oficiálny computeRoutes kontrakt](https://developers.google.com/maps/documentation/routes/reference/rest/v2/TopLevel/computeRoutes), [intermediates a legs](https://developers.google.com/maps/documentation/routes/intermed_waypoints).

Serverový key je iba v `X-Goog-Api-Key`. Explicitný minimálny `X-Goog-FieldMask`:

```text
routes.distanceMeters,routes.duration,routes.polyline.encodedPolyline,routes.legs.distanceMeters,routes.legs.duration,routes.legs.startLocation,routes.legs.endLocation,fallbackInfo
```

Polyline sa validuje proti pickup, VIA a dropoff a je súčasťou nového snapshotu. Steps,
descriptions, viewport a turn-by-turn pokyny sa nežiadajú. Prítomný `fallbackInfo`, duplicitné
JSON kľúče alebo ďalšie JSON hodnoty za očakávaným objektom znamenajú `ROUTING_INVALID`.
[Field masks](https://developers.google.com/maps/documentation/routes/choose_fields).

Validácia pred Pricing:

- HTTP 200, application/json, identity encoding; telo je obmedzené počas streamovania, nie až po načítaní. Redirect sa nesleduje.
- Práve jedna route a presne počet-bodov mínus jedna legs. Dokumentované prázdne `{}` alebo `routes:[]` sú `422 ROUTE_NOT_FOUND`; neplatná štruktúra je `503 ROUTING_INVALID`.
- Integer distanceMeters je kladné a najviac 10 000 000 m. Google duration je nezáporné sekundové číslo s najviac deviatimi fractional digits a `s`; záporné, nulové, exponent/NaN/missing údaje sa odmietnu. Duration musí byť najviac 604800 s; bezpečný BigDecimal sa normalizuje HALF_UP na milisekundy, aby splnil existujúci VerifiedRoute kontrakt. Hodnota po zaokrúhlení musí zostať kladná. Celé sekundy sa serializujú bez záporného scale, aby POST/JSONB/GET zachovali rovnaký číselný tvar.
- Každý leg má kladné metriky; súčet legs sa musí zhodovať s total v existujúcej tolerancii 1 m/1 s. VerifiedRoute.validFor(request) je posledná kontrola.
- StartLocation každého legu sa páruje s požadovaným bodom i a EndLocation s bodom i+1. Tým sa kontrolujú aj obe strany každej medzizastávky. Súradnice musia byť číselné, v rozsahu, pri správnom bode a v schválenom pokrytí.
- Haversine kontroluje iba odchýlku od požadovaného bodu proti nastavenému snap limitu + existujúcej 2 m tolerancii. Nikdy nedodáva cestnú vzdialenosť, ETA ani náhradnú cenu.

## PilotCoverage a snapshoty

Google neposkytuje autoritatívne tarifné region/municipality kódy. Zachovaná serverová PilotCoverage načíta schválený JSON (approvalReference, 1–128 neprekrývajúcich sa konzervatívnych buniek, max 256 KiB). Všetky pôvodné body musia byť striktne vnútri bunky ešte pred HTTP. Všetky snapped start/end body sa potom overia proti rovnakej klasifikácii; hranice a neznáme oblasti sa odmietnu.

Nové preťaženie resolvera kontroluje plnú presnosť Google súradníc: neokrúhľuje provider bod na 7 miest tak, aby omylom prijalo hraničný bod. Presnosť klientského RouteRequest sa nemení. Miestne názvy, Places ID, klientsky adresný text ani Google názov obce neurčujú tarifu.

Coverage SHA-256 fingerprint zostáva súčasťou provider tagu. Nové Google quotes majú `google_<32 hex>`, OSRM ostáva `osrm_<32 hex>` presne ako doteraz. Existujúce snapshoty sa neprepisujú ani neprepočítavajú. [Prázdna template](../../backend/config/pilot-coverage.template.json) nie je schválené slovenské pokrytie a pri aktivácii zlyhá.

## Bezpečná konfigurácia a limity

Úplná tabuľka env premenných je v [backend README](../../backend/README.md). Lokálny živý režim vyžaduje
GOOGLE, samostatný **TAXIDO_GOOGLE_ROUTES_API_KEY**, **TAXIDO_GOOGLE_ROUTES_COVERAGE_FILE**, schválené
tarify a pravidlá v [DEMO runbooku](../demo/README.md#google-routing-01). Serverový kľúč patrí výlučne
do prostredia backend procesu.

Produkčný endpoint je obmedzený na presnú oficiálnu HTTPS URL vyššie. Neprijíma sa klientsky endpoint, alternatívny host, port, query, userinfo, redirect alebo proxy. TLS certifikáty overuje bežný JDK HttpClient bez trust-all. Izolovaný režim vyžaduje súčasne `TAXIDO_GOOGLE_ROUTES_ISOLATED_TEST=true` a Spring profil `test` alebo `routes-stub`; povolí iba `http://127.0.0.1:<port>/directions/v2:computeRoutes`. Nejde o všeobecný dev SSRF bypass.

Defaulty: connect 1 s, celé response 3 s, max 1 retry, 256 KiB body, 4 súbehy, 60 pokusov/minútu na proces a 100 m snap limit. Rozsahy sú validované pri štarte. Každý HTTP pokus vrátane retry spotrebuje process-local fixed-window budget; semaphore nadlimitné súbehy odmieta bez fronty. Retry má 50 ms pauzu a je iba pre bezpečný compute transport/timeout alebo HTTP 502/503/504; 429, 4xx, malformed/oversize/invalid odpoveď sa neopakujú. Default jedno volanie trvá najviac približne 6,05 s; vlastné response timeouty/retries musia byť prevádzkovo zosúladené s 15 s web deadline. Pri timeout sa ruší future aj body subscription.

Tieto limity nie sú distribuovaná ani per-account quota. Pred verejným/multi-instance pilotom treba zosúladiť počet procesov, edge limity, Google kvóty a prevádzkový rozpočet. Žiadne caching/prefetch alebo background quote vytváranie nepribudlo.

Google Cloud: povoľte Routes API a billing, použite samostatný serverový key s API restriction iba Routes a IP restriction na schválené verejné egress IP servera. Browser Maps key a OAuth credentials majú iný účel. Nastavte kvóty, budget alerts a monitoring; alert sám nezastavuje výdavky. [Oficiálne nastavenie API](https://developers.google.com/maps/documentation/routes/get-api-key).

## Quote API a web lifecycle

Zachované API:

| Endpoint | Výsledok |
|---|---|
| POST /api/v1/quotes | CUSTOMER, živá session, cookie CSRF, 201 immutable PriceQuote + Location |
| GET /api/v1/quotes/{id} | Iba vlastný snapshot, cudzí/chýbajúci → rovnaká 404; aj expirovaný snapshot môže byť čitateľný |

`QuotePanel` používa iba `toQuoteRequest(draft)`: serviceType=TAXI, presná vehicleCategory, pickup/dropoff/stops. Žiadna cena, accountId, tariff ID, vzdialenosť, čas, Place ID alebo adresný text v requeste. `AuthSession.request` dodá aktuálne cookie/session a CSRF; POST sa automaticky neopakuje po 401, timeout/network ani neistom výsledku. GET môže využiť existujúci bezpečný read retry session vrstvy.

Frontend validuje skutočný wire kontrakt a väzbu na owner, body, stops, kategóriu, currency a timestamps. Číta `breakdown.grossTotal/netTotal/vatTotal/vatPercent`, `route.distanceMeters/durationSeconds`, tariff.vehicleCategory a expiresAt. Nevymýšľa price/eta/totalPrice. Konverzia m → km a s → min je iba formátovanie serverových metrík; kurz alebo cenu frontend nepočíta. Trvanie je odhad cesty, nie príjazd vodiča ani dôkaz dostupného auta.

Anonymný používateľ má bezpečný login odkaz s allowlistovaným návratom `/jazda`; heslový aj existujúci Google-only účet používajú rovnakú session. Po odchode na login sa poloha neukladá a editor začne prázdny. DRIVER/ADMIN bez CUSTOMER cenu nevyžiada. OIDC backend allowlist pribudol iba o presnú internú `/jazda`, nie voľný redirect.

Po úspechu sa quoteId zapíše do existujúceho RouteDraft, serverové prezentačné údaje zostanú v lokálnom QuotePanel. Každá zmena bodov/stops/poradia/kategórie/reset vymaže quoteId, zvýši synchronickú draft revision a odpojí panel. Request generation + draft revision + session generation/account + AbortController odmietajú staré výsledky aj pred dokončením React unmountu. Logout/account switch zruší celý editor a citlivé UI.

Časovač podľa serverového expiresAt skryje aktuálnu cenu, zruší quote referenciu a ponúkne explicitné Zistiť cenu. Žiadny automatický ďalší POST. **Overiť ponuku** vykoná iba GET rovnakého ID a znovu overí owner/route/expiry; historický GET nepredlžuje platnosť a nemá autoritu potvrdiť budúci Booking. Server zostáva autoritou pri budúcom použití quote; rozdiel hodín klienta nenahrádza serverovú kontrolu.

Po cene sa samostatne cez existujúce `/customers/me` overí stav profilu. CUSTOMER_NOT_FOUND zobrazí odkaz na `/profil`, ale nepredstiera, že Pricing profil vyžaduje. Výpadok profilu nevyrobí falošný hotový profil. Booking musí v ďalšej etape profil overiť autoritatívne.

## Chybový kontrakt

Žiadny nový produkčný error code nepribudol; adaptér používa existujúce routing kódy:

| HTTP / code | Význam |
|---|---|
| 400 INVALID_REQUEST | Neplatné quote DTO/body/kategória |
| 422 ROUTE_NOT_FOUND | Prázdny výsledok Google |
| 422 ROUTING_OUTSIDE_COVERAGE | Pôvodný/snapped bod mimo schváleného pokrytia |
| 429 ROUTING_BUSY / ROUTING_RATE_LIMITED | Súbežný alebo procesný request budget |
| 503 ROUTING_UNAVAILABLE / ROUTING_TIMEOUT | Disabled, transport, server failure alebo deadline |
| 503 ROUTING_UPSTREAM_LIMITED | Google HTTP 429; neopakuje sa |
| 503 ROUTING_UPSTREAM_ERROR | Permanentné upstream HTTP odmietnutie vrátane 400/401/403 alebo redirect |
| 503 ROUTING_INVALID | Neplatný typ/telo/metriky/order/snap/limity |
| 409 TARIFF_UNAVAILABLE | Chýba platná schválená tarifa |
| 409 QUOTE_EXPIRED | Existujúca serverová hranica použitia quote; web spracuje aj expiresAt z GET |
| 401 / 403 | Existujúca session, CUSTOMER alebo CSRF ochrana |

Web lokalizuje kódy a má bezpečný fallback pre 422/429/503 a network timeout. Neukazuje raw Google telo/key ani neloguje vlastné polohové/kontaktné dáta. Serverové error správy neobsahujú endpoint, súradnice ani provider body. Pri neistom POST výsledku UI výslovne uvádza, že požiadavku nezopakovalo.

## EHP

Rozhoduje billing adresa a zmluva účtu. Verejné Routes podmienky pre EHP aj globálnu zmluvu
výslovne pokrývajú časovo obmedzené cache latitude/longitude a osobitne Google ID. Táto výnimka
nepreukazuje oprávnenie na trvalé quote/booking snapshoty s metrami, trvaním a polyline ani
na cache Matrix ETA po decline. [#69 D04](https://github.com/jelgorn/TAXIDO/issues/69) je brána
pred prvým live použitím dotknutého obsahu, aj v DEMO. Posúdenie zahŕňa použitie mapy a atribúciu.
[Podmienky EHP](https://cloud.google.com/terms/maps-platform/eea/maps-service-terms) · [Globálne podmienky](https://cloud.google.com/maps-platform/terms/maps-service-terms)

### Najmenší navrhovaný tok V2

| Účel | Hranica aktivácie |
|---|---|
| Dočasné spracovanie | Na jeden autorizovaný dopyt z nezávisle získaných bodov si vyžiadať cestné metre. Trvanie žiadať len pre schválené zobrazenie. Prípadné ďalšie polia odôvodniť existujúcimi kontrolami trasy. Odpoveď a odvodené metriky držať len počas povoleného spracovania. |
| Zobrazenie | Metriky z Google Maps zobrazovať vždy s atribúciou pri údajoch mimo mapy. Pri zobrazení obsahu na mape zachovať atribúciu mapy a relevantné obmedzenia služby. |
| Uloženie | Google ID sa môže uchovať v rámci výslovnej výnimky. Výnimka pre dočasné cache lat/lng nerozširuje práva na raw response, metre, trvanie, konce legs, polyline ani Matrix ETA. V navrhovanom V2 sa Google obsah do trvalého snapshotu neukladá. |
| Finančné údaje | Po písomnom potvrdení môže TAXIDO prepočítať metre existujúcim statickým cenníkom. V povolenom snapshot-e zachovať vlastníka, vlastnú tarifnú verziu, menu, schválený rozpis a nemennú finálnu sumu. Samostatne potvrdiť, ktoré odvodené položky sa môžu trvalo uchovať, najmä distance charge, z ktorého sa dá približne spätne odvodiť vzdialenosť. |

Praktická zmena po potvrdení je oddeliť krátkodobý výpočet a zobrazenie od trvalej finančnej
časti V2. Zachovať transakčné overenie tarify, immutable sumu, platnosť, idempotenciu a čítanie
existujúcich V2 snapshotov. Prevádzkové body a prípadná trvalá geometria musia mať povolený
nezávislý zdroj. Súčasný quote zapisuje cestné metriky a schéma V62 vyžaduje route snapshot,
preto jednoduché odstránenie geometrie nestačí. Kým nie je potvrdený finančný rozsah a
implementovaný povolený snapshot, Google-gate musí ďalej odmietnuť ukladaný quote pred HTTP.
[EEA ToS §3.3.2](https://cloud.google.com/terms/maps-platform/eea#3-license) ·
[EEA Service Terms §3 a §20](https://cloud.google.com/terms/maps-platform/eea/maps-service-terms) ·
[Routes policies](https://developers.google.com/maps/documentation/routes/policies).

**Návrh otázky pre Google Maps Platform Support/Licensing, pripravený na odoslanie**

> Podľa zmluvy a billing jurisdikcie nášho Google Maps Platform účtu, ktoré z nasledujúcich
> použití sú povolené v internej taxi DEMO aplikácii a za akých podmienok? Compute Route Matrix
> Pro použijeme raz s dvoma syntetickými originmi a jedným pickupom. Vrátenú ETA a vzdialenosť
> použijeme dočasne na výber vodiča. Trvalo vznikne len záznam ponuky vybranému vodičovi bez
> Matrix metrík. Pri samostatnom Compute Routes plánujeme z nezávisle získaných bodov prečítať
> metre a prípadne trvanie, krátko zobraziť atribútované metriky a použiť metre s našou vlastnou
> statickou tarifou. V trvalej ponuke, objednávke a finančnom zázname by boli iba naša tarifa, mena,
> finálna suma a podľa povolenia cena za vzdialenosť, minimum, netto a DPH. Provider metre, trvanie,
> legs, geometria ani raw response sa neuchovajú. Prosíme označiť použiteľné ustanovenia alebo
> potrebné licenčné dodatky a osobitne potvrdiť, či možno uložiť finálnu sumu a uvedený rozpis.

## Testy, evidencia a reprodukcia

Aktuálne výsledky, desktop/mobile light/dark obrázky a zoznam zmien sú v [I06 evidencii](google-routes-evidence/README.md). Finálne počty sa zapisujú až po dokončení kontrol.

Finálny výsledok: **Maven verify BUILD SUCCESS, 1468 testov, 0 failures/errors/skipped, 12:43 min; web 217 unit + 192 browser testov, typecheck/lint/build PASS; samostatný skutočný Spring HTTP/PostgreSQL/browser E2E 1 PASS.** Google provider v oboch integračných vrstvách bol lokálny HTTP stub, nie živé Google API.

- GoogleRoutesRoutingTest: lokálny HttpServer, 0–8 stops/order/field mask, Google duration vrátane nanosekúnd, total/legs, každá snap strana, strict coverage/full precision, status/JSON/encoding/size, timeout, concurrency/budget/retries, key/SSRF a no fallback.
- GoogleRoutesQuoteIntegrationTest: skutočný Spring HTTP/security/CSRF + PostgreSQL Testcontainers + adaptér + lokálny Google stub + izolovaná testovacia tarifa + immutable DB snapshot/GET/owner/expiry. Existujúce OSRM a všetky ostatné backend sady zostávajú.
- Web unit a Playwright: presné DTO/CSRF/server fields, login/Google-only CUSTOMER, missing profile, expiry, stale/out-of-order/account switch, no POST replay, routing/tariff chyby, formatting, keyboard/light/dark/mobile/200 %/axe. Booking API a reálne Google požiadavky sú v testoch zakázané.

Úplné backend overenie používa existujúci dokumentovaný Linux Maven/Temurin runner z [OIDC dokumentácie](google-authentication.md), nie GitHub Actions. Bez test filters/skip pri `sh mvnw -B -ntp verify`. Web: typecheck, lint, test, build, test:browser.

Pri prvom úplnom behu prešlo všetkých 1468 testov, ale Spring Boot repackage zlyhal pri `.jar.original` na Windows Docker bind mounte. Zdrojový kód a testy neboli príčinou; pôvodný verify sa preto neoznačuje ako úspešný build. Následný celý verify používa čerstvý anonymný Linux volume pre build `target`; checkout zostáva ten istý `dev`, nevzniká nový Git worktree. Z koreňa projektu možno postup zopakovať takto (nezapínajte súbežný Maven build nad tým istým výstupom):

```powershell
$taxidoRoot = (Get-Location).Path
docker run --rm --env TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal `
  --mount type=bind,source=/var/run/docker.sock,target=/var/run/docker.sock `
  --mount "type=bind,source=$taxidoRoot,target=/workspace" `
  --mount "type=bind,source=$taxidoRoot/backend/target,target=/host-results" `
  --mount type=volume,target=/workspace/backend/target `
  --mount "type=bind,source=$env:USERPROFILE/.m2,target=/root/.m2" `
  --workdir /workspace/backend maven:3.9.9-eclipse-temurin-21 sh -c `
  'sh mvnw -B -ntp verify > /host-results/i06-linux-verify.log 2>&1; result=$?; mkdir -p /host-results/i06-linux-verify; cp -R target/surefire-reports /host-results/i06-linux-verify/; if [ "$result" -eq 0 ]; then cp target/taxido-backend-0.1.0-SNAPSHOT.jar /host-results/i06-linux-verify/; fi; exit "$result"'
```

Build/test log a skopírované reporty/JAR sú iba v ignored `backend/target/`; anonymný build volume odstráni Docker spolu s `--rm` runnerom. Nie je použitý skip flag, filtrovanie, Maven retry ani zmena produkčného buildu.

### Samostatný reálny Spring/PostgreSQL/browser E2E

Test-only `GoogleRoutesBrowserFixture` vytvorí jednorazový PostgreSQL, vykoná nezmenené migrácie, zapne localhost Google stub, založí syntetický CUSTOMER/ADMIN a cez reálnu ADMIN HTTP hranicu publikuje izolovanú testovaciu tarifu. Nie je súčasťou produkčného JAR. Nepoužíva existujúcu Compose DB ani jej `.env`. Výslovne vyžaduje TAXIDO_I06_BROWSER_FIXTURE=yes a vydrží najviac 20 minút.

Po dokončení Maven verify vytvorte v tom istom Linux runneri classpath cez `sh mvnw -B -ntp test-compile dependency:build-classpath -Dmdep.outputFile=target/i06-browser-classpath.txt`. Java args file má `-cp`, `target/test-classes:target/classes:<obsah classpath súboru>` a main `eu.taxido.backend.GoogleRoutesBrowserFixture`. Spustite runner s rovnakými workspace/.m2/Docker socket mountmi, TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal, opt-in env a **iba loopback port mappingom `127.0.0.1:18086:18086`**.

Fixture zapisuje lokálny ignored `backend/target/i06-browser-fixture.json` s výlučne syntetickým browser účtom. Web musí byť zostavený. Z `web` nastavte TAXIDO_REAL_QUOTES_E2E=yes a spustite Playwright s `--config=playwright.quotes-real.config.ts`. Test-only Node server na 127.0.0.1:4174 servuje build a proxyuje API iba do presného fixture endpointu 127.0.0.1:18086. Test overí cookie login, CSRF, reálny POST → Google HTTP stub → Pricing → PostgreSQL, rovnaký GET snapshot a žiadne Google/Booking volanie. Mapa zostáva vypnutá podľa skutočného commitnutého runtime JSON; tento test nepredstiera Google mapový renderer.

Po teste zastavte iba pomenovaný I06 fixture runner; Spring/Testcontainers ukončia vlastné disposable služby a ready súbor sa odstráni. Žiadne global prune/down --volumes ani zásahy do existujúcich DB. Výsledok tohto E2E sa uvádza samostatne od kontraktových web mockov a od živého Google smoke.

Pri vykonanom behu sa po diagnostickom odmietnutí ne-loopback HTTP cookies zachoval pôvodný WebCookiePolicy: Spring má profily `local,test`, vypnutý delivery a bind 127.0.0.1:18087. Iba test-only TCP hop počúva v runneri na 18086 a Docker ho publikuje na host loopback. Žiadny produkčný guard sa neuvoľnil. Upravený standalone fixture sa samostatne skompiloval javac s existujúcim Linux Surefire test classpathom; druhý súbežný Maven build sa nespúšťal. Reálny browser E2E potom prešiel. Stav a screenshoty sú v evidencii.

## Otvorené prevádzkové body

- Skutočný Google Routes smoke zatiaľ nie je vykonaný: nie je poskytnutý obmedzený serverový key, schválené reálne coverage ani tarifa. Syntetické fixture ceny nie sú zákaznícka produkčná ponuka.
- Prevádzkovateľ musí schváliť coverage bunky/kódy, cenník/DPH/minimum/platnosť, Google billing/egress restrictions/kvóty/SLA, výpadkový postup a EHP zmluvný kontext. Default DISABLED zachováva bezpečný stav.
- Pilotné bunky neoverujú celý cestný koridor a nie sú úplné obecné polygóny; zachováva sa konzervatívna existujúca politika vstupov a snapov. Úplné geografické pokrytie vyžaduje samostatne schválené dáta.
- Pred nasadením overiť živý Google provider na schválených bodoch, fyzické zariadenie/screen reader a časovú synchronizáciu servera/klienta. Multi-instance/per-account ochrany a prevádzkové quotas nemožno zamieňať s lokálnym budgetom.
- Booking a Payments sa neaktivujú. Backend už má existujúcu Booking hranicu, ale web I06 do nej nevolá a neobjednáva jazdu.

Git odovzdanie iba `dev`, bez nového worktree, PR, Actions a produkčného deploy.
