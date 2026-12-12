# ADR-005 — Transakčné realtime udalosti

| Pole | Hodnota |
|---|---|
| type | ADR |
| checked_ref_rt_03_54 | 2026-12-12 · kandidát nad `2fdb335212abdda831e337eb3cfa73668d2edbb8`. [Rozsah a overenie](../STATUS.md#rt-03-54--driver-sse-liveness-a-finančná-obnova). |
| status | DRAFT |
| decision | Cieľová architektúra je zadaná v RT-01. Kandidát V53–V54 po FIX-02 čaká na nezávislé RT-01-R03 review a úspešnú hosted CI. |
| owner | Backend, databázový a prevádzkový maintainer |
| scope | Outbox, kontrakt udalostí, replay, ochrana údajov a odovzdanie RT-02 |
| sources | [RT-01 / #52](https://github.com/jelgorn/TAXIDO/issues/52), [API-02](backend.md#api-02--kompatibilita-rest-a-realtime), [DATA-DESIGN-01](../audits/DATA-DESIGN-01.md), [V53](../../backend/src/main/resources/db/migration/V53__transactional_realtime_outbox.sql), [V54](../../backend/src/main/resources/db/migration/V54__realtime_projection_invalidations.sql) |
| checked_at | 2026-12-02 |
| checked_ref | Základ `0ab5fb156b1e1f28b9e27747fd8715a5316f658b`, review `b55e3beec61e9413bf84f93ab8dcf0fc5d09c3f3` a FIX-02. [Overenie implementácie](../STATUS.md#rt-01-fix-02). |

## Rozhodnutie

TAXIDO zostáva modulárny monolit. REST/HTTPS obsluhuje business príkazy, GPS príjem a
autoritatívne čítania. PostgreSQL vlastní stav a v tej istej transakcii uchováva
trvalé invalidácie. SSE poskytne jednosmerný tok s doručením aspoň raz, deduplikáciou
a obnovou z REST. FCM slúži ako best-effort oznámenie a prebudenie klienta pri uspatí aplikácie.
Otvorený SSE stream nikdy nepreberá autoritu nad príkazmi, platbami, session ani GPS.

Počet komponentov a prevádzkových závislostí zostáva nízky. SSE prináša limity proxy,
pomalých klientov a dlhých pripojení. PostgreSQL replay vyžaduje obmedzené dávky,
meranie lock wait a riadenú retenciu. REST fallback musí fungovať pri výpadku SSE, providera,
strate histórie aj pri rollbacku aplikácie. Rozsah DEMO potrebuje jednu PostgreSQL primárnu
inštanciu. Redis, Kafka, RabbitMQ, MQTT, gRPC, WebSocket, samostatný realtime gateway
a mikroslužby sú mimo rozhodnutia.

## Inventár a katalóg

Aktuálne odovzdanie udalostí je priame. V preskúmaných moduloch sa pre tieto prechody nepoužíva
Spring application-event bus. Booking, Offer, PaymentIntent, Payment, Earnings a Dispatch
coordination majú vlastné auditné riadky alebo receipts. Tie dokumentujú príslušné doménové
fakty. Doménové revízie payment intentu, providerovej operácie a platby, V25 lease generation,
verzia V51 perzistentného snapshotu a V53 revízia invalidácie majú odlišný význam.

Existujúci [PushEvents](../../backend/src/main/java/eu/taxido/backend/notifications/application/PushEvents.java)
má povinnú business transakciu. Ponuku produkuje `DispatchService`, zmeny rezervácie
`BookingService`, uvoľnenie aktívnej jazdy `DispatchService` a finančný výsledok
`GoPayLifecycle`. V26/V45 `push_event` a `push_delivery` viažu FCM signál na typ,
expiráciu, konkrétne registrácie a ich generation. Unikátne kľúče potláčajú duplicitné
signály a delivery. [PushDelivery](../../backend/src/main/java/eu/taxido/backend/notifications/application/PushDelivery.java)
kontroluje aktuálne oprávnenie, stav a expiráciu pri odoslaní. Používa claim s lease a
generation, pacing, obmedzené retry a zaznamená prijatie providerom. Rozsah existujúcej
push retencie vlastní [FCM kontrakt](../product/mobile-push-delivery.md). FCM signalizačné
záznamy sa zachovajú kvôli existujúcim klientom a transportnej politike. Jeden commit
môže vyvolať V53 invalidáciu aj FCM signál. V53 preberá fakty z autoritatívneho zápisu
a žiaden z týchto výstupov nerozhoduje o business stave.

Všetky udalosti v tabuľke sú invalidácie, s jediným payload poľom `snapshotId`.
Každý riadok vzniká v business transakcii z uvedeného faktu. Klient obnoví vlastnenú REST
projekciu pri jednotlivom evente a celú dotknutú projekciu pri medzere. V53 nerozširuje REST tvar.

| Event a aggregate | Zdroj faktu a mutačné cesty | Príjemca a REST obnova | Expirácia |
|---|---|---|---|
| `offer.changed` / `OFFER` | `DispatchService.createAutomaticOffer` a `close` pri ACCEPT, DECLINE, REVOKED a EXPIRED zapisujú `dispatch_offer_audit`. Reconciliation používa ten istý audit. V54 zachytáva aj zmeny eligibility nižšie. Samotný `last_checked_at` je interný. | Účet vlastníka ponuky podľa `dispatch_offer.driver_id`. `GET /api/v1/drivers/me/offers` alebo detail ponuky. | Vytvorenie preberá presný `dispatch_offer.expires_at` po 15 s. Ostatné invalidácie majú 5 minút. |
| `booking.changed` / `BOOKING` | `booking_transition_audit` pri CREATE, CANCEL, EXPIRE, ASSIGN, ARRIVE, START, COMPLETE a ABORT. V54 zachytí úspešný INSERT do `booking_driver_rating` bez ďalšieho business auditu. Opakované receipts ani odmietnutý rating nevytvoria druhý event. | Customer vlastník podľa `booking.owner_account_id`. `GET /api/v1/bookings/{id}`, zoznam, assignment alebo vlastnený ride detail. | 5 minút. |
| `ride.changed` / `RIDE` | Rovnaký Booking receipt, keď obsahuje preukázanú `reservation_id`. Zachytáva pridelenie, príchod, začiatok, dokončenie a abort vrátane uvoľnenia kapacity v tej istej transakcii. | Driver z presnej rezervácie. `GET /api/v1/drivers/me/readiness`, active-booking alebo vlastnená história jazdy. | 5 minút. |
| `payment-intent.changed` / `PAYMENT_INTENT` | `PaymentIntentService` a `GoPayLifecycle` zapisujú `payment_intent_event`. Relevantné zmeny `gopay_payment` pokrývajú aj checkout URL a provider stav, ktoré sa menia bez nového intent receiptu. Vstup/výstup efektovej operácie z množiny rozpracovaných operácií môže invalidovať `checkoutResolved` pri REJECTED/EXPIRED. Technické STATUS pokusy nezakladajú event iba kvôli lease. | Vlastník intentu. `GET /api/v1/payment-intents/{id}`. URL, stav providera a finančné údaje sa čítajú len cez autorizované REST. | 5 minút. |
| `payment.changed` / `PAYMENT` | `PaymentRepository.bind` a `financial` zapisujú `payment_event` po bindingu, capture, void, refund alebo reconciliation. Vstup/výstup zo stavu UNKNOWN/REVIEW pri CAPTURE, VOID alebo REFUND a zmena disposition REVIEW invalidujú aj odvodené pole reconciliation pri existujúcom Bookingu. Overený finančný výsledok uloží worker. | Vlastník Bookingu pre `GET /api/v1/bookings/{id}/payment`. Po dokončení či aborte aj Driver z preukázanej rezervácie pre vlastnený detail histórie. Aggregate ID je booking ID. | 5 minút. |
| `readiness.changed` / `DRIVER_READINESS` | `DriverService` a profilové flow zapisujú approval/presence a profilové atribúty. Assignment vznik alebo ukončenie a zmena aktivity či schválenia prideleného vozidla invalidujú rovnaký snapshot. `ride.changed` pokrýva samotnú jazdu. | Driver z profilu alebo aktuálneho assignmentu. `GET /api/v1/drivers/me/readiness`. Readiness lease klient obnoví iba po platnom overenom čítaní. | 5 minút. |
| Tracking a časová čerstvosť | `DriverLocationService`, `RideLocationService` a existujúci latest-location zápis. Každá GPS vzorka, vypršanie čerstvosti a uplynutie readiness lease ostávajú mimo durable outboxu. | Existujúce owner a consent kontroly. RT-02/RT-04 určia ephemeral coalescing, používanie freshness, povolenia a backpressure pred doručovaním. | Existujúce geolokačné freshness pravidlá. |

V53 revízia začína na 1 pre kombináciu účtu, roly, typu a agregátu. Viaceré relevantné zápisy
jedného agregátu v jednej transakcii môžu vytvoriť viaceré invalidácie. Jedno čítanie ich
môže bezpečne pokryť po preukázaní revízie. Žiadny event nemení 15 s offer TTL,
samostatný 15 s readiness lease, GPS freshness, dispatch eligible pravidlá, aktívne
priradenie, stopky checkoutu, zárobky, idempotency ani FINOPS rozpočet.

Vlastné `rating` konkrétnej jazdy patrí do revízne garantovanej projekcie `BOOKING`.
`driver.ratingAverage` a `driver.ratingCount` v detailoch jázd a súhrn v
`GET /api/v1/drivers/me/profile` sú živé REST polia. Pri otvorení alebo návrate do
popredia klient znovu načíta zobrazený detail alebo profil aj pri funkčnom streame.
Počas neprerušeného zobrazenia sa tieto polia obnovia pri manuálnom refreshi alebo pri
ďalšom autorizovanom čítaní tej istej projekcie. Rovnaké pravidlo platí pre iné jazdy
toho vodiča. Ich revízia nevyjadruje čerstvosť živého súhrnu. Jeden rating invaliduje
iba hodnotenú jazdu a nemení REST odpoveď ani pravidlo jedného hodnotenia.

### Závislosti odvodenej platnosti ponuky

| Zmena, ktorú číta `DispatchService.validity` | Invalidácia alebo obnova |
|---|---|
| Stav ponuky, vrátane assignmentu, ktorý akceptuje ponuku a zatvára konkurentov | Existujúci `dispatch_offer_audit`. |
| Booking CANCEL alebo EXPIRE z SEARCHING | V54 z lifecycle auditu invaliduje stále otvorenú automatickú ponuku. REST môže ukázať `REVOKED` skôr než reconciliation zapíše fyzický prechod. Neskorší audit môže prideliť ďalšiu revíziu. |
| Stav CARD autorizácie v `payment_record` alebo účinný provider stav, autorizácia, capture, void či disposition v `gopay_payment` | V54 invaliduje otvorenú ponuku dotknutého SEARCHING bookingu. Technický lease operácie sám nevstupuje do dispatch autorizácie. |
| Approval a online vodiča, identita aktívneho priradenia, approval, activity a kategória vozidla, vznik/uvoľnenie rezervácie kapacity alebo afiliácia vodiča či vozidla | V54 invaliduje aktuálne otvorené automatické ponuky podľa priamo dotknutého vodiča alebo vozidla. Každý trigger číta vlastníka cez samotnú ponuku a jej driver profil. |
| Stav/rola účtu, existencia customer profilu, aktivita celej flotily, prevádzkové zóny a zmeny geokonfigurácie | REST recovery uvedené nižšie. Pre revokovanú identitu platí ukončenie session/streamu. Členstvo a rola fleet manažéra vstupujú do administratívnej autorizácie, aktuálna ponuka používa afiliácie a aktivitu flotily. |
| `expiresAt`, search deadline, GPS poloha, presnosť, freshness a readiness lease | Lokálna expirácia podľa `serverNow` a `expiresAt`, pôvodné serverové kontroly času a REST recovery. Žiadny durable event z GPS vzorky. |

### Obnova otvorenej ponuky pre #53 a #54

Zmena aktivity flotily využíva ohraničenú REST revalidáciu, variant B. Pri variante
A je otvorená automatická ponuka unikátna na vodiča a vozidlo podľa V32. Aktuálne
afiliácie majú čiastočné indexy podľa vodiča a vozidla, história má indexy začínajúce
`fleet_id`. Lookup by mohol prejsť od otvorených ponúk k aktuálnym afiliáciám alebo
opačným smerom. Aj s deduplikáciou je horná hranica zápisov súčtom dotknutých
aktuálnych afiliácií vodičov a vozidiel s otvorenou ponukou. Schéma neobmedzuje veľkosť
flotily. Syntetický `EXPLAIN ANALYZE` na PostgreSQL 17 s indexmi V8/V32 vybral
bitmap scan otvorených ponúk a indexové lookupy aktuálnych afiliácií. Pre 100 000
ponúk vrátane histórie našiel 1 000 otvorených ponúk dotknutej flotily. Aj pri tomto
pláne by V53 vykonal zápisy po jednotlivých ponukách pod globálnym alokátorom
a exkluzívnym Fleet context lockom. Variant B zachováva existujúci wire formát aj
zápisy pri zmene flotily.

1. Pri načítaní vlastneného snapshotu alebo pri spracovaní autorizovanej invalidácie
   získanej zo zdravého SSE začne existujúci `DriverSessionCoordinator` obnovu známej
   ponuky s fyzickým `status=OFFERED` a kladným TTL. Obnova pokračuje aj pri
   `effectiveStatus=REVOKED` a `actionable=false`. Číta existujúci vlastnený detail
   `GET /api/v1/drivers/me/offers/{id}`. Ak stránka výsledkov ponuku neobsahuje,
   o jej stave rozhodne vlastnený detail. Pri návrate do popredia, resync a
   výpadku SSE použije koordinátor rovnaký
   mechanizmus spolu s existujúcim snapshotom alebo REST fallbackom.
2. Koordinátor zdieľa jeden prebiehajúci offer GET pre ten istý session scope a cieľ
   medzi časovačom, invalidáciou a čítaním UI. Po úspechu je ďalší periodický termín
   5 s od začiatku GET. Pomalý GET obsadí tento slot až do dokončenia alebo zrušenia.
   Deadline GET je skorší z jeho začiatku + 5 s a lokálnej expirácie ponuky. Po
   zrušení sa oneskorený výsledok zahodí. Pri zdravej sieti a úspešných odpovediach
   sa ďalšie čítanie začne do 5 s a obnova sa prejaví do 5 s + latencia GET,
   najviac do 10 s, ak ponuka medzitým neexpiruje. Pri nedostupnej sieti čas
   obnovenia akčnosti závisí od nasledujúceho úspešného čítania pred expiráciou.
3. Pri neúspešnom alebo neplatnom GET koordinátor hneď vypne akcie. Retryable GET
   používa lokálny backoff 2, 4 a najviac 5 s od skončenia pokusu. Ďalší štart je
   najskôr 5 s od začiatku predošlého GET a najskôr po platnom `Retry-After` pri
   429/503. Ak je najskorší ďalší termín na alebo za TTL, ďalší GET nevznikne.
   Akcie sa vypnú aj po 5 s od začiatku posledného úspešného GET. Znova sa povolia
   po platnom `actionable=true` pre tú istú ponuku, aktuálnu session a platnú
   readiness authority. Readiness lease má samostatných 15 s.
4. TTL sa naplánuje pomocou monotónneho času začiatku GET a rozdielu
   `expiresAt - serverNow`. Ďalšie čítanie môže lokálnu hranicu iba skrátiť.
   Expirácia, fyzický terminal stav, autoritatívna absencia vlastnenej ponuky,
   strata prístupu, OFFLINE alebo zmena session rušia naplánovanú aj rozpracovanú
   obnovu. Neskorá odpoveď ani odpoveď pre prekonanú invalidáciu nesmie vrátiť
   akcie. Bez otvorenej ponuky zdravé SSE nemá periodický offer GET. Časovač
   obnovy sám neposúva kurzor ani revíziu SSE. ACCEPT a DECLINE zostávajú
   autoritatívne REST príkazy s pôvodnými idempotentnými receipts.

Handover `#54` používa existujúce polia `status`, `effectiveStatus`, `actionable`,
`serverNow` a `expiresAt` a jeden existujúci offer scheduler. `#53` zachová
scope, poradie a snapshot watermark. `OfferRecoveryContractTest` modeluje čas
a životný cyklus. `DispatchAcceptanceIntegrationTest` spája tento model s vlastneným
HTTP čítaním a zdravým replayom. Meranie skutočných klientskych požiadaviek a
odozvy patrí k #54 a aktivačnému gate.

## Atómovosť a kurzor

V53 pridáva deferred constraint triggers na existujúce receipts a úzko vymedzené
projekcie. Až po business zápisoch trigger pridelí pozíciu a revíziu a vloží nemenný
riadok. Rollback transakcie odstráni všetky tri zápisy. Chyba vloženia eventu abortuje
business transakciu. Idempotentné cesty vracajú existujúce záväzné receipts.
Publikácia nevykonáva externé I/O. Voliteľný budúci after-commit signál môže urýchliť
prebudenie workera. Trvalou evidenciou zostáva riadok outboxu.

| Možnosť | Dôsledok |
|---|---|
| PostgreSQL sequence, UUID alebo čas pridelený pred commitom | Ak A dostane 100, B dostane 101 a commitne skôr, čitateľ po 101 už nemusí vidieť A. Bez ďalšieho mechanizmu nevhodné na replay. |
| Trvalý post-commit index | Writer sa vyhne spoločnému locku. Indexer potrebuje durable recovery, kontrolu backlogu a snapshot hranicu, ktorá zohľadní aj nezaradené commity. Vhodný až po nameraní nákladov súčasného riešenia. |
| Samostatný zámok pre každého príjemcu | Súbežné transakcie pre rôzne účty. Viacpríjemcová transakcia vyžaduje najprv zhromaždiť všetky scope a zamykať v jednotnom poradí, inak hrozí deadlock napríklad pri accept a súbežnom revoke. |
| **V53** · serializácia na konci write transakcie | Jeden spoločný `FOR NO KEY UPDATE` na `realtime_policy`, za ním account-role head a aggregate revision. Krátka kritická sekcia a deterministické poradie zámkov bez doplnkového workera. Všetci povolení producenti sa na konci transakcie krátko zoradia. |

Pokiaľ A drží spoločný zámok, B nemôže alokovať pozíciu pred ukončením A. Ak A ešte
zámok nedrží, B môže commitnúť prvá a dostane najbližšiu pozíciu. Po rollbacku sa
pozícia uvoľní spolu s headom a revíziou. Čitateľ vidí pre daný account-role scope
súvislý prefix úspešne commitnutých pozícií. Dávka môže obsahovať viaceré pozície toho istého
commitu. Medzi scope sa kurzory neporovnávajú. `occurredAt` popisuje čas zdrojovej zmeny
a môže pri opačnom poradí commitov klesnúť. PostgreSQL drží zámok do konca transakcie
a Repeatable Read používa jednu MVCC snímku. [Zámky PostgreSQL 17](https://www.postgresql.org/docs/17/explicit-locking.html) · [Izolácia](https://www.postgresql.org/docs/17/transaction-iso.html).

Poradie je business zápisy a až potom realtime allocator. Trigger používa bežné MVCC
čítania zdrojov, outbox nemá FK zámky do business tabuliek. Triggery sú predvolene deferred.
Pri vypnutej politike sa allocator nezamyká. Triggery ostávajú krátkou
režijnou prácou. V53 read index je primárny kľúč (account, role, position), ktorý umožňuje
prefix seek a včasné ukončenie po limite. Expiry index slúži budúcemu cleanupu.

ACCEPT a DECLINE pre novú odpoveď dokončia business zápisy a všetky čítania odpovede.
ACCEPT už má Fleet → zoradené účty → Booking → Driver → Vehicle → Location → Offers
a zapisuje rezerváciu a oba audity. DECLINE zamyká rovnaký kontext po ponuku pre svoju
vetvu. Odložené FK acceptance viažu vlastnú rezerváciu na ponuku už uzamknutú v tej istej
transakcii. V18 a platobné receipt kontroly čítajú autoritatívne riadky tejto transakcie.
Po poslednom zápise `SET CONSTRAINTS` selektívne spustí `realtime_offer_change`,
`realtime_booking_change` a `realtime_offer_capacity_eligibility`, teda V53/V54
producentov, ktorých môžu tieto príkazy naplánovať. Zámok alokátora získavajú
existujúce trigger funkcie s právami vlastníka. Runtime používateľ má nad
`realtime_policy` naďalej iba SELECT. Čakanie na alokátor tak prebehne
pred čítaním DB `clock_timestamp()`. Rovnosť či neskorší čas voči `expires_at`
odmietnu celú odpoveď. Včasný ACCEPT tým istým DB časom znova overí stále uzamknutú
autoritívnu GPS vzorku. Znova sa overuje jej vek, pretože presnosť, čas prijatia
a čas pozorovania už prešli eligibility kontrolou pred zápismi. Pri vytvorení ponuky
dispatch vynucuje, že jej TTL končí najneskôr s booking search deadline. Pôvodné
kontroly eligibility vrátane kontroly prevádzkových zón zostávajú v business fáze.
Klientsky readiness lease neposkytuje serveru časovú autoritu.

V32 ostáva odložený a znovu overí `clock_timestamp() < expires_at` v commitovej fáze
aj pri zbere OFF. Ostatné odložené FK a receipt kontroly tiež zostávajú naplánované
na commit. Chyba V32 vracia `409 OFFER_NOT_ACTIONABLE` a rollback zahŕňa outbox, head
aj revízie. Commitová kontrola predchádza viditeľnosti a WAL durability. Päťsekundový
`lock_timeout` zostáva technickým limitom. Replay commitnutej odpovede použije
existujúci receipt bez novej časovej kontroly.
[PostgreSQL SET CONSTRAINTS](https://www.postgresql.org/docs/17/sql-set-constraints.html) ·
[PostgreSQL clock_timestamp](https://www.postgresql.org/docs/17/functions-datetime.html#FUNCTIONS-DATETIME-CURRENT).

## Envelope, snapshot a replay

| Pole | Tvar v1 a hranice |
|---|---|
| `eventId` | Neprázdny UUID, stabilný pri replayi. Deduplikačný kľúč klienta v rámci session. |
| `eventType`, `aggregateType` | Uzavreté dvojice z katalógu. Neznámy typ je kritický. |
| `schemaVersion` | Celé číslo 1. V1 typ a envelope určujú aj payload. Samostatná verzia payloadu, ak bude potrebná, vyžaduje schválenú kompatibilitu. |
| `aggregateId`, `aggregateRevision` | UUID a celé 1 až 2^53−1 pre bezpečný JavaScript reader. Revízia invalidácie. |
| Interný `recipientScope` | Povinný účet UUID a rola CUSTOMER alebo DRIVER. `RealtimeReplay` berie aktuálny overený access session UUID z Identity. Scope sa neposiela v JSON. |
| `occurredAt`, `expiresAt` | Povinné UTC Instant ISO-8601, `expiresAt > occurredAt`. Expirácia pri `now >= expiresAt`. |
| `cursor` | Nepriehľadný base64url token s verziou, pozíciou, 10-minútovou platnosťou a HMAC. MAC viaže účet, rolu, access session a outbox epochu. `taxido.realtime.cursor-key` je samostatný tajný base64url kľúč s aspoň 32 dekódovanými bajtmi, spoločný pre repliky a mimo úložiska. Rotácia kľúča alebo session vyžaduje snapshot. |
| `payload` | Povinný objekt `{snapshotId: UUID}` rovný `aggregateId`. Žiadne PII v obsahu, stavy ani providerové identifikátory. UUID ostávajú linkovateľné. |

`RealtimeReplay.snapshot` číta Identity, head a autorizovanú projekciu v jednej read-only
`REPEATABLE READ` transakcii. Controller v RT-02 musí dodať kompozíciu, ktorá pokrýva celý
zvolený stream. Snapshot z jedného detailu nemá voči zvyšku streamu žiadny watermark.
`reconcile` overí kurzor eventu v rovnakej session, scope a policy epoche. V jednej DB
snímke načíta autorizovaný detail a vráti ho s revíziou aspoň rovnou revízii eventu.
Neúspešné overenie alebo nižšia preukázaná revízia vracia prázdny výsledok. Existujúce REST endpointy
je potrebné skladať cez ich application služby so zdieľanou transakciou a autorizáciou.
RT-02 odovzdá serverom načítaný event a autorizované čítanie pre ten istý agregát.
Hranica je prvé čítanie v transakcii. Skorší commit je v stave aj heade. Commit počas
čítania alebo medzi snapshotom a subscription má vyššiu pozíciu a ostane v replayi.
Snapshot a replay čítajú rovnakú PostgreSQL primárnu inštanciu.

`RealtimeReplay.replay` načíta najviac 100 pozícií pre presný scope, epochu a interval
za tokenom. Chýbajúca vnútorná alebo posledná pozícia, expirovaný event, neznámy event alebo
verzia, budúca pozícia, neplatný alebo cudzí token vrátia `RESYNC_REQUIRED` bez dát.
Čerstvý snapshot používa aktuálny head vrátane už expirovaných udalostí. Event id je
stabilné po opakovaní a reštarte.

### Východisková revízia pre #53, #54 a #55

1. Po úspešnom snapshot resync klient najprv aplikuje celý snapshot a potom uloží
   jeho watermark. Mapa revízií je prázdna. Kľúč mapy tvorí typ eventu a ID agregátu
   v aktuálnom account-role, session a policy epoch scope.
2. Prvý autorizovaný event pre neznámy kľúč môže mať ľubovoľnú platnú revíziu,
   napríklad 42 pre existujúci agregát alebo 1 pre nový. Klient vykoná `reconcile`.
   Až po aplikovaní získaného stavu uloží skutočne preukázanú revíziu a potvrdí event.
   Ak resource už zmizol, RT-02 musí poskytnúť autorizovaný dôkaz absencie z tej istej
   snímky. Samotná neoverená alebo generická chybová odpoveď nestačí.
3. Pri známej revízii nasledujúca revízia vyžaduje rovnaké čítanie. Duplicitu
   `eventId` alebo revíziu už pokrytú aplikovaným stavom môže klient spracovať bez
   ďalšej aplikácie. Ak čítanie predbehne replay, klient si uloží vyššiu preukázanú revíziu,
   pričom potvrdzuje pozície len v poradí prijatého súvislého prefixu.
4. Skok nad známu revíziu + 1, chýbajúca pozícia, nekompatibilita, neúplné čítanie
   alebo zmena epochy zastavia potvrdzovanie. Nový úplný snapshot znovu začína s prázdnou
   mapou, takže ďalší autorizovaný event s revíziou vyššou než 1 už nemusí spustiť resync.
   Pri opakovanom zlyhaní klient ponechá REST a čaká na zmenu session alebo kompatibility.

| Reader / producent | Správanie |
|---|---|
| Historický H REST ↔ N aktuálne REST | Bez zmeny wire shape a bez SSE. Reprezentatívne regresie Web, Customer a Driver popisuje API-02. |
| Budúci v1 reader ↔ v1 baseline alebo pridané voliteľné polia | Projekcia známych polí s kontrolou povinných typov, identity, korelácií, času a revízie. Aditívne pole nemá autoritu nad stavom. |
| Budúci v1 reader ↔ neznámy typ/verzia alebo neplatné povinné hodnoty | Resync a pri opakovaní REST fallback. Žiadne kritické typy sa potichu nepreskakujú. |
| Rollback N → predošlý backend | Najprv vypnúť doručenie, vrátiť klienta na REST. Archivovaný baseline V52 runtime lokálne prešiel health a cookie/CSRF nad V53 s vypnutým zberom. Staging rollback je samostatný manuálny krok. Automatický staging rollback vyžaduje zhodný migračný manifest oboch JAR. |

Historický fixture API-02 je testovací návrh, bez klientského SSE releasu.
Platný wire fixture V53 je `contracts/fixtures/realtime/v1-booking-changed.json`.
Dôkaz o cross-client REST platí pre uvedené CI a historické technické verzie.
Distribuovaný N/N−1 SSE reader je samostatná kontrola RT-02 až RT-04.

## Bezpečnosť, retencia a RT-02

- Produkcia derivuje účet z vlastníckeho riadku, nie zo vstupu requestu. Pri replayi platí
  aktívny účet, príslušná rola a live session. Scope príjemcu neobsahuje device token
  ani refresh credential. Pri odoslaní RT-02 znovu overí session, owner prístup a prípadný
  consent ku konkrétnemu resource. Po rotate, revoke, logout, expiry alebo account switch
  ukončí starý stream a zahodí jeho výsledky. Logy/metry bez payloadu, tokenov, ID účtu a GPS.
- Doručenie po SSE, pokus o doručenie cez FCM, prijatie FCM providerom a receipt ACK sú
  samostatné fakty. Receipt ACK ponuky znamená iba príjem. ACCEPT používa pôvodný REST
  príkaz a pôvodné pravidlá. Heartbeat bez SQL nesmie obnoviť readiness. Dedičnosť
  idempotency pre externý business príkaz rieši jeho vlastník a jeho vlastné receipts.
- RT-02 použije jednorazový after-commit podnet s durable replay fallbackom. Podnet môže
  zaniknúť. Krátka DB transakcia načíta dávku, spojenie ju nedrží počas streamu. Stavy
  pokusu budú queued, attempted, write completed alebo failed. Socket write ani FCM
  provider ACK nepotvrdzujú klientsku reconciliáciu. Pri páde procesu klient obnoví
  súvislý posledný potvrdený kurzor alebo REST snapshot. ACK bude idempotentný pre
  scope/session a eventId, s overením expiračnej a revokačnej hranice.
- Expirácia eventu, platnosť kurzora, fyzická retencia eventov, ACK/delivery retencia,
  revízie, latest GPS a backup retencia sú samostatné. V53 má owner-only politiku OFF,
  bez cleanup jobu. Zapnutie by bez schválenej fyzickej retencie spôsobilo neobmedzený
  rast. Pred aktiváciou [#33](https://github.com/jelgorn/TAXIDO/issues/33) schváli
  jednotlivé lehoty, erasure a výnimky. [#34](https://github.com/jelgorn/TAXIDO/issues/34)
  koordinuje bounded cleanup dávky. Medzery sa odhalia podľa head a pozície aj pri
  zmazanej celej histórii. Cleanup nesmie znížiť head ani resetovať živú revíziu.
  Pri erasure/reset treba zneplatniť príslušné kurzory pred odstránením týchto riadkov.
  Sledovať veľkosť tabuliek/indexov, dead tuples, WAL, rast revízií a vek najstaršieho eventu.
- RT-02 musí doložiť pokrytie celého streamu pri snapshot resync. Driver potrebuje
  readiness, vlastné ponuky a detail dotknutej jazdy. Customer/Web potrebujú relevantné
  booking/ride a payment projekcie vrátane aktívne obnovovaného intentu. Pri vynechaní
  projekcie sa globálny watermark tej relácie nevydá. Zaviesť bounded queue/executor,
  odpojenie pomalých klientov, idempotentný receipt ACK a kontrolované FCM TTL.
  Pri zmene DB politiky najprv zastaviť SSE, odvodniť existujúcich writerov, prepnúť
  epochu a nanovo vyžiadať snapshoty. Až potom sprístupniť novú epochu. Kľúč ani replay
  sa nezapínajú deploymentom V53–V54. #27 a #30 vlastnia scheduler izoláciu a ingress.
- R01-06 pred aktiváciou vyžaduje rozšíriť staging `runtime-check.sql` o katalógovú
  read-only kontrolu efektívnych práv `taxido_app`. Overí SELECT nad `realtime_policy`,
  `realtime_head`, `realtime_revision` a `realtime_event`, zákaz mutácie a TRUNCATE
  vrátane práv odvodených cez roly, ako aj zákaz priameho EXECUTE interných producer
  a policy funkcií. Izolovaná regresia gate musí odmietnuť chýbajúci SELECT aj
  nadbytočné UPDATE alebo EXECUTE.
- Pre [#36](https://github.com/jelgorn/TAXIDO/issues/36) navrhujeme pri 2× špičke DEMO
  aspoň 30 minút zmerať p99 event allocator wait, počet lock timeout/deadlock,
  p95 vek doručenej ponuky, podiel resync a rast outboxu. Preskúmať per-scope alokáciu
  alebo post-commit index pri p99 lock wait nad 20 ms, prírastku write p99 nad 10 %
  alebo ak viac než 1 % ponúk v syntetickej sieti dorazí po expirácii. Cieľ p95 veku
  doručenej ponuky je pod 7,5 s. Čísla sú návrh pre meranie, bez capacity PASS.

## RT-02 HTTP kontrakt a handover

| Metóda a cesta | Kontrakt |
|---|---|
| `GET /api/v1/realtime/{role}/snapshot` | `{value, watermark}`. Role segment je `driver` alebo `customer`. Aplikovať celý `value` a až potom uložiť `watermark`. |
| `GET /api/v1/realtime/{role}/stream` | Poslať `Last-Event-ID` s watermarkom alebo naposledy spracovaným súvislým kurzorom. `Accept: text/event-stream`. Voliteľné `trackingBooking=<uuid>` iba pre Customer stream a vlastnenú aktívnu jazdu. |
| `GET /api/v1/realtime/{role}/events/{eventId}` | `X-Realtime-Cursor` s kurzorom konkrétneho eventu. Odpoveď `{value:{aggregateType,aggregateId,present,value},aggregateRevision}`. Pri `present=false` dokladá server uložený event v aktuálnom scope a chýbajúcu vlastnenú projekciu v rovnakej DB snímke ako revízia. |
| `POST /api/v1/realtime/driver/offers/{offerId}/receipts/{eventId}` | `X-Realtime-Cursor` s kurzorom offer eventu, prázdne telo. `204` pri prvom aj opakovanom platnom potvrdení. Kontroluje aktuálny scope, session, event, vlastníctvo a hranicu skoršej z expirácie ponuky a eventu. ACCEPT a DECLINE používajú existujúce REST endpointy. |

Použiť Android bearer alebo web session cookie. Pri cookie POST platí existujúca CSRF kontrola.
Tokeny nepatria do URL. SSE úspech používa `Content-Type: text/event-stream; charset=UTF-8`,
`Cache-Control: private, no-store, no-transform` a `X-Accel-Buffering: no`.
Durable rámec má `id: <cursor>`, `event: <eventType>`, `data: <jednoriadkový v1 JSON>`
a ukončujúci prázdny riadok. Heartbeat je komentár `: heartbeat` bez dát alebo ID.
Ak používateľský agent automaticky reconnectuje s posledným prijatým SSE ID, klient musí
ukončiť automatický reconnect a spravovať kurzor z poslednej aplikovanej udalosti sám.
Opakované udalosti majú rovnaký `eventId`. Kurzory sú viazané aj na access session.

Snapshot Driver pokrýva readiness, profil, vlastnené ponuky, aktívnu jazdu s platbou
a vlastnenú históriu jázd s platobnou projekciou dostupnú pre aktívne schváleného Drivera.
Customer obsahuje vlastnené aktívne aj historické bookingy s ride detailom, platbou,
aktívnym assignmentom a vlastnené payment intents. Pri preplnení alebo neúplnom čítaní sa
watermark nevydá. Variant B používa polia `status`, `effectiveStatus`, `actionable`,
`serverNow` a `expiresAt` z existujúcej offer projekcie a jej vlastnený REST detail.

Tracking používa samostatný rámec `event: location.latest` s aktuálnou autorizovanou
vzorkou a jej expiráciou. Nemá `id`, ACK ani durable replay. Realtime číta iba najnovšiu
vzorku, keď je transport pripravený a durable dávka je prázdna. Výsledok podlieha
existujúcim pravidlám vlastníctva, aktívnej jazdy, čerstvosti a prístupu zdrojovej Driver
session. GPS upload a fallback zostávajú v existujúcom tracking REST. Retencia sa nemení.

HTTP `401 UNAUTHENTICATED`, `403 FORBIDDEN/CSRF_INVALID`, `409 RESYNC_REQUIRED`,
`429 REALTIME_RATE_LIMITED/REALTIME_CAPACITY/REALTIME_SNAPSHOT_BUSY` s `Retry-After`,
`503 REALTIME_DISABLED/REALTIME_SNAPSHOT_LIMIT`. Tracking používa existujúce
`404 BOOKING_NOT_FOUND` a `409 RIDE_TRACKING_INACTIVE`. Neplatné UUID vracia
`400 INVALID_REQUEST`. Po otvorení sa neobnoviteľný replay hlási rámcom
`event: resync-required` a `data: {"code":"RESYNC_REQUIRED"}` bez ID, potom EOF.
Po resync začať novým snapshotom. Pri opakovanom zlyhaní alebo počas rollout OFF použiť REST.

### Obnova, kapacita a ukončenie

V55 používa PostgreSQL `LISTEN/NOTIFY` s prázdnym signálom po úspešnom commite
pre každý outbox INSERT vrátane odložených V53/V54 triggerov. Listener zdieľajú všetky
streamy procesu. Neprenáša dáta a jeho výpadok pokrýva periodický recovery cyklus.
Recovery zisťuje head pre všetkých pripojených account-role scopes jedným batched SELECTom
nad primárnym kľúčom headu. Session kontrola používa samostatný batched SELECT. Iba
aktívne scopes s backlogom čítajú replay, ktorého rozsah určuje PK
`realtime_event(account_id,recipient_role,position)` a limit dávky. Session s rovnakým
účtom má vlastný podpísaný cursor a vlastný postup. Otvorený stream nedrží DB spojenie.

Nastavenia `taxido.realtime.delivery.*` majú tieto predvolené hranice:

| Nastavenie | Predvolené |
|---|---:|
| `connections` / `per-account` / `per-session` | 640 / 4 / 2 |
| `reconnect-millis` | 1500 |
| `workers` / `executor-queue` / `replay-batch` | 4 / 640 / 16 |
| `recovery-millis` / `session-check-millis` | 250 / 2000 |
| `heartbeat-millis` / `write-timeout-millis` / `stream-timeout-millis` | 15000 (Driver najviac 4000) / 5000 / 1800000 |
| `tracking-millis` | 2000 |
| `snapshot-concurrency` / `snapshot-limit` | 2 / 100 na kolekciu |

Nedostupný writer alebo pomalé zapisovanie ukončí spojenie. Buffer pripojenia drží
najviac jednu dávku a refill čaká na jej vyprázdnenie. Durable potvrdenie klienta vzniká
až po aplikovaní, takže opätovné spojenie obnoví nezapísaný prefix z outboxu. Heartbeat
vykonáva iba transportnú prácu. PostgreSQL listener obsadí jeden zo zdieľaných pool
slotov, recovery najviac jeden. Každý writer používa DB len pri krátkom čítaní. Boot pri
zapnutí kontroluje pool proti počtu writerov, snapshot slotov, listeneru, recovery
a rezerve pre business requesty. SSE lifecycle sa zastaví pred graceful shutdown Tomcatu.

#### Začiatok dátového rámca

Jediný writer spojenia začne na pripravenom `ServletOutputStream` spoločným poľom
`event:`. Samotný prefix neobsahuje typ, ID ani dáta a klientovi nevydá udalosť.
Samotné `write` môže uložiť všetkých šesť bajtov v servletovom buffri.
Writer počká na pripravenosť, vykoná samostatný `flush` prefixu a opäť overí
pripravenosť. Stav spojenia rozlišuje prefix v buffri a dokončené volanie flush.
Pri backpressure pokračuje po `onWritePossible` od príslušného kroku.
Tomcat 11.0.27 pri flushi aktívneho HTTP/1.1 výstupu prenesie bajty cez
`OutputBuffer.realWriteBytes` do `org.apache.coyote.Response.doWrite`.
Registrovaný WriteListener používa neblokujúci socketový výstup. V tomto bode
konektor prevzal začiatok konkrétneho poľa. Každý rámec tak stojí jeden flush
navyše. Pri zmene kontajnera, filtra alebo konektora treba zopakovať loopback bránu.
Až potom prvý SELECT
v novej transakcii REPEATABLE READ vytvorí autoritatívnu snímku pre tento začatý
rámec. **Táto snímka je linearizačný bod úspešnej admission.** Všetky čítania
musia potvrdiť session, účet, rolu, epochu a oprávnenie k zdroju. Durable event
navyše musí mať platnú expiráciu. Pri GPS sa znovu načíta najnovšia vzorka cez
`RideLocationService.read` vrátane Customer vlastníctva, jazdy, rezervácie,
schváleného Drivera, jeho zdrojovej session a freshness pravidiel. Prvé zistenie
zmeny polohy slúži len na rozhodnutie začať pole. Po strate prístupu alebo pri
starej vzorke sa súradnice do transportu nedostanú.

Po skončení transakcie ten istý writer dokončí rozpracované pole, dátové riadky
a flush. Zmena commitnutá pred snímkou platí už pre tento rámec. Pri zmene po
snímke sa už začatý rámec môže dokončiť. Každý ďalší rámec vo fronte má vlastnú
admission. Kurzor na serveri postupuje až po flushi. Pri odmietnutej GPS vzorke
sa prázdne pole ukončí bez dát a bez ID. Heartbeat používa iba transport.
Aplikačný writer a servletový callback ukončenia zdieľajú zámok pre konkrétne
spojenie. Callback počká na návrat rozpracovaného neblokujúceho I/O a vyradí
spojenie pred návratom do Tomcatu. Kontrola pripravenosti, zápis aj flush potom
rešpektujú stav vyradenia. Čítanie z DB, admission a volanie `AsyncContext.complete()`
prebiehajú mimo tohto zámku.

Periodický recovery ukončuje aj nečinné spojenia. Jediný writer a stav čiastočného
poľa sú lokálne pre spojenie v JVM. Poradie už commitnutých zmien voči snímke
určuje spoločný PostgreSQL primary aj pre ďalšiu JVM. Viacuzlový rollout čaká na overenie.

#### Poradie receipt a Identity lifecycle

ACK používa jednu transakciu READ COMMITTED. Po overení podpísaného kurzora získa
zdieľaný riadkový zámok na účte a potom na konkrétnej živej session. Logout, rotácia
aj globálna revokácia zamykajú účet pred zmenou session. Pri čakaní na skoršiu
revokáciu Identity znova vyhodnotí platnosť session. Pri opačnom poradí revokácia
čaká až na koniec receipt transakcie. Dva ACK môžu držať oba zdieľané zámky súčasne.
Predbežný INSERT použije kľúč session a eventu s `ON CONFLICT DO NOTHING`.
Rozhodnutie unikátneho indexu môže čakať na commit alebo rollback konkurenta.
Po návrate z INSERT Dispatch overí vlastníctvo a načíta deadline ponuky. Účet
vodiča, vlastník ponuky a jej deadline majú voči runtime nemennú väzbu.
Posledný SELECT používa novú READ COMMITTED snímku pre členstvo v role, aktívnu epochu
a koreláciu účtu, roly, pozície, typu, verzie, revízie, ponuky a ID eventu.
Databázový `clock_timestamp()` musí byť pred deadline session, ponuky aj eventu.
Tento príkaz rozhoduje o platnosti aj pri duplicite. Zamietnutie vyvolá rollback
celého pokusu vrátane prípadného INSERT. Pôvodný receipt inej transakcie zostane
zachovaný. Čas `received_at` pochádza z pokusu o INSERT. Úspech HTTP nasleduje po
commite. Jediným trvalým zápisom tejto operácie je technický receipt.

Pri zmene účtu v prehliadači úspešný password login revokuje pôvodnú session rodinu
z cookie. Google login s prihláseným účtom sa riadi existujúcim pravidlom odhlásenia.
Natívny klient pri zmene účtu vlastní zrušenie lokálneho transportu a logout starej
bearer session podľa #49.

### Staging ingress pre RT-INGRESS

- [Android HTTPS šablóna](../../ops/staging/nginx-android.conf.example) používa bearer a odstraňuje
  cookie/CSRF hlavičky. Povoľuje oba role streamy, v1/v2 snapshot a reconciliation a Driver
  receipt. Tracking REST povoľuje presné `PUT /api/v1/drivers/me/location`,
  `PUT /api/v1/drivers/me/bookings/{id}/location` a `GET /api/v1/bookings/{id}/driver-location`.
- [Web HTTPS šablóna](../../ops/staging/nginx-next.conf.example) smeruje presné Customer
  realtime čítania na tom istom origine priamo do Springu so session cookie a odstráni
  `Authorization`. Webové API vrátane cookie/CSRF zápisov a REST fallbacku ide cez existujúce Next
  rewrites. Spring naďalej vlastní role, session, CSRF a ownership.
- Obidva vhosty overujú pôvodnú metódu a URI. Realtime query povoľujú len na Customer streame
  ako jedno `trackingBooking=<uuid>`. `Last-Event-ID` a `X-Realtime-Cursor` sa prenášajú
  hlavičkami. Prístupové tokeny sa posielajú cez cookie alebo bearer hlavičku.
- Nginx používa HTTP/1.1 do privátneho Tomcatu. Pre SSE vypína buffering, cache, gzip a retry,
  zachováva `X-Accel-Buffering: no` a doručuje `Cache-Control: private, no-store, no-transform`.
  Čas medzi čítaniami z upstreamu je najviac 45 s. Server pri nečinnosti používa heartbeat
  15 s pre Customer a najviac 4 s pre Driver. Na každom proxy/LB treba overiť rezervu a obnovu
  po maximálnej dĺžke streamu 30 min.

V schválenom staging okne overiť `nginx -t`, TLS, správny origin, bearer/cookie a vlastníctvo.
Ak Nginx hlási malý bucket pre mapu webového originu, nastaviť `map_hash_bucket_size 64` v HTTP kontexte.
Počas 30 min sledovať priebežný flush heartbeatov a udalostí a zaznamenať všetky prerušenia.
Bežné access sessions platia 15 min. Smoke s bežnou session musí pokryť refresh a nový snapshot
s novým kurzorom. Samostatný súvislý 30-minútový transportný test vyžaduje syntetickú session
platnú cez celý interval a zachováva predvolenú životnosť bežnej session. Pri rolling restarte
zopakovať reconnect z posledného aplikovaného kurzora tej istej session po backoffe a overiť
súvislé doručenie udalostí. Pri požiadavke na resync načítať nový snapshot.

Pre FIN, RST a timeout samostatne zmerať čas od ukončenia klienta alebo detekcie timeoutu
po návrat `taxido.realtime.connections` na východiskovú hodnotu a potvrdiť prijatie nového streamu.
Zaznamenať režim, časy, výsledok reconnectu a presný SHA bez kurzorov, tokenov a polohy.
Kapacitná akceptácia a reconnect storm patria do #36.

Predvolený stav je `TAXIDO_REALTIME_DELIVERY_ENABLED=false` a DB `realtime_policy.enabled=false`.
Cursor kľúč sa nastavuje oddelene cez `TAXIDO_REALTIME_CURSOR_KEY`. Zapnutie patrí do
samostatne schváleného okna. Pri rollbacku vypnúť doručenie, uzavrieť existujúce streamy
a odobrať realtime pravidlá z povolených ciest pri zachovaní tracking REST. Pred reloadom
overiť `nginx -t` a po ňom bežné REST čítania. Zmenu DB epochy vykonať podľa postupu vyššie.
V55 receipt ukladá iba kľúč `(session_id,event_id)` a čas prijatia. Schválený
cleanup/erasure a retenčné lehoty pre outbox a receipts zostávajú v #33/#34.
FCM používa svoj existujúci samostatný wake-up tok. Prijatie FCM providerom a úspešný
socket flush sa merajú oddelene od klientského ACK.

## RT-02A — aktívny snapshot pre #54 a #55

Dve verzie bootstrapu používajú ten istý commit-ordered role stream. Pôvodný `/{role}/snapshot` zostáva úplným v1 bootstrapom vrátane histórie. Nový klient explicitne volí `/{role}/active-v2/snapshot` a párový `/{role}/active-v2/events/{id}`. Prefix je `/api/v1/realtime`. Verzia SSE envelope zostáva 1. Pri zmene verzie protokolu, účtu, roly alebo access session klient zahodí uloženú generáciu a začne príslušným bootstrapom.

Príklad pre nový Customer účet, s nepriehľadným kurzorom skráteným pre čitateľnosť:

```http
GET /api/v1/realtime/customer/active-v2/snapshot
```

```json
{"value":{"bookings":[],"paymentIntents":[],"paymentRecovery":[]},"watermark":"<cursor>","historyAction":"INVALIDATE_ALL"}
```

| Aktívna projekcia | Obsah |
|---|---|
| Customer `bookings` | Vlastné SEARCHING, ASSIGNED, ARRIVED a IN_PROGRESS s operačným pohľadom Bookingu, platbou a vlastneným assignmentom pre posledné tri stavy. Prezentačné detaily vrátane hodnotení poskytuje autorizované REST čítanie. |
| Customer `paymentIntents`, `paymentRecovery` | GoPay checkout pred bindingom, intent k aktívnemu bookingu a neuzavretá finančná práca. Otvorená autorizácia, požadované vysporiadanie, REVIEW a nedokončené operácie sa posudzujú spolu s bindingom a checkout resolution. Druhé pole nesie booking a platbu po vyradení jazdy z `bookings`. Uzavretý refund, void alebo capture bez ďalšej práce umožní vyradiť položku. Historický režim DEMO poskytuje REST detail. |
| Driver `readiness`, `profile` | Autoritatívna readiness, priradené vozidlo a aktívny booking. Doplnkový profil poskytuje zobrazované meno a referenciu na obrázok. Hodnotenie sa obnoví cez REST profil pri otvorení obrazovky. |
| Driver `offers`, `activePayment`, `paymentRecovery` | Fyzicky OFFERED s kladným TTL vrátane dočasne neakčnej ponuky, ACCEPTED pre aktuálnu jazdu, platba k aktívnej rezervácii a vlastnené historické detaily s otvorenou finančnou prácou. Platia existujúce kontroly schváleného Drivera, rezervácie, receipt a jazdy. |
| Lokálny command journal | Pending command alebo checkout ID sa uchová oddelene od cache. Po strate odpovede sa overí pôvodné ID, účet, operácia a autoritatívny stav cez existujúci REST detail. Samotné zmiznutie z aktívneho zoznamu nedokončuje príkaz. |

Limit platí na každú kolekciu, východiskovo 100, a dva snapshot sloty na repliku sa delia medzi obe verzie a v2 reconciliation. Pri prebytku skutočnej aktivity je výsledkom `503 REALTIME_SNAPSHOT_LIMIT`, pri obsadených slotoch `429 REALTIME_SNAPSHOT_BUSY` s `Retry-After`. Obe chyby ponechajú pôvodný aplikovaný cursor. Klient používa existujúci REST fallback s backoffom.

### Watermark a invalidácia histórie

Watermark v2 pokrýva súvislý prefix po head z rovnakej read-only PostgreSQL REPEATABLE READ snímky ako identita a úplná aktívna projekcia. Pre históriu prefix znamená, že klient zahodil všetky stránky, detaily, pokračovacie kurzory, odvodené počty a rozbehnuté výsledky zo staršej generácie. Klient vykoná výmenu aktívnej projekcie, zvýšenie generácie histórie, vyprázdnenie mapy revízií a uloženie watermarku v jednom lokálnom commite. Pri páde obnoví buď celý tento commit, alebo predchádzajúci bod obnovy. Každý commit nad touto hranicou má vyššiu pozíciu.

```http
GET /api/v1/realtime/customer/active-v2/events/00000000-0000-4000-8000-000000000001
X-Realtime-Cursor: <cursor-z-tejto-udalosti>
```

Príklad autorizovanej absencie v účte bez ďalšej aktivity:

```json
{"value":{"aggregateType":"BOOKING","aggregateId":"00000000-0000-4000-8000-000000000002","present":false,"active":{"bookings":[],"paymentIntents":[],"paymentRecovery":[]},"historyAction":"INVALIDATE_ALL"},"aggregateRevision":3}
```

Server v jednej proxy transakcii overí aktuálnu session, rolu, policy epochu, podpis a pozíciu kurzora, uložený event na tejto pozícii, UUID, typ, schému, expiráciu, aggregate ID a revíziu. Jeho projekčná funkcia v tej istej transakcii skontroluje vlastníctvo a načíta aktuálnu aktívnu projekciu. `present` označuje dnešnú dostupnosť vlastneného resource. Aj dostupná terminálna jazda môže byť už iba v histórii. Chýbajúci alebo neplatný event vyžaduje `409 RESYNC_REQUIRED`. PostgreSQL čítanie začaté pred cleanupom môže dokázať stav zo svojej snímky. Neskoršie čítanie už odstráneného eventu tento dôkaz nevydá.

Klient spracúva durable rámce sériovo. Pri udalosti pre neznáme ID vrátane historického ID overí dôkaz a aplikuje celý vrátený aktívny stav, invaliduje históriu a uloží preukázanú revíziu pod kľúčom session, rola, typ eventu a aggregate ID. Tieto zmeny uloží spolu s kurzorom konkrétnej spracovanej pozície. Prvý dôkaz môže začínať ľubovoľnou platnou revíziou. Vyššia preukázaná revízia dovoľuje rozpoznať už aplikované zmeny rovnakého kľúča. Jednotlivé ďalšie pozície spracuje v poradí. Duplicita event ID je idempotentná. Medzera nad známou revíziou + 1, neznámy kritický typ, neplatný dôkaz alebo chýbajúci prefix zastavia potvrdenia a vyžiadajú nový bootstrap. GPS rámec a heartbeat nemenia durable kurzor.

### Driver watchdog a finančná obnova (#54)

Driver po HTTP open čaká na úplný `: heartbeat` blok alebo dôveryhodný durable event. Prijatie
platného eventu je transportová aktivita, jeho projekcia sa uplatní až po autorizovanom proofe.
Pri obnovovaní je stream `HEALTHY` po heartbeate alebo po úspešnom spracovaní eventu.
Samostatný monotónny watchdog od otvorenia pokusu alebo od poslednej aktivity vyvolá REST fallback
po 9 s. Snapshot má 4 s a jednotlivý proof má 3 s vrátane dekódovania. Pri limite sa uložený
cursor neposunie a rezervácia ani finančný stav sa nemenia. S neplatným kurzorom alebo dôkazom sa
vykoná autorizovaný bootstrap. Heartbeat nemení readiness lease, GPS, offer TTL ani tracking grant.

Driver socket má 8 s connect a 12 s read timeout. Po stalle koordinátor zruší aktuálny stream,
hneď povoľuje existujúci REST fallback pri platnej readiness a obnoví stream od posledného
aplikovaného kurzora. List GET majú odstup aspoň 5 s a limit 8 s. Reconnect začína na 1,5 s,
rastie po opakovaných chybách a rešpektuje jitter a `Retry-After`. Pri obnove po kapacitnom limite
po úspešnej aplikácii snapshotu prejde koordinátor do CONNECTING s novým checkpointom.
Server drží 15 s offer TTL od pôvodného vytvorenia. Konkrétne časovanie je rozpočet lokálneho
kontraktu a vyžaduje meranie v schválenom prostredí.

Aktívny completion panel číta súbežne vlastnený detail ukončenej jazdy a sandbox earning.
Aplikovaný `payment.changed` pre jeho booking alebo nový snapshot invaliduje čítanie. Ďalšie
čítania spúšťa návrat do popredia a ručná obnova. Generácia, booking, credential revision a
životnosť obrazovky ohraničujú publikovanie. Stav platby a evidovaný zárobok sa zobrazujú z ich
autorizovaných projekcií. `COMPLETED` potvrdzuje ukončenie jazdy a `CAPTURED` potvrdzuje úhradu.

#### Časový rozpočet ponuky pri výpadku

Ak stall začne pri vytvorení ponuky, po 9 s ostáva z pôvodného TTL najviac 6 s.
REST fallback môže začať okamžite pri platnej readiness, jeho 8 s timeout však môže presiahnuť
zvyšok TTL. Reconnect začína najskôr po 1,5 s s jitterom a prípadným `Retry-After`.
Pri novom spojení už môže byť ponuka expirovaná. Do toho istého TTL sa musí zmestiť reakcia vodiča,
finálne readiness a offer detail GET, kontrola pri odoslaní aj prijatie príkazu serverom.
Klient zachová najskorší monotónny deadline, zahodí oneskorenú expirovanú ponuku a vyžaduje
platný REST readiness lease. Finálne čítania potvrdia pôvodné ID, booking, vozidlo a expiráciu.
Server má posledné slovo o prijatí. Výpadok môže znemožniť doručenie alebo potvrdenie ponuky.

#### Kompatibilita nasadenia a rollback

Tabuľka posudzuje predchádzajúcu RT-03 zostavu a kandidáta #54 so zapnutým SSE.
Podpora konkrétnych release artefaktov zostáva predmetom [#31](https://github.com/jelgorn/TAXIDO/issues/31)
a [#94](https://github.com/jelgorn/TAXIDO/issues/94).

| Driver APK | Backend | Správanie pri zapnutom SSE | Umiestnenie v rolloute |
|---|---|---|---|
| Starý | Starý | 15 s heartbeat pri 35 s socket read limite | Pôvodný kontrakt. |
| Starý | Nový | Rovnaký formát heartbeatov, pri nečinnosti typicky každé 4 s | Kompatibilný prechod podľa kontraktu. |
| Nový | Nový | 4 s Driver heartbeat pri 9 s watchdog limite | Cieľová dvojica. Aktivácia čaká na schválené overenie artefaktov a runtime. |
| Nový | Starý | Pri 15 s idle heartbeate klient po 9 s ukončuje stream, obnovuje ho a prechádza medzi pokusmi na REST | Nepodporované ako SSE. Použiť REST s vypnutým SSE. |

Použiť [manifest kandidáta a jeho provider-OFF preflight](../operations/sandbox-candidate.md)
pre presné SHA, tree, digesty, schému V64, APK identitu a konfiguračný preset. Najprv nasadiť
nový backend s delivery OFF a overiť REST. Až keď všetky uzly obsluhujúce stream používajú
kompatibilný backend a prejdú schválené HTTPS a fyzické brány, možno nasadiť kompatibilný
Driver APK a samostatne schváliť aktiváciu SSE. Driver SSE je pri distribúcii predvolene OFF.

Pri rollbacku pred výmenou backendu vypnúť serverový realtime delivery a ukončiť otvorené
streamy cez existujúci drain. Klienti majú pokračovať cez REST s platnou readiness.
Pre dlhší REST režim použiť Driver APK zostavený s vypnutým SSE. SSE znovu povoliť až po
obnovení kompatibilného backendu pre všetky aktívne Driver APK. Host rollback vyžaduje
overený predchádzajúci JAR s rovnakým migračným inventárom. Postup nevracia databázovú schému.

### Stránky histórie a obnovenie obrazovky

| Autorizované čítanie s prefixom `/api/v1` | Stránka a detail |
|---|---|
| `GET /bookings?scope=HISTORY&limit=20` | Keyset `created_at DESC,id DESC`, limit 1–50, ďalšia stránka cez `cursor=nextCursor`. Detail `GET /bookings/{id}`, platba `GET /bookings/{id}/payment`. Intent vedený v lokálnom journale sa overí cez `GET /payment-intents/{id}`. |
| `GET /drivers/me/bookings/history?page=0&size=10` | Offset podľa `released_at DESC,booking_id DESC`, veľkosť 1–10, `hasMore`. Detail `GET /drivers/me/bookings/history/{bookingId}` je dostupný aj pri strate odpovede na terminálny príkaz. |
| `GET /drivers/me/offers?page=0&size=25` | Offset podľa `created_at DESC,id DESC`, veľkosť 1–100, `hasNext`. Detail `GET /drivers/me/offers/{id}` poskytuje fyzický aj odvodený stav. |

Každá stránka je samostatné autorizované čítanie. Pri súbežnej zmene môže offset posunúť záznam na inú stránku a nový záznam môže pribudnúť pred už vydaný keyset. Klient deduplikuje podľa ID, označí požiadavku aktuálnou generáciou a neskorú odpoveď pre starú generáciu zahodí. Pri invalidácii otvorenej histórie obnoví prvú stránku a otvorený detail jedným súbežným čítaním na zdroj. Pri zatvorenej histórii až pri ďalšom otvorení. Nová invalidácia počas načítania zneplatní aj tento výsledok. Platný REST detail sa tým nestáva dôkazom revízie eventu.

| Tok | Poradie operácií klienta |
|---|---|
| Cold start | Zvoliť verziu → GET snapshot → atómovo uložiť aktívny stav, novú generáciu histórie a watermark → otvoriť stream s `Last-Event-ID`. |
| Healthy SSE | Prijať durable event → GET dôkaz podľa event ID a jeho cursoru → aplikovať zmenu a invalidáciu → potvrdiť súvislú pozíciu. Offer receipt poslať oddelene podľa existujúceho kontraktu. |
| Otvorenie histórie | Označiť GET generáciou → zobraziť stránku len pri zhodnej generácii → pokračovať cez návratovú pagináciu. |
| Aktívna jazda skončí | Commit pred hranicou už vidno v snapshote. Commit po hranici doručí replay → nahradiť aktívny stav → zachovať payment recovery → obnoviť otvorenú históriu → ukončiť tracking. |
| Reconnect | Zachovať aplikačný checkpoint → poslať posledný **aplikovaný** cursor → spracovať duplicity v poradí. Pri zmene účtu alebo session začať novým bootstrapom. |
| History gap | Zastaviť potvrdzovanie → zavrieť stream → GET nový aktívny snapshot → atómovo zahodiť staré stránky a revízie → obnoviť otvorenú obrazovku a stream. |

Variant B zachováva obnovu detailu fyzicky OFFERED ponuky do expirácie aj pri `actionable=false`. Samostatný 15 s readiness lease obnoví úspešné overenie readiness. Pri výbere ďalšieho rámca pracovník dáva prednosť svojej neprázdnej fronte alebo už pozorovanému headu pred odoslaním GPS. Head sa kontroluje po predbežnom čítaní GPS aj po autoritatívnom čítaní za neutrálnym prefixom. Nový commit sa môže stať pozorovateľným neskôr. Rozpísaný rámec dokončí jeho vlastný writer.


## RT-02B — Tracking authorization lease

[Issue #108](https://github.com/jelgorn/TAXIDO/issues/108) vlastní bezpečnostný kontrakt. Tracking grant je samostatný od 15 s readiness lease. Server viaže grant na booking, rezerváciu, schváleného Drivera, účet a konkrétnu mobilnú access session. Driver získava ticket iba pod živou session a pri potvrdenom assignmente.

**Produktové rozhodnutie RT-02B-FIX-02.** Po informovanom začatí služby vznikne v DriverShift prevádzková autorita v pamäti pre aktuálnu session s presnou polohou. GO ONLINE bez potvrdenej rezervácie obsluhuje dostupnosť a dispatch. Po potvrdenom assignmente DriverShift automaticky získa nový booking-specific grant. Prevádzková autorita pokrýva aj ďalšie oprávnené jazdy bez samostatného potvrdenia GPS. Povolenie Androidu, dostupnosť pre nové ponuky, prevádzková autorita a serverový grant majú vlastné podmienky. Oznámenie pri začatí práce vysvetľuje sprístupnenie pridelenému zákazníkovi. Právne posúdenie účelov, informačných povinností a právnych základov spracovania GPS zostáva samostatnou produkčnou compliance bránou. Referencia používateľského toku [Uber Driver – How to take trips](https://www.uber.com/ie/en/drive/basics/how-to-take-trips/), referencie zverejnených pravidiel polohy [Uber SK](https://www.uber.com/global/sk/privacy-notice-drivers-delivery-people/) a [Uber EN](https://www.uber.com/global/en/privacy-notice-drivers-delivery-people/).

### Driver a čas revokácie

**Produktové rozhodnutie RT-02B-FIX-03.** Vodič môže manuálne zmeniť ONLINE/OFFLINE iba bez aktívnej rezervácie. Backend pod zámkami Account → Driver odmietne skutočnú zmenu počas `ASSIGNED`, `ARRIVED` a `IN_PROGRESS` s `409 DRIVER_ACTIVE_RESERVATION`. Opakovanie už nastaveného stavu je idempotentné. ACCEPT a zmena dostupnosti sa serializujú cez spoločné zámky. Dispatch zachováva jednu aktívnu rezerváciu na vodiča a vozidlo a obsadeného vodiča vynechá pri ponukách. Až terminálny stav s uvoľnenou kapacitou znovu sprístupní zmenu. Počas jazdy Driver možnosť skryje. Táto verzia nepodporuje súbežné jazdy, Stop Requests ani plánované OFFLINE.

**Produktové rozhodnutie RT-02B-FIX-04.** Zákaznícky tracking je automatická súčasť oprávnenej ONLINE služby v stavoch `ASSIGNED`, `ARRIVED` a `IN_PROGRESS`. Driver na prijatie ponuky vyžaduje bežiacu GPS službu, platné systémové podmienky a čerstvú serverovú potvrdenku polohy pre dispatch. Počas jazdy sú produktové akcie zákazníckeho trackingu a Stop GPS skryté. Notifikácia automatického režimu zobrazuje účel polohy a otvorí aplikáciu. Po skončení jazdy Driver ponúkne zastavenie GPS služby v nastaveniach. Systémové povolenie, vypnutie lokalizácie a systémové zastavenie aplikácie zostávajú v rukách vodiča. Pri nedostupnej polohe Driver zobrazí stav a ponechá ovládanie jazdy podľa autority servera. Správanie pri vypnutých tracking flagoch zostáva zachované. [Verejné oznámenie Uberu o použití polohy](https://www.uber.com/global/sk/privacy-notice-drivers-delivery-people/) · [Systémové zastavenie Android FGS](https://developer.android.com/develop/background-work/services/fgs/handle-user-stopping).

**Právny základ TAXIDO zostáva otvorený.** Runtime permission je rozhodnutie Androidu o prístupe k zariadeniu. Lokálne potvrdenie oboznámenia je evidované podľa účtu a verzie informačného textu. Booking-specific grant je časovo obmedzená serverová autorizácia. Repozitár pre tieto účely nepreukazuje schválený právny základ ani evidenciu súhlasu podľa GDPR. Pred produkčnou aktiváciou musí prevádzkovateľ určiť právny základ osobitne pre dispatch a sprístupnenie pridelenému zákazníkovi, schváliť informovanie a zabezpečiť uplatnenie práv. Ak bude základom súhlas, musí byť pre daný účel preukázateľný a rovnako ľahko odvolateľný ako udelený. Dovtedy sú aktivačné flags OFF. [GDPR, články 6 a 7](https://eur-lex.europa.eu/eli/reg/2016/679/).

Pod `/api/v1/drivers/me/bookings/{id}/tracking-grant` sú JSON POST operácie s `Cache-Control: no-store`.

| Cesta | Telo | Odpoveď a účinok |
|---|---|---|
| Koreň | `{attemptId}` | 200 `{ticket}`. Čakajúci ticket je platný najviac jednu obnovovaciu periódu. Rovnaký živý pokus vráti rovnaký ticket. Po expirácii môže prepare vydať nový ticket aj pri rovnakom `attemptId`. |
| `/confirm` | `{ticket}` | 200 `{serverNow, expiresAt, renewAfter}`. Prvý platný confirm vytvorí generáciu. Retry živého grantu vracia jeho aktuálny deadline. |
| `/renew` | `{ticket, expiresAt}` | Rovnaký tvar. Predchádzajúci deadline je podmienka zápisu. Duplicita môže vrátiť existujúci deadline. Jeden request posunie deadline najviac o jednu obnovovaciu periódu. |
| `/revoke` | `{ticket}` | 204. Presná väzba na ticket, účet a access session. Platí aj pre čakajúci ticket a po vypnutí gate. Opakovanie úspešný stav nemení. |

GPS PUT pridáva `trackingGrant` s ticketom z generácie platnej pri odbere. V57 zamyká lifecycle v poradí Account → Booking → Driver → zdrojová Session → Tracking Authority. Revokácia konkrétneho ticketu potrebuje Account a Tracking Authority. Transakcia zdrojovej udalosti invaliduje autoritu pri zmene roly, účtu, approval, session, bookingu alebo rezervácie. Generácia prežije odstránenie poslednej vzorky. Odobratie a obnovenie oprávnenia medzi dvoma tickmi zmení generáciu, aj keby sa výsledný assignment zhodoval. Prvý confirm vymaže pôvodný legacy bod. V57 neprenáša staré vzorky medzi tabuľkami. V58 spúšťa existujúcu transakčnú invalidáciu s právami vlastníka schémy aj pri deaktivácii cez `taxido_role_writer`. Tracking tabuľky a priame spustenie trigger funkcie zostávajú tejto role neprístupné.

- Predvolené parametre pre DEMO sú `lease=PT45S` a `renewal=PT15S`. Freshness GPS je 45 s a minimálny odstup prijatých uploadov je 10 s. Android pri pohybe posiela typicky po 15 s a v pokoji po 30 s. Obnova využíva rovnaký in-flight slot ako upload. Obnoviť možno s použiteľným fixom mladším ako 20 s z aktuálneho behu zdroja, aj keď ho upload politika vynechala. Tichý alebo nedostupný zdroj tak nedrží grant nažive. Meraný produkčný SLA zostáva otvorený.
- Confirm vypočíta prvý deadline od vydania ticketu a oreže ho na koniec access session. Obnova je možná iba pred aktuálnym deadline. Jej nový deadline je najviac skorší z konca session a hodnoty `predchádzajúci deadline + renewal`. Duplicate alebo oneskorený retry nemôže oživiť expirovaný alebo odvolaný ticket.
- Stop v tej istej lokálnej operácii vyradí generáciu, zruší source a rozpracovaný transport, skryje receipt a naplánuje revoke s pôvodným ticketom. Neskorá odpoveď predchádzajúcej generácie neaktivuje zdroj. Bez siete je hranicou pôvodný databázový deadline plus najviac jedna rozpracovaná obnova. Ticket bol vydaný pred odoslaním confirm a jeho prvý deadline je nejviac `lease` od vydania. Pri jednom obnovení rozpracovanom pred Stop je teda konzervatívna horná hranica `lease + renewal`, pri predvoleniach 60 s podľa priebežného času PostgreSQL. Táto hranica sa týka novej serverovej admission, pri pokračujúcom behu databázových hodín. Sieť môže podržať rámec prijatý pred touto hranicou.
- Pri ukončení alebo výmene potvrdeného bookingu DriverShift vyradí pôvodnú lokálnu generáciu, zruší rozpracované operácie a odošle revoke známeho ticketu. Terminálna databázová transakcia invaliduje starý grant nezávisle od klienta. Ďalší potvrdený assignment pri platnej ONLINE službe dostane nový ticket, grant a čerstvé vzorky. Autoritatívne OFFLINE vyradí lokálnu prevádzkovú autoritu. Server zamietne prepare, confirm, renew a chránený GPS PUT pre OFFLINE zdroj aj pri oneskorenom requeste. Revoke zostáva dostupný.
- Strata povolenia alebo zdroja, logout, rotácia session, ukončenie služby či procesu vyradia príslušnú autoritu. Po ukončení služby alebo procesu treba nový vedomý štart. Bežná rotácia pri rovnakej identite postupuje podľa [RT-05](#kontinuita-driver-smeny-rt-05). Pri systémovom zastavení bez callbacku a bez doručeného revoke rozhoduje serverová expirácia. Pri výpadku siete existujúca služba pozastaví uploady a obnoví ich až po novom overení. Ak pôvodný lease počas pauzy expiroval, treba nový ticket a vzorku zachytenú po potvrdení. Administratívna deaktivácia pokračuje existujúcim bezpečnostným tokom. Strata GPS alebo siete sama nezruší jazdu.
- GPS uchováva iba aktuálny bod v príslušnej schéme. Chránený bod sa vymaže pri revokácii a zmene generácie. Fyzický cleanup odstraňuje expirované väzby a zvyšné body po retenčnej hranici v existujúcom workeri. Tombstone s čítačom žije s bookingom, bez vymazaných zdrojových identifikátorov. Expirácia sa uplatňuje aj pri vypnutom cleanupe.

#### Kontinuita Driver smeny RT-05

[#56](https://github.com/jelgorn/TAXIDO/issues/56) oddeľuje in-memory ONLINE úmysel
v DriverShift, autentifikovanú identitu v AuthRepository a časovo obmedzené readiness
a tracking oprávnenia. Existujúca location FGS zostáva spustená. DriverShift obnoví
chránené operácie po overení rovnakej Driver identity a epochy. Počas rotácie je GPS
publikácia pozastavená. Staré readiness,
SSE cursor a rozpracované výsledky strácajú autoritu. Existujúci koordinátor otvorí SSE
z nového snapshotu a zachová REST fallback. Čerstvé API čítanie potvrdí aktuálny profil,
vozidlo a booking. Obnova nepotrebuje ďalší príkaz ONLINE.

Idle vodič obnoví dispatch po čerstvom readiness a novom GPS fixe. Pri potvrdenej aktívnej
jazde získa existujúci tracking pipeline nový ticket a grant pre aktuálnu access session,
ak je tracking vyžadovaný. Revokácia starej access session vyradí serverový grant cez
existujúci V57 trigger. Nový grant potrebuje čerstvý fix a chráni pôvodný booking a rezerváciu
bez opakovania ride príkazov. Operácie starej generácie nemôžu publikovať výsledok.

Readiness lease je 15 s od monotónneho začiatku GET. Koordinátor plánuje údržbu o 5 s
pred deadline alebo skôr podľa kadencie REST. Timeout GET je 8 s. Automatické opakovanie
je single-flight a rešpektuje backoff aj Retry-After. Pred každým chráneným použitím sa
overí aktuálna generácia a deadline. SSE heartbeat je transportový signál bez obnovy
readiness alebo grantu. Offer TTL ostáva 15 s, dispatch GPS freshness 30 s a ride GPS
freshness 45 s. [Driver lifecycle](../product/android-driver-shift-service.md#rt-05--kontinuita-online-smeny).

#### Obnova grantu RT-02B-FIX-06

Booking určuje potvrdený assignment a povolené stavy jazdy. DriverShift vlastní prevádzkovú autoritu už spustenej FGS. RideTrackingCore vlastní časovo obmedzenú publikačnú autoritu a používa existujúci readiness koordinátor a slot DriverLocationOwner.

- Pri lokálnej expirácii alebo autoritatívne potvrdenej expirácii klient okamžite vyradí grant z publikácie, skryje receipt a zastaví staré PUT aj renew. Funkčná FGS pokračuje. Po novom readiness overení klient odvolá známy ticket. To pokrýva aj renew, ktorý server vykonal pred stratou odpovede.
- Jeden náhradný grant možno získať bez aktuálnej vzorky. Ak aj ďalší ticket alebo lease expiruje pred použiteľným fixom, klient ho odvolá a zdroj v existujúcej FGS čaká bez grantu. Použiteľný fix spustí nové readiness a prepare. Upload a renew vyžadujú ďalšiu použiteľnú vzorku zachytenú po potvrdení nového grantu.
- Retry prepare po strate odpovede používa pôvodné `attemptId`. Keď už je ticket známy, klient opakuje confirm priamo s týmto ticketom. Fresh fix po readiness je podmienkou opakovania renew s pôvodným serverovým deadline. Nové pokusy začínajú s novým `attemptId`.
- `NETWORK`, `UNAVAILABLE` a `RATE_LIMITED` z grant operácie pozastavia zdieľanie a vyžiadajú nové readiness. Odstup pokusov rastie exponenciálne od 1 s do 30 s a rešpektuje dlhší `Retry-After`. Pri PUT platí samostatný existujúci rozpočet chýb a odstup najviac 60 s pred uplatnením dlhšieho `Retry-After`. V recovery aj pri ukončení sa revoke serializuje so zápismi v rovnakom slote.

**Wire kontrakt pre Drivera.** Confirm, renew a chránený GPS PUT môžu v existujúcom HTTP 409 JSON error envelope vrátiť `code: RIDE_TRACKING_GRANT_EXPIRED`. Server najprv zamkne a overí živú session, účet, schváleného ONLINE Drivera, aktívny booking, rezerváciu a väzbu známeho ticketu. Expirácia platí od `now >= expiresAt`, vrátane expirácie medzi čítaním a SQL zápisom. Po revokácii, cleanupe alebo nahradení chýba pôvodná väzba a server vráti bežné zamietnutie. Starší Driver spracuje nový kód ako pôvodnú 409. Novší Driver pri nejednoznačnej 409 zo staršieho servera ukončí zdieľanie. Chránený PUT rozlišuje aj existujúci `LOCATION_OUT_OF_ORDER`, ktorý vyžiada nové readiness a vzorku. Tvar úspešných odpovedí, prepare/revoke, Customer GET/SSE, flag OFF, TTL a databázová schéma sa riadia pôvodným kontraktom.

| Stav a operácia | Strata spojenia pred spracovaním, počas neho alebo po commite | Expirácia, definitívna chyba alebo chýbajúci fix |
|---|---|---|
| Bez grantu → prepare | Readiness a backoff, opakovať rovnaký pokus. Commit s živým ticketom vráti ten istý ticket. | Ak bol pokus bez známeho ticketu, prepare môže vydať nový ticket po expirácii. Konflikt so živým cudzo viazaným pokusom ukončí autoritu. |
| Čakajúci ticket → confirm | Readiness a backoff, opakovať známy ticket. Commit so živým lease vráti existujúci deadline. | Typizovaná expirácia pred spracovaním alebo počas čakania vedie k revokácii. Prijatý lease sa odmietne aj po jeho konzervatívnom lokálnom deadline. Ostatné zamietnutia ukončia autoritu. |
| Lease → renew | Readiness a backoff, rovnaký ticket a deadline s novým fixom. Commit môže posunúť deadline iba raz. | Lokálny deadline blokuje dispatch aj neskorú odpoveď. Typizovaná expirácia vedie k revokácii. Bez aktuálneho použiteľného fixu sa renew neodošle. |
| Lease → GPS PUT | Pokus sa nereplayuje. Pri sieti a dostupnosti treba nové readiness a neskoršiu vzorku. Pri limite čaká aj `Retry-After`. | Deadline blokuje odoslanie aj použitie neskorej potvrdenky. Typizovaná expirácia vedie k revokácii. Konflikt poradia vyžiada nový fix. Zamietnutie autority ukončí zdieľanie. |
| Vyradený grant → revoke | Readiness a backoff, opakovať rovnaký ticket. 204 platí aj po strate odpovede na vykonaný revoke. | Starý grant už nemá lokálnu autoritu. Bez potvrdeného revoke recovery nevydá náhradný ticket. Definitívna chyba ukončí zdieľanie. |
| Bez grantu → čakanie na použiteľný fix | Readiness naďalej vlastní existujúci koordinátor. | Stará, oneskorená za freshness hranicou či neplatná vzorka obnovu nespustí. Platná vzorka umožní nový prepare po readiness. |
| Každý stav → koniec autority | Koniec alebo výmena bookingu vyradí starú generáciu; zmena session vyradí prevádzkovú autoritu. | Odobratie povolenia a systémový Stop ukončia službu. Neskoré odpovede starej generácie sa ignorujú. Po definitívnom zastavení je potrebný nový explicitný štart. |

#### Konzistencia GPS PUT RT-02B-FIX-07

- Chránený PUT po dokončení databázového INSERT alebo UPDATE znovu načíta `clock_timestamp()` v tej istej transakcii. Ak grant počas zápisu alebo čakania na zámok expiroval, `409 RIDE_TRACKING_GRANT_EXPIRED` vráti transakciu späť a potvrdenka nevznikne. Pri idempotentnom opakovaní sa platnosť overí po načítaní pôvodného bodu ešte pred vrátením jeho potvrdenky. Poradie, limity vzoriek a legacy PUT pri vypnutej autorizácii používajú pôvodné pravidlá.
- Výmena grantu pre tú istú jazdu zachová rozpočet GPS PUT aj jeho monotónny retry deadline vrátane `Retry-After`. Piate započítateľné zlyhanie v rade ukončí zdieľanie. Úspešný upload obnoví rozpočet a uplatní bežný minimálny odstup. Nová jazda začína s čistým rozpočtom a vlastným časovaním.

### REST a SSE pre PR #109

Po A môže automaticky vzniknúť grant B. FIX-04 zachováva wire kontrakt, capability aj podmienky admission. Zdroj môže prestať zdieľať pri systémovom zastavení, strate povolenia, výpadku alebo expirácii aj počas aktívnej jazdy. Customer klient viaže každý lokálny bod a generáciu publikácie na aktuálny booking. Pri konci alebo výmene A skryje bod a vyradí rozpracované REST/SSE operácie A. Tracking pre B začína potvrdením capability, aktuálneho assignmentu a samostatnou admission. Pri obnovení tej istej jazdy sa nový grant posudzuje samostatnou admission. Account-only a payment recovery pokračujú.

- **Capability a režim.** Rešpektovať samostatný predvolený OFF klientsky a fleet gate. Pri zapnutej autorizácii vráti server `X-Tracking-Authorization: lease-v1` na chránenom HTTP 200 SSE open a pri úspešnom 200/204 GET polohy. Gate smie byť zapnutý až po overení routingu všetkých súvisiacich požiadaviek na podporovaný fleet. Samotný SSE v1, active-v2, assignment ani GET 204 schopnosť alebo súhlas nedokazujú. Chýbajúca hlavička pri očakávanom chránenom trackingu znamená zavrieť tracking, skryť bod a zachovať jediný account-only stream. Rovnaká kontrola platí pri každom povolenom REST fallback čítaní polohy.
- **Admission.** Customer owner má pre aktívnu potvrdenú väzbu REST 200 s čerstvou vzorkou rovnakej generácie, inak 204 bez polohy. Nevlastnená väzba vracia 404, neaktívna 409. `GET /api/v1/realtime/customer/stream?trackingBooking=<uuid>` vyžaduje živý grant aj bez GPS bodu. Zamietnutie je 404/409 podľa vlastníctva. GPS payload zachováva `latitude, longitude, accuracyMeters, observedAt, expiresAt`. Expirácia je skoršia hranica freshness bodu a grantu.
- **Rámec a invalidácia.** `location.latest` ani `resync-required` nemajú durable ID, nemenia kurzor a nikdy nedostanú durable ACK. Recovery kontroluje splatné distinct bindingy v dávkach najviac 128, bez čítania súradníc a nezávisle od durable backlogu. Pri odlišnej generácii alebo strate grantu označí spojenie nevratne. Jediný writer po ukončení rozpracovaného rámca použije bezpečný prefix a odosiela `event: resync-required` s `{"code":"RESYNC_REQUIRED"}` a EOF. Pri neplatnej Customer session spojenie zavrie. Timeout sa pri invalidácii počíta aj od detekcie a priebežný čiastočný pokrok ho neposunie. Pri výpadku siete sa doručenie control frame negarantuje.
- **Hranica MVCC.** GPS potvrdené v autoritatívnej snímke vytvorenej po flushi neutrálneho prefixu pred commitom revokácie môže byť doručené neskôr. To isté platí pre REST rozhodnutie zo snímky pred commitom. Commit pred snímkou vylúči starú generáciu. Sieťový zápis pokračuje po skončení transakcie.
- **Lokálna publikácia.** Pred zmenou účtu, session, bookingu, assignmentu, pri control, EOF, známom disconnecte, pozadí a terminále synchrónne skryť bod, zvýšiť publication generation a vyradiť neskoré stream/GET/proof/timer callbacks. Neuchovávať bod naprieč vlastníkmi alebo procesmi. Ak spojenie potichu zamrzne, skryť najneskôr podľa `expiresAt`, s konzervatívnym monotónnym deadline a kontrolou pri resume či renderi. Prijať iba striktne novšie `observedAt` v živej lokálnej generácii.
- **Reconnect a denial.** Recovery začne bez polohy. Aplikovať celý active-v2 vrátane `INVALIDATE_ALL` pred watermarkom a obnoviť account-only stream. SSE control vyradí starú generáciu. Po obnove môže aktuálna potvrdená väzba tej istej jazdy vykonať nový ohraničený pokus a zobraziť nový bod až po admission s `lease-v1`. HTTP 409 `RESYNC_REQUIRED` pri otváraní streamu vyžiada nový snapshot a applied cursor. Tracking admission 404 alebo 409 `RIDE_TRACKING_INACTIVE` potlačí rovnaký pokus aj po identickom snapshote až do novej väzby alebo explicitného nového pokusu. Chýbajúca capability ponechá rovnaký bezpečný account-only režim. 401/403 a 429/503 spracuje existujúci auth/backoff owner vrátane `Retry-After`. Udržať iba jednu subscription. Terminal/cancel vyradí tracking a ponechá aktívne `paymentRecovery`, finančný journal a autorizovanú reconciliation existujúcim vlastneným GET. Recovery sama nikdy nespúšťa payment POST.
- **Android detail.** Zdravie streamu a aplikovanie invalidácie do detailu sú samostatné. Autoritatívny GET uzavrie iba invalidáciu, ktorú čítal pre aktuálnu jazdu a session. Pri prechodnej chybe alebo timeoute pokračuje existujúca single-flight obnova podľa backoffu a `Retry-After`. Novšia invalidácia zostáva pending. Zmena jazdy, zánik oprávnenia alebo odchod z detailu ukončia rozpracovanú obnovu. Po úspešnej reconciliation zdravý stream nepotrebuje periodický detail GET.

### Rollout a rollback

Poradie je V57–V58 → celý kompatibilný backend fleet → Driver APK → Customer Android/Web → výslovne schválená aktivácia. `TAXIDO_TRACKING_GRANT_ENABLED` a Driver debug property `taxido.uat.trackingGrant` sú samostatne OFF. Legacy PUT v zapnutom režime potrebuje grant. Pri vypnutí režimu má legacy vetva pôvodné správanie iba na dosiaľ nechránených bookingoch. V57 odmietne legacy INSERT/UPDATE pre chránený booking aj na N−1 writeri. Chránené body ostávajú mimo tabuľky, ktorú číta N−1.

Pri rollbacku vypnúť chránené čítania, zavrieť a odvodniť streamy aj rozpracované requesty pred návratom starých uzlov. V jednej schválenej databázovej transakcii ponechať čítače na bookingoch, vyradiť čakajúce ticket-y a granty a vymazať chránené body. Zachovať V57–V58 aj guard. Pred povolením N−1 prevádzky overiť nulový počet legacy bodov pre chránené bookingy. Aktivácia čaká na regresie #109, cielené nezávislé RT-02B-R02 a prevádzkové brány.

Pri odvodnenom fleete vykoná vlastník schémy revokáciu a purge.

```sql
BEGIN;
UPDATE taxido.tracking_authority
SET generation = generation + (started_at IS NOT NULL)::int,
    ticket = NULL, attempt_id = NULL, reservation_id = NULL, driver_id = NULL,
    account_id = NULL, session_id = NULL, expires_at = NULL, started_at = NULL
WHERE ticket IS NOT NULL;
DELETE FROM taxido.tracking_current_location;
SELECT count(*) FROM taxido.ride_current_location l
JOIN taxido.tracking_authority a USING (booking_id)
WHERE a.generation > 0;
COMMIT;
```
