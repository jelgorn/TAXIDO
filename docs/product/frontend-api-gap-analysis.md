# TAXIDO 1.0 — Frontend API gap analysis

Dátum: 25. 10. 2026. Auditovaný nový HEAD: `c76e55e3a1b39ecafd44760aac2b6f29bbe3cc62`. Zdrojom pravdy sú aktuálne Java controllery/DTO/služby, nie komentáre o „budúcej etape“. [Legacy inventár](legacy-feature-inventory.md) vysvetľuje dôkazové hranice a počet funkcií; [roadmapa](frontend-mvp-roadmap.md) určuje poradie práce.

Aktualizácia I03 nad `1e6e01c`: registrácia/overenie/resend majú nižšie uvedený nový serverový kódový kontrakt a V22. Historické počty auditu na konci nie sú výsledkom aktuálnych testov; tie uvádza [web-registration.md](web-registration.md). Google OIDC zostáva podľa [I02.1](google-authentication.md).

Aktualizácia I08 nad `27f8248`: owner-scoped Discovery API už existuje. [Kontrakt a overenie](customer-booking-list-api.md) dopĺňajú ACTIVE/HISTORY keyset list; klientská obnova a `/moje-jazdy` zostávajú pre I09. Historické počty pôvodného auditu sa nemenia.

## Rozhodnutie

**Customer web sa dá začať dnes:** identity, základný profil, quote, booking, detail/polling známeho ID a zrušenie SEARCHING majú použiteľné HTTP kontrakty. Pred úplným samostatným pilotom treba doplniť obnovu customer objednávok medzi zariadeniami a prevádzkové routing/email nastavenie.

**Aktuálny stav po I19 (26. 10. 2026):** I12 poskytuje DRIVER self-service online/offline, I13 ADMIN queue/kandidátov, I14 bezpečný ADMIN create/replay offer a I16 internú fallback konzolu. [I17 Driver Web](web-driver-offers.md) používa vlastný profil/vozidlá, presence, page/size ponuky a explicitný accept/decline. [I18 Active Ride](web-driver-active-ride.md) dopĺňa presné serverové zastávky, I15 kontakt viazaný na konkrétny active snapshot, arrive/start/complete a CompletionView receipt. I17/I18 zdieľajú command lock aj spätne kompatibilný pending slot; active 404 nepotvrdzuje stratený COMPLETE a explicitný replay používa pôvodné ID aj pri novej jazde. [Aktuálny gate a izolovaná reprodukcia](web-driver-active-ride-evidence/README.md). [I19 kompletný gate](full-ride-integration.md) je dokončený: nezávislé skutočné HTTP a React/browser register → SMTP verify → profile → quote → CASH → ADMIN offer → DRIVER accept → arrive/start/complete → customer history, SQL/replay/security/concurrency a post-commit response loss. [I19 výsledky a reprodukcia](full-ride-evidence/README.md). Automatický matching/distribúcia ostávajú samostatnou budúcou backendovou etapou; I19 nedokazuje pripravenosť automatickej produkčnej taxislužby ani živých externých providerov. Pôvodné interné mostíky [Harness][N33] dokumentujú historický stav, nie dnešný produkčný postup.

**AD01 foundation (26. 10. 2026):** [Driver GPS](driver-location-foundation.md) pridáva DRIVER-only vlastný PUT location, V24 current-record a internú matchable projekciu bez GPS v ADMIN/customer DTO. Zdieľa existujúcu operational/Fleet/capacity query. GPS základ je hotový; customer tracking sa nepridáva.

**AD02 (27. 10. 2026):** [Geografický top K a pravý Google Matrix pickup ETA](automatic-dispatch-eta.md), [bezpečný SYSTEM offer-create](automatic-dispatch-system-offer.md) a interná explicitná evaluation operácia sú implementované, default DISABLED. [Presný gate/runbook](automatic-dispatch-ad02-evidence/README.md) zachováva pôvodnú evidenciu. I16 zostáva interný fallback.

**AD03 (27. 10. 2026):** [Sekvenčný scheduler a persistentná PostgreSQL koordinácia](automatic-dispatch-orchestration.md) sú implementované default-off. I16 dopĺňa autorizovaný, auditovaný booking-scoped manual takeover; žiadny verejný evaluation trigger ani GPS/ETA DTO pre zákazníka/ADMIN nepribudol. Jeden foreground GPS owner pretrváva medzi `/vodic` a `/vodic/ponuky`, s pôvodnými privacy/session pravidlami. [Evidencia AD03](automatic-dispatch-ad03-evidence/README.md) uvádza reálny scheduler register-to-completion tok; fyzický GPS, živý Google a background mobile doručovanie zostávajú pilotné gates.

