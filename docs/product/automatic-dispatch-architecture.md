# Automatický dispatch — AD01, AD02 a hranica AD03

V celoštátnom vývojovom režime `taxido.dispatch.automatic.candidates` predvolene nastavuje päť
a povolí hodnoty 1–5. PostGIS vykoná eligibility a KNN zoradenie pred LIMIT. Matrix spotrebuje
najviac päť elementov na pokus v kole s jedným nástupom. Nulový výber preskočí HTTP.
Polomery, počet kôl, limity, revalidácia, jedna aktívna ponuka a jej 15-sekundové okno majú
existujúce mechanizmy AD02/AD03. Zóny sú predvolene vypnuté. Ak sú zapnuté, nástup s pôvodom
PLACES je nespôsobilý aj pri existujúcej objednávke.

Rozhodnutie 26. 10. 2026, základ `95e9299ea38506025ce7c313a07046916fa0242a`, existujúca vetva `dev`.

**Produkčné jazdy majú byť prideľované automaticky podľa čerstvej GPS polohy a reálneho cestného ETA. I16 je výhradne diagnostický a núdzový fallback.** UUID alebo poradie DB nikdy neurčuje najbližšieho vodiča. Vodič vždy explicitne prijíma/odmieta; bez autoacceptu, AI rankingu, dynamických cien alebo customer GPS trackingu.

## Etapy a vlastníctvo

| Etapa | Výsledok | Hranica |
|---|---|---|
| AD01 | Vlastný DRIVER GPS upload, aktuálny záznam, validácia, čerstvosť, retencia, interná matchable projekcia a foreground web opt-in | Implementované zdroje, nie matching alebo background mobile SLA; presný gate v [evidencii](driver-location-evidence/README.md) |
| AD02 | Geografický prefilter, Google Route Matrix pickup ETA a hardened SYSTEM offer-create | Dokončené a overené 27. 10. 2026; 1862 backend / 0 FAIL/ERROR/SKIP. Explicitná interná operácia default DISABLED; [gate](automatic-dispatch-ad02-evidence/README.md). Bez schedulera |
| AD03 | Sekvenčná distribúcia, PostgreSQL claim/lease/fencing, pokračovanie po decline/expiry, persistentné ETA limity a ADMIN takeover | Implementované default-off; [orchestration](automatic-dispatch-orchestration.md), [evidencia](automatic-dispatch-ad03-evidence/README.md). Verejný/mobile pilot má samostatné gates |

Identity vlastní účty, živé role/session a revokáciu. Drivers vlastní GPS, approval, ONLINE a administratívne priradenie. Vehicles vlastní kategóriu/approval/active. Fleet vlastní spoločný operačný kontext. Bookings vlastní SEARCHING, pickup, search deadline a lifecycle. Dispatch vlastní prijaté rezervácie kapacity, ponuky, pair idempotenciu a orchestrace. Pricing vlastní tarifu a cenu; jeho customer quote nie je pickup ETA use case.

## Audit súčasnej architektúry

Audit zahŕňal IdentityAccountAccess, DriverController/Service/View, DispatchCandidateSnapshot, DriverDispatchDiscovery, DispatchCandidateReadRepository, DispatchDiscoveryRepository, FleetPolicy, DispatchService/Policy, reconciliation/expiry workers, RoutingProvider, GoogleRoutesRoutingProvider/Settings, OsrmRoutingProvider/Settings, runtime grants, V1–V23, I12–I19 dokumentáciu/testy a web driver/AuthSession/read/recovery hooks.

Existujúci owning-module eligible SQL už kontroluje ACTIVE verified účet + DRIVER rolu, APPROVED/ONLINE driver, aktuálny vehicle assignment, APPROVED/active vozidlo správnej kategórie a nezávislosť alebo zhodnú aktívnu Fleet. Dispatch pridáva neprítomnosť ACTIVE rezervácie pre vodiča aj vozidlo. AD01 túto kompozíciu zdieľa, nevytvára paralelný algoritmus eligibility. `DriverView`, ADMIN queue/candidate/receipt ani customer DTO nedostali GPS.

