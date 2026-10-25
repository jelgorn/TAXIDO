# TAXIDO 1.0 — Etapa 4A: inventár legacy funkcií

Dátum: 25. 10. 2026. Výstup je audit a plán; žiadna frontend implementácia, migrácia, commit, Issue ani PR.

## Záver a spôsob počítania

**49 funkčných oblastí; pri 46 existuje dosiahnuteľná implementačná cesta v zdrojovom kóde. Nie je to 46 runtime overených ani bezpečne hotových funkcií.** Ďalšie oblasti sú nedosiahnuteľná dynamická cenová vetva F09, simulátor F48 a nedoložený jednotný matcher F49. Jedna oblasť sa počíta raz naprieč webom/Androidom; samostatné obrazovky, filtre a PHP kópie počet nenavyšujú. Ide o minimálny inventár auditovaného produktového rozsahu, nie počet všetkých funkcií PHP/Kotlin ani certifikáciu produkcie.

Stavy sú zámerne konzervatívne. `IMPLEMENTED_AND_VERIFIED` by vyžadoval bezpečný runtime dôkaz celého deklarovaného toku; v tejto read-only úlohe ho nemáme, preto **0**. `PARTIALLY_IMPLEMENTED` zahŕňa reálny UI → handler → DB/provider tok, pri ktorom chýba runtime overenie alebo časť kontraktu. `BROKEN_OR_UNSAFE` má prednosť pri doloženom bezpečnostnom probléme alebo nefunkčnej vetve; neznamená to, že každý request musí zlyhať. `DEMO_ONLY` je simulátor a `UNKNOWN` znamená nedostatok dôkazov.

| Stav | Počet oblastí |
|---|---:|
| IMPLEMENTED_AND_VERIFIED | 0 |
| PARTIALLY_IMPLEMENTED | 32 |
| BROKEN_OR_UNSAFE | 15 |
| DEMO_ONLY | 1 |
| UNKNOWN | 1 |

46 implementačných ciest = F01–F47 bez F09. Bezpečnostné problémy môžu byť spoločné viacerým oblastiam; stav PARTIALLY_IMPLEMENTED neznamená bezpečnosť priameho JDBC. Backendové testy sa nesmú vydávať za test legacy klientov.

## Rozsah a dôkazy

Nový projekt: `C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0`, HEAD `c76e55e3a1b39ecafd44760aac2b6f29bbe3cc62`, úvodný working tree čistý. Java 21 / Spring Boot 4.1.2 sú v `backend/pom.xml`; Flyway má V1–V20. `web/.gitkeep` a `mobile/android/.gitkeep` sú iba placeholdery.

Legacy: `C:/Users/Sebastián Šatan/source/repos/TAXIDO`. Projekt nemá vlastný .git; Git z tejto cesty nájde nadradený osobný repozitár. Jeho HEAD nie je verzia legacy a nepoužíva sa ako dôkaz. Žiadny legacy súbor nebol upravený ani skopírovaný. Neboli spustené endpointy, PHP/Kotlin aplikácia, crony, emulátory, deploy skripty ani DB operácie; nečítali sa databázové dáta, lokálne secret konfigurácie alebo osobné uploads.

Historický audit z 23. 10. 2026 bol východisko: [frontend analýza][L70], [business flows][L71], [katalóg obrazoviek][L69], [nálezy][L72]. Katalóg bol použitý ako mapa, nie ako dôkaz fungovania. Významné cesty boli znovu čítané v aktuálnych zdrojoch: auth, objednávka, cena, stops, driver actions, tracking, payment auth, profil/história/chat, onboarding a fleet/admin SQL. Schémové rozpory z historického auditu zostávajú historickým statickým dôkazom; aktuálna produkčná schéma nebola zisťovaná.

V Java projekte boli čítané všetky API controllery, autentifikačné filtre, DTO a rozhodujúce služby. Súčet existujúcich `backend/target/surefire-reports/TEST-*.xml`: **32 sád, 1 354 testov, 0 failures/errors/skipped**. Je to kontrola uložených výsledkov, nie nový beh. [CI workflow][N35] existuje; GitHub metadata potvrdili private `jelgorn/TAXIDO`, ale connector vrátil pri combined-status čítaní 403. Úspešné CI je používateľom dodaný baseline, nie nezávisle potvrdený aktuálny status. Starší [demo report][N37] opisuje vtedajší no-HEAD stav; dnes ho nahradil [F08 checkpoint][N36] a aktuálny Git HEAD.

## Skutočná štruktúra a navigácia

| Povrch | Autoritatívny lokálny snapshot | Obrazovky/tok |
|---|---|---|
| Customer PHP | `deployment/subdomains_20261001/customer/` | login/registracia → zakaznik_setup/ucet → zakaznik_objednat_taxi → route_review → vyber_taxi/vyber_vodica → sposob_platby → objednavka_caka/potvrdena → vodic_na_ceste/na_mieste → prebieha_jazda → platba/faktura_odoslana; bočné vetvy moje_objednavky, moje_faktury, plánovanie, reklamácie, paušál |
| Driver PHP | `deployment/subdomains_20261001/driver/` | login → registracia_vodica/vodiic_register_setup → menu/profil → vodic.php; jedna stránka obsahuje JSON actions, GPS, queue a lifecycle |
| Admin/dispečer | `deployment/subdomains_20261001/admin/admi_portal/` | dashboard, customers/drivers/vehicles, registrations/applications, orders/rides, invoices/payout_detail, pricing, managers/support, settings. [Menu][L64] a [bootstrap][L42] spájajú navigáciu s rolami. Samostatný konzistentný dispatch workspace nedoložený |
| Fleet | `deployment/subdomains_20261001/fleet/fleet_portal/` | podobné PHP kópie s fleet scope, dashboard, vodiči/autá/zákazníci, pricing, orders/rides, faktúry/performance/settings; scope treba hodnotiť po handleroch |
| Android | `app/src/main/java/eu/taxido/taxido/` | jedna zákaznícka Compose aplikácia, 58 ScreenIds; [ScreenIds][L56] + [MainApp when/currentScreen][L55]. Auth → route/map/review → taxi search → payment → requesting/pickup/arrived/trip → invoice; account/help/history/complaints/planned/chat sú bočné vetvy |
| Ďalšie povrchy | `api/`, `fleet/`, `grid/`, `tools/`; deployment b2b/fio | PHP payment/pricing/tracking API, bankový a B2B povrch, analytika/reposition a simulátory. Neboli vykonávané |
| Duplicitné snapshoty | `tmp_*`, `remote_*`, backupy, koreňové PHP | nie sú automaticky novšia alebo nasadená verzia. Inventár vychádza z pomenovaného deployment snapshotu, nie z náhodnej kópie |