AD02 gate dokončený: 1862 backend, 553 web unit, 314 mock browser, 11 standalone AD02 scenárov, 2 reálne AD01 a 3 reálne I19 browser regresie; všetky finálne FAIL/ERROR/SKIP = 0. Toto potvrdzuje explicitný use case a bezpečný SYSTEM command, nie automatický worker.

## Existujúce identity a customer operácie

Všetky cesty sú presné existujúce mapovania. `/api/v1/auth/*` je mobilný/public-auth transport a `/api/v1/web/auth/*` cookie transport; ostatné doménové API zdieľajú oba klienty. JSON musí zodpovedať validovanému DTO, neznáme polia backend odmieta.

| ID | Metóda a cesta | Request / response a podmienky | Dôkaz | Zmena backendu pre M1 |
|---|---|---|---|---|
| A01 | POST /api/v1/auth/register | email, password (12–128 znakov); 202 s neutrálnou správou, bez tokenu/role | [IdentityController][N01] | Nie |
| A02 | POST /api/v1/auth/verify-email | `{email,code}`; code `[0-9]{6}` zachová úvodné nuly; 204 bez session; 10 minút od serverového vydania, jednorazový | [controller][N01], [mail][N30] | I03 implementované; staré `{email,token}` sa odmieta 400 |
| A02R | POST /api/v1/auth/verification/resend | `{email}` → neutrálne 202; cooldown 60 s, spoločný register/resend rozpočet, bez výmeny hesla | [controller][N01], [politika I03](web-registration.md) | I03 implementované vo V22 |
| A03 | POST /api/v1/auth/login | email/password → accessToken, tokenType=Bearer, expiresAt, refreshToken, refreshExpiresAt | [IdentityController][N01] | Nie; pre mobil, web použije A07 |
| A04 | POST /api/v1/auth/refresh | iba refreshToken v JSON, bez Authorization/cookies; rotácia | [IdentityController][N01], [filter][N04] | Nie |
| A05 | POST /api/v1/auth/logout | platný bearer alebo iba refreshToken v tele; obe credentials naraz sú odmietnuté | [IdentityController][N01] | Nie |
| A06 | GET /api/v1/auth/me | accountId, email, roles zo servera; bearer | [IdentityController][N01] | Nie |
| A07 | GET /api/v1/web/auth/csrf; POST /api/v1/web/auth/login | bootstrap vráti headerName/cookieName; login email/password → 204 + session/refresh HttpOnly cookies | [WebIdentityController][N02] | Nie |
| A08 | GET /api/v1/web/auth/me | accountId/email/roles; overená cookie session | [WebIdentityController][N02] | Nie |
| A09 | POST /api/v1/web/auth/refresh; POST /api/v1/web/auth/logout | refresh token len v HttpOnly cookie; obe mutácie vyžadujú CSRF; 204 | [WebIdentityController][N02], [security][N05] | Nie |
| A10 | POST /api/v1/auth/password-reset/request; /confirm | request email → 202; confirm token/newPassword → 204, invaliduje sessions | [PasswordResetController][N29] | Nie |
| A11 | POST /api/v1/web/auth/password-reset/request; /confirm | rovnaké DTO, cookie/CSRF transport; confirm zmaže web auth cookies/CSRF | [PasswordResetController][N29] | Nie; voliteľný recovery UI |
| A12 | GET /api/v1/customers/me | CustomerProfile alebo 404 pri chýbajúcom profile; nie automaticky odhlásenie | [CustomerController][N06] | Nie |
| A13 | POST /api/v1/customers/me | firstName, lastName (max 100), E.164 phoneNumber, preferredLanguage sk/en (default en); 201 pri create alebo 200 pri existujúcom výsledku | [CustomerController][N06] | Nie |
| A14 | PATCH /api/v1/customers/me | iba meniace sa polia; chýbajúce = nezmeniť, explicitné null = odmietnuť | [CustomerController][N06] | Nie |
| A15 | POST /api/v1/quotes | pickup/dropoff latitude/longitude, serviceType=TAXI, vehicleCategory, voliteľné stops max 8 | [QuoteController][N07], [QuoteService][N38] | Nie; reálna odpoveď vyžaduje schválený routing/coverage a aktívnu tarifu |
| A16 | GET /api/v1/quotes/{id} | owner-scoped PriceQuote: quoteId, ownerAccountId, route, tariff, currency, breakdown, createdAt, expiresAt | [DTO][N08], [služba][N38] | Nie |
| A17 | POST /api/v1/bookings | quoteId, paymentMethod=CASH; práve jeden Idempotency-Key; 201 aj pri zhodnom retry receipte | [controller][N09], [služba][N31] | Nie |
| A18 | GET /api/v1/bookings/{id} | iba vlastná objednávka, vrátane terminálnej; neznáme/cudzie ID → 404 | [controller][N09], [DTO][N10] | Nie pre známe ID |
| A19 | POST /api/v1/bookings/{id}/cancel | prázdne telo alebo {}; SEARCHING → CANCELLED; opakované vlastné CANCELLED je stabilné; iný stav → 409 | [controller][N09], [state machine][N11] | Nie pre rozsah SEARCHING |
| A39 | GET /api/v1/bookings | I08: scope ACTIVE (default)/HISTORY, limit 1–50 (default 20), voliteľný opaque cursor; `{items,nextCursor}`, vlastný aktuálny kompaktný BookingListItem, bez kontaktov/GPS | [I08 kontrakt](customer-booking-list-api.md), [controller][N09] | Server implementovaný; I09 frontend nadväzuje |

