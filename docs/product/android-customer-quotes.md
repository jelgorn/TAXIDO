# I24 — serverové cenové ponuky

Jediná autorita je existujúci Spring `QuoteController`/`QuoteService`/`PriceCalculator`.
Map SDK poskytuje podklad, Places poskytuje miesto, Spring Pricing poskytuje cenu.
Žiadny nový pricing engine, endpoint, migrácia alebo klientská výsledná cena.

```json
{"pickup":{"latitude":48.1,"longitude":17.1},"dropoff":{"latitude":48.2,"longitude":17.2},"stops":[],"serviceType":"TAXI","vehicleCategory":"ECONOMY"}
```

Ide o syntetický príklad formátu, nie schválenú produkčnú trasu.
`POST /api/v1/quotes` očakáva201. `GET /api/v1/quotes/{UUID}` očakáva200 a obnovuje iba známe ID.
Oba používajú jediný Customer bearer cez I23 AuthRepository, bez cookies/CSRF, no-store headers
a bez OkHttp cache. Server coverage/routing/tarifa/DPH/TTL/immutable snapshot zostávajú nezmenené.

## Parser a korelácia

`QuoteJson` validuje presné UUID quoteId a ownerAccountId, route.request pickup/dropoff a celé
usporiadané stops, TAXI/category/EUR aj tariff currency/ID/algorithm. VerifiedRoute vzdialenosť
(0–10000000 m], čas (0–604800 s], najviac3 desatinné miesta, region/municipality/provider syntax.
BigDecimal parsuje JSON čísla bez Double; sumy sú nezáporné, gross kladný, max2 desatinné miesta,
net+vat=gross, VAT0–100 so serverovými4 desatinnými miestami a zhodné tariff VAT. Money limity
zodpovedajú V9 numeric(18,2), sadzba numeric(12,4). Breakdown položky majú overené typy/precision,
outsideRateApplied je boolean. Timestamps sú Instant, expiry>created, TTL≤1 deň, created najviac
60 s v budúcnosti pre toleranciu hodín. Expired snapshot sa môže načítať, ale nikdy sa nezobrazí
ako platná autoritatívna cena. GET musí vrátiť aj pôvodne požadované quoteId.

Parser nekalkuluje tarifu ani konečnú sumu; kontrola súčtu je iba invariant serverového DTO.
Formátovanie km/min/€ je prezentačné. ETA je čas jazdy, nie príchod vodiča.

## Lifecycle a bezpečnosť

Jeden POST v aktuálnom flow po explicitnom **Potvrdiť výpočet ceny**. Recomposition, zmena mapy,
návrat na foreground ani expirácia POST nespustia. Draft revision + request generation + accountId
+ auth epoch chránia response; edit zruší call a pôvodnú ponuku. Logout/account switch zruší staré
HTTP calls cez existujúci transport a vymaže trasu. Žiadne quote/PII saved state alebo persistence.

Transport má retryOnConnectionFailure=false a one-shot mutation body aj proti503 Retry-After:0.
401 môže obnoviť session, **POST sa nereplayuje**. Iba GET má jeden bezpečný replay pri rovnakej
serverovo overenej identite. Pri strate POST odpovede nepoznáme ID, ukážeme neistý výsledok a
neposielame druhý POST automaticky. Používateľ môže vedome vyžiadať novú ponuku. Pri známom ID
je dostupné **Overiť existujúcu ponuku** cez GET. Ak GET zlyhá, zostane iba neautoritatívne ID
pre **Obnoviť známu ponuku**, viazané na ten istý draft/epoch; stará cena sa skryje.
Expirácia odstráni platnú reference a skryje cenu;
timer nevykonáva žiadne business requesty. Cudzí účet/echo/category/protocol nevytvorí cenový fallback.

I23 64KiB limit, TLS, no redirects/authenticator/logging, epoch enqueue boundary a Keystore isolation
ostávajú. API allowlist obsahuje iba Customer profil a quotes; `/bookings` je explicitne odmietnuté.
Error boundary prenáša iba overené machine codes, nikdy raw server text či adresy v logoch.

## Chyby a obnova

Rozlíšené: ROUTE_NOT_FOUND, ROUTING_OUTSIDE_COVERAGE, ROUTING_TIMEOUT, upstream quota,
ROUTING_RATE_LIMITED/BUSY, ROUTING_UNAVAILABLE/INVALID/UPSTREAM_ERROR, TARIFF_UNAVAILABLE,
PRICE_UNAVAILABLE, INVALID_REQUEST, QUOTE_EXPIRED/NOT_FOUND a HTTP401/403/429/503/network/protocol.
Pri chybe nikdy0 €, fake km ani fake čas. Oprava bodov zachová ostatné body; ďalší POST vždy
vyžaduje nové vedomé potvrdenie. Žiadne automatické objednanie. I25 pridá booking až nad platnou
serverovou ponukou a vlastným idempotency/recovery kontraktom.

[Skutočný Android/Spring/PostgreSQL gate a výsledky](android-customer-route-evidence/README.md).
Live Google Routes je samostatná brána; lokálny GoogleRoutesMock preukazuje Spring Pricing,
SQL uloženie a Android kontrakt, nie cestu vypočítanú živým Google.
