# I21 — Android dispatch offers a recovery

[Operations/GPS](android-driver-operations.md), [presné gates](android-driver-evidence/README.md).
Server vlastní eligibility, Offer stav, Booking ASSIGNED a kapacitnú rezerváciu.

## HTTP a parsovanie

Všetky feature requesty idú cez existujúci AuthRepository s očakávaným epoch.
`OfferQuery(page,size)` je jediná nová query reprezentácia: page 0–10000, size 1–100 (UI 20).
Je povolená výhradne pre GET `/api/v1/drivers/me/offers`; HttpUrl.Builder pridáva iba page a size.
Path naďalej odmieta `?`, `%`, backslash, traversal, fragment, control znaky a neznáme transformácie.
Neexistuje voľná URL alebo mapa query názvov. GET-only replay zachová rovnakú typovanú query.

| Operácia | Kontrakt |
|---|---|
| GET `/drivers/me/offers?page=0&size=20` | OfferPage: items, page, size, hasNext; reálna zmena stránky, nie lokálny slice |
| GET `/drivers/me/offers/{offerId}` | OfferView korelovaný s pôvodným offerId |
| POST `/drivers/me/offers/{offerId}/accept` | Bez body a bez Idempotency-Key; 200 AcceptanceView |
| POST `/drivers/me/offers/{offerId}/decline` | Bez body a bez Idempotency-Key; 200 OfferView v DECLINED |
| GET `/drivers/me/active-booking` | Read-only reconciliation; 404 ani iná jazda nepotvrdia pôvodný accept |

OfferView: offerId, bookingId, vehicleId, status, effectiveStatus, actionable, createdAt, expiresAt,
respondedAt?, reasonCode?, unavailabilityReason?, vehicleCategory, routePrecision, routePreview,
serverNow, tripEstimate?.
Stavy sú OFFERED/ACCEPTED/DECLINED/EXPIRED/REVOKED; unknown status je protocol failure. Dôvody sú
bounded enum-like kódy, nie voľné serverové HTML. RoutePreview má 2–10 zoradených PICKUP/VIA/DROPOFF
bodov, finite geografické rozsahy a presnosť 0,01°. Vyžaduje APPROXIMATE_0_01_DEGREE. Nepredstavuje
presný pickup, navigáciu alebo ETA; AD02 interný ETA klient nedopočítava ani nezobrazuje.

AcceptanceView: bookingId, acceptedOfferId, status=ASSIGNED, driverId, vehicleId, confirmedAt.
Všetky štyri identifikátory musia zodpovedať uloženému pôvodnému príkazu. Nekonzistentný success
je neistý protocol result a ostáva na reconciliation; UI nevytvorí lokálnu rezerváciu.

Bearer pochádza iba z I20; no-store, HTTPS release enforcement, systémový trust, 64 KiB body limit,
one-shot mutácie, vypnuté redirects/connection retries, cancellation a epoch kontroly zostávajú.
Žiadne cookies, CSRF, Idempotency-Key, automatický unsafe replay ani logging response/Authorization.
404 a 422 majú nové normalizované Failure hodnoty; 401/403/409/429/503 zostávajú normalizované.

## Polling a rozhodnutie

Jeden sekvenčný read loop na DRIVER ownera, predvolene 5 s **po dokončení** predchádzajúceho čítania.
Constructor `OfferPollingPolicy` povoľuje interval 2–15 s. Obnovuje profil/assignment/vozidlo/active,
aktuálnu offer stránku a prípadný vybraný detail. Network/503/429: 10/20/40/60 s, maximum 60;
úspech obnoví základ. Nejde o garantované doručenie v 15 s okne na odpoveď. Bez siete sa ponuka
môže zmeškať; aplikácia nemení response window ani nevytvára background poll.

PAUSE/STOP, logout, role/epoch zmena a disposal rušia loop aj command job. Návrat spúšťa nové čítanie.
Mutácie/reconciliation pozastavia read loop; návrat revaliduje zoznam/detail/active. Aktuálny offerId,
page, foreground generácia a session epoch bránia oneskorenému výsledku znovu povoliť akciu.
Prvý read failure zneplatní fresh detail a zablokuje akcie. DRIVER 403 zastaví GPS a overí `/me`.

