# I18 — Driver Active Ride & Fulfillment

Dátum: 26. 10. 2026. Implementácia nad I17 `c15b3f05b3886b7087f34da6bb5407fa3cce6ca6`, na existujúcej vetve `dev`. Pracovný checkout je `source/repos/TAXIDO1.0`; pôvodný otvorený priečinok `Documents/ChatGPT/TAXIDO` bol prázdny. Bez novej vetvy, worktree, PR, GitHub Actions, produkčného endpointu, migrácie alebo závislosti.

## Audit a autorita

Audit zahŕňal roadmap, API gap analýzu, I17 vrátane evidencie a fixtures, I15 fulfillment, I02 authentication, I16 dispatch console, driver/auth feature, HTTP transport a router. Overené Java zdroje: DriverBookingController, BookingFulfillmentController, DispatchService, BookingService, DriverBookingView, CompletionView, BookingFulfillmentReads, BookingView.Stop, SecurityConfiguration, DriverService a arrival/start/completion/recovery/fulfillment integration tests.

Rozdiely oproti historickým dokumentom:

- I17 stránka aktívnej jazdy bola placeholder; I18 ju nahrádza. Pôvodný `parseActive` naďalej zahadzuje stops a jeho kontraktové testy sa nemenia. Spoločný workspace teraz používa samostatný prísnejší `parseRide`.
- Starší návrh 3–5 s polling nie je súčasný režim: implementácia I17 používa 10 s po ukončení read, backoff 20/40/60 s a hidden pause. I18 ho zdieľa.
- ARRIVE replay je dovolený v ARRIVED, nie všeobecne vo všetkých neskorších stavoch. START replay je dovolený v IN_PROGRESS. Čítanie neskoršieho stavu preto opisuje aktuálny stav, nie receipt stratenej odpovede.
- COMPLETE replay používa pôvodnú historickú RELEASED rezerváciu s RIDE_COMPLETED a potvrdenými auditmi. GET active 404 nepreukazuje dokončenie. Nová ACTIVE jazda B nie je náhradou za receipt A.
- Suspendovaný vodič môže naďalej prečítať vlastný active-booking; I15 kontakt vráti 404 a lifecycle mutácie server blokuje 409. OFFLINE samotné nezruší prijatú jazdu ani jej oprávnený lifecycle.
- Existujúca I17 browser assertion o budúcom I18 texte bola nahradená kontrolou aktívnej jazdy/ID. Bezpečnostné a request assertions zostali zachované; I17 mock dopĺňa explicitný contact 404.

Historické I15/I16/I17 evidence ani ich výsledky sa nemenia. Backend je jediná autorita pre status, časy, accepted reservation, release aj audit.

## HTTP a runtime kontrakty

Všetky operácie idú cez existujúci AuthSession.request pod `/api/v1`.

| Operácia | HTTP | Overenie |
|---|---|---|
| Aktívna jazda | GET `/drivers/me/active-booking` | booking/driver/vehicle UUID; ASSIGNED/ARRIVED/IN_PROGRESS; explicitné nullable arrivedAt/startedAt; stops |
| Kontakt | GET `/drivers/me/active-booking/customer-contact` | rovnaké bookingId ako konkrétny platný active snapshot; neprijíma klientské bookingId |
| Príchod | POST `/drivers/me/bookings/{bookingId}/arrive` | DriverBookingView pôvodnej identity, ARRIVED |
| Začiatok | POST `/drivers/me/bookings/{bookingId}/start` | DriverBookingView pôvodnej identity, IN_PROGRESS |
| Dokončenie | POST `/drivers/me/bookings/{bookingId}/complete` | CompletionView pôvodnej identity, COMPLETED, completed=true |

POST nemajú body ani Idempotency-Key. Žiadne odosielané súradnice, statusy alebo customer údaje. Server každú operáciu autorizuje znova podľa živej identity a prijatej rezervácie.

`parseRide` vytvára vlastnú presnú projekciu: 2–10 bodov, pozície 0..n−1, PICKUP → najviac osem VIA → DROPOFF, konečné numerické latitude −90..90 a longitude −180..180. Zobrazuje pôvodné serverové čísla. Nejde o approximate OfferView ani overené poštové adresy. Geocoding, navigácia, GPS, cena a platby sa nepridávajú.

ASSIGNED nemá lifecycle časy; ARRIVED vyžaduje arrivedAt a null startedAt; IN_PROGRESS oba časy v poradí. Completion vyžaduje všetky tri platné UTC Instant, arrivedAt ≤ startedAt ≤ completedAt, správne bookingId/driverId/vehicleId, status a boolean. Poradie sa porovnáva aj s nanosekundovou wire presnosťou; kalendárne neplatné dátumy sa odmietajú.

## UI

`/vodic/aktivna-jazda` má prehľad identity, status a serverové časy, usporiadané presné zastávky a oddelený kontakt. ASSIGNED ponúkne „Potvrdiť príchod“, ARRIVED „Začať jazdu“, IN_PROGRESS „Dokončiť jazdu“. Každý úkon otvorí vlastný pomenovaný panel s bookingId, dôsledkom a samostatným potvrdením/späť. COMPLETE výslovne vysvetľuje uzavretie jazdy a uvoľnenie kapacity.

UI nič optimisticky neposúva. Po úspechu obnoví aktívne čítanie; completion receipt je označený pôvodným booking/driver/vehicle ID a všetkými serverovými časmi. Žiadna automatická navigácia do ďalšej jazdy. Prázdny active stav je oddelený od nepotvrdeného príkazu. Receipt zostáva iba v pamäti aktuálneho workspace; po reload sa nepersistovaný receipt nerekonštruuje.