**Driver Android aplikácia nie je doložená.** Prítomnosť driver detailu v zákazníckej app neznamená driver klienta. Nenašli sa ViewModel/StateFlow/NavHost v auditovaných Kotlin sources. `LoginScreens.kt` je historický prázdny artefakt; login je v AuthScreens. Verejný marketing/B2B ani bankový portál nie sú kandidáti na skoré produktové MVP; live nasadenie žiadneho lokálneho snapshotu sa nepotvrdzuje.

## Inventár funkcií

V stĺpci „Nový HTTP kontrakt“ je existujúci endpoint; `—` znamená, že ekvivalent v aktuálnych controlleroch nebol nájdený. Skrátené suffixy /start, /complete a fleet podcesty sa pripájajú k uvedenému základnému prefixu; presné request/response a všetky metódy sú v [API gap analýze](frontend-api-gap-analysis.md). M1–M4 označujú fázy z [roadmapy](frontend-mvp-roadmap.md).
| ID | Funkcia | Legacy dôkaz | Rola | Stav | Účel a implementačný dôkaz | Závislosti | Nový backend | Nový HTTP kontrakt | Chýbajúci kontrakt | UI/asset odporúčanie | Riziká | MVP priorita |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| F01 | Web registrácia a serverové email overenie | [registracia.php][L01] | Customer | PARTIALLY_IMPLEMENTED | Vytvoriť a overiť účet; hash kódu, attempts, expiry a DB update sú v PHP. | PDO, session, SMTP | Áno | POST /api/v1/auth/register; POST /api/v1/auth/verify-email | Žiadny pre základný tok; resend nie je potvrdený. | ADAPT_UI | PHP runtime DDL a viac schém; nedoložené doručenie a browser E2E. | M1 / P0 |
| F02 | Web login/session/logout | [login.php][L02] | Customer, Driver | PARTIALLY_IMPLEMENTED | Overiť heslo, založiť session a presmerovať podľa role. | PDO, PHP session, CSRF/rate limit helpers | Áno | GET /api/v1/web/auth/csrf; POST /api/v1/web/auth/login; GET /api/v1/web/auth/me; POST /api/v1/web/auth/logout | Žiadny; použiť nový cookie transport. | ADAPT_UI | Login má aj fallback pre chýbajúcu session CSRF; helper existencia nezaručuje jednotnú politiku. | M1 / P0 |
| F03 | Android login a DEV USER | [AuthScreens][L03], [checkUser][L66] | Customer | BROKEN_OR_UNSAFE | BCrypt login existuje; alternatíva odovzdá ľubovoľné zvolené customer ID. | JDBC, BuildConfig, MainApp | Áno | POST /api/v1/auth/login; GET /api/v1/auth/me | Žiadny pre login. | DO_NOT_REUSE | DEV bypass bez DEBUG gate; klientská kontrola hesla a priamy DB účet nie sú dôveryhodná session. | M4; login mechanizmus pre M3 / P0 |
| F04 | Android registrácia/OTP | [VerificationScreen][L04], [MainApp][L05], [registerUser][L67] | Customer | BROKEN_OR_UNSAFE | Formulár a DB INSERT existujú; kód sa generuje a porovnáva v klientovi. | JDBC, SMTP z klienta | Áno | POST /api/v1/auth/register; POST /api/v1/auth/verify-email | Žiadny; serverový 43-znakový token namiesto legacy 6 číslic. | ADAPT_UI | OTP možno obísť modifikovaným klientom; nepoužiť odosielanie emailu ani DB writer. | M4 / P1 |
| F05 | Customer profil, heslo a fotografia | [get/updateUserProfile][L07], [AuthScreens][L03] | Customer | PARTIALLY_IMPLEMENTED | Čítanie/úprava profilu cez helper; formuláre obsahujú aj foto a heslo. | JDBC, upload API, formuláre | Čiastočne | GET/POST/PATCH /api/v1/customers/me; POST /api/v1/web/auth/password-reset/request; POST /api/v1/web/auth/password-reset/confirm | Foto/upload, zmena emailu a samostatná authenticated password-change chýbajú; reset existuje. | ADAPT_UI | Caller-supplied userId; necieliť MVP na všetky osobné a bankové legacy polia. | M1 základ / P0; rozšírenia neskôr |
| F06 | Adresa, GPS/map picker a route review | [web route][L08], [RouteScreens][L09] | Customer | PARTIALLY_IMPLEMENTED | Adresné návrhy, mapa, body a prehľad trasy majú reálne provider volania. | Nominatim/Geocoder, OSRM, Leaflet/osmdroid | Čiastočne | POST /api/v1/quotes | Adresné search/reverse API chýba; map tiles sú provider rozhodnutie; routing adaptér už existuje. | ADAPT_UI | Neoverené verejné provider limity a fallbacky; nepoužiť odhad vzdialenosti na výpočet ceny. | M1 mapové body; adresy M1 pilot / P0 |
| F07 | Zastávky v trase a ich uloženie | [RouteScreens][L09], [of_order_create/load][L10] | Customer | BROKEN_OR_UNSAFE | Editor a INSERT sú reálne, web používa stopky_json filtrované podľa stĺpcov. | Session draft, DB schéma, routing | Áno | POST /api/v1/quotes (stops); POST /api/v1/bookings | Žiadny pre najviac 8 VIA bodov; adresné mená nie sú v BookingStop. | ADAPT_UI | Historický schema audit dokladá stratu štruktúrovaných stops; aktuálnu produkčnú schému sme nečítali. | M1 / P1 |
| F08 | Základná cenová ponuka | [pricing_engine][L11], [TaxiSearch][L12] | Customer | PARTIALLY_IMPLEMENTED | Dosiahnuteľný výpočet km, minimum a DPH; UI zobrazí cenu. | PHP tarifa, routing; lokálne fallback ceny | Áno | POST /api/v1/quotes; GET /api/v1/quotes/{id} | Žiadny HTTP gap; schválená tarifa/provider/coverage musia byť nastavené. | ADAPT_UI | Klient môže použiť vlastný odhad; nový klient smie potvrdiť iba serverový quote. | M1 / P0 |
| F09 | Dynamická/market/traffic cenotvorba | [pricing_engine return][L11] | Customer, Admin | BROKEN_OR_UNSAFE | Výpočtový kód za nepodmieneným return sa pri tejto ceste nevykoná. | Externé signály, PHP engine | Nie; zámerne základná tarifa | — | Produktové rozhodnutie, nie frontend blocker. | DO_NOT_REUSE | Existencia faktorov nie je aktívna dynamická cena; nezapočítané medzi 46 dosiahnuteľných schopností. | Mimo MVP / P3 |
| F10 | Výber kategórie vozidla | [TaxiSearch][L12], [of_online_taxis][L13] | Customer | PARTIALLY_IMPLEMENTED | Filtrovanie triedy a prepočet/prezentácia výsledku. | Online autá, tarifa | Áno pre quote; nie živý katalóg dostupnosti | POST /api/v1/quotes (vehicleCategory) | Živá dostupnosť kategórií nie je API; na základné nacenenie netreba nový endpoint. | ADAPT_UI | Štyri API kategórie nie sú prísľub dostupného auta; žiadny vymyslený ETA. | M1 / P1 |
| F11 | Výber konkrétneho auta/vodiča, detaily | [of_online_taxis][L13], [TaxiSearch][L12] | Customer | PARTIALLY_IMPLEMENTED | DB online zoznam a selected_taxi sa prenáša do objednávky. | DB vodiči/autá/fotky/hodnotenia | Nie ako customer výber | — | Customer katalóg/detail ani požiadavka konkrétneho vodiča neexistujú; nejde o nutnú MVP funkciu. | DEFER | Legacy priame priradenie obchádza vlastníctvo dispatchu; nepoužiť náhodné ETA/default rating. | Mimo M1 / P2 |
| F12 | Vytvorenie okamžitej objednávky | [of_order_create][L10], [payment step][L14] | Customer | BROKEN_OR_UNSAFE | Reálny INSERT NOVA, snapshot a následný redirect/platba. | Session draft, PDO, cena z draftu | Áno bezpečnejším kontraktom | POST /api/v1/bookings | Žiadny; quoteId + CASH + Idempotency-Key. | REIMPLEMENT | Legacy prijíma klientskú cenu/driverId; objednávka vzniká pred GoPay úspechom, bez ekvivalentnej receipt idempotencie. | M1 / P0 |
| F13 | Čakanie, stav a navigácia aktívnej jazdy | [of_order_load/target][L15], [MainApp][L55] | Customer | PARTIALLY_IMPLEMENTED | Serverové načítanie/polling a vetvenie obrazoviek podľa stavu. | PHP session alebo JDBC, polling | Áno pre známe bookingId | GET /api/v1/bookings/{id} | Customer active/list recovery chýba; customer DTO neobsahuje priradeného vodiča/auto/ETA. | ADAPT_UI | Legacy má viac normalizácií stavov; nový UI musí iba zobraziť autoritatívny response. | M1 / P0 |
| F14 | Zrušenie customer objednávky | [of_order_cancel][L16] | Customer | BROKEN_OR_UNSAFE | DB update storna a poplatku je implementovaný. | PDO, email, legacy fee pravidlá | Áno v užšom rozsahu | POST /api/v1/bookings/{id}/cancel | MVP umožní iba SEARCHING; storno po ASSIGNED ani výpočet fee nie sú kontrakt. | REIMPLEMENT | Read-then-write bez atomickej podmienky stavu; nepreberať legacy poplatky ani rušenie IN_PROGRESS. | M1 / P0 |
| F15 | Customer potvrdenie nástupu/ukončenia | [boarding][L17], [completeRideFromCustomerApp][L57] | Customer | BROKEN_OR_UNSAFE | Customer má vlastné zápisy lifecycle; Kotlin pri zakázanom prechode iba zaloguje warning. | JDBC/PDO, ďalší stavový automat | Nie pre customer mutáciu; driver lifecycle áno | POST /api/v1/drivers/me/bookings/{bookingId}/start; POST /api/v1/drivers/me/bookings/{bookingId}/complete | Žiadny nový customer writer nenavrhovať. | DO_NOT_REUSE | Customer nesmie meniť driver execution fakty; prechodové pravidlá a capacity vlastní backend. | M2 driver ovládanie / P0 |
| F16 | Hotovosť a zobrazenie platobnej metódy | [sposob_platby][L14] | Customer, Driver | PARTIALLY_IMPLEMENTED | CASH vetva uloží metódu a pokračuje k objednávke. | Objednávka, legacy platobné stĺpce | Áno pre metódu; nie settlement | POST /api/v1/bookings (paymentMethod=CASH) | Potvrdenie prijatia hotovosti/rekonciliácia nie sú API; nie sú nutné pre interný lifecycle test. | ADAPT_UI | CASH ani COMPLETED neznamenajú PAID; faktúru ani úhradu nevymýšľať. | M1 / P0; pilot cash postup |
| F17 | GoPay create/status/return/webhook | [gopay auth][L18], [payment step][L14] | Customer | BROKEN_OR_UNSAFE | Volania providera a ukladanie stavu sú v kóde; sandbox E2E neoverený. | GoPay, DB, webhook, provider credentials | Nie | — | Celý autorizovaný payment kontrakt chýba; odložiť. | DO_NOT_REUSE | Spoločný app key nie je identita; auth fail-open pri prázdnom kľúči; web payment gate je nesúladný. | Mimo MVP / P3 |
| F18 | Uložené karty, preferencia a recurrence | [payment_method_select][L19] | Customer | BROKEN_OR_UNSAFE | Handler mení default kartu a preferenciu v transakcii. | GoPay IDs, DB, spoločný app key | Nie | — | Owner-scoped payment-method API neexistuje. | DO_NOT_REUSE | customer_id sa preberá zo vstupu; aplikácia nemá dôveryhodné individuálne oprávnenie. | Mimo MVP / P3 |
| F19 | QR/Fio bankové platby a matching | [QR create][L20], [Fio create][L21] | Customer, finance/admin | BROKEN_OR_UNSAFE | QR session a bankový payment command majú vykonateľné handlery. | Fio/GoPay config, banka, DB, worker | Nie | — | Bankové/QR API a settlement chýbajú; odložiť. | DO_NOT_REUSE | Citlivé finančné operácie cez app key; neoverená auth, provider prevádzka a idempotencia. | Mimo MVP / P3 |
| F20 | Customer história a filtre | [getCustomerOrderHistory][L22] | Customer | PARTIALLY_IMPLEMENTED | Query + UI filtre existujú, Kotlin query začína FROM faktura, nie všetky objednávky. | JDBC, faktúry, filtre | Iba detail známeho ID | GET /api/v1/bookings/{id} | Paginovaný owner-scoped zoznam + active discovery chýbajú. | ADAPT_UI | Bez faktúry môže jazda z histórie vypadnúť; netvoriť frontend históriu zo zoznamu lokálnych ID. | M1 recovery P0; plná história P2 |
| F21 | Faktúry: detail/prehľad/email | [getInvoiceFullDetail][L23], [payout detail][L48] | Customer, Admin, Fleet | PARTIALLY_IMPLEMENTED | DB read/render a email dispatch existujú. | DB faktúra, SMTP, server sender | Nie | — | Faktúra, účtovný doklad a doručenie nie sú Java API. | DEFER | Účtovné invarianty ani exactly-once mail neoverené; nekopírovať finančné či osobné dáta. | Mimo M1 / P2; pilot rozhodnutie |
| F22 | Hodnotenie jazdy a sprepitné | [rateRide][L24], [tip API caller][L25] | Customer | PARTIALLY_IMPLEMENTED | INSERT rating a HTTP tip caller existujú. | Jazda/objednávka, payment/DB | Nie | — | Owner-scoped rating/tip kontrakt chýba. | DEFER | Rating writer používa iba orderId; klientská finálna suma/tip nesmie určovať úhradu. | Mimo MVP / P3 |
| F23 | Plánovaná jazda: uložiť/list/edit/storno/email | [createPlannedRide][L26], [cancel handler][L27] | Customer, Driver | PARTIALLY_IMPLEMENTED | Reálne zápisy, ownership select a email; viac DB rezervácií. | PDO/JDBC, plánované tabuľky, SMTP | Nie | — | scheduledAt ani plánovaná rezervácia nie sú v BookingRequest. | ADAPT_UI | Nesmie sa zameniť SEARCHING okamžitá objednávka za budúcu rezerváciu; modely sú duplicitné. | Po M4 / P2 |
| F24 | Promo kódy a redeem | [validatePromoCode][L28] | Customer | PARTIALLY_IMPLEMENTED | DB validácia a createOrder redeem cesta sú implementované. | Promo tabuľky, cena, DB transakcia | Nie | — | Promo quote/redeem kontrakt chýba. | DEFER | Rozdielne dĺžky polí podľa historického schema auditu; nespojiť s lokálnym zľavovým výpočtom. | Mimo MVP / P3 |
| F25 | Mesačný paušál/balíky | [zakaznik_pausal][L29] | Customer | PARTIALLY_IMPLEMENTED | INSERT/UPDATE balíka, platba a spotreba jázd existujú. | GoPay, DB, pricing | Nie | — | Package lifecycle/entitlement API chýba. | DEFER | Druhá cenová/payment vetva a runtime DDL; neoverené súbežné čerpanie. | Mimo MVP / P3 |
| F26 | Reklamácie a výber jazdy | [createComplaint][L30], [web callback][L68] | Customer, Fleet/Admin | PARTIALLY_IMPLEMENTED | DB insert/read a web AJAX flow existujú. | DB reklamácie, session, owner/order | Nie | — | Owner/scoped complaint CRUD/thread API chýba. | ADAPT_UI | Mobilný userId nie je serverová autorizácia; v MVP prevádzkový kontakt určiť samostatne. | Po M1 / P2 |
| F27 | Textový chat s dispečingom/vodičom | [sendMessage][L32], [getChatMessages][L65] | Customer, Driver/dispatch | PARTIALLY_IMPLEMENTED | Text sa zapisuje/číta z DB, UI polluje. | JDBC, DB správy a kontakty | Nie | — | Autorizovaná konverzácia a doručovanie chýbajú. | DEFER | Chat automaticky zbiera rozsiahly identifikačný/lokalizačný kontext; minimalizovať údaje. | Mimo MVP / P3 |
| F28 | Chat príloha/foto | [sendAttachment][L31] | Customer | PARTIALLY_IMPLEMENTED | UI uloží text [FILE] s lokálnym URI; upload prenos súboru tu nie je. | Android content URI, DB text | Nie | — | Bezpečný upload/download a access policy chýbajú. | REIMPLEMENT | Lokálny URI nie je prenositeľná príloha; existencia pickeru nedokazuje doručenie. | Mimo MVP / P3 |
| F29 | Driver registrácia/profil/doklady | [vodiic_register_setup][L33] | Driver, Admin/Fleet | PARTIALLY_IMPLEMENTED | Formulár, draft, foto a dokladové DB zápisy existujú. | PHP session, uploads, schema helpers | Čiastočne cez ADMIN onboarding | POST /api/v1/admin/drivers; POST /api/v1/admin/drivers/{id}/approve; GET /api/v1/drivers/me | Self-service submission/upload a preukázaná kontrola dokladov chýbajú; admin approval existuje. | ADAPT_UI | Legacy množstvo osobných polí nekopírovať; approve v Java nepreukazuje reálnu dokladovú spôsobilosť. | M2 admin; M3 profil / P0 |
| F30 | Driver online/offline | [set_status][L34] | Driver | PARTIALLY_IMPLEMENTED | JS prepínač volá POST a mení dostupnosť v DB. | Session, vozidlo, vodič | Iba interná ADMIN služba | GET /api/v1/drivers/me (read); HTTP write — | Driver self-service kontrakt + serverové eligibility pravidlá chýbajú. | REIMPLEMENT | DriverService.setOnline vyžaduje ADMIN; nestačí vystaviť ho ako driver controller. | M2 / P0 |
| F31 | GPS ingest a poloha vodiča | [save_location][L35], [geolocation callback][L41] | Driver | PARTIALLY_IMPLEMENTED | Geolocation posiela lat/lng a PHP zapisuje DB. | Browser permission, DB, sieť | Nie | — | Autorizovaný ingest, čerstvosť, rate/retention a presnosť chýbajú. | REIMPLEMENT | Validácia session existuje, produkčný GPS/runtime/privacy neoverené; offline súradnice môžu byť staré. | M4 / P2; pilot UX rozhodnutie |
| F32 | Customer/public tracking a zdieľanie | [public_tracking_snapshot][L36] | Customer, anonymný | BROKEN_OR_UNSAFE | Query vráti jazdu, obe polohy a auto/vodiča podľa order_id. | DB, snapshot polling | Nie | — | Owner-scoped tracking API chýba; verejné zdieľanie len samostatný schválený návrh. | DO_NOT_REUSE | Žiadna session ani share-token podmienka v query; enumerácia jazdy a únik lokalizácie. | M4 / P2 |
| F33 | Driver objednávky/ponuky a accept/decline | [accept/reject][L37] | Driver | PARTIALLY_IMPLEMENTED | Session, FOR UPDATE objednávky, update a offer log existujú. | Driver PHP action API, DB kapacita | Áno pre existujúce ponuky | GET /api/v1/drivers/me/offers; GET /api/v1/drivers/me/offers/{offerId}; POST /api/v1/drivers/me/offers/{offerId}/accept; POST /api/v1/drivers/me/offers/{offerId}/decline | Bezpečný offer-create a operátorský queue chýbajú. | ADAPT_UI | COUNT obsadenosti nie je spoločný driver-slot lock; legacy reject môže rušiť objednávku. | M2 / P0 |
| F34 | Driver arrival/start/finish | [arrival/start][L38], [finish][L39] | Driver | BROKEN_OR_UNSAFE | Reálne mutácie, jazdy/faktúra a log; finish povolí aj PRIJATA. | PHP action API, DB, duplicitné stavy | Áno cez autoritatívny Java lifecycle | POST /api/v1/drivers/me/bookings/{bookingId}/arrive; /start; /complete; GET /api/v1/drivers/me/active-booking | Žiadny pre execution; kontakt zákazníka v DriverBookingView chýba. | ADAPT_UI | Legacy arrival už mení VYKONAVANA; nepreberať tieto prechody ani samostatný completion writer. | M2 / P0 |
| F35 | Offline fronta a auto accept/reject | [Sync/localStorage][L40] | Driver | PARTIALLY_IMPLEMENTED | Lokálna queue a automatické JS callbacky sú implementované. | localStorage, navigator.onLine, PHP requests | Nie pre automatiku; retry existujúcich akcií áno | Existujúce /offers/{offerId}/accept a /decline | Žiadny nový offline business endpoint; recovery cez serverové čítanie. | DO_NOT_REUSE | navigator.onLine negarantuje doručenie; starý offer/driver queue môže byť neplatný, bez session izolácie. | M3 ručné retry / P1; automatiku odložiť |
| F36 | Driver mapové ovládanie/zvuk/navigácia | [driver UI/callbacks][L41] | Driver | PARTIALLY_IMPLEMENTED | Browser geolocation, mapa a lifecycle tlačidlá sú previazané s akciami. | Leaflet/browser, externé nav odkazy, audio | Čiastočne; body a lifecycle sú v API | GET /api/v1/drivers/me/active-booking | Živá mapa/GPS nie; externá navigácia z autorizovaných bodov nevyžaduje nový backend. | ADAPT_UI | Zvuk nie je garantovaná push notifikácia; neukazovať vymyslenú polohu ani ETA. | M3 základ / P1 |
| F37 | Admin/dispečer login a role | [bootstrap][L42], [layout][L64] | Admin, manager, dispecer, guest | BROKEN_OR_UNSAFE | Guard a menu existujú; internalRoles zahŕňa guest. | PHP sessions, interni_uzivatelia | Áno len cieľové role a scope | GET /api/v1/web/auth/me; POST /api/v1/web/auth/login | Samostatná DISPATCHER rola neexistuje; pre prvý pilot použiť ADMIN. | REIMPLEMENT | Login guard nie je oprávnenie každej akcie; legacy role nemapovať automaticky. | M2 / P0 |
| F38 | Admin správa zákazníkov | [edit_customer][L43] | Admin/legacy interné role | BROKEN_OR_UNSAFE | SELECT/UPDATE zákazníka, preferencia, CSRF a formulár existujú. | PDO, bootstrap login | Nie ako admin customer CRUD | — | Admin customer list/detail/edit nie sú API; mimo prvého dispatch minima. | ADAPT_UI | Táto cesta nemá doložený edit-permission guard nad guest; Java /customers/me nie je ekvivalent admin CRUD. | Po MVP / P2 |
| F39 | Admin vodiči/vozidlá/schvaľovanie/priradenie | [admin add_driver](<C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/admin/admi_portal/add_driver.php:230>), [admin add_vehicle](<C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/admin/admi_portal/add_vehicle.php:142>), [fleet driver CRUD][L46] | Admin, Fleet | PARTIALLY_IMPLEMENTED | Legacy portál má CRUD a väzby vodiča/auta, stav a doklady. | PDO, fleet väzby, uploads | Áno pre základný ADMIN tok | POST /api/v1/admin/drivers; POST /api/v1/admin/vehicles; POST /api/v1/admin/drivers/{id}/vehicle-assignments; GET /api/v1/admin/drivers/{id}; GET /api/v1/admin/vehicles/{id} | Globálne list/search a dokumenty chýbajú; create/approve/activity/end už sú. | ADAPT_UI | Žiadne priame role/DB zápisy z klienta; oddeliť approval, aktivitu a online. | M2 / P0 |
| F40 | Admin orders/rides a priame editácie | [orders][L44], [edit_order UPDATE](<C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/admin/admi_portal/edit_order.php:79>) | Admin, Dispečer | BROKEN_OR_UNSAFE | Prehľady/joiny a editovacie PHP stránky existujú. | DB order/ride/fleet map | Čiastočne detail a recovery | GET /api/v1/admin/bookings/{bookingId}; POST /api/v1/admin/bookings/{bookingId}/abort | Queue/list/candidate read model chýba; ľubovoľné status/price editovanie nenavrhovať. | ADAPT_UI | Legacy editácia stavov/ceny nesmie nahradiť lifecycle; ADMIN abort je samostatný privilegovaný use case. | M2 / P0 |
| F41 | Admin pricing editor | [add_pricing][L45] | Admin, legacy Fleet | PARTIALLY_IMPLEMENTED | Validácia, INSERT a CRUD tarifných záznamov existujú. | PDO, regióny, cenník | Áno pre draft/activate/retire | POST /api/v1/admin/pricing/tariffs; POST /api/v1/admin/pricing/tariffs/{id}/activate; POST /api/v1/admin/pricing/tariffs/{id}/retire | Tariff GET/list/version browse chýba; command response už vracia tarifu. | ADAPT_UI | Legacy delete/default tarif sa nesmie preniesť na immutable Java verzie ani na Fleet správcu. | M2 príprava; editor P1 |
| F42 | Fleet scope, vodiči/vozidlá/členovia | [fleet driver scope][L46], [FleetPolicy][N22] | Fleet správca, Admin | PARTIALLY_IMPLEMENTED | Niektoré legacy CRUD kontrolujú fleet_vodic; rozsah nie je jednotný. | PHP bootstrap, fleet map tabuľky | Áno cez scope a affiliations | GET /api/v1/fleets; GET /api/v1/fleets/{id}/members; /drivers; /vehicles; POST /api/v1/admin/fleets; /{id}/managers; /{id}/drivers; /{id}/vehicles | Žiadny pre základné väzby; globálny onboarding nie je právom každého managera. | ADAPT_UI | Legacy fleet performance nemá WHERE fleet; nový scope musí rozhodovať server, nie menu/filter. | M2 prevádzková príprava / P1 |
| F43 | Dashboard, performance, invoice/payment detail | [performance query][L47], [payout_detail][L48] | Admin, Fleet | PARTIALLY_IMPLEMENTED | Agregované SQL a rendering existujú. Payout Detail zobrazuje faktúru/platbu, nevypláca peniaze. | DB objednávky/jazdy/faktúry/platby | Nie pre reporty/payout | — | Scoped analytika a finančné vyúčtovanie chýbajú; nie execution blocker. | DEFER | Násobiaci JOIN môže skresliť counts; fleet query je globálna. Názov payout nie je settlement. | Po MVP / P3 |
| F44 | Interní používatelia a správcovia | [support.php update][L49] | Admin/interné role | PARTIALLY_IMPLEMENTED | support.php obsahuje skutočný CRUD interni_uzivatelia, nie dôkaz helpdesk ticketingu. | PDO, role, bootstrap | Čiastočne grant/revoke Fleet managera | POST /api/v1/admin/fleets/{id}/managers; POST /api/v1/admin/fleets/{id}/managers/{accountId}/revoke | Všeobecný internal-user admin CRUD chýba; prvý ADMIN je offline bootstrap. | REIMPLEMENT | Nesmie vzniknúť verejný create ADMIN endpoint; názvy stránok nevypovedajú o účele. | M2 existujúce grants; zvyšok P3 |
| F45 | Emailové a lokálne notifikácie | [planned mail][L50], [CommonComponents][L51] | Customer, Driver | PARTIALLY_IMPLEMENTED | SMTP/email helpers, stavové oznámenia a lokálny zvuk existujú. | SMTP, polling, MainActivity audio | Identity email áno; ride notifications nie | POST /api/v1/auth/register; POST /api/v1/auth/verify-email; stav cez GET /api/v1/bookings/{id} | Ride email/push/SSE chýbajú; foreground polling možno implementovať dnes. | REIMPLEMENT | Žiadny SMTP secret v klientovi; zvuk ani email nie sú potvrdenie business prechodu. | M1 polling P0; push P2 |
| F46 | Pomoc, i18n, cenníky a spoločné UI | [I18n][L52], [CommonComponents][L51], [ScreenIds][L56] | Customer | PARTIALLY_IMPLEMENTED | Preklady, help/menu/price list a stavové komponenty sú v Compose navigácii. | Android resources, jazykový pack/DB | Čiastočne profil sk/en, quote | PATCH /api/v1/customers/me (preferredLanguage); POST /api/v1/quotes | Dynamický language-pack/public price-list API chýba; lokálne UI texty netreba blokovať API. | ADAPT_UI | Nevynášať kontakty/copy/ukážkové cenníky ako potvrdené produktové údaje. | M1 minimum / P1 |
| F47 | Reposition odporúčania/stanovištia | [driver_reposition_get][L53] | Driver, Fleet | PARTIALLY_IMPLEMENTED | Handler naozaj číta assigned/global odporúčania s TTL; kvalita generovania neoverená. | Recommendation tabuľky, analytické nástroje, app key | Nie | — | Autorizovaný recommendation kontrakt chýba. | DEFER | Driver ID vo vstupe a shared key; skóre/confidence nie sú dôkaz účinnej predikcie. | Mimo MVP / P3 |
| F48 | Simulovaná jazda/driver emulator | [driver_emulator][L54] | Developer/operator | DEMO_ONLY | Python orchestruje SQL a simulované lifecycle kroky; nejde o distribuovaný driver klient. | Priamy DB prístup, simulované polohy, nástroje | Nový izolovaný harness existuje | Nie produktové API; [BackendDemoIntegrationTest][N33] | Testový offer/online bridge nesmie byť produkčný kontrakt. | DO_NOT_REUSE | Produkčné defaulty nástrojov a DB writers; nespustené. Simulácia nepreukazuje reálnu jazdu. | Iba referencia testov / P3 |
| F49 | Jednotný produkčný automatický matching | [flow audit][L71], [driver flow][L37] | Dispatch | UNKNOWN | Nájdené selected_taxi, ponuky a emulátorové pick_driver; jeden konzistentný produkčný matcher nedoložený. | Kandidáti, online, eligibility, recovery | Nie; iba interné vytvorenie ponuky | — | Bezpečný operátorský tok najprv; automatiku odložiť. | DEFER | Nezamieňať klientský výber alebo simulator za produkčný matcher. | M2 manuálny dispatch / P0 |

