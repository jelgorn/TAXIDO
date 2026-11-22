# AD03 — prevádzka a bezpečný rollout

Worker je predvolene vypnutý. Toto je runbook pre kontrolovaný interný pilot, nie potvrdenie verejnej produkčnej pripravenosti. Implementáciu opisuje [orchestration](automatic-dispatch-orchestration.md), výsledky [evidencia](automatic-dispatch-ad03-evidence/README.md).

## Nastavenia

Prefix `taxido.dispatch.automatic.`; všetky duration majú milisekundovú presnosť.

| Nastavenie | Default | Povolené rozpätie |
|---|---|---|
| worker-enabled | false | explicitné true |
| poll-delay | PT2S | 100 ms–30 s |
| max-bookings-per-batch | 20 | 1–100 |
| max-concurrent-evaluations | 2 | 1–4 na JVM |
| lease-duration | PT30S | 2–120 s; viac než round-deadline |
| retry-backoff-min | PT2S | 100 ms–30 s |
| retry-backoff-max | PT1M | min–5 min |
| max-booking-attempts | 12 | 1–100 |
| response-window | PT20S | 1–120 s; najviac offer TTL |
| max-search-age | PT15M | response window–1 deň od workflow enrollment |

Provider AD02 limity a secrets ostávajú podľa [ETA](automatic-dispatch-eta.md). Worker fail-fast vyžaduje automatic.enabled=true, provider GOOGLE, zapnuté offers, BookingSearchPolicy, BookingExpirationWorker aj DispatchReconciliationWorker. Search timeout musí pokryť response window + ETA round; GPS freshness aj lease musia byť dlhšie než round. V25 storage musí existovať. Neplatné kombinácie a chýbajúci restricted provider configuration zlyhajú pri štarte.

## Rollout

1. Pri vypnutých workeroch aplikovať aditívnu V25 existujúcim migration účtom. Overiť V1–V24 checksum a runtime least privilege. Runtime nemá DDL/DELETE ani table-wide UPDATE na nových tabuľkách; audit je append-only.
2. Nastaviť externé Google project caps pre správne jednotky a skontrolovať Pricing rezervu pri plánovanom počte JVM. Persistentné ETA limity nenahrádzajú Pricing/project quota koordináciu.
3. Overiť server key restrictions, povolené API a IP, schválenú coverage, secrets mimo Git/logov. Žiadne frontend API key pre server Matrix.
4. Nasadiť všetky uzly s worker-enabled=false. Overiť V25, zdravie DB/provider konfigurácie, Bookings expiration a offer reconciliation. Samostatný shadow matcher sa nepridáva.
5. V izolovanom prostredí/pilotnej populácii zapnúť jeden worker s konzervatívnymi limitmi. Overiť first offer, explicitný decline/accept, timeout a pending recovery. Hodnoty poll/response/search schváliť podľa reálneho času reakcie vodiča.
6. Zapnúť druhý uzol proti rovnakej PostgreSQL. Sledovať skipped claims, lease takeovers, limity, čakajúce objednávky a business invarianty. Nenavyšovať cloud quota iba kvôli scale-out.
7. Zopakovať fault injection: pád po claime, po budget reservation, pred commitom a po committed offer, oneskorený starý owner, provider outage, DB lock timeout a ADMIN takeover. Nevykonávať deštruktívne fault testy nad zákazníckymi jazdami.
8. Až po fyzickom GPS smoke, živom Google/coverage/kvótovom overení a rozhodnutí o doručovaní povoliť explicitný interný pilot. Zaznamenať schválenia a merané limity.
9. Pri rollbacku vypnúť worker-enabled na všetkých uzloch a riadne ich reštartovať/zastaviť. Na definitívne zastavenie nových automatických offerov vypnúť aj automatic.enabled na všetkých uzloch; samotná zmena environment bez reštartu nemení bežiaci proces. Počkať na bounded in-flight evaluation/lease a overiť stav. Offers/reconciliation/expiration ponechať pre existujúce ponuky a booking timeout. DRIVER lifecycle a prijaté jazdy neanulovať. V25 ostáva aplikovaná; nerobiť down migration ani mazať workflow/audit. Starý AD02 binárny kód nenasadzovať ako aktivovaný automatic evaluator proti managed workflow.

## Metriky a diagnostika

`taxido.dispatch.orchestration{outcome=...}` má bounded výsledky SCANNED, CLAIM_ACQUIRED/SKIPPED, LEASE_TAKEOVER, FENCED, EVALUATION_STARTED, evaluation status, RETRY, BUDGET_RESERVED/EXHAUSTED, OFFER_EXPIRED/REVOKED, DRIVER_DECLINED, ACCEPTED, ATTEMPTS_EXHAUSTED, BOOKING_TERMINAL/SEARCH_TIMEOUT, WORKER_ERROR a SCAN_UNAVAILABLE. Presné enum evaluation výsledky sú v AutomaticDispatchEvaluation. `taxido.dispatch.system.offers` meria CREATED/REPLAY/STALE/CONFLICT. `taxido.dispatch.orchestration.backlog` meria AUTO workflow; `first_offer_wait` a `accepted_wait` merajú časy od Booking createdAt. Telemetria môže pri rollbacku konzervatívne zaznamenať pokus; authoritative počty sú DB/audit, nie counter.

Labely neobsahujú booking/driver UUID, GPS, pickup, kontakt ani provider payload. Prevádzkové chyby logujú iba sanitizovaný outcome. Bezpečnostný audit actorov je oddelený v DB. Súhrnné metriky jednej JVM nie sú automaticky agregátom všetkých uzlov.

Pri rastúcom backloge alebo ATTEMPTS_EXHAUSTED najprv rozlíšiť NO_DRIVER, nečerstvú GPS, provider/circuit/budget, lock timeout a search policy. Neobnovovať manuálne generácie/počítadlá. Tento read-only SQL odhalí aj SEARCHING objednávky, ktorých AUTO workflow už skončil bez ponuky:

```sql
SELECT b.status, s.mode, s.last_outcome, count(*)
FROM taxido.booking b
LEFT JOIN taxido.automatic_dispatch_state s ON s.booking_id=b.id
WHERE b.status='SEARCHING'
  AND NOT EXISTS (SELECT 1 FROM taxido.dispatch_offer o WHERE o.booking_id=b.id)
GROUP BY b.status,s.mode,s.last_outcome;

SELECT count(*) AS duplicate_pending_bookings
FROM (
  SELECT o.booking_id
  FROM taxido.dispatch_offer o
  JOIN taxido.automatic_dispatch_state s ON s.booking_id=o.booking_id
  WHERE s.mode='AUTO' AND o.status='OFFERED'
  GROUP BY o.booking_id HAVING count(*)>1
) d;

SELECT count(*) AS attempts, coalesce(sum(elements),0) AS matrix_elements
FROM taxido.automatic_dispatch_quota_slot
WHERE used_at>clock_timestamp()-interval '60 seconds';
```

SQL nevracia kontakty ani GPS. Pri fyzicky expirovanom OFFERED najprv overiť reconciliation a deadline; nepridávať konkurenčnú ponuku obchádzaním owning commandu. I16 explicitný takeover je povolený iba po vyriešení akčnej ponuky. Prijatá jazda patrí pôvodnému lifecycle/recovery procesu.