PostgreSQL/Testcontainers runtime používa `postgres:17.11-alpine`; PostGIS nie je nakonfigurovaný. Nový integračný test overuje jeho neprítomnosť na skutočnom disposable serveri. Pre uloženie aktuálneho bodu a bounded discovery nie je potrebný. AD02 musí pred zmenou obrazu, extension alebo spatial indexov zmerať skutočnú populáciu a query plan; AD01 takú závislosť nepridáva.

`RoutingProvider.route(RouteRequest)` dnes vracia verified customer route vrátane geography/coverage a metrík pre quote; QuoteService navyše zahŕňa customer permission, tarifu, VAT, minimálnu cenu, quote TTL, ownership a booking snapshot. AD02 nesmie vytvárať zákaznícke quotes na meranie vodič → pickup. Adaptéry už majú timeout, concurrency, request budget, response-size a endpoint/allowlist pravidlá. Možno po audite zdieľať bezpečný HTTP transport/validáciu, nie bezmyšlienkovite volať fare use case alebo obísť provider budget.

## AD01 interný kontrakt pre AD02

`MatchableDriverLocations.page(category, afterDriverId, limit)` je interná Spring application služba. Limit je 1–100 a UUID keyset slúži iba na stabilnú enumeráciu, **nie ranking ani výber najbližších K**. Jedna RR SQL projekcia skladá existujúcu operational/capacity relation s Drivers-owned čerstvou GPS relation; po query znovu odstráni body, ktoré medzičasom expirovali. Výstup obsahuje driverId/vehicleId/category/fleetId, bod, accuracy a observedAt/receivedAt; jeho toString je redigovaný. Nemá HTTP controller.

Výsledok je snapshot, nikdy authorization budúceho offer. AD02 musí geograficky prefiltrovať **celý oprávnený vzťah pred top K**, nie zobrať prvých K UUID a až potom merať vzdialenosť. Budúci command musí opäť pod lockmi dokázať GPS, identitu, Fleet, assignment, kapacitu, booking a search deadline.

## AD02 realizácia a spresnenia pôvodného ADR

Aktualizácia 27. 10. 2026: [pickup ETA](automatic-dispatch-eta.md), [hardened SYSTEM create](automatic-dispatch-system-offer.md), [izolovaný dôkaz/runbook](automatic-dispatch-ad02-evidence/README.md). Historický návrh nižšie ostáva ako kontext rozhodnutí; aktuálny kód a tieto dokumenty sú autoritou realizácie.

- `AutomaticDispatchEvaluation.evaluate(bookingId)` je jediná explicitná application operácia, bez HTTP triggera a background matching workerov. Bookings poskytuje minimálny immutable `DispatchPickup`.
- `GeographicDriverDiscovery` volá geo SQL z Dispatch repository nad celou zdieľanou eligible/capacity/GPS relation pred top K. Zahrnie accuracy envelope a znovu overí freshness po SQL. Žiadna UUID stránka pred geografickým filtrovaním; bez PostGIS/novej migrácie po syntetickom benchmarku.
- `DriverPickupEtaProvider` má samostatný Google Route Matrix REST adapter s TRAFFIC_AWARE defaultom, explicitnými partial/error výsledkami, bounded parserom/timeoutmi/retry a circuit breakerom. Žiadne Pricing quote ani Haversine fallback.
- `createAutomaticOffer` reuse existujúce jadro, odmieta obsadenú kapacitu a pod kompatibilnými lockmi stabilizuje presnú GPS/assignment/pickup identitu. SYSTEM audit, permanent-pair replay a OFFERED bez rezervácie ostávajú existujúcimi kontraktmi.
- Pôvodné AD02 rozpočty sú **per-process**. Shared `GoogleCallBudget` cez Pricing application boundary chráni HTTP calls a rezervu Pricingu; Matrix má vlastný element budget. AD03 pridáva persistentné účtovanie spravovaných ETA attempts medzi JVM a reštartmi. Celá Google project quota vrátane Pricingu stále vyžaduje externé caps. ETA cache sa nepridáva.
- AD01 je GPS základ a AD02 poskytuje hardened ETA/create. AD03 implementuje default-off sekvenčné workflow; presné gates určujú samostatné evidencie. Produkčné zapnutie a mobilný pilot vyžadujú ďalšie schválenia.

