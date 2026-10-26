# I14 — verifikačná evidencia

Dátum: 2026-10-26. Základ: `dev` / `6721fc9`.

## Overenie

Cielený beh: **BUILD SUCCESS**, **647 testov**, 0 failures/errors/skipped.
[Úplný zoznam 11 cielených sád](targeted-tests.txt); nová ADMIN sada má **80 scenárov**.
Úplný `sh mvnw -B -ntp verify`: **BUILD SUCCESS**, **1682 testov**, 0 failures/errors/skipped,
čas **14:51 min**; Spring Boot **4.1.2 repackage SUCCESS**.
[42 sád a SHA-256 JAR](verification.txt). Nová ADMIN sada znovu prešla všetkých 80 scenárov.
Packaged JAR obsahuje ADMIN controller a V23; testovací response gate v produkčnom JAR nie je.
Plné ignored logy/Surefire reporty/JAR: `backend/target/i14-linux-verify*`.
Otvorené implementačné blokery nie sú známe; I16/I17 UI a plný I19 gate zostávajú mimo tejto etapy.
Linux Maven/Temurin 21, Docker socket, host override a anonymný Linux target volume;
žiadne skip flags, GitHub Actions, pracovná DB alebo platený provider.

Cielená sada: `AdminDispatchOfferIntegrationTest`, `AdminDispatchReadIntegrationTest`,
`DispatchOffersIntegrationTest`, `DispatchAcceptanceIntegrationTest`, `DriverOnboardingIntegrationTest`,
`DriverArrivalIntegrationTest`, `BookingCreationIntegrationTest`, `BookingStateIntegrationTest`,
`FleetIntegrationTest`, `ModuleBoundaryTest`, `HistoricalClosureIntegrityIntegrationTest`.

## HTTP a concurrency dôkazy

Nová samostatná sada má vlastný disposable PostgreSQL, syntetické identity/sessions a lokálny OSRM stub.
Produktové create aj accept sú skutočné HTTP operácie, bez trusted offer bridge.
Response-loss filter existuje iba v test konfigurácii a zadrží iba odpoveď po dokončení transakcie;
nezamyká ani nenahrádza business logiku, authentication alebo audit.

- Duplicitný súbežný POST: 201 + 200, jedna ponuka a jeden ADMIN creation audit.
- Dvaja vodiči: dve ponuky, nula rezervácií pred accept; konkurenčný accept vytvorí jedinú rezerváciu.
- Create proti CUSTOMER cancel a worker expire, I12 OFFLINE, driver/vehicle suspend,
  assignment end a Fleet deactivation: odmietnutie alebo následne neakčná ponuka; žiadna rezervácia.
- Create proti DRIVER accept: jedna rezervácia a ASSIGNED; konkurenčná ponuka odmietnutá alebo REVOKED.
- Skutočný lock wait pozorovaný cez `pg_blocking_pids`: revokácia ADMIN roly/session,
  deadline a OFFLINE počas čakania, osobitne role/deadline po Vehicle wait.
- Replay po Vehicle wait obnoví eligibility bez nového INSERT/auditu.
- Skutočný päťsekundový lock timeout: bezpečné 503 a žiadny offer/audit.
- Strata odpovede: commit viditeľný druhému spojeniu, reálny HttpClient timeout, následný 200 retry
  s pôvodným UUID/TTL a jediným creation auditom, bez rezervácie.

## Migrácia

V23 pridáva iba nullable ADMIN actor FK a rozšírenie existujúceho auditného CHECK.
Žiadny nový grant, index, backfill alebo zmena V1–V22. Clean schéma aj V22 upgrade so
SYSTEM creation, DRIVER decline a SYSTEM expiry/revoke históriou sú súčasťou novej sady.
Existujúce latest-schema assertions sa posunuli na V23; pevné historické targety sa nemenia.
Historický porovnávací helper ignoruje iba nový NULL stĺpec offer auditu; všetky pôvodné hodnoty
aj neželaný non-null backfill by sa naďalej odlišovali. Pôvodné testy sa neodstraňujú.

[Presný API kontrakt, retry politika a obmedzenia](../admin-dispatch-offer-command.md).

[80 jednotlivých ADMIN scenárov](command-scenarios.txt), [HTTP create/accept E2E](http-e2e.txt),
[timeout po commite](response-loss.txt), [nezmenená V1–V22 história](migration-history.txt).

[Úplný zoznam zmenených súborov](changed-files.md).