Domov otvára zoznam ponúk s reálnym stránkovaním, dostupnosťou, expiráciou a stavmi načítania,
chyby a prázdnej stránky. Otvorenie dostupnej ponuky vyžiada samostatný GET detailu. Detail sa
môže otvoriť aj po príchode novej ponuky a umožňuje návrat do zoznamu.
Aktuálny Driver WIP (`DRV-FINISH-FIX-03`, nad HEAD `94e42986b89db03d917c2e5c218daf92c76352a0`):
tap na staré oznámenie neprebije načítanú jazdu ASSIGNED/ARRIVED/IN_PROGRESS. Počas prvého čítania
aj rozbehnutého obnovenia čaká na dokončený stav; po revalidácii relácie sa znovu kontroluje aktuálny
účet, epoch, pending a aktívna jazda. Bez aktívnej jazdy sa ponuka číta existujúcim autorizovaným GET;
oznámenie samo nepotvrdzuje dostupnosť a nespúšťa ACCEPT/DECLINE ani lifecycle príkaz.
FIX-03B viaže odložený tap na účet a epoch pri prijatí. Zmeny stavu pollingu nerušia jeho overenie
relácie. Pred otvorením sa znova overí vlastníctvo tapu aj aktuálny stav jazdy a pending príkazu.
Po načítaní aktívnej jazdy sa čítania ponúk preskočia. Ak jazda neexistuje a detail vybranej ponuky
vráti 404, výber sa zruší a zoznam zobrazí nedostupnosť. Iné chyby detailu zostávajú chybami čítania.
FIX-03C prijíma otvorenie oznámenia atómovo podľa dvojice `contextId` a `eventId`. Samostatný
no-backup súbor `push-open.v1` uchováva len SHA-256 dvojice a koniec jej platnosti. Zmena epochu,
Activity ani nový proces súbor nemažú. Prvé otvorenie sa prijíma najviac 10 minút pred koncom
platnosti ponuky a menej ako 10 minút po ňom, podľa času zariadenia. Už prijatý event zostáva
blokovaný do konca tohto okna. Pri ďalšom úspešnom zápise sa vynechajú skončené záznamy.
Limit je 64 živých záznamov. Pri zaplnení alebo chybe úložiska sa nový tap odmietne bez čítania
ponuky. Chýbajúce alebo neplatné ID sa odmietne bez náhrady. Prvé doručenie starého oznámenia
v okne naďalej vyžaduje platný kontext a autorizovaný GET. Pri prechode do ponúk sa sekcia
a výber nastavia spolu pred jediným pollom.
FIX-03D zapisuje do toho istého súboru formát v2 s kontrolným súčtom CRC32 a najvyšším časom
použitým pri úspešnom prepise. Pri prijímaní aj prerezaní platí väčší z aktuálneho času zariadenia
a uloženej hranice. Platné záznamy v1 prejdú do v2 pri najbližšom úspešnom zápise so svojimi
pôvodnými hashmi a termínmi. V1 neobsahuje hranicu pre už odstránené záznamy. Poškodený alebo
nepodporovaný formát prijatie zablokuje. Súbor má najviac 2 573 bajtov.
Ak sa nesprávne posunutý čas uloží, skoršie oznámenia môžu zostať mimo okna až do dobehnutia
hranice. Čas zariadenia nie je overený serverový čas. Zaplnenie aplikácia oznámi stručnou
správou a zoznam ponúk ostáva dostupný. Duplikát sa ignoruje bez hlásenia.
Opätovný výber tej istej sekcie zachová detail jazdy a opakovaný výber načítavanej/načítanej ponuky
nevytvára ďalší read loop. Vlastníci zostávajú [Workspace](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverWorkspace.kt)
a [ViewModel](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverViewModel.kt).
Unikátnosť ponuky platí pre dvojicu booking a vodič. Rôzne objednávky môžu vytvoriť viac
ponúk pre toho istého vodiča. Prijatie naďalej podlieha serverovej kontrole kapacity.
Jedno stlačenie „Prijať jazdu“ alebo „Odmietnuť“ vyberá rozhodnutie pre zobrazené ID
ponuky. Prvý pokus má jeden business POST. Klient použije overenú projekciu a jej
pôvodný deadline, trvalo uloží zámer a tesne pred odoslaním skontroluje reláciu,
identitu a lokálny kontext ponuky. Otvorenie ponuky z neovereného push podnetu
naďalej vyžaduje autorizovaný detail. Počas spracovania sú obe rozhodnutia
zablokované. Pri neistote obnova číta výsledok pôvodnej ponuky.

ACCEPT vyžaduje potvrdenú aktuálnu polohu podľa existujúcich klientskych pravidiel.
Spring ju overuje aj po čakaní na zámky a pred dokončením transakcie. Android
prechádza do aktívnej jazdy na základe korelovaného potvrdenia alebo autoritatívnej
obnovy. Po potvrdenom DECLINE sa vráti k čakaniu na objednávky.