## Pôvodný ADR: DriverPickupEtaProvider

Nasledujúci podpis bol návrh v AD01; presný implementovaný kontrakt je v `DriverPickupEtaProvider` a dokumentácii AD02:

```java
interface DriverPickupEtaProvider {
    EtaBatch estimate(Pickup pickup, List<LocationSnapshot> candidates, Instant deadline);
}
```

Input Pickup vznikne iba z serverového SEARCHING booking snapshotu, nie z voľného client hintu. LocationSnapshot nesie driver/vehicle/assignment identitu, presné body, accuracy, observedAt/receivedAt a GPS expiry. Provider dostane iba minimum na trasu osobného vozidla k pickup. Žiadny customer kontakt, fare quote ani obchodný status. Batch je najviac 20 kandidátov a má povinný deadline.

Každý výsledok sa koreluje driverId, vehicleId a pôvodným GPS snapshotom. Nesie reálne durationSeconds/distanceMeters, provider, computedAt/validUntil alebo konečný stav UNAVAILABLE/NO_ROUTE/TIMEOUT/BUDGET_EXHAUSTED. Metiky musia byť konečné, nezáporné a s providerovým dôkazom; akceptovať nulovú trasu iba pri explicitnom provider potvrdení zhodného routovateľného bodu. Chýbajúca GPS ani neznáma hodnota nie sú nula. Chybný/malformed/partial výsledok sa nesmie zmeniť na úspech.

ETA platí najviac do min(GPS expiry, computedAt + 5 s, booking search deadline). Volanie je mimo DB transakcií/lockov, obdobne ako dnešný routing mimo Quote transaction. Realizácia má samostatný adapter pre Google Route Matrix podľa overených provider kontraktov a licencie; AD01 nezavádza nový externý request.

### Prefilter, budget a ranking

Počiatočný návrh AD02: najviac K=20, geografický radius 5 km; ďalší explicitne bounded pokus 10/20 km iba v schválenej coverage. Bbox a haversine sú lacný geografický prefilter, nie odhad cestného času. Presný radius, K a indexovanie sa overia meraním na syntetickej aj pilotnej populácii. Bez POSTGIS možno začať bezpečným PostgreSQL matematickým prefilterom; pri raste zvážiť kompatibilný runtime PostGIS samostatnou migráciou/benchmarkom.

Počiatočný rozpočet: najviac 20 ETA elementov na round, tri roundy na booking a 60 elementov celkovo; globálne najviac 120 elementov/min a dve paralelné provider požiadavky. Limituje sa počet HTTP calls aj matrix elementov, nie iba počet batchov. Tieto hodnoty sú návrhové, nie providerový limit alebo produkčné SLA. Konkrétny budget musí rešpektovať spoločnú kvótu projektu a vyhradiť kapacitu zákazníckemu pricingu. Nepoužiť oddelené počítadlá tak, aby obchádzali spoločnú Google kvótu. HTTP timeout: connect ≤500 ms, response ≤2,5 s, round deadline ≤4 s; maximálne jeden read retry len pri zostávajúcom deadline a budgete.

Rank iba validné cestné ETA: durationSeconds ASC, road distance ASC, observedAt DESC, UUID ASC ako posledný deterministický tie-break. UUID nie je vzdialenosť ani preferencia vodiča. Nesľubovať ETA z priamej vzdialenosti, priemerného km/h, nulovej default hodnoty alebo náhodného poradia.

Cache je v prvom AD02 reze voliteľná; bez meraného prínosu ju vynechať. Bezpečný návrh je pamäťová TTL ≤2 s, presný GPS snapshot a pickup/routing options + departure-time bucket v kľúči, anonymizovaný kľúč a validUntil nikdy za GPS expiry. Nové observedAt, pohyb, zmena vozidla, options alebo booking deadline cache zneplatnia. Žiadna dlhodobá per-driver GPS cache/história či súradnice v telemetry. Hrubé grid zaokrúhlenie sa nesmie použiť bez preukázanej chyby ETA.

