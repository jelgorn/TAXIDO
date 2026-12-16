# I19 — Kompletný Customer → Dispatch → Driver integračný gate

<a id="offline-ride-83a"></a>
## #83-A — Offline CARD tok po potvrdený CAPTURE

Spoločný backendový scenár spustí Spring `local,test` s overlayom [`google-routing-demo.properties`](../../backend/config/google-routing-demo.properties),
disposable PostgreSQL 17/PostGIS a Flyway V1–V64. Google Routes, Google Matrix a GoPay používajú skutočné adaptéry na loopback HTTP fixtures.
Profil `test` povoľuje účtovanie iba v syntetickom Google scope `taxido-test` a oba Google adaptéry používajú svoje explicitné isolated-test endpointy.
GoPay má syntetické admission pre jeden účet a jeden intent s limitom 1 000 centov na intent aj celé okno. Test-only transport smeruje všetky jeho požiadavky na loopback a z produkčnej konfigurácie preberá V3 validáciu.
FCM je vypnuté. Syntetické verification emaily končia vo vlastnom dočasnom Mailpit kontajneri bez SMTP relay. `ad02` používa dynamické
Testcontainers porty s predvolenou Docker väzbou. Tarify všetkých štyroch kategórií vytvorí a aktivuje existujúce Admin API.
Test prenesie jedinú Economy jazdu s fixture sadzbou `1,00 EUR/km` bez DPH, sadzbou DPH `23 %` a sandbox commission policy v2 (`5 %`).

Routes má limit dvoch HTTP pokusov denne aj mesačne. Prvý pokus dostane odpoveď bez trasy
a nevytvorí ponuku. Druhý pokus vráti trasu s medzizastávkou a umožní vypočítať cenu.
Server zamietne nepodporovaný pôvod bodu pred HTTP. Matrix má dva dispatch pokusy,
najviac tri elementy na booking, deň a mesiac a nula retry.
Prvý shortlist pošle dva elementy. Po DECLINE môže ďalší shortlist poslať jeden element pre druhého vodiča. TTL každej ponuky je 15 s.
Spring workery samy autorizujú a zviažu intent, plánujú obe SYSTEM ponuky a overia CAPTURE cez provider STATUS.
Aktívny grant je viazaný na rezerváciu a terminálny stav ukončí zdieľanie polohy. Customer a Driver SSE invalidácie odkazujú na ten istý booking a finančný výsledok sa načíta cez owner-scoped REST.