## Znovupoužitie A — vizuálne assety

Toto sú kandidáti z aktuálnych súborov, nie súhlas s právami tretej strany ani výsledok vizuálneho/a11y testu. Žiadny asset sa v tejto etape nekopíruje. Pred prevzatím skontrolovať vlastníctvo/licenciu, rozmery, variant, metadáta a obsah; osobné fotografie a údaje sú vylúčené.

| Kandidát a dôkaz | Odporúčanie | Konkrétny postup a hranica |
|---|---|---|
| [Customer logo horizontal black](<C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/taxido_logo_horizontal_black.png>), [yellow circle](<C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/taxido_logo_horizontal_yellow_circle.png>), [Android app logo](<C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/res/drawable/taxido_logo_app.png>) | REUSE_ASSET | Vybrať jednu schválenú značkovú verziu pre každý povrch; preniesť iba samotný obrázok, nie PHP template/remote URL |
| [Favicon SVG](<C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/favicon-taxido.svg>), Android [visibility vector](<C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/res/drawable/ic_visibility.xml>) a [volume vector](<C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/res/drawable/ic_volume_up.xml>) | REUSE_ASSET | Overiť pôvod a čitateľnosť. Android XML nie je web SVG; web ikonu odvodiť v zodpovedajúcom formáte, neportovať XML ako HTML |
| [login-bg-bratislava.png](<C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/login-bg-bratislava.png>) | DEFER | Dekoratívne pozadie nie je nutné pre M1. Až po overení práv/veľkosti, bez zhoršenia kontrastu a výkonu |
| [Font configuration][L60], [web CSS][L62] | ADAPT_UI | Android používa FontFamily.SansSerif, web Arial/Helvetica/sans-serif; v preverovaných resource cestách nebol nájdený vlastný font bundle. Preniesť typografickú hierarchiu, neťahať nový font bez potreby |
| [colors.xml][L59], [CSS tokens][L62] | ADAPT_UI | Android taxi yellow #FBC02D, web #f7c52b/#ffd84d a tmavé #111827. Zjednotiť jeden schválený token set; overiť kontrast textu/ikon aj bez farby. Nie je hotový jednotný design systém |
| [Theme.kt][L61] | DO_NOT_REUSE | Material scheme stále používa Purple/Pink template; dynamické farby sú vypnuté, časti UI však berú žltú z resources. Nekopírovať rozpor do novej aplikácie |
| [Map picker/route UI][L09], [Leaflet helper][L63] | ADAPT_UI | Prevziať rozlíšenie pickup/via/dropoff, panel trasy, legendu a stavy oprávnenia. Mapová knižnica/tiles sa schvália osobitne; atribúcia providera musí zostať |
| [Live tracking helper][L36], [lokálna cena][L10] | DO_NOT_REUSE | UI markup nezbavuje callbacky neautorizovaného trackingu a lokálneho cenového rozhodovania; prepojiť iba nové DTO |
| GoPay logá/QR, provider značky | DEFER | M1 je CASH; nepoužiť provider tlačidlá, ktoré naznačujú funkčnú integráciu |
| uploads, fotky zákazníkov/vodičov/vozidiel, faktúry, snapshoty dát | DO_NOT_REUSE | Osobné/prevádzkové údaje nepatria medzi seed ani reusable assets; nečítané a nekopírované |

