# AD02 — syntetický geografický benchmark

PostgreSQL 17.11-alpine, Flyway V1–V24, SELECT cez taxido_app, disposable Docker Desktop Linux engine. Jeden EXPLAIN ANALYZE po ANALYZE pri každej populácii; výsledky nie sú produkčné SLA ani štatistický percentile benchmark.

| Syntetickí vodiči | Top K | Execution ms | Planning ms | Sort memory KiB |
|---:|---:|---:|---:|---:|
| 100 | 20 | 0.738 | 11.571 | 27 |
| 1000 | 20 | 5.921 | 12.547 | 27 |
| 10000 | 20 | 49.523 | 11.374 | 27 |

Všetci syntetickí vodiči prechádzajú eligible/GPS filtrom, takže geografické poradie sa počíta nad celou populáciou pred LIMIT 20. Plán má Limit → Sort (top-N heapsort) → eligible joins. Použité indexy: driver_current_location_pkey, identity_account_pkey, identity_account_role_pkey. Malé/prázdne Fleet/reservation/offer/assignment relations môže planner oprávnene skenovať; netvrdíme, že každý existujúci partial index bol v tomto datasete použitý.

Sort memory je bounded top K workspace, nie celková pamäť PostgreSQL procesu. [Sanitizovaný EXPLAIN ANALYZE](geo-benchmark.json) obsahuje actual rows/loops, buffer hits/reads a peak memory dostupných hash operátorov. DB join/hash workspace rastie s populáciou; do JVM sa prenáša najviac 20 kandidátov. Žiadny PostGIS alebo nový index/migrácia. Bez nového indexu neexistuje before/after zlepšenie, ktoré by bolo možné pravdivo vykázať.

Reprodukcia: GeographicDriverDiscoveryIntegrationTest.reproducibleBenchmarkReportsActualPlansRowsMemoryAndLatency cez focused/verify runbook. Pri zaťažení nad meraných 10000 vodičov treba nové meranie vrátane distribúcie GPS, obsadenej kapacity, p95/p99, query concurrency a cold-cache behov; tento syntetický jednorazový plán ich nenahrádza.
