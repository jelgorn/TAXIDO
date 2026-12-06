# SANDBOX-AUDIT-01 · Prečo dnes nevieme zopakovať platenú jazdu

| Pole | Hodnota |
|---|---|
| type | EVIDENCE |
| status | DRAFT |
| owner | Backend, DB a prevádzkový maintainer |
| scope | #81, CARD-only DEMO, lokálny checkout, izolované testy a historická evidencia. Pilotný cieľ 200 vodičov / 20–100 jázd denne. |
| sources | [Incidenty a výsledky](../STATUS.md#gopay04c-final), [prevádzkový kontrakt](../operations/gopay-sandbox.md), [GoPay](https://doc.gopay.com/), [zdrojový strom](../../backend/src/main), [diagnostika](SANDBOX-AUDIT-01.sql) |
| checked_at | 2026-12-06 |
| checked_ref | 02f819e65492de297784c26938cb681c66b3e9a2 (ďalej B58) |

## Záver pre vlastníka

**DEMO NO-GO.** Vieme zopakovať jednu konkrétnu prekážku ešte pred platbou. Historický preflight scenára B odmietol existujúci lokálny JAR obsahujúci V58 aj so správnym SHA-256. Vyžaduje presne V1–V40. Chráni pôvodnú session. Pre dnešný natívny checkout treba samostatný manifest a schválený rozpočet s presnou väzbou quote a operácie. Zmena čísla v starom validátore by obišla účel kontroly. Táto prekážka platí **pri použití historického runnera**. Bez identifikácie prostredia posledného incidentu nevieme, či ho operátor použil.

Preukázaný historický finančný incident mal inú príčinu. Po úspešnej autorizácii poslal runner storno so zlým Content-Type. Spring vrátil 415, Booking expiroval a worker bezpečne uvoľnil blokáciu. Nasledujúca session s JSON prešla až po potvrdený VOID. Finančný výsledok bol známy päť sekúnd pred príchodom notifikácií, čím vznikol druhý, falošne negatívny výsledok runnera. Pre súčasné hlásenie chýba čas, identita buildu, sanitizovaná stopa intentu a pozorovanie providera. Chybný merchant, cena, orphan dáta ani pokazený CAPTURE sa tým nepotvrdili.

**Prvý krok pre #83:** preukázať zhodu JAR–schéma–klienti na jedinom zatvorenom kandidátovi, overiť restore a routovanie, potom v oddelenom schválenom okne zaznamenať jeden pokus. Prioritu má zachovanie identity neistého CREATE. Redesign DB ani rozdelenie monolitu tento problém neriešia.

## Prostredie a proveniencia

Jediný registrovaný checkout, čistá pôvodná vetva PR #115 na 9829bde97eed1482faaced7a058137bf23a34405. Po fetch a FF-only je lokálny main totožný s origin/main na B58. Auditná vetva vznikla z B58. Lokálne testy nižšie bežali nad týmto aplikačným stromom. Existujúci JAR s digestom 0c2e5fc256b896bbf4ce119896cb89fee4e70d471204c05edd6cc9cb0f9da887 má V58, jeho zdrojový SHA nebol doložený. Žiadny staging artefakt sa nepodarilo priradiť k B58.

| Prostredie | Backend | Web | Customer / Driver APK | DB | Provider | Realtime |
|---|---|---|---|---|---|---|
| Lokálny vývoj | JDK 21, Spring Boot 4.1.2, 0.1.0-SNAPSHOT | Next 16.4.6, app 0.1.0 | oba zdroje 0.1.0 (1), samostatné identity | cieľ V58 | predvolene OFF | delivery OFF |
| Lokálny Docker | backend/compose.yaml zabezpečuje závislosti | mimo compose | mimo compose | PostGIS 17-3.6, pin sha256:1ac10b2551ba84ae05db8e7da477afcd0a3fede99bcb7705da2ee157390cb095 | bez PSP | efektívna konfigurácia aplikácie neoverená |
| CI | výber podľa diffu | Node 24.15.0 | závisí od zmeny | Testcontainers v DB testoch | fixtures | vybrané testy |
| Izolovaná integrácia | B58, Spring HTTP + worker | samostatné unit testy | JVM oddelene | disposable PG/PostGIS V58 | kontrolovaná odpoveď alebo OFF | iba nastavenie fixture |
| Controlled DEMO | historický dual-APK run 24 v STATUS | samostatný povrch | historická dvojica | historický fixture | simulovaný | bez dôkazu aktivácie teraz |
| Staging | JAR/SHA NOT_VERIFIED | SHA NOT_VERIFIED | oba SHA NOT_VERIFIED | aplikovaná verzia/checksum NOT_VERIFIED | konfigurácia, secrets a profil NOT_VERIFIED | flags NOT_VERIFIED |
| Skutočný Sandbox | posledný doložený A/V40 | návrat a callback historicky | aktuálne APK neoverené | historická V40 | A auth/void, B bez live capture | NOT_VERIFIED |
| Produkcia | len statická konfigurácia | build neoverený | release URLs neoverené | nečítaná | samostatné secrets/profil/approval | neoverené |

Rozhranie používa prefix /api/v1. Samotný prefix neurčuje kompatibilitu N/N−1. Android vkladá taxido.debug.baseUrl alebo taxido.release.baseUrl pri zostavení. Next vyžaduje TAXIDO_BACKEND_ORIGIN v backend režime. Adresa nainštalovaných klientov je NOT_VERIFIED. V šablóne GoPay Nginx presný GET notifications smeruje na Spring :8081 (5 s), zákaznícky zvyšok na Next :3001, Driver ide súkromnou cestou. Proxy neopakuje upstream požiadavky. Docker healthcheck DB/Mailpit ani bežiaci backend nedokazujú platnosť certifikátu, verejné DNS, dostupnosť návratu, token alebo otvorenú admission. OSRM compose pinuje router aj nginx digestom, depends_on sám neoverí použiteľnú trasu. Hibernate validate pri štarte, Flyway predvolene OFF, migrácie samostatným účtom. Pri reštarte treba zachovať DB, journal a prijaté operácie. Efektívny pool, čas štartu, proxy a shutdown na cieľovom hoste sú neznáme.

Customer debug APK zostavené a použité na emulátore malo SHA-256 1a8ff37336d6dff8d07392dc06aa4b272fe41e5b0eb2b6f430054425593379a7. Existujúce lokálne Driver debug APK malo digest f5369902aad88034a6ed8ddeeaf8552407226ba47dff9ebc44477b4fde10eba5, jeho zdrojový SHA nebol overený. Obe aplikácie cielia na API 37. Lokálny JAR obsahuje flyway-core 12.4.0. Log izolovaného backendu potvrdil validáciu 58 migrácií. ops/staging/deploy_backend.py:144–149 robí pg_dump, pg_restore --list a digest; dôkaz vykonaného restore na samostatnej DB si vyžaduje #66. Liveness/readiness probes sú v základnom application.yaml vypnuté.

### GitHub a existujúci backlog

Na B58 bez samostatného Actions behu pre squash SHA. [PR #114 CI](https://github.com/jelgorn/TAXIDO/actions/runs/47686588684) mal head 12a9f6e5d7261ac0292ba26eeb12372a1cd94763, base 3050a86fbaf35e04a3e9354d3887f9ad24fa2f08 a skutočný Driver checkout 2e6f925ed1733f2fbaab16e0769f4dead6778cd6. CI gate a Driver SUCCESS, backend/web/Customer v tomto behu SKIPPED.

| Issue | Stav pri čítaní | Význam na main |
|---|---|---|
| #25, #26, #27, #28 | všetky OPEN | otvorené medzery recovery, projekcie, schedulerov a externého refundu, pozri nálezy |
| #30, #31, #36 | OPEN | #100 ingress a #80 kontrakty integrované, meranie záťaže a aktivácia zostávajú otvorené |
| #41, #42, #45 | OPEN | release gate otvorený, Customer opravy v otvorených PR #115 a #87 |
| #43, #44 | CLOSED | #74 na main, session/draft a detail/recovery |
| #46, #49 | OPEN | #78 a #79 integrované, otvorený issue sám neznamená absenciu kódu |
| #47, #48, #50 | OPEN | politika hesiel, map retry, obnova Driver terminálneho príkazu, bez zistenia, že spôsobili platobný incident |
| #52, #53, #58 | CLOSED | realtime foundation #85/#86 a V52 cleanup integrované |
| #54, #55, #56 | OPEN | #106/#114 Driver, #109/#112 Customer/web, #113 GPS na main, runtime gates otvorené |
| #66, #81, #82, #83, #84 | OPEN | restore, tento audit, stabilná cena, remediation a budúce surge |

Ďalší otvorený PR #101 mení test sharding. Jeho výsledky sa neprenášajú na tento checkout.

## Platba a jazda v kóde

```mermaid
sequenceDiagram
 participant C as Customer
 participant S as Spring
 participant D as PostGIS
 participant W as Worker
 participant G as GoPay
 participant R as Driver
 C->>S: login, quote, potvrdenie a POST payment-intents
 S->>D: zamkni quote, intent + rezervácia + READY CREATE
 W->>D: claim a commit UNKNOWN
 W->>G: token a CREATE mimo transakcie
 W->>D: provider ID, checkout URL, pozorovanie
 C->>G: otvorenie brány a karta
 G-->>C: návrat
 G-->>S: GET notification s id
 W->>G: autentifikovaný STATUS
 W->>D: AUTHORIZED, samostatná väzba Booking
 S->>R: offer, REST alebo aktívny realtime signál
 R->>S: accept, arrive, start, complete
 S->>D: completion, uvoľnenie capacity, účtovné podklady
 W->>G: STATUS, CAPTURE, STATUS
 W->>D: potvrdený PAID, CAPTURED a projekcia earnings
```

| Krok | Iniciátor a kontrakt | Autorita, transakcia a zmena stavu | Duplicitný pokus / porucha / obnova |
|---|---|---|---|
| 1 | IdentityController / WebIdentityController, auth/login | identity_session, natívny bearer alebo web cookie/CSRF | refresh/rotácia, po zániku session znova overiť účet |
| 2–3 | Customer zadá body a kategóriu, QuoteController POST /quotes | validácia TAXI, poradia a kategórie pred výpočtom | zmena trasy/kategórie potrebuje nový quote |
| 4 | QuoteService.create → ownedQuoteRoute | externý routing mimo DB transakcie, dodá vzdialenosť a trvanie. ETA pre ponuku rieši dispatch zvlášť | ROUTING_UNAVAILABLE / ROUTING_INVALID, žiadny intent |
| 5 | PriceCalculator + PricingRepository.insertQuote | krátka transakcia zamkne účet/tarifu, uloží pricing_quote + snapshot | quote má vlastnú identitu a expires_at, po expirácii nová ponuka |
| 6–8 | Customer potvrdí konkrétny quote cez POST /payment-intents, PaymentIntentService.create | jedna transakcia, kontrola profilu, vlastníka, nepoužitého quote, CARD, rozpočtu. payment_intent PENDING_AUTHORIZATION, gopay_payment, gopay_operation READY a rezervácia | owner + hash kľúča, porovnanie intent/quote, konflikt alebo pôvodná odpoveď, rollback pri zlyhaní |
| 9–10 | GoPayLifecycle.runBatch, GoPayPaymentGateway.call/create | zamknutie account/booking/intent/provider, lease 90 s, prechod UNKNOWN, commit. Token a CREATE mimo DB. Ďalšia transakcia uloží ID/observation | jeden mutačný POST, pri strate odpovede existuje možnosť platby bez lokálneho ID, REVIEW, žiadny slepý replay |
| 11–12 | Customer GET /payment-intents/{id}, browser/Custom Tab na overený gw_url, karta u GoPay | UI číta vlastný intent. Autoritu nad držbou má PSP | po návrate/strate siete GET tej istej identity, neukladať URL/token do logu |
| 13–14 | návrat do klienta alebo GET /payments/gopay/notifications, GoPayNotifications; worker GET payment/{id} | callback dáva podnet na STATUS. Pozorovanie v gopay_observation až po kontrole merchant/order/amount/EUR/id | opakované notifikácie iba žiadajú overenie. STATUS môže zopakovať bezpečný GET raz |
| 15–16 | GoPayLifecycle.execute/bind → BookingService.createAuthorizedCard | overený AUTHORIZED + aktívny účet + platný quote, samostatná transakcia vytvorí booking a BOOKING_CREATED. Striktný staging žiada aj CAPTURE approval | unikátna väzba, opakovanie bind, pri neskorej auth expirácia a durable VOID |
| 17–18 | AutomaticDispatchOrchestrator, PostGIS discovery, Driver GET /drivers/me/offers | po vzniku Booking vyberie oprávneného ONLINE vodiča s čerstvou polohou, vozidlom správnej kategórie a kapacitou, dispatch_offer | TTL/expiry worker, opätovný owned REST read pri strate FCM/SSE |
| 19 | DriverOfferController POST /drivers/me/offers/{id}/accept | DispatchService zamyká ponuku/Booking a rezervuje kapacitu, ASSIGNED | preteky o kapacitu alebo expirácia → konflikt, načítať vlastnú aktuálnu jazdu |
| 20–22 | DriverBookingController POST /drivers/me/bookings/{id}/{arrive,start,complete} | DispatchService kontroluje vlastníctvo a povolený predchodca, ARRIVED → IN_PROGRESS → COMPLETED. Uvoľní rezerváciu, uloží podklady earnings a vyžiada finančné spracovanie | opakovanie číta aktuálnu jazdu/receipt, zlyhanie DB nesmie čiastočne ukončiť jazdu |
| 23–24 | GoPayLifecycle.eligible/financialResult | COMPLETED, pôvodná držba a časový limit, čerstvý STATUS → full CAPTURE → STATUS. PAID s príslušnou operáciou uloží captured_at a payment_record CAPTURED | timeout → UNKNOWN + STATUS, oneskorený výsledok pozri #26, pri nekompatibilnom terminálnom stave #25 |
| 25 | DriverEarningsController /sandbox, zákaznícky detail | sandbox_driver_earning vzniká pri completion podľa terms. sandbox_earning_read spája aktuálny payment_event/record a verified facts. Až potvrdená platba potvrdí zárobok | refund alebo neznámy výsledok menia čítanú projekciu. Externý refund má medzeru #28 |

```mermaid
stateDiagram-v2
 [*] --> PENDING_AUTHORIZATION
 PENDING_AUTHORIZATION --> UNKNOWN: worker claim
 PENDING_AUTHORIZATION --> EXPIRED: pred odoslaním
 UNKNOWN --> UNKNOWN: čaká na dôkaz
 UNKNOWN --> AUTHORIZED: platný hold a účet
 UNKNOWN --> EXPIRED: neskorý hold
 UNKNOWN --> REJECTED: CANCELED alebo TIMEOUTED
 AUTHORIZED --> BOOKING_CREATED: bind
 AUTHORIZED --> EXPIRED: neplatný bind
```

```mermaid
stateDiagram-v2
 [*] --> READY
 READY --> IN_FLIGHT: claim
 IN_FLIGHT --> UNKNOWN: timeout alebo expirácia lease
 IN_FLIGHT --> FAILED: CREATE už nie je prípustný
 IN_FLIGHT --> REVIEW: chýba approval alebo neplatná mutácia
 IN_FLIGHT --> FINISHED: platné pozorovanie
 UNKNOWN --> FINISHED: overené vyrovnanie
 UNKNOWN --> READY: iba opakovateľný STATUS
 FINISHED --> READY: nový STATUS
```

REVIEW je aj dispozícia provider záznamu. CAPTURED/VOIDED/REFUNDED sú finančné fakty/projekcie, nie stavy intentu. Ďalšie dispozície sú OPEN, VOID_REQUIRED, CAPTURE_REQUIRED a REFUND_REQUIRED. Pred autorizáciou nie je bezpečné predpokladať absenciu platby na základe zavretia browsera. Po autorizácii storno/expirácia vyžiada VOID, po capture je refund samostatná schválená operácia. Limity slučky a trvalé REVIEW sú predmetom #25.

## Kontrakt GoPay a hranice dôkazu

| Časť | Kontrakt a výsledok porovnania |
|---|---|
| D01 | GoPayConfiguration vyberá pevný HTTPS host podľa režimu. Client credentials → Bearer payment-all pre každé volanie, kontrola token_type a kladného expires_in, bez zdieľanej cache. Connect 3 s, požiadavka 8 s, redirect zakázaný. Strict staging kontroluje jediný profil staging, merchant/ref, súlad worker/checkout/selektora. Environment, Spring konfigurácia a build vstupy musia byť zmerané na procese. Formálna zhoda neoveruje oprávnenia obchodníka, TLS reťazec ani dosah callbacku. |
| D02 | Gateway.create posiela PAYMENT_CARD, EUR, celočíselné centy, preauthorization=true, order_number a return/notification URL. CREATE a následný zápis provider ID nemôžu tvoriť jednu DB transakciu. Zánik procesu medzi nimi má rovnaký lokálny prejav ako stratená odpoveď. Samotné order_number nedokazuje idempotenciu vzdialeného POST. |
| D03 | Return nenesie finančnú autoritu. STATUS porovná id, order, target ACCOUNT/GoID, presné centy a menu. CREATED/PAYMENT_METHOD_CHOSEN môžu pretrvať aj po návrate. UNKNOWN bez provider ID potrebuje zásah podľa #25. Neočakávané PAID pred očakávaným capture patrí na REVIEW. |
| D04 | Plný capture posiela prázdne telo, partial capture TAXIDO nepoužíva. Operácia vyžaduje COMPLETED a hold, vek intentu <4 dni. Provider receipt ACCEPTED/FINISHED/FAILED neznamená PAID. Worker znova číta stav. Ak operácia nemá očakávaný terminálny dôkaz, financialResult môže ponechať UNKNOWN a plánovať STATUS o 10 s bez konečného vysvetlenia. |
| D05–06 | VOID na AUTHORIZED → CANCELED, schválený full REFUND po PAID → REFUNDED. Worker rozpozná PARTIALLY_REFUNDED ako review. Externý plný refund bez lokálnej operácie má samostatný nedostatok #28. Pozorovania zachovávajú históriu, lease chráni pred výsledkom cudzieho claimu. Obnova používateľského rozhrania vychádza z vlastného intentu/Bookingu. |

Referenčný kontrakt: [GoPay API, Payment creation, Payment inquiry, Preauthorized payment a notifications](https://doc.gopay.com/). Overené dokumentáciou a produkčným Java klientom. Kontrola reálneho účtu a reálna odpoveď providera na B58 sú BLOCKED.

## Reprodukcia a časové osi

**FIRST_FAILING_BOUNDARY najnovšieho hlásenia = NOT_IDENTIFIED.** Pre preskúmaný historický runner je to E01/validate_archive. Pre zdokumentovaný prvý pokus A je to HTTP rozhranie Customer CANCEL. Pre aktuálne staging + OSRM konfiguráciu je to E01/ROUTING_PROVIDER. Všetky tri hranice nastanú inde. Chýbajúci capture v scenári B bol gate pred volaním, žiadna odpoveď od GoPay B nebola doložená.

Alias A1 a A2 v tabuľke označuje v každom riadku vždy tú istú trojicu intent/booking/provider a jediný CREATE konkrétnej session. Skutočné identifikátory zostávajú v pôvodnom chránenom zázname. Correlation ID, presný hash idempotency kľúča, machine code a neuvedené HTTP statusy sú UNKNOWN. Z časovej blízkosti sa nedá dokázať identita odosielateľa.

| UTC 2026-11-15 | Trojica / operácia | HTTP / stav pred → po | DB, provider a worker |
|---|---|---|---|
| pred 10:27:58 | A1 / CREATE raz | autorizačný výsledok AUTHORIZED | jeden Booking SEARCHING, hold aktívny |
| 10:27:58 | A1 / CANCEL | 415, bez úspešnej zmeny | PowerShell poslal formulárové telo, Spring neprijal príkaz |
| 10:30:58 → 10:31:01 | A1 / EXPIRE, VOID raz | SEARCHING → EXPIRED, AUTHORIZED → CANCELED | worker vykonal VOID, receipt VOIDED. Následný nezávislý GET 200, bez CAPTURE/REFUND |
| 11:01:18 → 11:01:19 | A2 / consent, CREATE raz | platný quote → intent | jedna lokálna rezervácia pokusu, CREATE FINISHED |
| 11:01:40 → 11:01:42 | A2 / STATUS, JSON CANCEL | AUTHORIZED, storno 200 | práve jeden Booking → CANCELLED |
| 11:01:47 → 11:01:52 | A2 / VOID raz, callback hint | potvrdený VOID, potom dva handlery | CANCELED, VOIDED, bez unresolved. Runner exit 1 bol predčasný pri čakaní na callback |

Zdrojom oboch časových osí je [historické overenie](../STATUS.md#gopay04c-final). Aktuálny izolovaný úspech preukazuje OsrmDispatchCaptureIntegrationTest kontrolou počtu operácií v PostGIS a počtu volaní mocku. Backend GET receipt vrátil 200/CAPTURED po opakovanom COMPLETE, v DB PAID, práve jeden CAPTURE a jeden payment_record. Pri simulovanej strate odpovede po CREATE GoPayLifecycleIntegrationTest overil zachovanie UNKNOWN aj po reštarte bez druhého POST. Jednotlivé event timestampy a request korelácia týchto dvoch fixture pokusov nie sú v agregáte Surefire. Preto z nich nekonštruujeme produkčnú časovú os.

## Aktuálne nálezy

Každý riadok platí pre B58. Kroky v stĺpci pre reprodukciu sú buď vykonanou sondou/testom, alebo explicitne označenou cestou v kóde. Odhady sú vývojárske dni vrátane úzkeho regresného testu.

| ID / priorita / dôkaz | Súbor:symbol:riadok, predpoklad a reprodukcia | Očakávanie → skutočný výsledok, dopad | Najmenšia náprava, regresia, závislosť a issue |
|---|---|---|---|
| SBX-OPS-01 P1 CONFIRMED_TEST | ops/staging/preflight_gopay05b.py:validate_archive:54. Vypočítať SHA-256 existujúceho JAR s V58 a predať oboje funkcii. | Pre current B je potrebný správny manifest. Historický runner vrátil False. Rovnaký JAR cez preflight.packaged_jar_valid vrátil True. Žiadny POST ani zmena dát. | #83 po #66: používať dnešný validátor, overiť digest všetkých klientov a rollback, zachovať historický pin. Test oboch runnerov s V40/V58. 1–2 d. |
| SBX-CFG-01 P1 CONFIRMED_TEST | ops/staging/preflight.py:validate, kontrola ROUTING_PROVIDER. V konfigurácii izolovaného PreflightTest nastaviť routing na OSRM, vyhodnotiť aj s allow_live=True. | Bezplatná OSRM cesta z historického B prejde lokálnym dispatch testom so stubom. Staging validátor dovolí len DISABLED alebo GOOGLE, OSRM vráti BLOCKED. Bez schválenej cesty k route nevznikne quote. | #83 potvrdiť cieľový routing s ownerom. Pre OSRM skontrolovať coverage, Route aj Table a rovnaké limity v staging. Test prejde s dostupnou trasou, zlyhá pred checkoutom pri nedostupnej. 1–2 d. |
| SBX-PAY-01 P1 CONFIRMED_TEST | GoPayLifecycle.java:execute:101 a GoPayPaymentGateway.java:call:115. Test expiredCreateLeaseBeforeSendIsUncertainAndNeverPostsAfterRecovery. OAuth pred POST tiež môže zlyhať. | Ak vieme dokázať nulový send, má existovať bezpečný uzáver. Test dostal UNKNOWN/REVIEW, počet POST=0. Pri strate odpovede môže naopak existovať hold bez provider ID. Náhradný pokus by riskoval duplicitu. | #25 zaznamenať odlíšiteľné výsledky pred transportom a neistý send. Bez dôkazu neobnovovať mutáciu. Test 401 na tokene, pád na oboch stranách odoslania, manuálna closure a opakovaný callback. 2–4 d. |
| SBX-PAY-02 P2 CONFIRMED_TEST | GoPayLifecycle.java:execute:104 a PaymentRepository.financial:28. V catch má mutácia stále platný lease, iný STATUS už získal novší dôkaz. | Zachovať CAPTURED. Catch žiada RECONCILIATION_REQUIRED, V37 prechod z CAPTURED povoľuje. Lease chráni identitu práce, nekontroluje novší finančný fakt. V izolovanej sonde receipt klesol z CAPTURED na RECONCILIATION_REQUIRED, earning na UNKNOWN, captured_at zostal uložený. | #26, pred zvýšením súbežnosti zamknúť a znova vyhodnotiť aktuálny fakt aj v catch. Bariérový test oneskorenej chyby po úspechu. 1–2 d. |
| SBX-PAY-03 P1 CONFIRMED_TEST | GoPayLifecycle.java:financialResult:172, V43 sandbox_earning_read:73–81. Po capture dostať cez STATUS stav REFUNDED bez lokálneho REFUND. | Lokálny full refund má fixture PASS. Externý full refund bez unresolved refund nevyberie vetvu zápisu refunded_cents. Izolovaná sonda prečítala provider_state REFUNDED, zákaznícky receipt CAPTURED a Driver earning CONFIRMED. Nesprávny receipt aj zárobok. | #28 odvodiť evidenciu z overeného PSP faktu, neplánovať druhý refund. Test externý full/partial, opakovanie, oneskorenie, restart. 2–3 d, po #26. |
| SBX-RT-01 P2 CONFIRMED_TEST | PushConfiguration.java:applicationScheduler:25 + GoPayWorker.tick. Default scheduler má jedno vlákno. Aktivovať pomalý PSP v izolovanom timing teste. | Synchrónny batch až 16 kandidátov robí OAuth a provider HTTP na scheduleri. Expirácia ponuky a ďalšie nešpecifikované scheduled jobs môžu čakať, aj keď HTTP nedrží DB transakciu. Samostatný push scheduler tento tok neizoluje. Kontrolovaná sonda zadržala runBatch, splatný DispatchReconciliationWorker.reconcile nebežal počas 500 ms, po uvoľnení sa vykonal. Cieľová latencia nezmeraná. | #27 oddeliť GoPay/SMTP od časovo kritických jobov, zmerať najstaršie omeškanie a pool wait. Pomalý stub pri expirácii offer, pred pilotom load #36. 1–3 d, po #26 pri zmene súbežnosti. |
| SBX-CUS-01 P1 CONFIRMED_CODE | BookingCommands.kt:retry/send:130–149, MobileHttpApi.kt:262. Obnoviť uložený intent po zániku procesu pred jeho odoslaním, nech quote expiruje. | Retry potrebuje INTENT_NOT_FOUND. Filtrovaný machine code nedosiahne vetvu missingIntent, lokálny pending záznam môže blokovať ďalšiu objednávku. Bez dokázanej druhej platby. | #42, posúdiť existujúci PR #115, jeho HTTP regresiu spustiť aj na integrovanom SHA. Samostatne #45 po storne. 0,5–1 d po review. |

Súčet je sedem súčasných nálezov (5×P1, 2×P2). Dva konfiguračné nálezy sú podmienené zvoleným runnerom/routingom. Štyri konkrétne release prekážky pre platené DEMO sú dohľadateľný current kandidát, overená cesta ku quote, bezpečná obnova neistého CREATE a obnova Customer. Externý refund je P1 finančná konzistencia, jeho pilotný gate treba držať aj pri DEMO s explicitne obmedzenými operáciami. Historické 415 a predčasné ukončenie runnera sú ALREADY_FIXED, mimo súčtu. Preukázaná chyba v produkčnom GoPay kontrakte ani poškodená staging DB sa nenašli.

## DB, cenotvorba a architektonické rozhodnutia

V9 obmedzuje scope/currency, štyri enum kategórie a jednu ACTIVE verziu na scope. Quote má explicitnú expiráciu (default PT5M). PriceCalculator používa kilometer, outside sadzbu pri jazde mimo obce alebo od 20 km, minimum a DPH. Zaokrúhli gross HALF_UP na dve miesta z nezaokrúhleného net. Entry/fixed/per-minute musia byť nula. Snapshot viaže tarifnú verziu, cenu, menu a vlastníka. PaymentIntent používa presný prevod na centy, full capture pôvodnú blokáciu. V29/V36/V37 viažu quote, intent, provider, booking a receipt pomocou zložených FK, unikátnych kľúčov, revízií a dôkazov. V43 kontroluje, že provízia a driver earning dávajú gross podľa terms. V52 obmedzuje cleanup historických intentov. Pri diagnostike odlíšiť accrual pri COMPLETED od neskoršieho settlement. Aplikovaná história Flyway na skutočnom staging je UNKNOWN.

[Read-only SQL](SANDBOX-AUDIT-01.sql) sa vykonalo v jednom repeatable-read snapshote výhradne na transientnom PostGIS testu. V58, 0 neúspešných verziovaných migrácií, 0 GoPay intentov v okamihu vzorky, 0 zistených konfliktov. Overuje vykonateľnosť dotazov. Prázdna vzorka neurčuje kvalitu staging dát. Úplnosť historických checksumov overiť Flyway validate oproti artefaktu, úspešné riadky v histórii nestačia. Pre pilot navyše overiť plán query, lock wait a pool pri 200 Driveroch; počet denných jázd neurčuje počet GPS/SSE požiadaviek.

| Cieľ #82 | Cena a dôsledky | DB a payment dopad |
|---|---|---|
| A. Paušál podľa kategórie | Predvídateľná suma bez vzdialenosti. Krátka a dlhá jazda majú rovnakú cenu; routing stále slúži pre oprávnenosť trasy/dispatch. | Nová verzia explicitnej politiky a pevnej sumy v existujúcej tarife; uložiť do nového snapshotu, historický dekodér zachovať. |
| B. Stabilné base/km/min | Rovnaké sadzby, rôzne trasy môžu stáť rôzne. Potrebuje spoľahlivú vzdialenosť/dĺžku jazdy a pravidlo DPH/zaokrúhlenia. | Nová verzia kalkulátora/validácie a aditívna migrácia pre nenulové base/min. Rovnaký frozen gross cez checkout/booking/capture/earnings pri oboch modeloch. |

Owner rozhoduje A/B, štyri sady EUR hodnôt a platnosť. #84 ostáva odložený. Žiadny dôkaz, že zmena ceny medzi potvrdeným quote a capture spôsobila hlásenú poruchu. Expirovaná historická tarifa môže zastaviť vznik nového quote ešte pred PSP.

| Komponent | Rozhodnutie | Dôvod / cieľ | Migračné riziko / priorita |
|---|---|---|---|
| PaymentIntent a booking | KEEP | atomic intent + READY, unikátny quote a booking, auth pred dispatch | nízke, zachovať invariant |
| Operácie a recovery | MAJOR_FIX | #25 uzáver NOT_SENT / dôkaz pre POSSIBLY_SENT; čítať aj staré UNKNOWN | stredné až vysoké, DEMO |
| Finančný automat | MINOR_FIX | #26 a #28, stale error a externý refund | vysoké pri zmene projekcie, finančné regresie |
| Pricing | MINOR_FIX po rozhodnutí | jedna verzovaná politika pre štyri kategórie | stredné, #82 |
| DB schéma | KEEP | väzby, cenové snapshoty, append-only história, read-only diagnostika | staging restore vysoké, #66 |
| Dispatch a capacity | KEEP | PostGIS, owner/eligibility, jedna aktívna kapacita, ride komandy v backende | nízke, fixture overená |
| Scheduler | MINOR_FIX | izolovať časovo kritické joby, #27 | stredné, preveriť lock order/pool |
| Realtime / push | KEEP | transakčná invalidácia, cursor, autorizovaný REST snapshot a bounded fallback, FCM je signál | runtime efektívne flags neoverené, #30/#36 |
| Android Customer | MINOR_FIX | rovnaký account/epoch a intent/key pri refresh/foreground; #42 pending po smrti procesu | stredné, #115 |
| Android Driver | KEEP | jeden owner GPS, readiness a offer accept na serveri, offline/reconnect musí potvrdiť REST | fyzické zariadenie/neprerušená poloha neoverené |
| Web | KEEP | create-booking.ts a recovery.ts viažu journal na účet a identitu, časový limit, readAttempt, bounded refresh; cookie/CSRF. Browser návrat iba obnoví stav | multi-tab a reload s reálnym merchantom neoverené |
| Sandbox konfigurácia / deployment | MINOR_FIX | používať aktuálny preflight, preveriť routing, SHA, Flyway, private Driver API a verejný callback | vysoké pre existujúcu DB, #66/#83 |
| Observability | MINOR_FIX | spojiť request, operáciu, worker, STATUS a edge bez tokenu; GoPayWorker už počíta backlog, unknown, vek a stuck authorizations | nízke, #83 |
| Test architektúra | KEEP | fixture a kontraktové testy lokalizujú poruchy, reálna autorizácia/settlement potrebuje samostatný gate | nízke, #41 |

Nie je podklad na plošnú opravu constraints, zmenu izolácie DB ani novú infraštruktúru. Aditívnu migráciu zvážiť iba pre nový payment evidence typ alebo vybranú pricing policy. Staging orphan, deadlock, dlhé lock waits, zlyhanie siete, chybné OAuth credentials, starý APK aj nedoručený callback sú hypotézy do získania korelovanej stopy. Health a testové seedovanie ich nevylučujú.

## Testy a runtime matica

Všetky nové výsledky, ak nie je uvedené inak, majú tested SHA B58. B je lokálny Spring HTTP + disposable PostgreSQL/PostGIS + INTEGRATION_MOCK_PROVIDER. U je lokálny UNIT test, A je ANDROID_EMULATOR, S je schválený REAL_SANDBOX_PROVIDER/STAGING_E2E. Trieda dôkazu platí pre konkrétnu hranicu. HTTP_LOOPBACK v dispatch teste overuje OSRM Table stub, GoPayPaymentGatewayTest vkladá transport priamo. Ani jeden z nich nevykonal TLS/OAuth so skutočným GoPay.

| Testovaný rozsah | Spustenie a výsledok |
|---|---|
| B58 backend | Maven test, 168 PASS, 0 preskočených. GoPayLifecycleIntegrationTest 42, OsrmDispatchCaptureIntegrationTest 1, PricingIntegrationTest 90, gateway 30, staging config 2, notification controller 3. |
| Staging nastavenia | Python unittest test_preflight.py 27 PASS a test_preflight_gopay*.py 6 PASS, syntetické env, bez externých volaní. |
| Web | Node 24.15.0 podľa frontend CI, session/pending-ride/payment-intents/payments 64/64 PASS. Na lokálnom Node 22.11.0 zlyhalo 5 session testov (59/64). Rozdiel prostredia je reprodukovaný, konkrétna príčina v Node nebola izolovaná. |
| Android JVM | JUnitCore s triedami a classpath projektu, Customer PaymentIntentTest, CustomerRealtimeTest, BookingCreateTest 50/50; Driver DriverRealtimeCoordinatorTest 13/13. Štandardný Gradle test worker na tomto Windows checkoute nevedel načítať triedy. Alternatívny JVM výsledok platí iba pre menované triedy. |
| Android emulator | Customer debug APK z B58, read-only AVD API 37, PaymentRecoveryDeviceTest 1/1 PASS. Interceptovaný browser, obnovenie po návrate číta pôvodný intent, bez skutočnej karty aj bez usmrtenia procesu. |
| Iné gates | PHYSICAL_DEVICE NOT_RUN, reálny FCM/GPS/Navigation NOT_VERIFIED, S BLOCKED bez schválenej aktívnej session a manifestu, PRODUCTION NOT_AUTHORIZED. |

| ID | Prostredie | Očakávanie a skutočný výsledok / dôkaz | Verdikt |
|---|---|---|---|
| E01 | lokálny config | Moderný archive check prijal V58. Historický B ho odmietol, staging odmietol OSRM. Nasadené verzie neznáme | FAIL pre tieto dve kombinácie |
| E02 | B | Nová Spring aplikácia s disposable DB a Mailpit obslúžila HTTP | PASS |
| E03 | B | Flyway migrácie do V58, história failed=0, Hibernate startup. Validácia checksumov cieľovej DB chýba | PASS izolované / staging NOT_VERIFIED |
| E04 | B | POST quotes vrátil 201, pricing a tarifa otestované v PricingIntegrationTest | PASS |
| E05 | B | admission s presnou cenou, rezervácia a replay jedného intentu | PASS |
| E06 | B/U; S | gateway zostavil presný CARD CREATE, fixture poskytla gw_url | PASS kontrolovane / S BLOCKED |
| E07 | B; S | injektovaný AUTHORIZED umožnil bind. Fyzický hosted checkout v tejto revízii nevykonaný | PASS kontrolovane / S BLOCKED |
| E08 | B/A; S | duplicate hint → STATUS, návrat z test browsera → GET; edge pôvod a doručenie nepreukázané | PASS čiastkovo / S BLOCKED |
| E09 | B | noBookingBeforeVerifiedAuthorization… práve jedna väzba | PASS |
| E10 | B | automatický offer, cudzí driver 404, vlastník accept 200 | PASS |
| E11 | B | arrive/start/complete 200, opakovaný complete, aktívne capacity=0 | PASS |
| E12 | B; S | fresh status, jedno capture, jeden receipt CAPTURED; reálny B nevykonaný | PASS kontrolovane / S BLOCKED |
| E13 | B | receipt a výpočet sandbox zárobku vrátane kompenzácie po internom refunde | PASS |
| F01 | U/B | transport mapuje chyby a po strate finančnej istoty vyžaduje review. Rozlíšenie zamietnutého tokenu od poslaného CREATE je predmet #25 | FAIL pre diagnostiku pred POST |
| F02 | B | expiredCreateLeaseBeforeSend… používa vložený expirovaný lease, 0 POST a UNKNOWN/REVIEW, chýba bezpečná closure | FAIL pre cieľ NOT_SENT |
| F03 | B | lostCreate… reštart a replay rovnakého kľúča, 1 POST, žiadny provider ID | PASS pre ochranu proti duplicite |
| F04 | B | 2 callbacky v jednom intervale, 1 uložená skupina, bez autority z query parametra | PASS |
| F05 | B | currentNonAuthorizedStatus… overil neskorší STATUS po neúspešnom bind. Dočasná sonda zároveň reprodukovala degradáciu po overenom PAID pri oneskorenej chybe mutácie | FAIL pre oneskorenú finančnú chybu |
| F06 | B | lateAuthorizationQueuesDurableVoid… expirovaný quote sa nespotrebuje | PASS |
| F07 | U/A | rekonštrukcia pending po process death vo fixture, emulator iba lifecycle/return. OS kill pred send s expirovaným quote na B58 neoverený | NOT_VERIFIED celý scenár |
| F08 | U/B | BookingCreateTest response loss obnoví identitu, lifecycle replay neduplikuje CREATE | PASS simulované |
| F09 | B | restartApplication s DB a neistým CREATE/mutáciou zachoval identitu a obnovil status | PASS |
| F10 | B | lostFinancialResponse… používa STATUS po reštarte, žiadny druhý capture | PASS |
| F11 | B/A | declinedPayment… bez Bookingu a emulator REJECTED vyriešil pending. Zavretie brány samotné neukončuje hold | NOT_VERIFIED pre všetky cancel vetvy |
| F12 | B | approvedCancellation… jeden VOID na autorizovaný hold, bez capture | PASS |
| F13 | B | interný full refund po capture, jeden operationId, netto earnings nula. Externý prípad nižšie | PASS interný / FAIL externý |
| F14 | U | zadržaný GoPay batch na produkčnom scheduleri odložil splatný dispatch tick o najmenej 500 ms | FAIL v izolovanej sonde |
| F15 | U | logout pri create, kontrola session epoch a Driver account switch počas proof | PASS simulované |
| F16 | U | Driver rolling restart, bounded snapshot/ack, ďalší foreground. Reconnect v reálnej mobilnej sieti nemeraný | PASS simulované |

Mock lifecycle používa MutableClock, priamo mení PSP stav, manuálne volá runBatch a niektoré testy vkladajú lease SQL. Gateway test skontroluje požiadavku v pamäti. Nevykonáva vzdialený OAuth, DNS, certifikát, verejný callback, 3DS ani reálnu dobu čakania na vodiča. Emulátor blokuje ACTION_VIEW pred externým HTTP. Preto možno súčasne mať zelený test a nefunkčný staging. Ďalší test má cielene spojiť zatvorený zostavený JAR so staging preflightom, reálnym schváleným routingom a reštartom nad disposable restore. Až potom má zmysel platený tok v **testovacom** merchantovi.

## Remediation pre #83

| Poradie / titul úlohy | Scope, závislosť | Merge gate a regresia | Samostatný runtime gate | Odhad |
|---|---|---|---|---|
| A1 #83 Identita kandidáta a diagnostika pokusu, P1 | Manifest SHA/digests, verzie klientov a profil, hash konfigurácie bez hodnôt, čas a korelácia fáz. Využiť existujúce gopay_audit, observation a worker metrics. | V58 prejde správnym validátorom, V40 runner ho odmietne; sanitizovaný záznam rozlíši token/CREATE/STATUS/DB bind. | na zatvorenom kandidátovi súhlasia všetky identity a DB checksum | 1–2 d |
| A2 #66 Obnoviteľný staging, P1 | po A1 preveriť migračný plán a obnoviť zálohu do samostatnej DB. Zachovať pôvodnú históriu a finančné identity. | migrácie a rollback drill z restore, read-only diagnostika | potvrdený restore, roly a TLS verify-full | 1–3 d |
| A3 #83 Predplatobné gates, P1 | po A1 vybrať jednu schválenú cestu routing/ETA. Kontrola certifikátu, callback allowlistu, readiness vodiča a účtu bez PSP mutácie. | Route aj Table na schválenej lokalite, expirácia tarify a offline Driver blokujú pred checkoutom | verejný callback a private Driver API dostupné, bez dlhu z predošlej session | 1–2 d |
| B1 #25 Bezpečný uzáver CREATE, P1 | po A1, rozlíšiť preukázaný NOT_SENT od možného odoslania, kompatibilita starých UNKNOWN. | pred/po send, odpoveď stratená, reštart, jeden POST, žiadny nový intent pri neistote | backlog bez nevysvetlených holdov, explicitné closure | 2–4 d |
| B2 #42 Obnova Customer, P1 | existujúci #115; závisí od kontraktu #31, súbežne s B1. #45 oddelene. | presný HTTP code, process death pred send, expirovaný quote, account switch a rovnaký kľúč | dvojica APK na rovnakom SHA/origine a retry po offline | 0,5–1 d |
| B3 #82 Štyri stabilné kategórie, P1 | vlastník zvolí model a hodnoty, backend zmrazí snapshot. Mimo scope surge a prepočet existujúcich jázd. | štyri kategórie, verzia, expirácie, súbežná aktivácia a invariant centov až po earnings | presný platný tarifný snapshot v manifeste | 2–4 d |
| B4 #26/#28 Zachovanie potvrdenia a externý refund, P2/P1 | po B1, bez opakovania PSP mutácie. Pre DEMO uzavrieť pravidlo pre PAID a ďalšie zmeny stavu | oneskorená chyba po PAID, overený externý full/partial refund → konzistentná projekcia | kontrola všetkých finančných stavov pred uzavretím session | 3–5 d |
| B5 #83/#41 Skutočný Sandbox E2E, P1 | po A2/A3/B1–B4, nové finančné povolenie, oddeliť úspešnú jazdu a schválený cancel/void | kontrolovaný preflight + presný protokol PASS/FAIL, CI na kandidátovi | jeden pokus na schválenie, potom celý release gate #41 vrátane požadovaných opakovaní | 1–2 d + okná |
| C1 #27/#36 Scheduler a pilotná kapacita, P1/P2 | samostatné executory a meranie jitteru, queue, pool, GPS/SSE pri 200 Driveroch; ak omeškanie blokuje DEMO, presunúť pred B5 | limitované fronty, pomalý PSP/SMTP s paralelným offer expiry a reštartom | p95/p99 podľa odsúhlasených SLO, physical GPS/navigation/FCM a ingress | 2–4 d |
| D1 #84 Budúce dynamické ceny, P3 | odložiť do samostatného rozhodnutia po pilotovi | samostatný návrh | žiadna aktivácia v DEMO | neodhadnuté |

```mermaid
flowchart LR
 A1[Manifest a diagnostika] --> A2[Restore]
 A1 --> A3[Routing a ingress]
 A1 --> B1[Bezpečný CREATE]
 B1 --> B4[Ochrana settlement a refund]
 A2 --> B5[Schválená jazda a gate 41]
 A3 --> B5
 B4 --> B5
 B2[Customer recovery] --> B5
 B3[Schválené tarify] --> B5
 B4 --> C1[Scheduler a pilotný load]
```

### Overovací runbook pre nový kandidát

1. Z čistého main vytvoriť jeden build manifest s full SHA, SHA-256 JAR/APK/web artefaktu, image digestmi, verziou kontraktu /api/v1 a očakávanými migráciami. Overiť ich priamo na štartovanom procese a zariadeniach. Zvoliť zatvorený provider-OFF profil, izolované testovacie účty a disposable DB. Existujúci sandbox s holdom zachovať.
2. Na disposable restore použiť migračný účet, Flyway validate proti presným resources kandidáta. Otvoriť runtime s aplikačnou rolou, read-only SQL z prílohy. Zaznamenať verziu, chyby, vek unresolved a väzby. Pri konflikte blokovať ďalšiu admission. Nepoužiť reset alebo cleanup ako finančné vyrovnanie.
3. V schválenom prostredí použiť aktuálne ops/staging/preflight.py --env-file <private-env> --jar <candidate> --android-properties <driver-config> --customer-android-properties <customer-config> --check-db. Len pri samostatnom schválení príslušnej konfigurácie pridať --allow-staging-sandbox, prípadne --allow-live-config pre statickú kontrolu povolených služieb. Zaznamenať iba názov kontroly a PASS/BLOCKED. Pre OSRM treba najskôr vyriešiť SBX-CFG-01. Historické window/journály sa nepoužívajú na nové pokusy.
4. Bez otvorenia checkoutu overiť externý HTTPS return/notification routing, správny host, private Driver endpoint, zhodný account/vehicle/category, ONLINE, čas a presnosť GPS, ponukový worker a kapacitu. Pri vypnutom SSE/FCM overiť bounded REST. V oddelenom okne dokladovať schválený runtime flags snapshot (delivery, search, expiry, automatic dispatch, offers, earnings), scheduler health a koreláciu edge/príjem/STATUS.
5. Po výslovnom povolení Sandbox merchant/cohort/rozpočtu/operácií/okna a podmieneného void vykonať schválený serverový quote. V46 budget a V47 approval previazať s konkrétnym quote, cents, účtom a povolenou operáciou. Ak chýba tarifa, consent alebo čas na checkout, skončiť pred CREATE. Použiť jednu testovaciu kartu na hostovanej bráne a jednu identitu intentu.
6. Pre každý krok uložiť UTC, anonymizovanú koreláciu, alias intent/booking/provider/op, HTTP status, machine code, starý/nový stav, výsledok DB a STATUS a počet pokusov. Nepersistovať URI s tokenom, bearer/cookies, kontakt, číslo karty ani raw odpoveď. Overiť postupnosť podľa diagramu. Podmienka PASS je presne jeden Booking a CAPTURE, potvrdený PAID rovnakých centov, konzistentný receipt/zárobok a uvoľnená capacity.
7. Pri prvom nečakanom výsledku zastaviť novú admission, uchovať workera, DB a journal, čítať pôvodný intent. Bez provider ID spracovať cez #25 s operátorom/merchant evidenciou. Pri známej platbe vykonať schválený STATUS. VOID iba pri oprávnenom stave a výslovnom súhlase; po PAID platí schválená dispozícia. Bez podmieneného oprávnenia na cleanup si vyžiadať rozhodnutie. Neopakovať mutáciu kvôli chybe runnera.
8. Uzavrieť budget aj selektor, nechať dobehnúť prijatú prácu. Overiť UNKNOWN/review, držby, receipt/earning a scheduler backlog, uzavrieť ingress po vyrovnaní. Pre rollout zachovať predchádzajúci artefakt a otestovaný restore. Pred rollbackom zosúladiť prijaté PSP fakty, samotná obnova DB by mohla stratiť úspešnú vzdialenú mutáciu. Uložiť manifest a časovú os oddelene od secrets. Na release vykonať ďalšie samostatne schválené jazdy podľa #41.

### Rozhodnutia vlastníka

Vybrať A/B a ceny pre #82; zvoliť schválený routing pre DEMO (OSRM vyžaduje zmenu staging kontraktu); určiť konkrétny testovací merchant/cohort, limity, časové okno a povolené CREATE/CAPTURE/VOID a dispozíciu po PAID. Schválenie auditu neotvára žiadnu z týchto brán.

## Diagnostické sondy mimo hlavnej testovacej sady

Revízia aplikačného kódu B58. Dočasné testové zdroje, nový Testcontainers DB/merchant stub pre rozhodujúce finančné sondy. Ich výsledky nie sú súčasťou čísla 168. Na opakovanie použiť izoláciu a pomocné operácie z GoPayLifecycleIntegrationTest. Pri zmene stub správania vytvoriť nový context. Prvý spoločný beh sond ponechal injektované odmietnutie tokenu v mocku pre nasledujúci test. Preto nepriniesol dôkaz o refunde. Samostatný beh na novej DB reprodukoval refund po overenom capture.

| Sonda | Reprodukovateľné poradie krokov | Pozorovanie a prvá odchýlka |
|---|---|---|
| F01, pred CREATE | Založiť quote a intent cez fixture API. V injektovanom gateway.create vyvolať GOPAY_CREDENTIALS_REJECTED ešte pred uložením platby do mapy stubu, spustiť runBatch. | Mock eviduje 0 provider platieb. DB intent UNKNOWN, dispozícia REVIEW. Strata informácie nastala pri spracovaní výnimky. Skutočná OAuth odpoveď sa nevolala. |
| F13, externý full refund | authorizedBooking → completeAsDriver → runBatch → GET /bookings/{id}/payment = CAPTURED. Nastaviť stub na REFUNDED bez lokálneho refund príkazu, doručiť id do GoPayNotifications.received a spustiť runBatch. | DB gopay_payment.provider_state=REFUNDED. GET receipt 200/CAPTURED, Driver GET /earnings/sandbox/{booking} 200/CONFIRMED. Zlyhanie vzniklo po overení STATUS pri premietnutí externého refundu do lokálneho finančného záznamu. |
| F05, oneskorená chyba | Po dokončení jazdy v obsluhe capture nastaviť stub na PAID, doručiť notification a interleavovať druhý runBatch. Overiť receipt 200/CAPTURED. Potom z pôvodnej mutácie vyvolať GOPAY_OUTCOME_UNKNOWN. | Po návrate do catch ostal captured_at, ale receipt bol 200/RECONCILIATION_REQUIRED a Driver earning 200/UNKNOWN. Vynútené poradie zodpovedá dvom workerom, bez závislosti od šťastia pri plánovaní vlákien. |
| F14, scheduler | Vytvoriť scheduler cez PushConfiguration.applicationScheduler. Spustiť skutočný GoPayWorker.tick s kontrolovane zadržaným runBatch. Po vstupe naplánovať okamžitý DispatchReconciliationWorker.reconcile. | Počas 500 ms neprišlo ani jedno volanie dispatch služby. Po uvoľnení workera sa splatný reconcile vykonal. Je to dôkaz zdieľanej kapacity plánovača, nie odhad produkčnej latencie. |

**Klientske flagy a stav PR.** Customer debug berie taxido.uat.customerSse a taxido.uat.customerTrackingSse, Driver debug taxido.uat.driverSse. Release hodnoty sú false. Web berie NEXT_PUBLIC_CUSTOMER_SSE_ENABLED a NEXT_PUBLIC_CUSTOMER_TRACKING_SSE_ENABLED; backend delivery má default false. Zapnutie iba jedného konca nezabezpečí stream. Dispatch má samostatný ohraničený počet paralelných vyhodnotení a virtuálna poloha ani SSE callback nemenia stav jazdy. PR #87/#101/#115 mali pri kontrole úspešný CI gate, všetky tri boli otvorené. Aktuálny preflight už má voľbu na oddelenú kontrolu staging Sandbox; SBX-OPS-01 sa týka výberu historického runnera.

## Finálny verdikt

| Ukazovateľ | Hodnota |
|---|---|
| AUDIT_BASE_SHA | 02f819e65492de297784c26938cb681c66b3e9a2 |
| AUDIT_HEAD_SHA / AUDIT_PR_URL | head a URL publikovaného draftu sú v GitHub PR a odovzdaní v chate; testovaný aplikačný SHA je B58 |
| AUDIT_DOCUMENTATION_COMPLETE / ENVIRONMENT_INVENTORY | YES / PARTIAL |
| SANDBOX_REPRODUCTION / FIRST_FAILING_BOUNDARY | BLOCKED / NOT_IDENTIFIED pre posledný reálny incident |
| ROOT_CAUSE_VERIFIED / GOPAY_CONFIGURATION | PARTIAL / NOT_VERIFIED |
| PAYMENT_ARCHITECTURE / DATABASE_ARCHITECTURE / PRICING_ARCHITECTURE | FIX / KEEP / FIX po owner rozhodnutí |
| ANDROID_CUSTOMER / ANDROID_DRIVER / WEB_CHECKOUT | NOT_VERIFIED / NOT_VERIFIED / NOT_VERIFIED pre celý live tok |
| DEPLOYMENT_CONFIGURATION / REALTIME_RUNTIME | NOT_VERIFIED / NOT_VERIFIED na cieľovom systéme |
| REAL_GOPAY_SANDBOX / SANDBOX_STABILITY | BLOCKED / NOT_VERIFIED |
| CONFIRMED_FINDINGS_COUNT / P0 / P1 / P2 / P3 | 7 / 0 / 5 / 2 / 0 |
| DEMO_BLOCKER_COUNT / REMEDIATION_PLAN | 4 / READY |
| DEMO_READINESS / PRODUCTION_ACTIVATION / ISSUE_81_STATUS | NO-GO / NOT_AUTHORIZED / OPEN |
| NEXT_RECOMMENDED_TASK | #83 A1, identifikovať jeden zatvorený kandidát a získať korelovaný preflight; finančné opravy vykonať v existujúcich #25/#26/#28 |