## Znovupoužitie B — používateľské toky

| Tok | Odporúčanie | Čo zachovať a čo presne nahradiť |
|---|---|---|
| Registrácia a verifikácia [L01][L01] [L04][L04] | ADAPT_UI | Formulár → neutrálne potvrdenie → email/token formulár → login. Reimplementovať serverové HTTP overenie; neprenášať klientský OTP/SMTP, legacy role/fleet voľbu ani dlhý osobný formulár |
| Login/session [L02][L02] [L03][L03] | REIMPLEMENT | Zachovať účel a vizuálnu hierarchiu; používať cookie+CSRF alebo bearer. DEV_USER_PICKER a loggedUserId ako session zrušiť v novom návrhu |
| Objednávka [L10][L10] [L14][L14] | ADAPT_UI | Trasa → kategória → platná cenová ponuka → potvrdenie CASH → stav. Žiadny customer výber driverId a žiadna klientská price write |
| Výber zastávok [L09][L09] | ADAPT_UI | Usporiadaný pickup/via/dropoff editor, limit podľa API (8 via), validácia susediacich duplicitných bodov, jeden nový quote po zmene |
| Potvrdenie ceny [L11][L11] | REIMPLEMENT | Zobraziť sumy/DPH/menu a expiresAt zo servera; po zmene trasy/kategórie zahodiť starý quote. Žiadny lokálny tarifný fallback |
| Auto/kategória [L12][L12] [L13][L13] | ADAPT_UI | V M1 len kategória z explicitného API enumu; dostupnosť sa nesmie predstierať. Konkrétne auto/driver detail DEFER do bezpečného read modelu |
| Prijatie/odmietnutie vodičom [L37][L37] | ADAPT_UI | Ponuka a ručné potvrdenie; actionable/effectiveStatus/expiry zo servera. Reimplementovať API mutácie a obnovu po konflikte, neprenášať COUNT kapacity/auto-accept |
| Arrival → start → complete [L38][L38] [L39][L39] | ADAPT_UI | Jasné tri akcie s loading/error a potvrdeným výsledkom. Použiť nové serverové stavy, timestamps a receipts; nepoužiť legacy stavovú sémantiku |
| História/profil [L07][L07] [L22][L22] | ADAPT_UI | Základný profil cez /me dnes; história až owner-scoped list. Faktúrový query nie je kompletná história jázd |
| Platby/karty/QR [L18][L18] [L19][L19] [L20][L20] | DO_NOT_REUSE | Bezpečnostná hranica je chybná; pre M1 iba nový CASH kontrakt. Budúca provider integrácia je samostatný serverový návrh |
| Naplánované jazdy/promo/paušál [L26][L26] [L28][L28] [L29][L29] | DEFER | Zachovať auditované požiadavky do neskoršieho backlogu; nevytvárať imitáciu na klientovi |