### Cookie/CSRF sekvencia, ktorá musí byť implementovaná presne

1. Pri web session bootstrape zavolať GET `/api/v1/web/auth/csrf`, prečítať metadata a plain hodnotu z pomenovanej JS-readable CSRF cookie. Metadata nie sú samotný token.
2. POST web login poslať cez same-origin fetch s cookies a hlavičkou X-XSRF-TOKEN z tejto cookie. Web login nevracia accessToken v JSON; session a refresh cookie sú HttpOnly, Secure, SameSite=Lax, host-only, Path=/.
3. Login a refresh starú CSRF cookie vymažú. Pred ďalšou mutáciou znovu GET csrf a načítať novú hodnotu; nepoužiť maskovaný request attribute ani starý header. GET web me potom potvrdí identitu a roly.
4. Všetky cookie-auth mutácie na spoločných doménových cestách (/customers/me, /quotes, /bookings, driver/admin/fleet) musia poslať CSRF header. Ochrana nie je obmedzená na `/web/auth`.
5. **Register, verify-email a verification/resend nemajú web alias.** Web ich volá na A01/A02/A02R s `credentials: 'omit'` a bez bearer hlavičky. Filter na mobilných auth cestách odmieta session/refresh cookies, aj keď je operácia permitAll. Nevytvárať duplicitný /web/register endpoint len kvôli tomu.
6. Pri 401 koordinovať jednu refresh operáciu. Web refresh vyžaduje čerstvý CSRF bootstrap a refresh cookie; potom znovu csrf/me. Bez úspechu vyčistiť cache a zobraziť login. Cookie+Authorization kombinácia dá 400 AMBIGUOUS_CREDENTIALS.
7. Logout serverovo revoke-ne session a zmaže cookies; vyčistiť customer/driver cache a drafty naviazané na účet. Po zmene účtu sa staré booking dáta nesmú zobraziť.
8. Lokálny HTTP cookie režim je existujúca explicitná výnimka len pre loopback + local/test profiles. Vite /api proxy má zachovať rovnaký host a bezpečnostný transport; production má rovnaký origin cez HTTPS. V aktuálnom SecurityConfiguration nie je pridaný CORS tok pre ľubovoľný oddelený frontend origin.

Dôkazy: [WebCookiePolicy][N03], [OpaqueTokenAuthenticationFilter][N04], [SecurityConfiguration][N05], [WebAuthenticationIntegrationTest][N34]. Prípadný 403 CSRF obnoviť nanajvýš jedným csrf bootstrapom; business mutáciu zopakovať iba v rámci existujúcej idempotencie, nie nekonečnou slučkou.

### Quote a booking DTO: čo UI smie predpokladať

