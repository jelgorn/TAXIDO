# AD02 — geografický prefilter a pickup ETA

Základ AD01 `0d454cdbc44f9c1b5d2734fe97d66155dabb73c9`, existujúci checkout `source/repos/TAXIDO1.0`, vetva `dev`. [SYSTEM command](automatic-dispatch-system-offer.md), [aktuálna evidencia a reprodukcia](automatic-dispatch-ad02-evidence/README.md). AD01 GPS základ je hotový. AD02 je explicitné interné vyhodnotenie; AD03 worker/distribúcia nie sú implementované. Finálny stav gate uvádza evidencia.

## Audit a vlastníctvo

Audit vychádzal z AD01/ADR, I12–I19 dokumentácie a skutočných `MatchableDriverLocations`, `DispatchDiscoveryRepository`, `DispatchService/Repository`, `AdminDispatchReads/DispatchPolicy`, `DriverLocationPolicy/Service/Repository/Discovery`, `DriverService`, `VehicleService`, `FleetPolicy`, `IdentityAccountAccess`, `BookingService/DispatchBookingSnapshot`, Pricing `RoutingProvider`, Google/OSRM adaptérov, konfigurácie, expiration/reconciliation workerov a V1–V24/grantov/indexov. Pôvodná UUID keyset stránka nie je geografický výber. Pôvodný trusted SYSTEM create pripúšťal obsadenú kapacitu; jeho historické testy túto semantiku vyžadujú. Preto nový command používa existujúce create jadro so samostatnou hardened vetvou. ADMIN kontrakty sa nemenia.

Bookings poskytuje `DispatchPickup`: bookingId, kategóriu, prvú PICKUP position/súradnice a searchDeadline. Identitou snapshotu je tento nemenný celok; stop je v existujúcej schéme identifikovaný pozíciou v bookingu. Read pre nové vyhodnotenie vracia iba pripravený SEARCHING/CASH booking so živým CUSTOMER. Historický read slúži iba na overenie nemennej identity pri replayi. Nenahráva sa kontakt, celá trasa, cena ani quote. GPS pochádza z Drivers, assignment ID z existujúcej owning eligible relation.

## Geografický top K

`GeographicDriverDiscovery.nearest` skladá presne `DispatchDiscoveryRepository.availableRelationSql()` a `DriverLocationDiscovery.freshRelationSql()`. Driver/account/role/approval/ONLINE, vehicle assignment/approval/activity/category, zhodná aktívna Fleet a neprítomnosť ACTIVE rezervácie vodiča aj vozidla sa neimplementujú druhýkrát.

SQL aplikuje latitude bounding interval a haversine nad **celou** oprávnenou relation; až potom `ORDER BY aerial_meters,driver_id LIMIT K`. Longitude delta je periodický sínus, takže funguje antimeridián; latitude interval sa na póloch orezáva na ±90. Argumenty sú bindované, vstupné body finite a v rozsahu. Argument asin/sqrt je orezaný na [0,1] proti rounding chybe. Žiadny PostGIS ani prenos celej tabuľky do JVM.

Radius zahŕňa uncertainty envelope: `aerial_meters <= radius + accuracy_meters`. Poradie určuje vzdialenosť stredov meraní; accuracy z kandidáta neodstraňuje AD01 maximum. Preto bod tesne za rádiusom môže patriť do prefiltera, ak jeho interval neistoty hranicu pretína. Toto nie je dôkaz fyzickej GPS presnosti ani ETA. Latitude bbox používa radius + maximálnu povolenú accuracy, takže korektný envelope kandidát nevypadne. Aktuálnosť sa znovu kontroluje po SQL, vrátane času spotrebovaného pomalým query. SQL má bounded statement timeout a vyhodnotenie aj monotónny round deadline.

Pôvodné permanentné páry booking/driver sa vylúčia pred LIMIT. V rámci jedného vyhodnotenia sa každý kandidát odmeria najviac raz. Pri prázdnej množine alebo bez použiteľnej trasy možno explicitne rozšíriť radius 5 → 10 → 20 km; neexistuje background retry loop. Benchmark používa tú istú query a taxido_app na disposable PostgreSQL 17.11. Sanitizované plány, indexy, rows, latencia a sort memory sú v evidencii. Nový index/migrácia sa nepridali: existujúce partial capacity/assignment indexy postačujú pre meranú syntetickú populáciu; haversine nad širšou eligible množinou ostáva CPU práca DB, nie indexovaný spatial nearest-neighbour. Produkčný load/pilot sa musí zmerať samostatne.

## Google REST kontrakt