Circuit breaker návrh: pri aspoň piatich vzorkách a ≥50 % transport/provider zlyhaní v 30 s okne otvoriť na 30 s; half-open dovolí jediný budgetovaný probe. Pri outage/budget exhaustion bez validného ETA zostať SEARCHING, vykonať bounded backoff alebo explicitný I16 fallback operátora. Žiadna tichá náhrada vzdušnej vzdialenosti za ETA. Metriky nesú počty/latenciu/provider outcome, nie GPS, kontakty, credentials alebo provider raw response.

## ADR: hardened SYSTEM create pre AD02

Audit potvrdil konkrétny rozdiel: `DispatchService.offer(bookingId,driverId)` volá trusted create s `administrator=null`. Kontrola `repository.occupied(driverId,vehicleId)` v create vetve je podmienená ADMIN actorom. Trusted SYSTEM preto môže vytvoriť fyzické OFFERED pre obsadenú kapacitu, ktoré následný effective read označí ako neactionable. Vytvorenie nie je assignment ani rezervácia. Existujúci reconciliation worker iba zatvára/revaliduje ponuky; nehľadá vodičov ani automaticky nevytvára ponuky. AD01 túto historickú trusted semantiku nemení.

AD02 potrebuje samostatný hardened SYSTEM command s rovnakým capacity denial ako ADMIN create, bez falošného ADMIN účtu. Musí rešpektovať Fleet context → zoradené distinct Accounts → Booking → Driver → Vehicle → Offer/Reservation poradie dnešných writerov. GPS update používa iba kompatibilný Account → Driver → Location suffix. ETA HTTP request nesmie držať tieto locky.

Command znovu overí živú driver rolu, approval/ONLINE, Fleet, aktuálny vehicle/assignment/category, voľnú driver aj vehicle kapacitu, čerstvý GPS a jeho zhodu s ETA snapshotom, SEARCHING a deadline aj po čakaní na locky. GPS row treba stabilizovať za Driver lockom voči retention delete a overiť čas tesne pred insertom. Zmena snapshotu znamená nový ETA round alebo odmietnutie, nie použitie starého odhadu. Capacity/Identity/Fleet/Booking writers zostávajú autoritou.

Audit je SYSTEM/OFFER_CREATED, nikdy falošný ADMIN actor. OFFERED nevytvára rezerváciu; až explicitný ACCEPT atómovo vytvorí jedinú ACTIVE rezerváciu a ASSIGN audit. Zachová sa trvalá unikátna dvojica bookingId/driverId. Opakovaný command vráti pôvodný receipt; po DECLINED/EXPIRED/REVOKED sa nesmie prepísať táto ponuka alebo obísť unique pair. Ďalšie roundy preskočia už oslovených vodičov. Súbeh workerov, response loss, obsadenie kapacity medzi ETA a create, deadline a revokácia pod lock wait musia mať nové regresné dôkazy.

## AD03 a pilot

AD03 koordinuje jednu sekvenčnú aktívnu ponuku na booking, pokračovanie pri decline/expiry/eligibility loss a bounded retry do search deadline. Používa PostgreSQL claimy/lease/fencing medzi procesmi, atomický offer/workflow commit, revalidáciu pri každom command a deterministické retry poradie. [Orchestration](automatic-dispatch-orchestration.md) a [operations](automatic-dispatch-operations.md) opisujú presný kontrakt. I17 ostáva explicitný driver accept/decline; doručovanie na pozadí a notifikácie potrebujú samostatný kontrakt. Žiadna offline mutation queue alebo autoaccept.

Pred produkčným pilotom sú samostatné gates: fyzický GPS smoke na zabezpečenom mobile vrátane permission denial/accuracy/clock drift, schválený provider a kvóty, privacy/retention prevádzka, observability bez PII, load/fairness a operátorský outage postup. AD01 nie je dôkazom fyzickej GPS presnosti ani garantovaného príjmu na pozadí.