- Kategórie sú explicitný vstupný enum `ECONOMY / BUSINESS / FIRST_CLASS / XX7`, služba TAXI a mena EUR. Enum v type/formulári je kontrakt, nie hardcoded dostupnosť vozidla, rola používateľa alebo aktuálny stav jazdy.
- Súradnice majú rozsahy ±90/±180, najviac 7 desatinných miest, najviac 8 medzizastávok; susedné rovnaké body sa odmietajú. Poradie je pickup → stops → dropoff.
- PriceQuote.route obsahuje verified metriky/geografiu a request body, **nemá cestnú polyline**. OSRM adaptér žiada overview=false/steps=false. UI môže zobraziť body a serverové metriky; priamu spojnicu nemožno označiť za overenú cestu. Samostatný geometry read model je neskorší UX kontrakt.
- Cena je v `breakdown.netTotal/vatTotal/grossTotal`, menu preberať z response. Po zmene trasy/kategórie vytvoriť nový quote a vyžiadať nové potvrdenie. GET quote môže vrátiť aj historický záznam; booking validuje expiresAt serverovo a pri expirácii vracia QUOTE_EXPIRED.
- BookingRequest nesmie obsahovať cenu, driverId, vehicleId, ownerAccountId, status, serverový timestamp, adresné texty ani scheduledAt. Booking vzniká zo snapshotu quote a aktuálneho customer profilu; profil musí pred create existovať.
- BookingView má bookingId/customerId/quoteId/status/paymentMethod/createdAt, voliteľné arrivedAt/startedAt/completedAt/abortedAt, contact{name,phoneNumber}, price a stops{position,kind,latitude,longitude}. **Nemá driverId, auto, ŠPZ, ETA, GPS ani adresné labely.**
- Idempotency-Key má 16–128 znakov z `[A-Za-z0-9_-]`; UUID string vyhovuje. Jeden potvrdený zámer = jeden kľúč + rovnaký request aj pri timeoute. Retry create vracia pôvodný snapshot, ktorý môže byť starší než súčasný stav; po retry treba GET booking, nie prepísať aktuálny stav receiptom.
- `SEARCHING → CANCELLED/EXPIRED/ASSIGNED → ARRIVED → IN_PROGRESS → COMPLETED` opisuje existujúce serverové fakty, nie klientsky stavový automat. Po priradení customer cancel neexistuje. ABORTED je privilegovaná recovery vetva, WAITING_PAYMENT enum neznamená implementované karty.
- Služba nezaručuje jeden aktívny booking na zákazníka. Návrh recovery musí rátať so zoznamom; nespoliehať sa na jediný lokálne uložený activeBookingId.

Dôkazy: [QuoteController][N07], [RoutingProvider DTO][N39], [OSRM][N26], [BookingView][N10], [BookingService][N31], [state machine][N11].

## Existujúce driver, dispatch a admin operácie

