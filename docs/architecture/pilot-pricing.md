# PRICING-01 — pilotný cenník (interné demo)

Toto sú **komerčne neodsúhlasené** sadzby pre interné demo TAXIDO. Nie sú schválením
bratislavského pokrytia ani pokynom na produkčné spustenie. Bratislava je zvolené pilotné mesto,
ale schválený PilotCoverage súbor, jeho geografické bunky a regionálny kód zatiaľ neexistujú.

## Sadzby a výpočet

Konfigurácia je v [`backend/config/pilot-tariffs.json`](../../backend/config/pilot-tariffs.json).
Načíta sa iba pri explicitnom offline generovaní DRAFT požiadaviek; aplikácia ju pri štarte nečíta.

| Kategória | Netto/km | Netto minimum | DPH | Minimum s DPH |
|---|---:|---:|---:|---:|
| ECONOMY | 0.8130 | 4.0650 | 23 % | 5.00 |
| BUSINESS | 1.0569 | 5.6911 | 23 % | 7.00 |
| FIRST_CLASS | 1.4634 | 8.1301 | 23 % | 10.00 |
| XX7 | 1.2195 | 7.3171 | 23 % | 9.00 |

Všetko je EUR, service_type TAXI, algorithm LEGACY_KM_MIN_V1. Entry/fixed/minute fee sú nula,
outside_per_km_net je rovnaké ako per_km_net. Nepridáva sa dynamický násobič ani príplatok.
Zmena sadzieb znamená nový číslovaný DRAFT, nie zmenu historického záznamu.

Autoritatívny zostáva existujúci PriceCalculator: `rawNet = max(distanceMeters / 1000 * rate, minimum)`;
`netTotal = HALF_UP(rawNet, 2)`; `grossTotal = HALF_UP(rawNet * 1.23, 2)`;
`vatTotal = grossTotal - netTotal`. Koncová suma sa počíta z nezaokrúhleného rawNet,
nie opätovným násobením už zaokrúhleného netTotal. Napríklad ECONOMY minimum:
rawNet 4.0650 → netto 4.07, koncová cena 5.00, DPH 0.93.
BUSINESS 10 km: rawNet 10.5690 → netto 10.57, koncová cena 13.00, DPH 2.43.

| Presná overená cestná vzdialenosť | ECONOMY | BUSINESS | FIRST_CLASS | XX7 |
|---|---:|---:|---:|---:|
| 2 km | 5.00 | 7.00 | 10.00 | 9.00 |
| 5 km | 5.00 | 7.00 | 10.00 | 9.00 |
| 10 km | 10.00 | 13.00 | 18.00 | 15.00 |
| 15 km | 15.00 | 19.50 | 27.00 | 22.50 |

Ide o cestnú vzdialenosť od overeného RoutingProvider, nie vzdušnú vzdialenosť medzi súradnicami.
Rovnaké sadzby platia aj pri outsideMunicipality/20 km pravidle, iba v povolenom pokrytí.
Žiadna tarifa nerozširuje PilotCoverage. Chýbajúci routing/pokrytie nesmie vytvoriť cenu.

## Bezpečná príprava DRAFTov

`PilotTariffDraftPlan` je offline Java CLI bez Spring komponentu, HTTP klienta, DB prístupu,
seedovacieho hooku či aktivácie. Generuje štyri JSON požiadavky pre **existujúci** ADMIN endpoint.
Nepotrebuje a nečíta prihlasovacie údaje. Nepribudol endpoint, migrácia ani globálna tarifa.

Operátor musí explicitne dodať schválený coverage súbor, vnútorný referenčný bod v zamýšľanom
regióne, nové číslo verzie a časové okno (UTC, najviac mikrosekundová presnosť).
Generátor používa skutočný PilotCoverage parser aj resolve; regionCode preberie z bunky,
nikdy ho neodhaduje z názvu mesta a nikdy nevytvorí NULL/global fallback.
Prázdna repository šablóna je odmietnutá. Schválenie obsahu a správny výber súboru musí
nezávisle overiť operátor; syntaktický parser nedokazuje geografickú ani komerčnú aprobáciu.