## Znovupoužitie C — Kotlin Compose

| Kandidát | Odporúčanie | Posúdenie |
|---|---|---|
| [ScreenIds][L56] / [MainApp navigácia][L55] | REIMPLEMENT | Vlastný when + previousScreen + globálny rememberSaveable. Znovu použiť iba mapu používateľských zámerov; nový malý Navigation Compose graph pre auth/profile/offers/active ride, bez DEV routes |
| [OperationStatusBadge][L51] | ADAPT_UI | Takmer prezentačný komponent, no text berie z globálneho AppI18n. Extrahovať stav/text/callback ako vstupy, zjednotiť rozmery a prístupné pomenovanie |
| [Header/Footer][L51] | ADAPT_UI | Logo/layout môžu poslúžiť. Komponenty priamo volajú MainActivity sound/menu a majú pevný kontakt; tieto väzby nepoužiť, pripraviť obyčajné callbacky a schválený obsah |
| ProfileTextField a formuláre v [AuthScreens][L03] | ADAPT_UI | Prezentačné časti odpojiť od DB/helpera, pridať field errors a správny focus/keyboard; dátový profil výrazne zúžiť podľa Java kontraktu |
| [Type.kt][L60] / resource logo | ADAPT_UI / REUSE_ASSET | Typografická hierarchia + overené brand bitmapy; nie celá template Theme.kt |
| ViewModel štruktúra | REIMPLEMENT | V prehľadanom app/src/main/java nie je ViewModel/StateFlow implementácia. Nie je čo portovať; navrhnúť jeden malý ViewModel na feature, immutable UI state a udalosti |
| [MainApp state][L55] | REIMPLEMENT | rememberSaveable/SharedPreferences držia identity ID, cenu a lifecycle. Uložiť len navigačný/draft UI stav; serverový booking po obnove znovu načítať, identitu overiť cez /me |
| [DatabaseHelper][L06] | DO_NOT_REUSE | JDBC + DB credentials/DDL + klientská autentifikácia/pricing/lifecycle + HTTP provideri v jednej triede. Nahradiť REST clientom a tenkými feature repositories, bez DB/SMTP/provider secrets |
| [OrderTransition][L58] / [customer complete][L57] | DO_NOT_REUSE | Druhý stavový automat a warning namiesto odmietnutia. DTO status možno mapovať na UI text/akcie, ale nesmie vytvoriť nezávislé oprávnenie alebo prechod |
| [RouteScreens][L09] / map widget | ADAPT_UI | Znovu zostaviť prezentačné ovládanie nad DTO. Nevynášať HTTP geocoding/pricing fallback a legacy location singleton do nového ViewModel |
| [Chat prílohy][L31] | REIMPLEMENT | content URI uložený ako text nie je zdieľateľný upload. Chat aj attachment transport DEFER mimo MVP |