| ID | Metóda a cesta | Použitie a skutočný limit | Dôkaz |
|---|---|---|---|
| A20 | GET /api/v1/drivers/me | DriverView: driverId/accountId/approvalStatus/online/approvedAt/createdAt/updatedAt; session musí mať DRIVER | [DriverController][N12] |
| A20a | PATCH /api/v1/drivers/me/presence | I12: povinný JSON boolean online; vlastná živá DRIVER identita, approval pre online, audit/no-op, offline bez release accepted kapacity | [kontrakt I12](driver-presence-api.md) |
| A21 | GET /api/v1/drivers/me/vehicles; /active-vehicle | Zoznam vlastných priradení a aktuálne vozidlo; chýbajúce vozidlo nie je auth chyba | [DriverController][N12] |
| A22 | GET /api/v1/drivers/me/offers?page=0&size=20 | OfferPage items/page/size/hasNext; validácia page 0–10000, size 1–100 | [controller][N13], [služba][N25] |
| A23 | GET /api/v1/drivers/me/offers/{offerId} | iba vlastná ponuka, OfferView s effectiveStatus/actionable/expiresAt/unavailabilityReason, category a hrubým routePreview | [controller][N13], [DTO][N14] |
| A24 | POST /api/v1/drivers/me/offers/{offerId}/accept | bez tela alebo {}; AcceptanceView bookingId/acceptedOfferId/status/driverId/vehicleId/confirmedAt, atomická kapacita | [DriverOfferController][N13] |
| A25 | POST /api/v1/drivers/me/offers/{offerId}/decline | bez tela alebo {}; OfferView; nie customer cancel ani príkaz vybrať ďalšieho vodiča | [DriverOfferController][N13] |
| A26 | GET /api/v1/drivers/me/active-booking | DriverBookingView alebo 404 ACTIVE_BOOKING_NOT_FOUND; po completion 404 je očakávaný empty stav | [controller][N15], [DTO][N16] |
| A27 | POST /api/v1/drivers/me/bookings/{bookingId}/arrive | prázdny request → DriverBookingView, serverový arrivedAt | [DriverBookingController][N15] |
| A28 | POST /api/v1/drivers/me/bookings/{bookingId}/start | prázdny request → DriverBookingView, serverový startedAt | [DriverBookingController][N15] |
| A29 | POST /api/v1/drivers/me/bookings/{bookingId}/complete | prázdny request → CompletionView vrátane completedAt a completed; server release kapacity | [controller][N15], [služba][N25] |
| A30 | GET /api/v1/admin/bookings/{bookingId} | RecoveryBookingView pre ADMIN, nie zoznam dispatch queue | [AdminBookingController][N17] |
| A31 | POST /api/v1/admin/bookings/{bookingId}/abort | reasonCode z AbortReason, voliteľný note max 500, povinný Idempotency-Key; recovery podľa backend podmienok | [AdminBookingController][N17] |
| A32 | POST /api/v1/admin/drivers; GET /api/v1/admin/drivers/{id}; GET /api/v1/admin/drivers/{id}/audit | OnboardingRequest {accountId}; schvaľovanie a grants rieši služba; nie driver self-signup ani create ADMIN | [DriverAdministrationController][N18] |
| A33 | POST /api/v1/admin/drivers/{id}/approve; /reject; /suspend | reject/suspend {reason}; serverová approval politika, suspend nie je dokončenie jazdy | [DriverAdministrationController][N18] |
| A34 | POST /api/v1/admin/drivers/{id}/vehicle-assignments; /vehicle-assignments/current/end | assign {vehicleId}, end bez tela → 204; serverové eligibility/scope/kapacitné podmienky | [controller][N18], [služba][N24] |
| A35 | POST /api/v1/admin/vehicles; GET /api/v1/admin/vehicles/{id}; GET /api/v1/admin/vehicles/{id}/audit | create registrationNumber/brand/model/passengerCapacity 1–8/category | [VehicleAdministrationController][N19] |
| A36 | POST /api/v1/admin/vehicles/{id}/approve; /reject; /suspend; /activity | reject/suspend {reason}; activity {active}; approval a activity sú oddelené | [VehicleAdministrationController][N19] |
| A37 | POST /api/v1/admin/pricing/tariffs | draft: versionNumber, regionCode, TAXI/category/EUR, perKmNet/outsidePerKmNet/minimumNet/vatPercent, validFrom/validUntil; 201 TariffVersion | [TariffAdministrationController][N23] |
| A38 | POST /api/v1/admin/pricing/tariffs/{id}/activate; /retire | existujúce ADMIN commands; read/list controller zatiaľ neexistuje | [TariffAdministrationController][N23] |

DriverBookingView obsahuje bookingId/status/arrivedAt/startedAt/driverId/vehicleId/stops. Nemá customer meno/telefón, cenu, dropoff label, GPS ani vodičskú históriu. Offer preview používa zaokrúhlené body, nie presné pickup súradnice; klient ich nesmie odvodiť ani odhaliť pred prijatím. Po accept načítať active-booking, po arrive/start ho invalidovať, po complete zachovať potvrdený výsledok a 404 active interpretovať ako žiadnu aktívnu rezerváciu. [DTO][N14] [DTO][N16]

Accept/decline/arrive/start/complete/cancel majú vlastné serverové retry pravidlá; nevyžadujú univerzálny nový Idempotency-Key. Identifikátor resource a prázdny payload sa pri retry nemenia. Po strate odpovede vykonať read/reconcile; pri complete možno zopakovať ten istý complete pre rovnaké bookingId, nie automaticky pokračovať na ďalší lifecycle krok.

## Fleet kontrakty a oprávnenia

| Metóda a cesta | Request / účel | Oprávnenie |
|---|---|---|
| GET /api/v1/fleets?page=0&size=20 | scopovaný FleetPage | Autentifikácia + serverový scope |
| GET /api/v1/fleets/{id} | detail | ADMIN alebo aktívny manager danej aktívnej fleet |
| GET /api/v1/fleets/{id}/members; /drivers; /vehicles | page/size, voliteľné history=false | rovnaký scope; nie všeobecný globálny driver/vehicle katalog |
| POST /api/v1/fleets/{id}/members | {accountId} | scope |
| POST /api/v1/fleets/{id}/members/{membershipId}/end | {reason} | scope |
| POST /api/v1/fleets/{id}/drivers/{affiliationId}/end; /vehicles/{affiliationId}/end | {reason}; ukončenie affiliation, nie fyzické mazanie histórie | scope a business guardy |
| GET /api/v1/fleets/{id}/audit | page/size | scope |
| POST /api/v1/admin/fleets | {name} | ADMIN |
| POST /api/v1/admin/fleets/{id}/activity | {active, reason?} | ADMIN |
| POST /api/v1/admin/fleets/{id}/managers | {accountId} | ADMIN |
| POST /api/v1/admin/fleets/{id}/managers/{accountId}/revoke | {reason} | ADMIN |
| POST /api/v1/admin/fleets/{id}/drivers; /vehicles | {driverId} alebo {vehicleId} | ADMIN |