Spring pri DECLINE dovolí odmietnuť stále otvorenú, časovo platnú a vlastnenú
ponuku aj pri expirovanej alebo chýbajúcej dispatch polohe. Uplatní stav rezervácie,
schválenie, ONLINE, priradenie vozidla, zónu aj kapacitu. Duplicitná požiadavka
vráti pôvodný DECLINED s rovnakým časom. Pravidlá projekcie ponúk a ich
reconciliation zostávajú v platnosti. [Overenie](../STATUS.md#driver-offer-architecture-01).

### Sekvencia rozhodnutia pred DRIVER-OFFER-ARCHITECTURE-01

```mermaid
sequenceDiagram
    participant UI as Driver Android
    participant Store as Trvalé úložisko
    participant Spring
    UI->>Spring: GET readiness po geste
    Spring-->>UI: Stav vodiča a vozidla
    UI->>Spring: GET detail tej istej ponuky
    Spring-->>UI: Stav a údaje ponuky
    UI->>Store: Uložiť zámer
    UI->>Spring: POST ACCEPT alebo DECLINE
    Spring-->>UI: Výsledok príkazu
```

### Sekvencia priameho rozhodnutia

```mermaid
sequenceDiagram
    participant UI as Driver Android
    participant Store as Trvalé úložisko
    participant Spring
    UI->>UI: Gesto a korelácia overenej ponuky s pôvodnou lehotou
    UI->>Store: Uložiť pôvodný zámer
    UI->>UI: Skontrolovať reláciu a kontext tesne pred odoslaním
    UI->>Spring: POST ACCEPT alebo DECLINE
    Spring->>Spring: Autoritatívna validácia a transakcia
    alt Potvrdená odpoveď
        Spring-->>UI: Korelovaný výsledok
    else Neistá odpoveď
        UI->>Spring: Existujúce čítania na obnovu pôvodného zámeru
    end
```

<a id="driver-experience-04"></a>
### Údaje zobrazené pred rozhodnutím

| Údaj | Zdroj a hranica |
|---|---|
| Kategória a platnosť | Existujúci kontrakt ponuky. Klient používa existujúcu monotónnu lehotu a serverové okno 15 s. |
| Cena a spôsob platby | Voliteľný `payment` (`amount`, `currency`, `method`) z uloženej objednávky, iba pri živej ponuke. Je to cena jazdy, nie zárobok vodiča; nič sa neprepočítava. Appka pri chýbajúcej alebo neplatnej hodnote zobrazí, že cena nie je dostupná. |
| Čas a vzdialenosť jazdy | Voliteľný `tripEstimate` s celými jednotkami `durationMinutes` a `distanceKilometers`. Server použije iba obe platné, už uložené súhrnné metriky z cenovej ponuky vyhľadávanej objednávky. Zaokrúhli ich na najbližšiu minútu a kilometer (HALF_UP, minimum 1). Hodnoty sprístupní iba pri vlastnej dostupnej ponuke a bez trasy alebo geometrie. Klient funguje aj so starším kontraktom. |
| Čas a vzdialenosť jazdy z Google Routes | NEEDS_PRODUCT_DECISION pre schválený prenos čerstvých údajov. Produkčná Google trasa sa v cenovom snapshote neuchováva. Táto zmena nemení retenciu a neposiela žiadnu ďalšiu požiadavku. |
| Čas a vzdialenosť k nástupu | NEEDS_PRODUCT_DECISION. Čerstvé ETA z Matrix patrí do interného radenia kandidátov a dnešný kontrakt ho nezverejňuje. |
| Čitateľné názvy oblastí | NEEDS_PRODUCT_DECISION pre schválený zdroj oblasti nad zaokrúhlenými bodmi. Klient neukazuje súradnice ako adresu. Presné zastávky, meno a kontakt sú dostupné až cez autorizáciu pridelenej jazdy. |
| Odhad zárobku | NEEDS_PRODUCT_DECISION. Cenový snapshot nesie cenu zákazníka. Existujúci ledger účtuje dokončené jazdy podľa samostatných DEMO a sandbox pravidiel. Chýba schválený predjazdový odhad vrátane jeho významu a použiteľnej politiky. Android sumu nedopočítava ani neformátuje, kým server neposkytne zmluvný údaj. |

<a id="driver-experience-03"></a>
### Obnova polohy a uzavretie aktívnej ponuky

Pri neaktuálnej potvrdenej polohe použije otvorená ponuka jeden pokus cez existujúceho
vlastníka polohy. Pokus čaká najviac 6 s a končí najneskôr s ponukou. Platné serverové
potvrdenie polohy zostáva použiteľné počas priebežného uploadu až do konca svojej platnosti.
Pri zlyhaní možno obnoviť polohu alebo povoliť presné oprávnenie. Po obnove nasleduje iba
autorizované čítanie ponuky. Samotná obnova nikdy neodošle ACCEPT.

Pri uloženom REVOKED alebo EXPIRED, serverovej nedostupnosti objednávky, potvrdenej absencii
v úplnej aktívnej SSE projekcii alebo uplynutí serverovej lehoty sa detail bezpečne zavrie.
REST a SSE dodržiavajú pozorované uzavretie aj pri oneskorenej odpovedi. Dočasný odvodený
`CANDIDATE_NOT_ELIGIBLE` pri uloženej `OFFERED` môže súvisieť s GPS. Prijatie zostáva
zakázané, kým detail nepotvrdí dostupnosť. Rozhodnutie a kapacitu aj po obnove určuje server.
[Overenie DRIVER-EXPERIENCE-03](../STATUS.md#driver-experience-03).

ASSIGNED receipt opisuje prijatie v konkrétnom serverovom čase. Aktuálny stav jazdy sa číta osobitne;
žiadny customer kontakt, presné stops alebo GPS iných vodičov sa v ponuke nezobrazujú.

## Durable intent a process death

Pred HTTP mutáciou musí byť dokončený atómový a read-back overený zápis
`noBackupFilesDir/driver-command.v1`. AndroidKeyStore AES-256-GCM má **samostatný** alias
`taxido.driver-command.v1` a AAD `TAXIDO/driver-command/v1`; nespája sa s refresh súborom/kľúčom.
Obsah: accountId, driverId, operation, createdAt; pri presence boolean online, pri ponuke pôvodné
offerId/bookingId/vehicleId. Žiadne credentials, zákaznícke dáta alebo súradnice.

Zlyhanie zápisu/readback/čítania/dešifrovania blokuje nové mutácie. Poškodený pending záznam sa
potichu nezmaže ako „žiadny príkaz“. Nový účet nevidí cudzie detaily a nemôže prepísať jeho neistý
intent; pri takom zázname nové mutácie fail closed. Toto je jeden lokálny pending workflow, nie
cross-device command register. Na vyriešenie cudzieho intentu je potrebný pôvodný účet; vymazanie
app dát odstráni aj lokálnu možnosť obnoviť pôvodný zámer, bez tvrdenia o serverovom výsledku.

| Neistý príkaz | Automatická obnova môže vykonať iba tieto reads |
|---|---|
| PRESENCE | GET DriverView; iba zhodný driver a požadovaný serverový boolean vyrieši intent |
| DECLINE | GET profilu a pôvodnej ponuky. Uložený `DECLINED` potvrdí odmietnutie. |
| ACCEPT | GET profilu, pôvodnej ponuky a podľa potreby aktívnej jazdy. Uložený `ACCEPTED` s `respondedAt` a zhodná aktívna jazda potvrdia prijatie. |

Pri oboch rozhodnutiach sa overuje pôvodný účet, vodič, ponuka, booking a vozidlo.
Nezmeniteľný uložený stav `EXPIRED` alebo `REVOKED` so zhodným `effectiveStatus`, serverovým dôvodom uzavretia,
`actionable=false` a prázdnym `respondedAt` potvrdí, že rozhodnutie neprebehlo. Klient uvoľní pôvodný
zámer bez potvrdenia prijatia či odmietnutia. Samotný odvodený stav, 404, iná aktívna jazda alebo
neúplný dôkaz ponechajú výsledok neistý. Výber inej ponuky nemení uložený zámer.
ACCEPT a DECLINE sa z neistoty obnovujú výhradne čítaním pôvodnej ponuky, aj po reštarte.
Prvé definitívne HTTP odmietnutie môže intent uvoľniť. NETWORK/503/PROTOCOL ponechávajú
nepotvrdený zámer na ďalšie čítanie.
V tomto WIP odvodzuje [RecoveryPresentation](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/recovery/RecoveryPresentation.kt)
protokolové varovanie aj z `decisionOutcome=INCONSISTENT`, pokiaľ zostáva pending intent.
Úspešné všeobecné čítanie ho preto nezmení na bežné STILL_PENDING. Prechodný sieťový/serverový,
bezpečnostný alebo storage problém má naďalej vlastnú prioritnú správu; intent aj blokovanie nových
príkazov zostávajú. Skutočný autoritatívny výsledok môže obnovu vyriešiť. Táto zmena nemení
klasifikáciu dôkazov ani algoritmus opakovania mutácií a nepreukazuje živé FCM alebo release readiness.

Po reštarte najprv prebehne I20 bootstrap/refresh/`/me`, až potom account-scoped pending restore.
Samotný bootstrap neposiela business POST/PATCH. Súhlas GPS sa neobnoví. Host gate overuje nový PID,
nezmenený ciphertext pôvodného pending intentu a nezmenený počet business mutácií počas bootstrap.
Obnova neúspešnej/ROTATING auth session zostáva pôvodným I20 fail-closed postupom.

## Otvorené hranice

I22 doplní vlastný bezpečný fulfillment UI a lifecycle príkazy nad aktívnou jazdou. I21 nevolá
ARRIVE/START/COMPLETE ani contact endpoint. Background GPS, FCM/device registration, spoľahlivé
doručovanie pri zamknutej obrazovke, OEM power policies a živé Google kvóty sú samostatné kontrakty.
