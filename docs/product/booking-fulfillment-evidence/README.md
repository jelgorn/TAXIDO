# I15 — verifikačná evidencia

Dátum: 2026-10-26. Základ: `dev` / `5e64d00`.

Prvý úzky beh: **BUILD SUCCESS**, 44 testov, 0 failures/errors/skipped:
31 fulfillment scenárov a nezmenený ModuleBoundaryTest (13).
Následne pribudol priamy test application authorization (spolu 32 fulfillment scenárov).
Širšia požadovaná cielená regresia: **BUILD SUCCESS**, **612 testov**, 0 failures/errors/skipped,
čas **07:53 min**. [10 sád a ich výsledky](targeted-tests.txt).
Úplný `sh mvnw -B -ntp verify`: **BUILD SUCCESS**, **1714 testov**, 0 failures/errors/skipped,
čas **15:09 min**, Spring Boot **4.1.2 repackage SUCCESS**.
[43 sád a SHA-256 JAR](verification.txt). Fulfillment sada znovu prešla všetkých 32 scenárov.
JAR obsahuje nový controller a pôvodných 23 migrácií; test fixtures sa doň nebalia.
Plné ignored logy/Surefire reporty/JAR: `backend/target/i15-linux-verify*`.
Známe implementačné blokery nezostali; frontend I16/I17/I18 a obmedzenia in-flight snapshotu sú v kontrakte.

## Dôkazy

- Vlastný disposable PostgreSQL 17 Testcontainers, runtime `taxido_app`, syntetické identity/session
  infra fixtures a lokálny OSRM stub. Produktové create/accept/lifecycle kroky idú cez HTTP.
- Pre-accept assignment/contact 404; vlastník po accept identifikuje prijaté vozidlo,
  iba priradený schválený vodič dostane immutable Booking kontakt.
- Foreign a neexistujúci Booking majú identické 404 body. CUSTOMER/DRIVER/ADMIN hranice,
  cookie/Bearer, mixed credentials, revokované role/sessions a disabled účty.
- Customer profile edit nezmení snapshot kontaktu. OFFLINE + nové administratívne vozidlo B
  nezamení pôvodné prijaté vozidlo A. Suspendovaný vodič stráca kontakt bez release rezervácie.
- Fleet colleague/losing offer nedávajú prístup. Po release sa kontakt nedá získať zo starého
  accepted offer; po dokončení A a prijatí B endpoint vráti iba B.
- Porovnanie business JSON snapshotov pred/po GET potvrdzuje nulové mutácie Bookings, Customer,
  Drivers, Vehicles, Assignments, Offers, Reservations, Fleet a auditov.
- Pozastavené skutočné GET transakcie počas HTTP accept/complete/abort dokazujú konzistentný
  read-only REPEATABLE_READ snapshot (vrátane `SHOW transaction_isolation`). Fresh GET po terminal je 404.
- Exact minimal JSON fields a no-store sú overené; žiadny kontakt v OfferView/recovery DTO.
- Chýbajúci alebo nesúladný accepted/ASSIGN receipt je denied; owning-store výpadok vracia bezpečné 503.

## Schéma a kompatibilita

Žiadna nová migrácia, grant alebo index. Existujúce V10/V12/V13/V18/V19/V20/V23 invariants postačujú.
BookingView, BookingListItem, DriverBookingView, OfferView a AdminOfferReceipt ostávajú bez zmeny.
Historické migračné súbory a I12–I14 dôkazy sa neprepisujú.

[Kontrakt, status matica a obmedzenia pre frontend](../booking-fulfillment-details.md).

[32 fulfillment scenárov](fulfillment-scenarios.txt), [skutočný HTTP-only E2E](http-e2e.txt),
[nezmenené migrácie a existujúce DTO](compatibility.txt).

[Úplný zoznam zmenených súborov](changed-files.md).