Presné spustenie, rozlíšenie backendových a klientskych dôkazov a otvorené podmienky sú v [evidencii #83-A](full-ride-evidence/README.md#offline-ride-83a).
Termín sandbox earning v tomto behu označuje účtovný záznam v syntetickej fixture. Schválené tarify #82, hosted topológia, live Google a live GoPay Sandbox majú vlastné overenia.

## Historický I19

Základ: I18 `d27f066fd222f47f011296bc11bc59373c1455fa`, checkout `source/repos/TAXIDO1.0`, existujúca vetva `dev`. Git status bol čistý, fetch potvrdil rovnaký HEAD a origin/dev. Bez novej vetvy, worktree, PR alebo spustenia GitHub Actions.

## Dve nezávislé úrovne dôkazu

**Gate A** je `CustomerDispatchDriverHttpLifecycleIntegrationTest`: dva JUnit scenáre, skutočný Spring HTTP server/security, PostgreSQL a SMTP. Žiadny business krok nevolá application service z testu. Prvý test integruje registráciu až po serverovú históriu, druhý uvoľní dva HTTP ACCEPT požiadavky spoločnou bariérou a overí jediného víťaza. Každý test má vlastné disposable prostredie.

**Gate B** je `web/e2e-real/full-ride.spec.ts`: Playwright ovláda existujúci React production build v piatich samostatných browser contexts: CUSTOMER, ADMIN, dvaja DRIVER a cudzí CUSTOMER. Prvý scenár je jeden súvislý UI tok register → verify → profile → quote → booking → admin offer → driver accept → arrive → start → complete → customer history. Pomocné replay/concurrency HTTP kroky používajú samostatné riadne prihlásené DRIVER sessions podľa I18 vzoru, aby runner nesúťažil s cookie jar živého UI. Ďalšie dva scenáre cielene overujú security a post-commit response loss. Existujúce `web/e2e` testy majú explicitný mock backend a nie sú dôkazom Gate A ani B.

I19 je dokončená po úspechu všetkých povinných gates: 2 focused HTTP testy, 3 reálne browser scenáre, 1 716 backend testov v plnom verify, 541 Vitest a 314 mock browser regresií. Typecheck/lint/build prešli. Presný výsledok, dátum dokončeného behu a počty sú v [evidencii](full-ride-evidence/README.md).

## Úvodný audit a reuse

Audit zahŕňal frontend roadmap/gap analysis, web-registration, web-authentication, web-customer-profile, google-routes-pricing, web-booking-lifecycle, customer-booking-list-api, booking-fulfillment-details, web-dispatch-console, web-driver-offers a web-driver-active-ride. Overené boli reálne registration/bookings/my-rides/dispatch/driver/active-ride browser testy, `DriverActiveRideBrowserFixture`, backend fulfillment/acceptance/completion tests a produkčné controllery, služby a DTO Identity, Customers, Pricing, Bookings, Drivers/Vehicles a Dispatch/Fulfillment.

I03 dokazuje email/code; I07/I09 quote/booking a owner discovery; I16 ADMIN offer; I17 DRIVER accept; I18 lifecycle/recovery. I18 fixture však offline vytvára aj ostatné identity a nenadväzuje browser registráciu na dokončenie tej istej jazdy. I19 preto používa nový test-only `FullRideTestEnvironment`, spoločný len pre nové I19 gates; staré fixtures a evidencie I03–I18 zostávajú nezmenené. Reuse: existujúci `GoogleRoutesMock`, rovnaký PostgreSQL bootstrap, Mailpit image a Linux Maven/Testcontainers/Ryuk aj TCP hop vzor I16–I18. Nepribudol druhý Docker orchestration framework.

## Izolácia a hranica bootstrapu

Každé prostredie má čerstvý PostgreSQL 17.11 kontajner `taxido-i19-postgres-<suffix>` a databázu `taxido_i19_<suffix>`, nový Mailpit v1.32.0, lokálny routing HTTP stub a unikátne testovacie credentials. Flyway vykoná nezmenené V1–V23 cez `taxido_migration`; Spring používa `taxido_app`, čo oba gates dokazujú aj cez pg_stat_activity. Testy nevykonávajú žiadny business SQL zápis.

Jediný offline privilegovaný zápis po migráciách vytvorí prvý ACTIVE ADMIN účet, hash náhodného hesla a ADMIN rolu. Ani ADMIN session sa neinsertuje: vznikne password loginom s cookie/CSRF. Testovací coverage súbor je infra konfigurácia. Tarifa vzniká a aktivuje sa existujúcim ADMIN HTTP API. Všetci CUSTOMER a budúci DRIVER sa registrujú cez public API; plánovaný produkčný email delivery worker naozaj odošle verification kód do izolovaného SMTP sinku. Žiadne priame aktivovanie účtu, volanie dispatcher.deliverNext z gate ani fallback pri SMTP chybe.

ADMIN onboarding `POST /admin/drivers` v jednej transakcii provisionuje DRIVER rolu, profil a audity. I19 overí živé /me ešte v pôvodnej session. Registrovaná CUSTOMER rola zostáva zachovaná, preto vodičský read cudzieho booking končí owner 404. Nasleduje ADMIN approval, create/approve/activate vehicle a assignment. DRIVER sa cez React prihlási vlastnou session a vykoná ONLINE.

Runtime používa existujúce profily `local,test`, loopback bind, development cookie policy, HttpOnly session/refresh, SameSite=Lax a skutočný CSRF filter. Produkčný cookie guard sa nemení. Test-only TCP hop publikuje API a Mailpit len cez host loopback; Node static server/proxy pripúšťa jediný backend `http://127.0.0.1:18126`. Browser route guard blokuje externé originy, nevyrába business odpovede. Google OAuth a Maps runtime sú vypnuté; React používa legitímny manuálny editor súradníc. Google Routes adaptér má existujúci explicitný isolated-test režim a lokálny HTTP stub. SMTP má prázdne provider credentials a výslovne vypnuté externé TLS/auth nastavenia. Žiadny request na produkčné Google ani externý SMTP.

## UI a HTTP kontrakty

| Krok | Existujúce produkčné API pod `/api/v1` | Gate B vykonanie |
|---|---|---|
| Register/verify | POST `/auth/register`, `/auth/verify-email` | React `/registracia`, `/overenie-emailu`; test-only runner číta šesťmiestny kód z Mailpit API |
| Login/identity | `/web/auth/csrf`, POST `/web/auth/login`, GET `/web/auth/me` | React password login; vlastné role/session |
| Profil | POST/GET `/customers/me` | React `/profil`, serverový owner read |
| Quote | POST `/quotes` | React `/jazda`: pickup/VIA/dropoff a ECONOMY, serverová EUR cena |
| CASH booking | POST `/bookings` | Výslovné UI potvrdenie; presne `{quoteId,paymentMethod:"CASH"}` a jeden Idempotency-Key |
| Tarifa/onboarding | `/admin/pricing/tariffs`, `/admin/drivers`, `/admin/vehicles`, approval/activity/assignment | Oprávnené ADMIN HTTP provisioning operácie, UI pre ne zatiaľ nie je |
| Presence | PATCH `/drivers/me/presence` | React `/vodic`, overenie APPROVED profilu a vozidla |
| Dispatch | GET `/admin/dispatch/queue`, `/{bookingId}/candidates`, POST `/admin/dispatch/offers` | React `/admin/dispecing`: výber booking/vodiča, explicitné odoslanie, 201 OFFERED receipt |
| Ponuka | GET `/drivers/me/offers/{id}`, POST `/{id}/accept` | React `/vodic/ponuky`, actionable detail a potvrdenie prijatia |
| Assignment | GET `/bookings/{id}/assignment` | Owner HTTP a obnovený customer UI stav ASSIGNED; po completion 404 |
| Aktívna jazda/kontakt | GET `/drivers/me/active-booking`, `/customer-contact` | React `/vodic/aktivna-jazda`, presná serverová identita a stops |
| Lifecycle | POST `/drivers/me/bookings/{id}/arrive`, `/start`, `/complete` | Výslovné React potvrdenia, vlastný DRIVER/CSRF, žiadne body ani Idempotency-Key |
| História | GET `/bookings?scope=HISTORY&limit=20`, `/bookings/{id}` | CUSTOMER logout/relogin, React Moje jazdy → História → detail |

Prvý browser scenár dokazuje server quote cez owner/currency/distance/price a zhodu s booking snapshotom; SQL následne dokazuje transakčný pôvod a audity. Testovací routing vráti pre dva úseky 2000 m a testovacia tarifa EUR 2,46. Nejde o živý routing ani platnú produkčnú cenovú ponuku.

## Invariants, security a retry

Read-only SQL kontroluje jednu booking, creation idempotency receipt, CREATE/ASSIGN/ARRIVE/START/COMPLETE audit po jednom, ADMIN OFFER_CREATED s pôvodným actorom a DRIVER_ACCEPTED s vlastným driverId. Rezervácia je previazaná na skutočný ACCEPTED offer a rovnaké booking/driver/vehicle. Po dokončení je jedna RELEASED s RIDE_COMPLETED, jeden release audit, nula ACTIVE a uvoľnená kapacita vodiča/vozidla. Časy rešpektujú created ≤ accepted ≤ arrived ≤ started ≤ completed = released. Owner account je pôvodný z /me.

Customer create replay zachová key aj quote a vráti pôvodnú 201 odpoveď. ADMIN pair replay vráti 200 a pôvodné offerId. ARRIVE replay je prípustný len v ARRIVED, START replay v IN_PROGRESS; ARRIVE po START dá 409. COMPLETE replay vráti pôvodný CompletionView bez druhého release. Gate A má skutočne súbežné HTTP prijatia; Gate B dve skutočné konkurenčné ponuky a prvý UI accept, po ktorom druhý DRIVER dostane 409. Overuje sa jedna ACTIVE rezervácia a jeden ASSIGN.

Security scenáre: CUSTOMER→ADMIN 403; CUSTOMER/ADMIN-only lifecycle 403; iný owner booking/assignment 404; iný DRIVER contact/offer 404; neplatný CSRF 403 bez mutácie. Anonymný active GET je 401. Anonymný unsafe request s iba CSRF cookie prejde inou existujúcou security chain a končí CSRF_INVALID 403; test tento kontrakt výslovne rozlišuje. ADMIN suspension počas živej DRIVER session zneprístupní kontakt 404 a arrive 409, bez ARRIVE auditu. Samostatný reálny logout revokuje session, /me vráti 401; UI ešte drží snapshot a jeho unsafe POST skončí na existujúcej CSRF hranici 403. Citlivý obsah sa odpojí, počet business POST zostane jeden. Test nefalšuje session ani úspešný business response.

ADMIN queue/candidate/offer receipt sa kontrolujú na neprítomnosť kontaktu, telefónu a presných bodov. Browser storage sa kontroluje aj počas neistého COMPLETE; obsahuje nanajvýš existujúce neosobné recovery metadáta. Credentials a verification code ostávajú len v pamäti/ignored ready súbore, nie v evidencii. Trace/video/automatické screenshoty sú vypnuté; config vypína aj automatický failure DOM snapshot pomocou prepínača overeného v uzamknutom Playwright runtime. Evidencia neobsahuje surové DTO, kontakty ani body trasy. I19 neukladá screenshoty, pretože výsledok dokazuje sanitizovaným JSON a konkrétnymi server/SQL assertions.

Response loss používa `route.fetch()` do skutočného backendu, vyžaduje 200 CompletionView a committed SQL stav; až potom zahodí odpoveď browseru. Žiadna syntetická úspešná odpoveď. Active 404 nesmie potvrdiť completion, reload nevykoná POST. Ďalšia vlastná HTTP session/požiadavka predstavuje ďalšiu kartu a prijme novú B. Výslovný UI retry stále POSTuje pôvodné A, dostane pôvodný receipt a nezmení ACTIVE B. Test netvrdí exactly-once sieťový transport.

## Produktové hranice

I16 = interný manuálny fallback a diagnostika; I17 = webové ponuky vodiča; I18 = webový lifecycle aktívnej jazdy; I19 = kompletný integračný gate. Automatický matching a distribúcia ponúk sú samostatná budúca backendová etapa. Dokončenie I19 neznamená pripravenosť na automatickú produkčnú taxislužbu.

I19 nedokazuje živý Google Maps/Routes/OAuth, produkčný SMTP a doručiteľnosť, platby ani doklady, fyzickú jazdu/GPS, notifikácie, monitoring, matching engine, produkčnú záťaž alebo fyzický screen reader. Testovacia tarifa, osoby, telefóny aj geografické body sú syntetické. Nemení sa produkčná expiry ani bezpečnostná politika. Presný runbook a vlastný cleanup sú v [evidencii](full-ride-evidence/README.md).