FINOPS-01B vyžaduje pre každý Google Matrix pokus platný dispatch claim. Finančná rezervácia
`origins × destinations` sa commituje spolu s V25 kvótou. Pri zamietnutí sa obe rezervácie
rollbacknú a adaptér request neodošle. Retry potrebuje vlastnú rezerváciu. OSRM ďalej používa
svoju V25 cestu. Serverové Google HTTP je v tejto fáze povolené iba do izolovaného loopback stubu.
[Zdrojový stav](../STATUS.md#finops-01b)

Overené proti oficiálnemu [Compute Route Matrix](https://developers.google.com/maps/documentation/routes/compute_route_matrix) a [REST reference](https://developers.google.com/maps/documentation/routes/reference/rest/v2/TopLevel/computeRouteMatrix).

`POST https://routes.googleapis.com/distanceMatrix/v2:computeRouteMatrix`, JSON body `origins[].waypoint.location.latLng`, jedna `destinations[].waypoint.location.latLng`, `travelMode=DRIVE`, explicitná `routingPreference`. `X-Goog-Api-Key` je iba serverový header. Field mask: `originIndex,destinationIndex,status,condition,distanceMeters,duration,fallbackInfo`. `fallbackInfo` navyše umožňuje odmietnuť providerom degradované computation preference. Bez departureTime používa Google čas requestu.

Adapter koreluje podľa originIndex/destinationIndex, nikdy podľa poradia odpovede. Duplicity alebo index mimo rozsahu odmietnu batch. Chýbajúci element dostane explicitné PROVIDER_FAILURE; zostávajúce validné elementy možno zoradiť, pričom batch je PARTIAL_FAILURE. Prázdny status `{}` znamená OK; nenulový gRPC code má prednosť pred condition. `ROUTE_NOT_FOUND` s OK statusom je NO_ROUTE, nie globálny outage. Chýbajúce metriky nie sú nula. Duration je decimal protobuf seconds string s najviac 9 fractional digits a technickým stropom 604800 s; road distance je nezáporné celé číslo ≤10000000 m. Nulová dvojica je povolená iba pre ROUTE_EXISTS s presne rovnakými požadovanými bodmi a oboma explicitnými nulovými metrikami. Iné zero/mixed-zero sa odmietnu.

Parser má byte cap, hĺbku 16, limit dĺžky čísel, duplicate-key/trailing-token denial, JSON content-type a identity encoding. Transport má deadline aj na dokončenie body, cancellation a bounded subscriber; nečíta neobmedzený InputStream. Malformed body sa nezaloguje. Redirecty, proxy a trust-all TLS sa nepoužívajú. Jediný produkčný endpoint je presný HTTPS allowlist; loopback endpoint s presnou cestou vyžaduje `isolated-test=true` **a** aktívny Spring `test` profil. API, testy ani klient nevolia host. Stub má rovnaký dokumentovaný wire model; testy nikdy nekontaktujú Google.

Produkčný default je TRAFFIC_AWARE. Zohľadňuje aktuálnu dopravu pri mierne vyššej latencii, no nejde o garantovaný čas príjazdu. TRAFFIC_UNAWARE má nižšiu latenciu a používa cestnú sieť bez aktuálnej dopravy. TRAFFIC_AWARE_OPTIMAL sa v tejto politike nepovoľuje. [Traffic trade-offs](https://developers.google.com/maps/documentation/routes/config_trade_offs), [billing](https://developers.google.com/maps/documentation/routes/usage-and-billing): Matrix sa účtuje po elementoch a traffic-aware používa vyššiu SKU. Žiadne cenníkové sumy alebo platené volania nie sú súčasťou gate.

## Konfigurácia a limity

Prefix `taxido.dispatch.automatic.`; Spring environment variables používajú štandardný uppercase underscore binding. Zmeny vyžadujú restart; neexistuje management HTTP prepínač.

| Property | Default / pevný validovaný strop |
|---|---|
| enabled | false |
| provider | GOOGLE; explicitné DISABLED tiež prípustné |
| api-key | prázdny; enabled GOOGLE bez správneho key formátu zlyhá pri štarte |
| endpoint / isolated-test | pevný Google endpoint / false |
| routing-preference | TRAFFIC_AWARE; alternatíva TRAFFIC_UNAWARE |
| candidates | 20 / 20 na batch |
| radii-meters | 5000,10000,20000; kladné vzostupné, max 20000 |
| max-rounds / booking-elements | 3 / 60; retry tiež spotrebuje elementy |
| elements-per-minute / calls-per-minute | 120 / 60; sliding per-process okno |
| concurrent-requests | 2; bez neobmedzenej čakacej fronty |
| connect-timeout / response-timeout / round-deadline | PT0.5S / PT2.5S / PT4S; hodnoty nemožno zvýšiť nad tieto stropy |
| retries | 1; len transport/timeout a HTTP 500/502/503/504, zostávajúci čas/budget |
| max-response-bytes | 65536; maximum 262144 |
| eta-ttl | PT5S; maximum PT5S |
| breaker-samples / breaker-window / breaker-open | 5 / PT30S / PT30S |
| tracked-bookings | 10000; maximum 100000, fail closed pri plnom registri |

Rozlišujú sa per-request elementy, booking rounds/elementy, process elements/min, process HTTP calls/min, concurrent requests a deadline. Všetky pokusy vrátane retry sa účtujú pred HTTP. Booking registry uchováva iba UUID/deadline/counts; pri searchDeadline sa odstráni, pričom expired booking sa už nepripustí. Bez searchDeadline sa budget v procese neobnoví a registry cap zlyhá uzavreto. Nejde o persistentný budget naprieč restartmi ani distribuovaný limiter; AD03 musí koordinovať viaceré procesy a opakované vyhodnotenia persistentne.

`GoogleCallBudget` sa zdieľa medzi skutočnou Spring Pricing aj Matrix inštanciou. `taxido.google.calls-per-minute=120` a `pricing-reserve=20` chránia HTTP kapacitu v jednom JVM; ETA nemôže minúť rezervu Pricingu. Pricing má navyše svoj pôvodný limiter; ETA svoj element limiter. Compute Routes má request kvótu, Matrix element kvótu, preto shared HTTP counter **nepredstiera** jednotnú billing jednotku ani pokrytie celého Google Cloud projektu. Viaceré JVM, iné služby a kľúče vyžadujú projektové quota caps/monitoring a AD03 distributed guard; tieto lokálne počítadlá ich nenahrádzajú. Pred rolloutom overiť projekt/key restrictions a reserve podľa reálnej pricing záťaže.

Circuit breaker sleduje transport/provider failure v sliding okne, pri aspoň nakonfigurovaných vzorkách a ≥50 % failure otvorí circuit. Stav je bounded na 100 vzoriek. Po open intervale povoľuje jediný budgetovaný half-open probe, úspech zavrie circuit; NO_ROUTE s platným provider statusom je zdravá odpoveď. Budget/concurrency odmietnutie nie je provider outage. Bez budgetu alebo providera sa ponuka nevytvára.

## Ranking a integrácia AD03

Iba SUCCESS elementy s aktuálnym snapshotom: duration ASC → road distance ASC → observedAt DESC → unsigned lexikografický UUID ASC. ETA nesie pickup/driver/vehicle/assignment identity, presné pôvodné observedAt/receivedAt/accuracy/bod/expiry, provider outcome, computedAt a validUntil. Platnosť neprekročí min(GPS expiry, computedAt + 5 s, searchDeadline), command navyše dostane zostávajúci round deadline. Žiadna ETA cache, Haversine/OSRM fallback ani QuoteService.

`AutomaticDispatchEvaluation.evaluate(bookingId)` používa propagation NEVER a vykoná najviac jedno explicitné bounded vyhodnotenie. Výsledok: CREATED, ALREADY_EXISTS (race/replay receipt), NO_MATCHABLE_DRIVERS, NO_VALID_ETA, ETA_PROVIDER_UNAVAILABLE, BUDGET_EXHAUSTED, BOOKING_NOT_READY, STALE_SNAPSHOT alebo CAPACITY_CONFLICT. Interný provider ďalej rozlišuje disabled/no-route/transport/timeout/provider/partial/stale/budget. Zlyhanie DB/lock timeout môže vyvolať existujúcu infraštruktúrnu výnimku; budúci worker ju musí spracovať bounded backoffom, nie vydávať za no-route.

Operácia nemá scheduler ani controller. GET nič nevytvára. AD03 musí doplniť claimy, jednu sekvenčnú aktívnu ponuku, pokračovanie po decline/expiry, persistentné budgety/attempt coordination, fairness a delivery SLA. Automatické prideľovanie jazdy nie je po AD02 produkčne hotové.

Micrometer: `taxido.dispatch.eta.requests/elements/results/duration`, `taxido.dispatch.evaluations` a `taxido.dispatch.system.offers`. Labels obsahujú iba bounded outcome, nikdy UUID, presné GPS, pickup, kontakt, raw body alebo key. GPS zostáva iba v krátkom internom immutable request/result modeli; audity používajú pôvodný offer kontrakt.
