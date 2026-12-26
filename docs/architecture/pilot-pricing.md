# PRICING-01 — pilotný cenník (interné demo)

## Celoštátna sada pre lokálny vývoj

ARCHITECTURE-SIMPLIFICATION-02 používa pre nové Google Routes ponuky štyri kategórie z aktívnej
sady `region_code IS NULL`. Pre všetky vzdialenosti sa použije `per_km_net`, minimum, EUR, DPH a
existujúce zaokrúhľovanie. Historický regionálny postup nižšie dokumentuje pôvod sadzieb a audit.
Rovnaké sadzby zo súboru `config/pilot-tariffs.json` možno pripraviť bez geografických vstupov.
S rovnakým classpath ako nižšie spustite z `backend/`:

```powershell
java -cp $pilotClasspath eu.taxido.backend.pricing.infrastructure.PilotTariffDraftPlan `
  config/pilot-tariffs.json $newVersion $validFromUtc $validUntilUtc > target/local-nationwide-drafts.json
```

Lokálny ADMIN zadá štyri DRAFTy a vykoná jednu [aktiváciu sady](#aktivácia-a-audit).
Existujúcu regionálnu históriu zachová samostatná verzia s nulovým `regionCode`.

## Sadzby a výpočet

Izolované fixture hodnoty sú v [`backend/config/pilot-tariffs.json`](../../backend/config/pilot-tariffs.json).
Načíta sa iba pri explicitnom offline generovaní DRAFT požiadaviek; runtime tarify číta výhradne z PostgreSQL.

| Kategória | Netto/km | Netto minimum | DPH | Minimum s DPH |
|---|---:|---:|---:|---:|
| ECONOMY | 0.8130 | 4.0650 | 23 % | 5.00 |
| BUSINESS | 1.0569 | 5.6911 | 23 % | 7.00 |
| FIRST_CLASS | 1.4634 | 8.1301 | 23 % | 10.00 |
| XXL | 1.2195 | 7.3171 | 23 % | 9.00 |

Všetko je EUR, service_type TAXI, algorithm LEGACY_KM_MIN_V1. Entry/fixed/minute fee sú nula,
outside_per_km_net je rovnaké ako per_km_net. Nepridáva sa dynamický násobič ani príplatok.
Zmena sadzieb znamená nový číslovaný DRAFT, nie zmenu historického záznamu.

Autoritatívny zostáva existujúci PriceCalculator: `rawNet = max(distanceMeters / 1000 * rate, minimum)`;
`netTotal = HALF_UP(rawNet, 2)`; `grossTotal = HALF_UP(rawNet * (1 + vatPercent / 100), 2)`;
`vatTotal = grossTotal - netTotal`. Koncová suma sa počíta z nezaokrúhleného rawNet,
nie opätovným násobením už zaokrúhleného netTotal. Napríklad ECONOMY minimum:
rawNet 4.0650 → netto 4.07, koncová cena 5.00, DPH 0.93.
BUSINESS 10 km: rawNet 10.5690 → netto 10.57, koncová cena 13.00, DPH 2.43.

| Presná overená cestná vzdialenosť | ECONOMY | BUSINESS | FIRST_CLASS | XXL |
|---|---:|---:|---:|---:|
| 2 km | 5.00 | 7.00 | 10.00 | 9.00 |
| 5 km | 5.00 | 7.00 | 10.00 | 9.00 |
| 10 km | 10.00 | 13.00 | 18.00 | 15.00 |
| 15 km | 15.00 | 19.50 | 27.00 | 22.50 |

Ide o cestnú vzdialenosť od overeného RoutingProvider, nie vzdušnú vzdialenosť medzi súradnicami.
Rovnaké sadzby platia aj pri outsideMunicipality/20 km pravidle. Chýbajúci routing nesmie vytvoriť cenu.

## Bezpečná príprava DRAFTov

`PilotTariffDraftPlan` je offline Java CLI bez Spring komponentu, HTTP klienta, DB prístupu,
seedovacieho hooku či aktivácie. Generuje štyri JSON požiadavky pre **existujúci** ADMIN endpoint.
Nepotrebuje prihlasovacie údaje. V60 používa rovnaké tvary požiadaviek a odpovedí.

Operátor dodá nové číslo verzie a časové okno (UTC, najviac mikrosekundová presnosť). Generátor
vytvára celoštátnu sadu s nulovým `regionCode`; služba nemá súbor oblasti prevádzky.

Z adresára `backend`, PowerShell/Java 21:

```powershell
.\mvnw.cmd -DskipTests package dependency:build-classpath '-Dmdep.outputFile=target/pilot-classpath.txt'
.\mvnw.cmd '-Dtest=PilotTariffDraftPlanTest' '-DargLine=-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-public-ttl-java' test
if ($LASTEXITCODE -ne 0) { throw 'Build failed' }
$pilotClasspath = 'target/classes;' + (Get-Content target/pilot-classpath.txt -Raw).Trim()
# Verziu a cenové okno dodá operátor.
java -cp $pilotClasspath eu.taxido.backend.pricing.infrastructure.PilotTariffDraftPlan `
  config/pilot-tariffs.json `
  $newVersion $validFromUtc $validUntilUtc > target/pilot-drafts.json