Dôkazy: [FleetController][N20], [FleetAdministrationController][N21], [FleetPolicy][N22]. Existujú len globálne account role CUSTOMER/DRIVER/ADMIN [N32][N32]; fleet manager je scope cez membership. Nevymýšľať FLEET_MANAGER/DISPATCHER role v /me ani odvodiť oprávnenia z legacy menu.

Driver a vehicle potrebujú zhodnú aktívnu fleet **alebo môžu byť obaja nezávislí**. Nie je pravda, že každá jazda musí mať fleet. Admin onboarding/approval, vehicle activity, affiliation a assignment sa pripravujú existujúcimi API; prvý ADMIN zostáva oddelený offline bootstrap. Súčasné admin API nemajú globálny account/driver/vehicle list/search; scoping cez Fleet list či známe ID postačí na prípravu testu, nie automaticky na pohodlný každodenný dispatch.

## Medzery: blocker alebo odložiteľná funkcia

Nasledujúce položky rozlišujú **návrhy budúcej práce** a výslovne označené vyriešené medzery. Nové URI/DTO sa majú schváliť v príslušnom malom Issue; tam, kde ekvivalent existuje, sa má znovu použiť.

| Gap | Čo existuje | Čo presne chýba / minimálny zásah | Dopad |
|---|---|---|---|
| G01 Driver online/offline | I12: GET driver a PATCH /drivers/me/presence; ADMIN-only setOnline zachovaný | Backend medzera vyriešená: vlastná živá identita, audit, no-op a eligibility/kapacitné súbehy; [kontrakt a testy](driver-presence-api.md) | [I17 DRIVER web](web-driver-offers.md) je implementovaný vrátane profile read recovery po strate PATCH |
| G02 Bezpečné vytvorenie ponuky | I14: POST /admin/dispatch/offers, živý ADMIN, 201 create/200 pair replay | Backend medzera vyriešená: [ADMIN command](admin-dispatch-offer-command.md), V23 skutočný actor audit, eligibility/kapacita pod lockmi, HTTP create/accept E2E; bez rezervácie pri create | I16 interný fallback aj I17 DRIVER offer UI sú implementované; I19 úplný HTTP/browser gate je dokončený a overený |
| G03 Operátorská queue/kandidáti | I13: GET /admin/dispatch/queue a /{bookingId}/candidates | Backend medzera vyriešená: [ADMIN read model](admin-dispatch-read-model.md), minimálne DTO, bounded keyset, eligibility/capacity snapshot bez mutácií; command musí eligibility znova overiť | I14 command je implementovaný; I16 interná fallback konzola je dokončená |
| G04 Reálny routing a coverage | Hotový OsrmRoutingProvider, PilotCoverage a quote endpoint | Schválený provider, address allowlist, reálna coverage konfigurácia, tarifa a outage postup; neprepisovať routing adaptér ani nevytvárať druhý quote endpoint | P0 pre reálnu cenu/jazdu; konfiguračná/prevádzková brána |
| G05 Address search/reverse | Súradnice v QuoteRequest | Provider rozhodnutie + bezpečný kontrakt/proxy pre vyhľadávanie a reverse, kvóty a atribúcia. M1 interný rez môže začať mapovým výberom bodov | P0 pre všeobecný adresný customer UX; nie blocker začatia implementácie |
| G06 Customer discovery/history | I08: GET /bookings so scope ACTIVE/HISTORY, bounded keyset, owner z identity; zachovaný GET booking/{id} | Backend medzera vyriešená [I08](customer-booking-list-api.md); I09 pripojí zoznam, cursor a obnovenie prvej stránky po zmene, bez lokálnej autority vlastníctva | I09 frontend zostáva P0 pre M1 relogin/iné zariadenie; plné historické filtre P2 |
| G07 Údaje potrebné pri vyzdvihnutí | I15: owner GET /bookings/{bookingId}/assignment a DRIVER GET /drivers/me/active-booking/customer-contact | Backend medzera vyriešená: [fulfillment kontrakt](booking-fulfillment-details.md), ACTIVE accepted reservation + ASSIGN receipt, pôvodné vozidlo, immutable kontakt iba pre prijímajúceho schváleného vodiča; po terminal nedostupné | I18 zobrazuje presné stops a korelovaný kontakt; po complete/abort/strate oprávnenia kontakt odpojí; bez driver mena/GPS/ETA |
| G08 Foreground stav | GET booking, offers, active-booking | Žiadny chýbajúci backend kontrakt: klient môže periodicky čítať s backoffom, ručným refresh a revalidáciou po reconnect/resume | I17 používa 10 s klientsky foreground interval, hidden pause, read backoff a ručný refresh; SSE/WebSocket nie je blocker |
| G09 GPS tracking | Iba route body, bez ingest/stream | Autorizovaný ingest a owner read, freshness/accuracy/TTL/retention a permission UX; verejné share tokeny len osobitne | M4; prevádzkový blocker iba ak schválený pilot vyžaduje live GPS |
| G10 Push/ride notifikácie | Identity email queue; žiadny ride notification transport | Push/device registration alebo events až po rozhodnutí; email infra nie je ride event kontrakt | Odložiteľné pri foreground pollingu; M3 musí priznať foreground-only offer režim |
| G11 Expiry a recovery prevádzka | Search/offer policy a workers existujú, default vypnuté | Nastaviť validné TTL/timeouts/workers, overiť expiry/backlog/recovery a incident vlastníka; worker nie je automatický matching | P0 pre samostatný pilot; klient nesmie sám zapísať EXPIRED |
| G12 Identity email/recovery | I03 register/6-miestny HMAC kód/resend a SMTP dispatcher; password reset ponecháva vlastný opaque token | Pre produkciu nastaviť dedikovaný HMAC key, SMTP/TLS/sender/domain a prevádzkové doručovanie. Nevolať test deliverNext z webu | I03 implementované; produkčné SMTP je samostatná prevádzková konfigurácia |
| G13 Payments/settlement/invoice | CASH metóda a lifecycle facts | Cash prevádzkový postup + dokladové rozhodnutie pred pilotom; elektronické platby/fakturačné API až samostatne | Payment gateway neblokuje cash MVP; bez prevádzkového rozhodnutia nie pilot |
| G14 Admin katalógy/tariff browsing | Známe-ID detail/command response, Fleet paginácia | Globálne list/search iba ak potrebné operátorovi; active tariff/history browse pre plný editor | UI rozšírenie, nie dôvod duplikovať existujúce create/approve/activate |
| G15 Route labels/geometry | Lat/lon stops, server distance/duration | Čitateľné labels cez geocoding; geometry iba ak produkt sľubuje priebeh cesty | Label UX podľa G05; geometry P2, neblokuje body/quote |
| G16 Ďalšie legacy funkcie | Java API pre ne nie je | Planned rides/promo/monthly packages/chat/reviews/photos/payment methods a documents vyžadujú vlastné návrhy | DEFER; nie blockery najmenšieho okamžitého CASH toku |

