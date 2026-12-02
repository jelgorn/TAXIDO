# ADR-005 — Transakčné realtime udalosti

| Pole | Hodnota |
|---|---|
| type | ADR |
| status | DRAFT |
| decision | Cieľová architektúra je zadaná v RT-01. Implementačný návrh V53 čaká na nezávislé review. |
| owner | Backend, databázový a prevádzkový maintainer |
| scope | Outbox, kontrakt udalostí, replay, ochrana údajov a odovzdanie RT-02 |
| sources | [RT-01 / #52](https://github.com/jelgorn/TAXIDO/issues/52), [API-02](backend.md#api-02--kompatibilita-rest-a-realtime), [DATA-DESIGN-01](../audits/DATA-DESIGN-01.md), [V53](../../backend/src/main/resources/db/migration/V53__transactional_realtime_outbox.sql) |
| checked_at | 2026-12-02 |
| checked_ref | Základ `0ab5fb156b1e1f28b9e27747fd8715a5316f658b`. [Overenie implementácie](../STATUS.md#rt-01). |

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
| `offer.changed` / `OFFER` | `DispatchService.createAutomaticOffer` a `close` pri ACCEPT, DECLINE, REVOKED a EXPIRED zapisujú `dispatch_offer_audit`. Reconciliation batch a prehodnotenie pri automatickom dispatchi používajú rovnaký zápis. Samotný `last_checked_at` je interný. | Účet vlastníka ponuky podľa `dispatch_offer.driver_id`. `GET /api/v1/drivers/me/offers` alebo detail ponuky. | OFFERED preberá presný `dispatch_offer.expires_at` po 15 s. Ostatné zmeny 5 minút. |
| `booking.changed` / `BOOKING` | `BookingService` zapisuje `booking_transition_audit` pri CREATE, CANCEL, EXPIRE, ASSIGN, ARRIVE, START, COMPLETE a ABORT. Zahrnuté sú worker expirácia, GoPay binding a Dispatch command cesty. Opakované receipts nevykonajú druhý prechod. Existujúci ADMIN write endpoint pre obnovu jazdy bol vyradený. | Customer vlastník podľa `booking.owner_account_id`. `GET /api/v1/bookings/{id}`, zoznam, assignment alebo vlastnený ride detail. | 5 minút. |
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
čítania zdrojov, outbox nemá FK zámky do business tabuliek. Writer ponechá V53 triggery
deferred. Pred pridaním ďalšej deferred kontroly, ktorá zamyká business riadky inej transakcie,
preskúmaj lock order. Pri vypnutej politike sa allocator nezamyká. Triggery ostávajú krátkou
režijnou prácou. V53 read index je primárny kľúč (account, role, position), ktorý umožňuje
prefix seek a včasné ukončenie po limite. Expiry index slúži budúcemu cleanupu.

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
`reconcile` dá detailu iba jeho revíziu v rovnakej DB snímke. Existujúce REST endpointy
je potrebné skladať cez ich application služby so zdieľanou transakciou a autorizáciou.
Hranica je prvé čítanie v transakcii. Skorší commit je v stave aj heade. Commit počas
čítania alebo medzi snapshotom a subscription má vyššiu pozíciu a ostane v replayi.
Snapshot a replay čítajú rovnakú PostgreSQL primárnu inštanciu.

`RealtimeReplay.replay` načíta najviac 100 pozícií pre presný scope, epochu a interval
za tokenom. Chýbajúca vnútorná alebo posledná pozícia, expirovaný event, neznámy event alebo
verzia, budúca pozícia, neplatný alebo cudzí token vrátia `RESYNC_REQUIRED` bez dát.
Čerstvý snapshot používa aktuálny head vrátane už expirovaných udalostí. Event id je
stabilné po opakovaní a reštarte. Klient potvrdí pozíciu po autorizovanej reconciliácii,
v tej istej session epoche a s revíziou aspoň rovnou eventu. Potvrdenie musí pokrývať
súvislý prefix. Pri opakovaní už pokrytej revízie môže túto pozíciu potvrdiť bez ďalšej aplikácie.
Skok revízie, nekompatibilita alebo neúplné čítanie vyžadujú spoločný snapshot recovery.
Ak sa obnova opakovane nedarí, klient ponechá REST a čaká na zmenu session alebo kompatibility.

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
  sa nezapínajú deploymentom V53. #27 a #30 vlastnia scheduler izoláciu a ingress.
- Pre [#36](https://github.com/jelgorn/TAXIDO/issues/36) navrhujeme pri 2× špičke DEMO
  aspoň 30 minút zmerať p99 event allocator wait, počet lock timeout/deadlock,
  p95 vek doručenej ponuky, podiel resync a rast outboxu. Preskúmať per-scope alokáciu
  alebo post-commit index pri p99 lock wait nad 20 ms, prírastku write p99 nad 10 %
  alebo ak viac než 1 % ponúk v syntetickej sieti dorazí po expirácii. Cieľ p95 veku
  doručenej ponuky je pod 7,5 s. Čísla sú návrh pre meranie, bez capacity PASS.
