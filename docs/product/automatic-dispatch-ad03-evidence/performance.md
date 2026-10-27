# AD03 — meraná syntetická záťaž

27. 10. 2026, Docker Desktop Linux na zdieľanom Windows hoste, JDK 21/Maven runner, PostgreSQL 17.11-alpine. Zdroj: `AutomaticDispatchLoadBenchmark`, [reprodukčný script](benchmark.sh), [surové sanitizované výsledky a plán](benchmark-results.json). Žiadne platené Google ani produkčný SMTP.

Všetky tri workloady vytvorili skutočných **10, 100 a 1 000 bookings cez quote + CASH HTTP**, bez vkladania business záznamov SQL. Dva schválené syntetické driver/vehicle profily vznikli HTTP. Pre 10 boli ONLINE s čerstvou GPS a presným Matrix localhost stubom; 100/1 000 sú zámerný no-driver/outage-fairness workload s oboma OFFLINE. Nejde o test 1 000 súčasných vodičov alebo 1 000 úspešných ponúk.

Parent JVM obsluhuje API, dva samostatné child JVM majú produkčný scheduler (celkovo tri Spring procesy). Pred spustením schedulerov sa meria každý skutočný DB claim z parenta a uvoľní sa cez finish; ide o nezaťaženú claim latenciu, nie sampled worker request latency. Parent drží krátkodobú testovú Booking lock barrier počas štartu oboch peerov. Obaja scheduleri sú pripravení pred uvoľnením bariéry; SKIP LOCKED im neblokuje štart. Evaluation limit je 2 a response window 30s; fixture nemení produkčné defaulty. Pricing stub má schválené konfiguračné maximum 600/min a pri generovaní 1 000 sa po 500 quotes čaká 60s, aby generátor neobchádzal ochranu. ETA cap zostáva pôvodný.

| Skutočné bookings | Claim p50 / p95 ms | Čas po vytvorení vstupov vrátane dvoch JVM štartov | Evaluation min/max | Ponuky | ETA requesty / elements | Duplicity / deadlocks |
|---|---:|---:|---:|---:|---:|---:|
| 10 ONLINE | 13,40 / 14,71 | 20,52 s | 1 / 1 | 10 | 10 / 20 | 0 / 0 |
| 100 bez vodiča | 11,57 / 18,80 | 31,05 s | 2 / 2 | 0 | 0 / 0 | 0 / 0 |
| 1 000 bez vodiča | 10,51 / 17,04 | 99,77 s | 2 / 2 | 0 | 0 / 0 | 0 / 0 |

Pri 10 je od Booking createdAt po offer priemer 20 532,33 ms, p95 20 670,25 ms; úmyselne zahŕňa čakanie na štart oboch JVM a bariéru. Pri 100/1 000 sa first-offer latencia **nemeria**, pretože žiadny vhodný vodič neexistuje. Stub zaznamenal 10 HTTP attempts pri konštantnom HTTP 200 a Micrometer oboch JVM spolu 20 úspešných element results, bez failure výsledku. Pri no-driver vetve je počet HTTP calls nula a failure percento nedefinované. Raw providerFailureResults sú terminálne provider výsledky (nie počet všetkých individuálnych retry HTTP failures). Samostatný browser outage scenár má kontrolovaný HTTP 503, nie tento load dataset.

Scheduler process CPU vrátane JVM startup bolo spolu 47 490 / 59 280 / 79 680 ms. DB activity sa vzorkovala každých 100ms: 181 / 271 / 886 vzoriek, žiadny pozorovaný Lock wait sample; rýchlejšie contention udalosti tým nie sú vylúčené. PostgreSQL deadlocks=0 v každej izolovanej DB. CPU samotného PostgreSQL sa samostatne nemeralo; raw výsledok uvádza maximálny počet active sessions (1/1/2) ako hrubú vzorkovanú DB load diagnostiku. Host súbežne vykonával regresné gates, preto čísla nie sú kapacitný limit ani nezávislý hardware benchmark.

V okamihu snapshotu bolo 10/100/1 000 bookings stále SEARCHING, čo je správne bez ACCEPT. AUTO backlog bol 10/92/998: väčšina no-driver workflow dokončila druhý pokus a čakala na ďalšie obslúženie konkrétneho workflow s ATTEMPTS_EXHAUSTED. Snapshot nepredstiera úplne vyprázdnený queue. Každá objednávka dostala presne požadovaný počet evaluation; žiadna nebola ignorovaná. Namerané minimum=maximum neposkytuje dôkaz dlhodobej fairness pri zmiešaných príchodoch a reálnom mobilnom správaní; tento pilotný gate zostáva potrebný.

Dataset navyše obsahuje samostatný EXPLAIN ANALYZE/BUFFERS query-ordering experiment s 100 uloženými bookings × 10 logickými opakovaniami a LIMIT 100. Je výslovne označený ako syntetický plánový experiment; nenahrádza skutočný 1 000-booking HTTP workload uvedený vyššie. Bez fiktívneho before/after indexového zlepšenia. Skutočný geografický top-K/discovery benchmark s väčšou driver populáciou zostáva v AD02 a jeho integračnej regresii.
