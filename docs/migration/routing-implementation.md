# TAXIDO 1.0 – Routing Integration & Pilot Pricing Preparation, etapa 3A.1

Dátum: **24. 10. 2026**. Projekt/Git root: `C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0`.
Nadväzuje na [Pricing](pricing-implementation.md), [architektúru](target-architecture.md),
[domény](domain-modules.md) a [README](../../backend/README.md). Booking/Dispatch sa neimplementujú.

## Overené podklady a rozsah

Read-only znovu overené [pricing_engine.php](../../../TAXIDO/api/pricing_engine.php):1151–1195
(OSRM), 1275–1291 (sadzba/minimum/VAT), 1322–1397 (dosiahnuteľný výpočet) a relevantné časti
[pricing_engine_v2.php](../../../TAXIDO/api/pricing_engine_v2.php),
[pricing_quote.php](../../../TAXIDO/api/pricing_quote.php) a
[web flow](../../../TAXIDO/deployment/subdomains_20261001/customer/order_flow_common.php).
Žiadny pôvodný endpoint ani produkčná DB sa nespustili. Schválené pilotné ceny ani geografické dáta
v podkladoch nie sú doložené, preto sa nevkladajú a automaticky neaktivujú.

HTTP kontrakt bol porovnaný s [oficiálnym OSRM API v5.24](https://project-osrm.org/docs/v5.24.0/api/):
Route service zachová vstupné poradie, súradnice sú lon/lat, výsledné metriky metre/sekundy, odpoveď má
code/routes/legs/waypoints. Aj chyby NoRoute/NoSegment môžu prísť ako HTTP 400; nie sú retryable úspechy.
Názov profilu v URL nenahrádza overenie, že vlastný dataset bol pripravený autom/driving profilom.

Legacy pripája medzizastávky medzi pickup/dropoff v poradí, používa public OSRM driving a pri zlyhaní
odhadne haversine km a čas pri 30 km/h. Obce získava Nominatim; pri neznámych obciach môže pokračovať.
Nový backend namiesto takéhoto fallbacku zlyhá. Reálny public demo server sa v práci nevolal.

## Implementovaný adaptér a tok

OsrmRoutingProvider implementuje existujúci RoutingProvider, používa JDK HttpClient bez ďalšej knižnice.
Konfigurácia je voliteľná a default disabled. Ak je enabled, vytvorí sa skutočný HTTP adaptér a schválené
PilotCoverage; neplatná konfigurácia zlyhá pri štarte. Disabled zachová pôvodné 503 ROUTING_UNAVAILABLE.

RouteRequest dostal immutable optional `stops` (0–8). Dvojargumentový konštruktor ostáva kompatibilný,
staré JSON snapshoty bez stops sa načítajú ako prázdny zoznam. Súradnice sa nemenili: latitude ±90,
longitude ±180, najviac 7 desatinných miest, žiadne NULL ani rovnaké susedné body. Round trip s platnou
medzizastávkou je možný; dva rovnaké body bez stops sú neplatné. POST /quotes má Bean Validation aj
na jednotlivých stops. Poradie je súčasťou snapshotu a budúceho Booking route porovnania.

Tok: živý CUSTOMER → validácia → všetky body v schválenom pokrytí → bounded HTTP
`/route/v1/driving/{lon,lat;...}` → validácia odpovede → VerifiedRoute → pôvodný výpočet → immutable
quote → GET len vlastníkom. Parametre alternatives=false/overview=false/steps=false/generate_hints=false
obmedzujú odpoveď a nevyžadujú geometriu. Klient nemôže poslať URL/profil, vzdialenosť, čas ani cenu.

QuoteService.NEVER a následná krátka TransactionTemplate transakcia zostávajú zachované. Po HTTP sa
znovu overí session/Account, platná tarifa sa načíta FOR SHARE a quote sa commitne s celým snapshotom.
Nepribudli HTTP volania pod account/tariff lockom. PriceCalculator sa nemenil.

## Kontroly odpovede a limity

- Vyžaduje application/json a nekomprimované telo; limit platí počas odberu bajtov, aj bez Content-Length.
- Vyžaduje code Ok, práve jednu route, presný počet legs a waypoints; typy čísel nesmú byť stringy.
- Distance/duration musia spĺňať pôvodné limity VerifiedRoute: kladné, max 10 000 000 m/604800 s,
  najviac 3 desatinné miesta. Súčet legs sa musí zhodovať s total v tolerancii 1 m/1 s na rounding.
- Každý waypoint sa páruje s bodom v rovnakom poradí. Overuje sa provider snapping distance aj
  odchýlka snapped bodu, následne rovnaká schválená region/municipality klasifikácia.
- Haversine sa používa **iba na odmietnutie nadmerného snappingu**, nikdy na cenu alebo náhradnú trasu.
  Súradnicová kontrola môže používať double; finančné a cestné metriky sa čítajú/vyhodnocujú ako BigDecimal.
- Response deadline zahŕňa aj čítanie tela; pri timeout sa HTTP future/body odber ruší. Connect timeout
  je samostatný. Retry je najviac raz, iba pre transport/timeout alebo 502/503/504 bezpečného GET.
- Redirect, neplatný JSON, permanentné HTTP chyby a upstream 429 sa neopakujú. Nevykonáva sa sleep/retry slučka bez limitu.
- Semaphore odmietne nadlimitné súbehy bez fronty; process-local fixed-window budget počíta každý HTTP
  pokus vrátane retry. Jeden request má najviac 2 application pokusy, každý obmedzený response timeoutom.

Presné env premenné/defaulty/rozsahy sú v [README](../../backend/README.md): connect 1 s, response 3 s,
retry 1, telo 256 KiB, 4 súbežné požiadavky a 60 upstream pokusov/minútu, snap limit 100 m.
Tento limit chráni upstream jedného procesu, nie je persistentná fair quota každého zákazníka.
Pri viacerých procesoch alebo verejnom pilote treba samostatne navrhnúť per-account/edge obmedzenia.

## SSRF a serverová konfigurácia

Origin musí mať presný tvar http[s]://IPv4:port bez path/query/fragment/userinfo. IP musí byť explicitne
v TAXIDO_OSRM_ALLOWED_ADDRESSES a v RFC1918 rozsahu. DNS, public demo, verejné/link-local/metadata,
IPv6 a alternatívne IP zápisy nie sú v tomto MVP povolené. Explicitné allow-loopback=true dovolí iba
127.0.0.1 pre lokálny mock/dev. ProxySelector používa NO_PROXY a HttpClient Redirect.NEVER.
HTTPS zachováva normálne overenie certifikátu vrátane IP SAN. Žiadny trust-all alebo API kľúč nevzniká.

Prevádzkovateľ vyberá vlastnú IP/port a allowlistuje iba OSRM. Nastavenia nie sú klientské request polia.
Aplikačný guard nenahrádza sieťový egress firewall ani overenie, že zadaná privátna služba je skutočne
schválená OSRM inštancia. DNS hostname/IP-verzia 6 či public vendor vyžadujú nový bezpečný návrh,
nie vypnutie tejto validácie. Chybové odpovede neobsahujú provider body, súradnice ani tajomstvá.

## Schválené pilotné pokrytie

OSRM samo neposkytuje tarifnú obec/región. PilotCoverage používa serverový JSON s approvalReference
a 1–128 schválenými konzervatívnymi bunkami. Súbor je limitovaný na 256 KiB, načíta sa pri štarte,
jeho SHA-256 prefix je súčasťou provider tagu v quote. Zmena súboru vyžaduje nový schválený rollout/reštart.

Každá bunka obsahuje regionCode a municipalityCode (uppercase kód do 32 znakov) a min/max latitude/
longitude so správnym poradím. Bunky sa nesmú prekrývať. Hraničné body sa nepriraďujú žiadnej bunke;
vstupné aj snapped body musia byť striktne vo vnútri a mať rovnaké kódy. Každá zastávka sa kontroluje.
Počet či presnosť buniek sa nesmie zamieňať za kvalitu dát: operátor musí overiť, že celý obdĺžnik leží
vo vnútri správnej obce. Ide o úmyselne čiastočné pilotné pokrytie, nie automatický register hraníc.
Pri potrebe úplných/konkávnych hraníc treba samostatne overiť geodatový zdroj/polygonový resolver.

[Šablóna](../../backend/config/pilot-coverage.template.json) je zámerne prázdna a zlyhá pri pokuse
o aktiváciu bez doplnenia. Nepredstiera žiadne reálne slovenské oblasti. Odporúčaný operátorský postup:

1. Získať schválené coverage dáta a evidovať nezávislé overenie s approvalReference mimo zdrojového kódu.
2. Vytvoriť lokálny serverový súbor podľa šablóny; doplniť len overené kódy a bezpečné vnútorné hranice.
3. Nastaviť TAXIDO_OSRM_BASE_URL, ALLOWED_ADDRESSES a COVERAGE_FILE podľa README, potvrdiť sieťové pravidlá,
   dataset/profil, TLS, SLA, licenciu a privacy. Loopback ponechať false mimo explicitného lokálneho prostredia.
4. Až potom zapnúť TAXIDO_OSRM_ENABLED=true; pri neplatnej konfigurácii opraviť dáta, nie zaviesť fallback.
5. Otestovať schválené vzorky reálnej vlastnej inštancie a odmietnutie bodov mimo pokrytia. V tejto úlohe
   bol použitý iba lokálny mock; tento prevádzkový dôkaz sa nepredstiera ako vykonaný.

## Pilotné tarify a audit

Bez novej migrácie sa používajú V9 tabuľky/granty a TariffService. Nové minimálne ADMIN-only cesty:

| Endpoint | Príkaz |
|---|---|
| POST /api/v1/admin/pricing/tariffs | Validovaný DRAFT: versionNumber, nullable regionCode, TAXI, kategória, EUR, perKmNet, outsidePerKmNet, minimumNet, vatPercent, validFrom/validUntil |
| POST /api/v1/admin/pricing/tariffs/{id}/activate | Publikovať DRAFT; iná ACTIVE v rovnakom scope → 409 |
| POST /api/v1/admin/pricing/tariffs/{id}/retire | Ukončiť ACTIVE verziu; nové quotes ju nepoužijú |

Žiadne hodnoty ceny/DPH nie sú pre pilot vygenerované. Operátor zadá iba schválený dokumentovaný cenník,
pred publikovaním overí net/gross interpretáciu, DPH, platnosť a regionCode voči schválenému pokrytiu.
Entry/fixed/minute/algorithm/actor/status nie sú povolené request polia. Číselné/časové kontroly a
tarifná priorita ostávajú v pôvodnej službe. Jedinečnosť scope/version a ACTIVE scope vynucuje DB.
Neplatné DTO dá 400, konflikt 409 TARIFF_CONFLICT, stavový konflikt 409, chýbajúce ID 404 a DB výpadok 503.

Spring Security vyžaduje ADMIN, service guard živú session a aktuálnu rolu. Cookie mutácie majú CSRF,
Bearer rovnakú autorizáciu; klientský actor ID sa neprijíma. V9 už uchováva created/activated/retired
actor/time a nemenné parametre, čo auditne rozlišuje každú verziu a jej jedinú aktiváciu/retirement.
Nevznikol všeobecný audit framework/editor/UI ani fiktívny seed. Úprava ceny vždy vytvára novú verziu;
retire/activate sú samostatné bezpečné operácie, počas prípadnej medzery môže API vrátiť TARIFF_UNAVAILABLE.
Staré quote snapshoty ani ich expirácia sa neprepočítavajú. Schválené sadzby nie sú dostupné, takže
skutočný pilotný cenník zostáva nezadaný/neaktivovaný.

## Cenová kontrola a produktové otázky

Znovu potvrdený PHP/Java vzorec: max(km × selected net km rate, net minimum), potom samostatne HALF_UP
na 2 miesta pre net a rawNet × (1 + VAT/100) pre gross. Nie VAT z už zaokrúhleného net. Entry/fixed/time
sú v dosiahnuteľnej PHP vetve 0, dynamika až za return. Java PriceCalculator a jeho regresie sa nezmenili.

| Oblasť | Potvrdené / rozdiel a potrebné rozhodnutie |
|---|---|
| Km/metre | Použitá cestná vzdialenosť; Java zachová presné metre, cena sa nepočíta zo zaokrúhleného display km |
| Outside | PHP odlišné koncové obce alebo ≥20 km → outside sadzba na celú trasu; Java rovnaký vzorec bez klientského ignore flagu |
| Zastávka mimo obce | Pri rovnakých koncových obciach a <20 km legacy ignoruje obec zastávky; správanie sa nemení, potvrdiť pilotnú politiku |
| Minimum a fees | Aktívna vetva používa minimum, ale entry/fixed/minute nulu; pozitívne nové fees vyžadujú samostatné potvrdené pravidlá |
| Net/gross/VAT | Java používa tarifný parameter, žiadne automatické právne určenie DPH. Overiť schválený cenník a legálne používanie sadzby |
| Web vs API | PHP web floor na desatiny/vlastná cena, API dve desatiny + VAT; úplná parita nepreukázaná |
| Scope | PHP driver/class fallback a id_fleet bez jednoznačného fleet filtra; Java presný region/category → explicitný global default. Driver/fleet tarify nepodporované |
| Bratislava/promo/dynamika | Žiadny automatický hardcoded cenník, promo minimum alebo dynamické ceny; schválené regionálne parametre vloží ADMIN |

Regresie sú staticky odvodené, nie výsledok vykonania pôvodnej produkcie. Lokálny mock dokazuje transport,
väzbu metrík na quote a persistenciu, nie end-to-end cenovú paritu s nasadeným TAXIDO.

## Overenie a hranice pre Booking

OsrmRoutingTest má 36 scenárov s lokálnym HTTP mockom: body/stops/order/metriky, snapping, SSRF,
JSON/status/NoRoute, body limit/deadline, bounded retry, budget a concurrency. RoutingQuoteIntegrationTest
má 20 scenárov so skutočným PostgreSQL a HTTP aplikáciou: POST → OSRM mock → testovacia tarifa →
uložený quote → vlastný GET, multi-stop, odmietnuté routing chyby, expiry/IDOR, tarifné verzie/konflikty,
audit actor/time, neautorizovaná správa a cookie/CSRF. Všetky sadzby/oblasti v testoch sú izolované fixtures.
`mvnw.cmd -B -ntp verify`: **BUILD SUCCESS; 518 testov, 0 failures, 0 errors, 0 skipped**.
Zachovaných všetkých 462 pôvodných testov + 36 OSRM a 20 HTTP/PostgreSQL integračných scenárov.
Log: `backend/target/routing-verify.log`; XML: `backend/target/surefire-reports/`; JAR v `backend/target/`.
Použitý bol existujúci Windows socket-directory workaround. Testy nezávisia od verejného internetu;
všetky routing HTTP volania smerovali na lokálny mock. V1–V9 a tri pôvodné architektonické dokumenty
zostali SHA-256 nezmenené. Testcontainers a HTTP mock ukončili vlastné dočasné zdroje; trvalý Compose
volume sa nemenil. Git commit sa nevykonal, pôvodný TAXIDO zostal iba read-only referenciou.

V1–V9 sa nemenia, ďalšia migrácia nevznikla. Runtime granty/immutability/FK/UNIQUE/CHECK zostávajú.
Booking môže použiť existujúcu validačnú hranicu a nový multi-stop snapshot; stále potrebuje vlastnú
atómovú UNIQUE quote_id spotrebu/idempotenciu a kapacitný model. Žiadna rezervácia alebo Booking entita
nevznikla. Pred pilotom zostáva reálny OSRM dataset/coverage/TLS/SLA, schválené tarifné hodnoty a vyriešenie
produktových rozporov. Odporúčaný krok: schválenie týchto podkladov a nácvik vlastnej inštancie, potom
samostatná implementácia Bookingu. React/Android, Dispatch, platby ani legacy sa nemenia.
