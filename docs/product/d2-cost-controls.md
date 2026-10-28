# D2 — kvóty, maximálne objemy a cost ledger

Overené 28. 10. 2026. Žiadny schválený cloud účet/rozpočet, žiadna live spotreba v tejto práci.
[Ledger](d2-evidence/cost-ledger.csv) má plán a nevyplnenú skutočnú billed spotrebu;
nula vykonaných volaní sa nesmie zameniť za potvrdenú nulovú faktúru neexistujúceho účtu.

## Jednotky a rezervovaný strop

Prvý jednotlivý live interval, **zatiaľ neschválený**, má tieto konzervatívne maximá:

| Služba | Prvý smoke envelope | Jednotka/ovládanie |
|---|---:|---|
| Server Compute Routes | 1 quote = max1 call | TRAFFIC_UNAWARE, bez VIA v quote → typicky Essentials; retries0, Pricing RPM2 |
| Standalone Matrix | 1 call / 2 elements | 2 origins ×1 destination, TRAFFIC_AWARE → Pro |
| AD03 cez reálny Matrix adaptér | max2 calls / 4 elements | 2 evaluation attempts ×1 round ×2 kandidáti, retries0; druhý round po decline typicky1, strop4 |
| Matrix spolu | max3 calls / 6 elements | Oddelene sledovať HTTP calls a elementy, aj neúspešné/neurčité pokusy |
| Navigation | max2 route requests / 3 destinations | PICKUP a VIA+DROPOFF, bez explicitného reštartu; Navigation Request SKU |
| FCM | max2 sends | 2 offers ×1 device ×maxAttempts1; accepted a device-observed oddelene |
| SMTP verification | max3 send attempts | Jeden kontrolovaný challenge, pôvodný bounded 60 s retry; žiadne náhodné adresy |
| Web Maps/Places | 0 | `map-config.json enabled:false`; prípadný živý adresný smoke potrebuje ďalší budget |

Opakovanie FCM matice nie je obsiahnuté v jednom smoke. Navrhovaný osobitný envelope pre 8 behov je
max8 quotes, max16 AD03 calls/32 elements +2 standalone elements, max16 FCM sends, max24 SMTP attempts.
Navigation sa v ňom nereštartuje (samostatný limit3 destinations). Každý nový challenge, quote po expiry,
Android restart/nový štart guidance, ďalšia registrácia alebo manuálny retry vyžaduje nový počet a approval.
Tento plán nie je oprávnenie vykonať žiadny z nich. Viac registrovaných zariadení násobí FCM sends.

## Cena a nezávislé brzdy

Podľa aktuálneho [globálneho cenníka](https://developers.google.com/maps/billing-and-pricing/pricing)
je prvý platený tier Routes Essentials 5 USD/1000 requests, Matrix Pro 10 USD/1000 elements
a Navigation Request 25 USD/1000 destinations. Orientačná **hrubá rezerva bez free allowance** pre prvý
envelope: `1×0.005 + 6×0.010 + 3×0.025 = 0.140 USD`. Nie je to ponuka ani faktúra; potvrdiť SKU,
zmluvu, menu/daň a aktuálne ceny pred každým live oknom. Neodvodzovať súhlas z free tieru.
[Routes jednotky](https://developers.google.com/maps/documentation/routes/usage-and-billing),
[Navigation billing](https://developers.google.com/maps/documentation/navigation/android-sdk/pricing).

Project quota musí owner nastaviť **pred** volaním: dostupné Routes requests/min a Matrix elements/min,
Navigation queries/daily controls podľa Console, s rezervou pre iné kľúče/klientov. Zapísať skutočne dostupnú
quota metriku/jednotku/hodnotu; nevymýšľať univerzálny daily destination cap, ktorý projekt neposkytuje.
Pri nedostupnom tvrdom dennom cape sa spoliehať na malý izolovaný cohort, runtime budget, krátke test
okno a manuálny STOP/revoke. Žiadna kombinácia klientskych counterov negarantuje úplný finančný cap.

Billing budget/alerts nastaviť pre staging projekt na ownerom schválenú sumu s upozorneniami pred
vyčerpaním rezervy. **Alerts-only budget nie je tvrdý spending cap** a môže meškať.
[Oficiálny budget kontrakt](https://docs.cloud.google.com/billing/docs/how-to/budgets) opisuje aj samostatné
spend-cap možnosti pre podporované služby; nesmie sa predpokladať ich dostupnosť pre Maps SKU.
Alert, API quota a aplikačný limiter sa schvaľujú a overujú oddelene.

AD03 V25 uchováva `eta_rounds/eta_requests/eta_elements` v `automatic_dispatch_state` a distribuované
sliding sloty v `automatic_dispatch_quota_slot`. Nepoužívať neexistujúcu budget tabuľku ani ručný reset
counterov. `taxido.google.*` je iba shared JVM **HTTP** guard4/min s Pricing reserve2; Matrix má navyše
element limiter4/min. Viac procesov/iných klientov stále potrebuje Google project quotas.
Nový preflight odmieta zvýšenie reviewovaného env envelope, ale sám nepočítá runtime globálnu faktúru.

FCM je podľa [Firebase pricing](https://firebase.google.com/pricing) no-cost produkt; compute, storage,
identity, observability a egress môžu stáť peniaze zvlášť. Neoznačiť celý Firebase projekt za bezplatný.
SMTP/VPS/PostgreSQL/doména/backup/monitoring zostávajú `QUOTE_REQUIRED`, bez vymyslenej mesačnej ceny.

## Záznam po skončení

Do CSV doplniť UTC začiatok/koniec, bezpečný project pseudonym, konkrétne SKU/ID, request count a jednotku,
quota metric/hodnotu, budget menu/sumu, schválené maximum a approver reference. Skutočné requests/elements
čítať z provider usage a serverových agregátov; billed usage/cenu až po Console/export reconciliation.
`PROVIDER_ACCEPTED` a `DEVICE_OBSERVED` majú vlastné stĺpce, nie dve fakturované správy.
Nikdy GPS, kontakty, account/booking UUID ani FID. Export môže meškať: do potvrdenia `PENDING_EXPORT`.
Nezverejňovať billing account ID alebo privátne ceny bez owner súhlasu.

[Issue #14](https://github.com/jelgorn/TAXIDO/issues/14) Google vs Mapbox Navigation SDK v3 zostáva otvorené.
D2 dodáva jednotky a budúce merania, nemení provider a nepredstiera hotový mesačný TCO.