Zachované sú TAXIDO tokeny, light/dark, 44 px controls, viditeľný focus, keyboard, status/alert a layout od 320 px vrátane 200 % textu. Existujúce `/vodic` a `/vodic/ponuky` fungujú ďalej.

## Spoločná koordinácia a recovery

Existujúci `useDriverCommands` vlastní jeden synchronický flight lock aj jeden account-scoped pending slot pre presence, accept/decline aj lifecycle. Nemôžu vzniknúť dva súbežné príkazy alebo nový accept popri nepotvrdenom COMPLETE. Navigácia medzi driver routami workspace neodpojí. Session/role/account boundary ho odpojí a abortuje požiadavky.

I18 rozširuje presný pending formát o `{kind:'lifecycle',operation:'ARRIVE'|'START'|'COMPLETE',accountId,driverId,bookingId,vehicleId,createdAt}`. Platné I17 formáty/kľúče zostávajú kompatibilné. Intent sa pred prvým POST skopíruje/zafixuje, zapíše a prečíta späť zo sessionStorage. Chýbajúce, poškodené alebo nedostupné storage blokuje prvý POST. Extra polia sa odmietajú. Storage je iba recovery hint tej istej karty/účtu, nie dôkaz commitu ani cross-device register.

Po mount/reload bežia iba GET reconciliation. Neexistuje automatický POST pri mount, online, polling alebo 401 refresh. Retry je vždy vedomý úkon nad tým istým uloženým ID a operation.

- ARRIVE/START response loss: matching active booking/driver/vehicle v zodpovedajúcom alebo prípustnom neskoršom stave preukáže iba aktuálny serverový stav. Inak sa zachová pôvodný intent a explicitný replay.
- COMPLETE response loss: active 404, iná jazda alebo chýbajúci kontakt nikdy nepotvrdia úspech. Pending sa vymaže až po validnom CompletionView pôvodného POST/replay. Replay A počas B používa stále A, zobrazuje receipt A a nezapisuje B; následný GET nezávisle obnoví B.
- Network/timeout/503/malformed success sú neistota. Prvé definitívne 4xx odmietnutie sa odlíši od straty odpovede; po obnove môže povoliť nový vedomý úkon. Pri už neistom recovery pokuse zostáva intent zachovaný aj po 404/409. 401/403 odpoja citlivý workspace. Neznáme serverové code sa zobrazí bezpečným lokálnym textom + status/code, bez serverového message/HTML.

Reads sa počas príkazu/reconciliation pozastavia a staré controllery odpoja. Nová revision obnoví profil/active/offers. `useDriverRead` používa single-flight, cancellation a ignoruje neskoré odpovede aj pri ignorovanom abort. Pri neterminálnej chybe môže zostať posledná hodnota, jasne označená ako neaktuálna; mutácie sa nepovolia do revalidácie.

## Kontakt a security

Kontakt sa načítava iba na aktívnej obrazovke pre platnú aktívnu jazdu a čerstvý zodpovedajúci APPROVED profil. Jeden contact GET nasleduje po úspešnom active read (spravidla najskôr po 10 s); nie je druhý active poll ani samostatný PII timer. Každý contact request patrí presnému objektu active snapshotu. Novší read, hidden pause, command, zmena identity alebo unmount ho okamžite odpojí; cleanup zahodí aj response, ktorá ignorovala abort.

`contact.bookingId` sa musí rovnať snapshot bookingId. Odpoveď B sa nikdy nevykreslí v A. 401/403/404 aj ostatné contact chyby odstránia hodnotu; pri 401/403 sa odpojí workspace. Kontakt A je skrytý už počas neistého dokončenia A. Pri potvrdenej novej B sa načíta nanovo. Pri chybe kontaktu sú nové lifecycle úkony pozastavené do revalidácie.

Persistujú sa iba minimálne neosobné identifikátory príkazu. Žiadny kontakt, presné body, adresa, plný response, token, log alebo telemetry. Parser projektuje iba meno a E.164 telefón; `tel:` sa skladá iba z validovaného čísla. Existujúci same-origin HttpOnly cookie, CSRF, no-store, coordinated refresh, generation a AbortSignal ostávajú jedinou auth vrstvou. ADMIN-only účet nemá DRIVER výnimku.

Serverový read je snapshot: commit abort/complete mimo tohto klienta sa dozvie až nasledujúcou odpoveďou. Už odoslaný kontakt nemožno spätne odvolať. Nepredstiera sa živé GPS ani okamžitá cross-tab znalosť terminálneho stavu. Pri vymazaní sessionStorage nemožno stratený intent obnoviť klientskym odhadom.

## Overenie a limity

Presné aktuálne PASS/FAIL/SKIP, reálne SQL invariants, screenshoty a izolovaný reprodukčný runbook sú v [I18 evidencii](web-driver-active-ride-evidence/README.md). Unit/RTL, explicitný mock backend a skutočný Spring/PostgreSQL/browser sú oddelené dôkazy. Fixture používa syntetické osoby/telefóny, čerstvý PostgreSQL, taxido_app a lokálny routing stub. SQL iba overuje invariants; dostupné business operácie idú cez existujúce HTTP.

I19 plný register-to-completion gate, automatický matching, produkčná konfigurácia Google/email/tarify a fyzický screen reader zostávajú samostatné. I18 nemení backendovú authorization alebo lifecycle politiku.