### Prečo netreba nové API na všetko

Profil /me, assigned vehicle, offer polling, accept/decline, driver active-booking, arrive/start/complete, ADMIN onboarding/approval/assignment, Fleet grants/affiliations aj tariff draft/activate/retire už majú kontrakt. UI test potrebuje pripravené dáta cez tieto API a oprávnenie, nie nový debug/forceAssign endpoint.

Rovnako nemá vzniknúť univerzálne PATCH status/price/reservation API, customer complete, verejné offer-create ani HTTP grant ADMIN. I12 rieši G01 vo vlastniacom Drivers module so zachovaním lock poradia/live role checks/kapacitných guardov; G02 je vyriešené v I14; interná fallback konzola I16 je dokončená. Pôvodný audit 4A nemenil Flyway V1–V20; I12 nepotrebuje novú migráciu.

## Chyby a klientské retry hranice

Súčasný error kontrakt je `{status, code, message}` [ApiError][N40] a obdobné feature handlery; correlationId či fieldErrors sa nesmú predpokladať, ak ich response nemá. UI má vlastné lokalizované texty podľa overeného code a generický fallback, neloguje tokens, kontakty, súradnice ani provider payload.

| Výsledok | Správanie klienta |
|---|---|
| 400/validácia | Opraviť vstup; pri INVALID_IDEMPOTENCY_KEY opraviť formát/počet hlavičiek, nie automaticky opakovať |
| 401 | Jedna koordinovaná refresh/recovery sekvencia; bez úspechu login a vyčistenie cache |
| 403/CSRF_INVALID | Čerstvý CSRF bootstrap, nanajvýš kontrolovaný retry; FORBIDDEN neobchádzať zmenou role/ID |
| 404 profil/active-booking | Význam podľa konkrétneho endpointu: chýbajúci profil → vytvoriť profil; žiadna driver aktívna jazda → empty stav; cudzie booking ID nesprístupniť |
| 409 QUOTE_EXPIRED/TARIFF_UNAVAILABLE/IDEMPOTENCY_CONFLICT/BOOKING_STATE_CONFLICT | Obnoviť serverové dáta, informovať používateľa, nový quote potvrdiť; žiadne optimistické business rozhodnutie |
| 422 ROUTING_OUTSIDE_COVERAGE | Zobraziť nedostupnú trasu a opravu bodov; nepoužiť vzdušnú vzdialenosť alebo legacy cenu |
| 429/503/network timeout | Obmedzený backoff pre reads, explicitný stale/offline stav; mutations retry len pri zachovanom zámere/receipt pravidle |
| Neznámy status/code | Bezpečný fallback + refresh; nevymyslieť forward prechod alebo tlačidlo na dokončenie |