Z adresára `backend`, PowerShell/Java 21:

```powershell
.\mvnw.cmd -DskipTests package dependency:build-classpath '-Dmdep.outputFile=target/pilot-classpath.txt'
.\mvnw.cmd '-Dtest=PilotTariffDraftPlanTest' '-DargLine=-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-public-ttl-java' test
if ($LASTEXITCODE -ne 0) { throw 'Build failed' }
$pilotClasspath = 'target/classes;' + (Get-Content target/pilot-classpath.txt -Raw).Trim()
# Tieto hodnoty dodá operátor až po schválení pokrytia a cenového okna.
java -cp $pilotClasspath eu.taxido.backend.pricing.infrastructure.PilotTariffDraftPlan `
  config/pilot-tariffs.json $approvedCoverage $approvedAnchorLatitude $approvedAnchorLongitude `
  $newVersion $validFromUtc $validUntilUtc > target/pilot-drafts.json
if ($LASTEXITCODE -ne 0) { throw 'No usable draft plan was generated' }
```

Rovnaké vstupy vytvoria rovnaký plán. Preskúmajte všetky štyri objekty a uložte schválenie plánu
spolu s coverage fingerprintom/approvalReference a cieľovým prostredím. V tejto etape odosielajte
plán **iba do overeného izolovaného/local testovacieho backendu**. Generátor sám nič neodosiela;
nepripája sa k existujúcemu staging ani produkcii. Nepoužívajte produkčný ADMIN token v deme.
Žiadny zo súborov test/resources sa nesmie použiť ako bratislavské pokrytie.

Každý objekt sa samostatne odosiela cez existujúci
`POST /api/v1/admin/pricing/tariffs` s reálnou aktívnou ADMIN session:
Bearer alebo cookie + platný CSRF. Očakávajte 201 a `status=DRAFT`.
Uchovajte v internom operačnom zázname odpoveď (najmä id, scope, version, status), nikdy token.
Nevkladajte popri pláne actor/status/algorithm/fee polia: API ich odmietne a nuly dopĺňa server.

Opakovanie neprepisuje údaje: unikátny `(region, service, category, currency, version)` z V9
vráti 409 TARIFF_CONFLICT aj pri súbehu. Čiastočný beh nie je atómový štvor-kategóriový import:
po chybe zastavte odosielanie, porovnajte prijaté id a obsah s plánom a doplňte len chýbajúce
DRAFTy. Po neistej sieťovej odpovedi najprv overte existujúci záznam v schválenom read-only
operačnom postupe; nesnažte sa obísť konflikt novým číslom verzie. Existujúci záznam sa nikdy
neaktualizuje a konflikt sa nepovažuje automaticky za zhodu obsahu. DRAFT netreba aktivovať
na kontrolu importu. Mechanizmus zámerne nemá automatické retry/retire/activate.

## Aktivácia a audit

Lifecycle zostáva DRAFT → ACTIVE → RETIRED cez TariffService. Aktivácia je **samostatná explicitná
ADMIN operácia** `POST /api/v1/admin/pricing/tariffs/{id}/activate`; vyradenie používa `/retire`.
Táto etapa neaktivuje nič v existujúcom staging ani produkcii. Izolované integračné testy
aktivujú iba vlastné testovacie záznamy vo vlastných dočasných PostgreSQL kontajneroch.

V9 vyžaduje unikátnu ACTIVE verziu v scope. Pri riadenej výmene treba starú ACTIVE explicitne
retire pred aktiváciou novej; počas medzery môže byť kategória neocenená alebo môže platiť
už existujúci explicitný global fallback. Nevytvára sa nový fallback pre tento pilot.
PricingRepository dáva prednosť platnej regionálnej ACTIVE tarife pred globálnou;
platnosť je `validFrom <= now < validUntil`. Neaktívna/chýbajúca/expirujúca tarifa cenu nevymýšľa.
TariffService ukladá skutočných created/activated/retired ADMIN aktérov a časy.
Advisory lock serializuje publikovanie; existujúce DB indexy a oprávnenia chránia verzie a snapshoty.