## Hranice bezpečného prenesenia

Prenášať najmä brand assety a poradie používateľských krokov, prípadne malé odpojené prezentačné Compose prvky. **Žiadny automatický port PHP/Kotlin business kódu.** Neprenášať DB credentials/JDBC, SQL business writery/DDL, DEV bypass, klientské OTP, verejný tracking podľa ID, provider/app secrets, platobné auth, cenové fallbacky, OrderTransition ani offline business queue. Hodnoty secrets sa v reporte neuvádzajú.

Presný plán novej klientovej architektúry, MVP a reviewovateľných Issues je v [roadmape](frontend-mvp-roadmap.md); kontraktové blockery a existujúce ekvivalenty v [API analýze](frontend-api-gap-analysis.md).

## Spresnenia potvrdené novým čítaním zdrojov

- Kotlin `getCustomerOrderHistory` dnes začína query `FROM faktura` a LEFT JOIN na objednávku [L22][L22]. Historický slovný opis „história z objednavky“ je nepresný; záznam bez faktúry nemusí byť v tejto histórii.
- Fleet performance má globálny SELECT a viacnásobný JOIN bez fleet WHERE [L47][L47]. Niektoré fleet CRUD scope majú [L46][L46]; nemožno preto označiť celý fleet portál ani za jednotne scopovaný, ani paušálne za úplne bez kontrol.
- `payout_detail.php` číta faktúru/platbu [L48][L48]; nie je dôkaz skutočnej výplaty vodiča. `support.php` obsahuje CRUD interných účtov [L49][L49], nie automaticky helpdesk.
- Driver PHP overuje session rolu aj aktívnosť účtu; iba single-session guard je [zakomentovaný](<C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/driver/vodic.php:88>). To nie je dôkaz úplne anonymných driver actions. Samostatná jednotná CSRF kontrola actions nie je v čítanej ceste doložená.
- [markOrderReadyForDispatch](<C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt:6223>) umožňuje aj ZRUSENA → NOVA, ak je nastavený payment-obligation timestamp. Tento mechanizmus a customer completion writer sa nesmú preniesť; potvrdenie záväzku nie je potvrdenie úhrady.
- [GoPay webhook](<C:/Users/Sebastián Šatan/source/repos/TAXIDO/api/gopay_webhook.php:63>) načítava stav od providera, čo je správnejšie než dôvera samotnému callback payloadu. Neodstraňuje to chybnú app autorizáciu ani riziko ukladania všetkých HTTP hlavičiek [webhook logger](<C:/Users/Sebastián Šatan/source/repos/TAXIDO/api/gopay_webhook.php:40>).