## Overenie a hranice istoty

- Prečítané všetky aktuálne API controllery a príslušné DTO/security/service vetvy; absencia medzier posúdená nad celým `backend/src/main/java`, nie len podľa názvu súboru.
- Súčet existujúcich Surefire XML je 1 354/32, bez zlyhaní/skips. Suite/harness sa v etape 4A znovu nespúšťali; legacy sa nespúšťalo vôbec.
- GitHub repository metadata bolo dostupné; combined CI status bol 403 (integration permissions). Aktuálna remote CI úspešnosť nie je nezávisle potvrdená týmto auditom. Workflow sa nezmenil.
- Routing/provider, SMTP a skutočná coverage/tarifa neboli zapínané; neboli čítané secrets ani používané produkčné kontakty.
- Odporúčaná zmluvná regresia pre budúcu implementáciu: izolovaný PostgreSQL/Mailpit/loopback OSRM, cookie aj bearer variant, owner/role negatívne prípady, expiry/race/retry, bez SQL seedovania business stavov. Existujúci harness používa interné online/offer kroky; po G01/G02 má samostatný HTTP-only integračný scenár preukázať ich náhradu.

[N01]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/identity/api/IdentityController.java:32>
[N02]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/identity/api/WebIdentityController.java:32>
[N03]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/identity/infrastructure/WebCookiePolicy.java:14>
[N04]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/identity/infrastructure/OpaqueTokenAuthenticationFilter.java:59>
[N05]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/configuration/SecurityConfiguration.java:22>
[N06]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/customers/api/CustomerController.java:29>
[N07]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/pricing/api/QuoteController.java:30>
[N08]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/pricing/domain/PriceQuote.java:7>
[N09]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/bookings/api/BookingController.java:24>
[N10]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/bookings/application/BookingView.java:10>
[N11]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/bookings/domain/BookingStateMachine.java:4>
[N12]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/drivers/api/DriverController.java:18>
[N13]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/dispatch/api/DriverOfferController.java:10>
[N14]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/dispatch/application/OfferView.java:6>
[N15]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/dispatch/api/DriverBookingController.java:14>
[N16]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/dispatch/application/DriverBookingView.java:8>
[N17]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/dispatch/api/AdminBookingController.java:24>
[N18]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/drivers/api/DriverAdministrationController.java:21>
[N19]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/vehicles/api/VehicleAdministrationController.java:18>
[N20]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/fleet/api/FleetController.java:23>
[N21]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/fleet/api/FleetAdministrationController.java:21>
[N22]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/fleet/application/FleetPolicy.java:21>
[N23]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/pricing/api/TariffAdministrationController.java:25>
[N24]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/drivers/application/DriverService.java:87>
[N25]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java:40>
[N26]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/pricing/infrastructure/OsrmRoutingProvider.java:54>
[N29]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/identity/api/PasswordResetController.java:25>
[N30]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/identity/infrastructure/IdentityEmailDispatcher.java:61>
[N31]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java:40>
[N32]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/identity/domain/AccountRole.java:3>
[N33]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/test/java/eu/taxido/backend/BackendDemoIntegrationTest.java:154>
[N34]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/test/java/eu/taxido/backend/WebAuthenticationIntegrationTest.java:105>
[N38]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/pricing/application/QuoteService.java:49>
[N39]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/pricing/domain/RoutingProvider.java:9>
[N40]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/identity/api/ApiError.java:3>