if ($LASTEXITCODE -ne 0) { throw 'No usable draft plan was generated' }
```

Rovnaké vstupy vytvoria rovnaký plán. Preskúmajte všetky štyri objekty a uložte schválenie plánu
spolu s cieľovým prostredím. V tejto etape odosielajte
plán **iba do overeného izolovaného/local testovacieho backendu**. Generátor sám nič neodosiela;
nepripája sa k existujúcemu staging ani produkcii. Nepoužívajte produkčný ADMIN token v deme.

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

PostgreSQL identifikuje sadu kombináciou `(region, TAXI, EUR, versionNumber)`. V60 používa
pôvodné tarifné riadky. Existujúci unikátny index odlišuje štyri povolené kategórie a pripustí
najviac jednu aktívnu tarifu kategórie v scope. Databázový trigger pred commitom vyžaduje štyri
publikované riadky s rovnakou platnosťou a aktivačným/vyraďovacím auditom. Ďalší trigger zamieta
zmenu publikovaných hodnôt. Runtime môže vložiť iba DRAFT pre nový typ sady.

ADMIN odošle všetky štyri DRAFTy s rovnakým číslom verzie a intervalom. Po začiatku platnosti
volá raz `POST /api/v1/admin/pricing/tariffs/{id}/activate` s ID ktoréhokoľvek člena. Existujúci
transakčný advisory lock serializuje publikovanie. Aktivácia ukončí staré ACTIVE riadky v scope
a publikuje štyri nové v jednom commite. Opakovanie pre už aktívneho člena vracia 200. Chýbajúca
kategória, rozdielna platnosť, expirovaná či staršia verzia vyvolajú 409. `/retire` vyradí celú
publikovanú sadu. Návrat k predchádzajúcim hodnotám sa audituje publikovaním vyššej verzie
s predtým schválenými hodnotami. Vytvorenie, aktivácia a vyradenie ukladajú ADMIN identitu aj čas.
ADMIN môže zobraziť aj vyradeného člena cez `GET /api/v1/admin/pricing/tariffs/{id}`.

Aktivácia používa jednu časovú značku s mikrosekundovou presnosťou pre audit publikovania a vyradenia.
Po oboch zápisoch, ktoré môžu čakať na zámky, aplikácia znovu overí `validFrom <= now < validUntil`.
Toto je rozhodovací bod pred commitom. Ak sada už nie je platná, operácia vráti 409 a rollback zachová
predchádzajúce tarify aj audit. Viditeľnosť novej sady nastane pri commite PostgreSQL.

PricingRepository vyberá platnú regionálnu sadu a potom prípadnú existujúcu výslovne publikovanú
globálnu sadu. Pri absencii platnej kompletnej sady môžu počas prechodu slúžiť existujúce jednotlivé
ACTIVE tarify s pôvodnou regionálnou prioritou. Ak je v dosahu kompletná sada, odhad používa všetky
jej kategórie. Historické DRAFTy nemožno jednotlivo aktivovať. Platnosť je
`validFrom <= now < validUntil` .

Anonymný odhad číta všetky kategórie v jednom databázovom snapshote. Súbežný commit prepne celý
výsledok zo starej sady na novú. Quote používa rovnaký výber a PriceCalculator. Routing beží mimo
cenovej transakcie. Odhad má TTL 90 s (max 120 s) skrátenú platnosťou použitej tarify. Uložený
quote má vlastnú expiráciu. Booking a autorizácia používajú jeho uložené sumy a tarifné ID aj po
publikovaní novšej verzie. Existujúce verzie JSON snapshotov a REST odpovedí ostávajú kompatibilné.
Pri zdieľanom zámku historickej tarify quote obnoví čas z aplikačných hodín a po získaní zámku
zopakuje výber nad aktuálne commitnutými riadkami. Pred zápisom znova overí zákazníka a platnosť tarify.
Public availability je informatívna a neudeľuje rezerváciu.

## Sandbox CARD provízia

Tabuľka `sandbox_commission_policy` obsahuje nemenné EUR/CARD/SANDBOX podmienky. V1 má 10 %,
V2 má 5 %, obe počítajú z gross total s HALF_UP na cent. Pri bookingu sa po overenej autorizácii
vyberie explicitná verzia a uloží sa spolu so sadzbou a approval referenciou. Pri completion sa sadzba
číta z bookingu. Provízia sa vypočíta raz. Výnos vodiča je gross total mínus provízia. Pri
13,00 EUR je to 0,65 EUR a 12,35 EUR. Pri 10,10 EUR je to 0,51 EUR a 9,59 EUR. Autorizovaná suma
zostáva gross total. Potvrdenie, neznámy výsledok a korekcie sledujú existujúci payment event a dôkaz
capture/refund. Ide o izolovaný testovací model.

Existujúci provider a earnings gate, `TAXIDO_EARNINGS_SANDBOX_ACTIVATION_AT` a
`TAXIDO_EARNINGS_SANDBOX_ACTIVATION_REFERENCE` dopĺňa explicitný
`TAXIDO_EARNINGS_SANDBOX_POLICY_VERSION`. Pri vypnutí ostáva prázdny. V60 vloží iba nemenné
definície politík, takže nasadenie schémy samo nemení výber ani nepublikuje sadzby.

Budúci schválený cenový algoritmus môže dostať samostatnú identitu v `TariffVersion` a vlastnú
vetvu v `PriceCalculator`. Staré snapshoty čítajú uloženú cenu a identitu algoritmu.

## Overenie

`PilotTariffDraftPlanTest` overuje sadzby a generátor, `RoutingQuoteIntegrationTest` a
`PricingIntegrationTest` výber tarify, public/quote paritu a nemenné snapshoty. Testy nedokazujú
živú Google trasu ani produkčnú aktiváciu. Výsledky vlastní [STATUS](../STATUS.md).
Produkčné anonymné pricing zostáva predvolene vypnuté a vyžaduje existujúce deployment gates.