## Kontrola tejto etapy

Záverečná kontrola prešla: 3 dokumenty, 128 platných lokálnych zdrojových/asset odkazov vrátane platnosti čísel riadkov, 49 unikátnych F-ID a 26 unikátnych plánovaných I-ID. Markdown tabuľky majú zhodné počty stĺpcov a code fences sú uzavreté. Počty stavov sa zhodujú s inventárom. Endpointy boli porovnané s controller mapovaniami a rozhodujúce obmedzenia so službami.

SHA-256 porovnanie: **235/235 pôvodných tracked súborov nového projektu bez zmeny**, vrátane Java/test/config zdrojov a V1–V20; **338/338 legacy zdrojových/auditných/asset súborov v porovnávanom rozsahu bez zmeny**. Nie je to kompletný diskový manifest ani dôkaz runtime kvality. Working tree obsahuje iba nový docs/product/ s tromi požadovanými súbormi. Git diff --check prešiel; nové Markdown súbory sa kontrolujú aj samostatne, keďže sú untracked. Nové funkčné testy sa nespúšťali: zmenili sa iba tri Markdown dokumenty.

[L01]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/registracia.php:459>
[L02]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/login.php:360>
[L03]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/AuthScreens.kt:233>
[L04]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/AuthScreens.kt:551>
[L05]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/MainApp.kt:2081>
[L06]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt:3283>
[L07]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt:3347>
[L08]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/zakaznik_objednat_taxi.php:119>
[L09]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/RouteScreens.kt:193>
[L10]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/order_flow_common.php:321>
[L11]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/api/pricing_engine.php:1328>
[L12]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/TaxiSearchScreen.kt:1>
[L13]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/order_flow_common.php:236>
[L14]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/sposob_platby.php:20>
[L15]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/order_flow_common.php:393>
[L16]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/order_flow_common.php:401>
[L17]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/order_flow_common.php:443>
[L18]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/api/gopay_common.php:76>
[L19]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/api/payment_method_select.php:22>
[L20]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/api/qr_payment_create.php:7>
[L21]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/api/fio_payment_create.php:26>
[L22]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt:5765>
[L23]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt:7939>
[L24]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt:10788>
[L25]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt:4441>
[L26]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt:5413>
[L27]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/planovana_jazda_cancel.php:371>
[L28]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt:4944>
[L29]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/zakaznik_pausal.php:377>
[L30]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt:5878>
[L31]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/ChatScreen.kt:73>
[L32]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt:3699>
[L33]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/driver/vodiic_register_setup.php:520>
[L34]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/driver/vodic.php:531>
[L35]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/driver/vodic.php:486>
[L36]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/api/public_tracking_snapshot.php:19>
[L37]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/driver/vodic.php:708>
[L38]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/driver/vodic.php:1060>
[L39]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/driver/vodic.php:1203>
[L40]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/driver/vodic.php:1720>
[L41]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/driver/vodic.php:1928>
[L42]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/admin/admi_portal/bootstrap.php:244>
[L43]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/admin/admi_portal/edit_customer.php:239>
[L44]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/admin/admi_portal/orders.php:4>
[L45]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/admin/admi_portal/add_pricing.php:39>
[L46]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/fleet/fleet_portal/drivers.php:26>
[L47]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/fleet/fleet_portal/performance.php:6>
[L48]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/admin/admi_portal/payout_detail.php:12>
[L49]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/admin/admi_portal/support.php:130>
[L50]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/planned_ride_notification_lib.php:146>
[L51]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/CommonComponents.kt:48>
[L52]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/I18n.kt:1>
[L53]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/api/driver_reposition_get.php:55>
[L54]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/tools/driver_emulator/driver_emulator.py:309>
[L55]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/MainApp.kt:639>
[L56]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/ScreenIds.kt:3>
[L57]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt:10819>
[L58]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/OrderTransition.kt:4>
[L59]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/res/values/colors.xml:1>
[L60]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/ui/theme/Type.kt:1>
[L61]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/ui/theme/Theme.kt:1>
[L62]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/style.css:1>
[L63]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/order_flow_common.php:613>
[L64]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/admin/admi_portal/layout.php:30>
[L65]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt:3907>
[L66]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt:5140>
[L67]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/app/src/main/java/eu/taxido/taxido/DatabaseHelper.kt:11042>
[L68]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/deployment/subdomains_20261001/customer/zakaznik_reklamacie_vytvorit.php:139>
[L69]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/docs/technical-audit/analysis/11-screen-route-catalog.md:1>
[L70]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/docs/technical-audit/analysis/04-frontend-mobile-analysis.md:1>
[L71]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/docs/technical-audit/analysis/05-business-flows.md:1>
[L72]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO/docs/technical-audit/analysis/06-technical-findings-roadmap.md:1>
[N22]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/fleet/application/FleetPolicy.java:21>
[N33]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/test/java/eu/taxido/backend/BackendDemoIntegrationTest.java:154>
[N35]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/.github/workflows/backend-ci.yml:1>
[N36]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/docs/migration/git-baseline-f08.md:1>
[N37]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/docs/migration/backend-demo-readiness.md:1>