Routing sa nemení a beží mimo DB transakcie. Existujúce krátke pricing transakcie, zdieľané
tarifné zámky, timeouty a idempotency Bookingu zostávajú bezo zmien. Import vytvára len DRAFTy.
Quote snapshot ani booking snapshot sa pri aktivácii/vyradení neprepočítavajú.

PublicRideOptionsService a QuoteService používajú rovnakú aktívnu tarifnú verziu a PriceCalculator.
Pri rovnakých overených metrikách a verzii je suma zhodná; neskorší quote po zmene tarify sa
legitímne prepočíta. Anonymný odhad má naďalej TTL **90 s** (max 120 s), skrátenú najbližším
validUntil použitých taríf. Dlhšia platnosť ceny neznamená čerstvú dostupnosť vodiča.
SERVICE_NOT_READY/AVAILABILITY_UNKNOWN zostávajú fail-closed; estimate nevytvára Booking,
rezerváciu ani garanciu prijatia/ceny.

## Podmienky spustenia Bratislavy

Pred pilotom treba nezávisle schváliť konzervatívne geografické bunky, skutočné regionCode/
municipalityCode a approvalReference; nakonfigurovať rovnaké pokrytie v routing adaptéri;
overiť vstupné aj snapped body, routing a jeho cost/egress limity. Následne schváliť obchodné
sadzby, DPH, verzie a validity a vykonať kontrolovanú ADMIN aktiváciu podľa cieľového prostredia.
Konfigurácia cenníka sama nestačí. Chýbajúce pokrytie sa nesmie obísť neobmedzenou globálnou tarifou.
Produkčné anonymné pricing zostáva predvolene vypnuté a vyžaduje existujúce deployment gates,
vrátane overeného single-instance obmedzenia alebo zdieľanej admission ochrany, bezpečného
client-address proxy boundary a samostatného prevádzkového posúdenia dispatch pripravenosti.

## Overenie

`PilotTariffDraftPlanTest`: načíta skutočný konfiguračný súbor a existujúci PriceCalculator;
16 explicitných príkladov 2/5/10/15 km overuje netto, gross, DPH, minimum a outside sadzbu.
Overuje deterministický regionálny plán, odmietnutie duplicitných/neznámych polí, chybných sadzieb,
chýbajúceho coverage, bodu mimo coverage a chybnej validity.

`RoutingQuoteIntegrationTest`: skutočný Spring Boot HTTP → OSRM adaptér → loopback HTTP routing
fixture → PostgreSQL 17.11 (Flyway, runtime rola, ADMIN/CUSTOMER sessions). Pilotné sadzby sa
vkladajú cez skutočné ADMIN API ako DRAFT a explicitne aktivujú v izolácii. Testuje štyri
kategórie pri každej vzdialenosti, public/quote parity, jednu routing operáciu na public request,
90 s TTL/skrátenie tarifou, prioritu regiónu, expiráciu/fallback, opakované aj súbežné DRAFTy,
nemenný quote, odmietnutie nepovolenej oblasti a absenciu business zápisov z estimate.
Región TEST a approvalReference LOCAL_MOCK_TEST_ONLY sú iba existujúce syntetické fixtures.
Samostatný pilot-coverage-fixture.json obsahuje tiež iba izolované testovacie bunky, nie Bratislavu.

Širšie PricingIntegrationTest/BookingCreationIntegrationTest overujú lifecycle súbeh, účtové
a tarifné zámky, nemenné quote/booking snapshoty, role, cookie/CSRF a booking idempotency.
OsrmRoutingTest/GoogleRoutesRoutingTest používajú lokálne HTTP fixtures, nie platené služby.
Presné výsledky vykonaných príkazov sú uvedené v Git checkpoint reporte PRICING-01.
Tieto testy **nedokazujú** reálnu cestnú trasu Bratislavy, geografické schválenie, Google billing,
prevádzkovú pripravenosť dispatchu ani nasadenie Next.js/nginx.

### Vykonané kontroly PRICING-01 (2026-11-02)

Z adresára `backend`:

```powershell
.\mvnw.cmd '-Dtest=PilotTariffDraftPlanTest,PriceCalculatorTest,RoutingQuoteIntegrationTest' '-DargLine=-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-public-ttl-java' test
.\mvnw.cmd '-Dtest=PilotTariffDraftPlanTest,PriceCalculatorTest,RoutingQuoteIntegrationTest,PricingIntegrationTest,BookingCreationIntegrationTest,PublicRideOptionsServiceTest,PublicRideOptionsFilterTest,PublicDriverAvailabilityTest,PublicEstimateAdmissionTest,PricingConfigurationTest,ModuleBoundaryTest,OsrmRoutingTest,GoogleRoutesRoutingTest,GoogleRoutesQuoteIntegrationTest,WebAuthenticationIntegrationTest,RuntimeLeastPrivilegeIntegrationTest,StagingConfigurationContractTest' '-DargLine=-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-public-ttl-java' test
.\mvnw.cmd -DskipTests package dependency:build-classpath '-Dmdep.outputFile=target/pilot-classpath.txt'
```

Úzka sada: **64/64**. Širšia sada: **495/495**, 17 tried, 0 failures/errors/skipped.
Úzka sada je podmnožina širšej, počty sa nesčítavajú. Rozdelenie širšej sady:

| Testy | Počet | Dôkaz |
|---|---:|---|
| PilotTariffDraftPlanTest | 25 | Izolovaný generátor + skutočný PriceCalculator |
| PriceCalculatorTest | 12 | Izolovaný výpočet |
| RoutingQuoteIntegrationTest | 27 | Spring HTTP + skutočný OSRM adaptér + lokálny HTTP provider + PostgreSQL 17.11 |
| PricingIntegrationTest | 90 | Spring HTTP/služby + deterministic TestRouting + PostgreSQL 17.11; transakcie a súbeh |
| BookingCreationIntegrationTest | 49 | Spring HTTP + OSRM adaptér/lokálny provider + PostgreSQL 17.11; snapshoty/idempotency |
| GoogleRoutesQuoteIntegrationTest | 20 | Spring HTTP + Google adaptér/lokálny mock + PostgreSQL 17.11; bez Google internetu |
| WebAuthenticationIntegrationTest | 30 | Spring HTTP + PostgreSQL 17.11; cookie/CSRF/role regresie |
| RuntimeLeastPrivilegeIntegrationTest | 86 | Skutočné PostgreSQL 17.11 SQL/roly/Flyway, nie Spring HTTP E2E |
| OsrmRoutingTest / GoogleRoutesRoutingTest | 36 / 55 | Lokálne provider HTTP fixtures |
| ModuleBoundaryTest | 14 | Zdrojové hranice modulov |
| PricingConfigurationTest / StagingConfigurationContractTest | 11 / 2 | Konfiguračné kontrakty |
| PublicRideOptionsFilterTest / PublicRideOptionsServiceTest | 27 / 6 | Mock/fixture kontrakty verejného odhadu |
| PublicEstimateAdmissionTest / PublicDriverAvailabilityTest | 3 / 2 | Izolované admission/availability pravidlá |

Build/package a dependency classpath: **PASS** (testy sa pri package vedome neopakovali).
CLI bol tiež spustený ako samostatný Java proces: dve rovnaké generovania nad označenou fixture
dali totožný plán štyroch kategórií pod regiónom TEST; prázdna coverage šablóna skončila nenulovým
exit kódom a bez JSON výstupu. Bez DB či sieťového prístupu generátora.
ASCII JVM temp adresár je existujúci Windows workaround pre native sockets v testoch.
Po doplnení explicitného overenia rozdielnych obcí v tom istom fixture regióne prešla záverečná
úzka sada PilotTariffDraftPlanTest znovu **25/25**; runtime implementácia sa odvtedy nemenila.

Celý nesúvisiaci backend/mobile/frontend test suite, browser/HTTPS/nginx tok a reálny Google
smoke sa v PRICING-01 nespúšťali. Reálne Bratislava coverage ani staging/produkčná aktivácia
sa nevykonali. Dokončené je izolované overenie cenníka, nie geografické alebo produkčné spustenie.
