# DRIVER-COMMAND-AND-OFFER-ARCHITECTURE-AUDIT-01

| Pole | Hodnota |
|---|---|
| type | PLAN |
| status | DRAFT |
| owner | TAXIDO maintainer |
| scope | Android Driver, Customer Android, Web, Spring, PostgreSQL, syntetické integračné overenie |
| sources | [Driver](#odkazy-na-kód), [backend a migrácie](#odkazy-na-kód), [verejné zdroje](#verejné-správanie-konkurencie) |
| checked_at | 2026-12-20 |
| checked_ref | e51a0ccbc61b73bd4d9af083a708014564868790 |

**ARCHITECTURE_AUDIT_READY_FOR_REVIEW** · Posúdený bol lokálny rozpracovaný kandidát na `codex/driver-experience-02` vrátane už vykonanej transportnej opravy START. Audit nenavrhuje okamžitú aktiváciu funkcií. Odhady a parametre TO-BE čakajú na rozhodnutie.

## Rozhodnutia na schválenie

1. **START a COMPLETE priamo po trvalom uložení zámeru.** Zrušiť povinný nový readiness GET po geste. Zachovať lokálnu koreláciu so zobrazenou rezerváciou, identitu a revíziu relácie, poslednú kontrolu pred odoslaním a serverové overenie v transakcii. Najprv preukázať korektnú prácu s oneskorenou odpoveďou a výpadkom procesu.
2. **ACCEPT a DECLINE s jedným POST po otvorení platnej ponuky.** Odstrániť čítanie celej readiness a opakovaný detail pred POST po preukázaní serverovej ekvivalencie. Otvorenie z neovereného push podnetu stále potrebuje dôveryhodnú projekciu ponuky. Neoslabiť serverovú kontrolu GPS pri ACCEPT v tej istej zmene.
3. **Pripravenosť GPS riešiť pred publikovaním ponuky.** Najprv experimentovať s požadovanou rezervou čerstvosti pri výbere a vydaní ponuky v rámci existujúceho limitu 30 s. Až podľa meraní rozhodnúť o prípadnej zmene podmienok pri ACCEPT.
4. **ONLINE a OFFLINE posudzovať samostatne.** ONLINE dnes predstavuje serverovú dostupnosť. Pripravenosť na dispatch navyše vyžaduje oprávnenia, vhodné vozidlo, kapacitu a potvrdenú polohu. Pri zmene klientského preflightu zjednotiť pravidlo vozidla a súbehu s rezerváciou na serveri.

## AS-IS

Android Driver má jedného vlastníka aplikačného zberu polohy `DriverShift` → `DriverLocationOwner`. `DriverSessionCoordinator` zdieľa readiness medzi obrazovkou a službou. `DriverViewModel` pripája akciu k zobrazenému profilu, ponuke alebo jazde. `DriverCommands` serializuje mutácie, uloží zašifrovaný zámer a obnovuje výsledok cez korelované serverové čítania. Spring definuje prechody, PostGIS posudzuje geografiu a PostgreSQL uplatňuje zámky, unikátne obmedzenia a audit. Release kapacity, účtovné efekty a vznik outbox záznamov sú výsledky serverovej transakcie. [D1] [D2] [D3] [B1] [B2] [B3]

**Readiness.** `DispatchService.readiness` je read-only `REPEATABLE_READ` snímka profilu, priradeného aktívneho vozidla a aktívnej jazdy. `DriverReadiness.offerEligible` vyžaduje schváleného ONLINE vodiča bez aktívnej jazdy. `dispatchReady` pridáva aktívne schválené vozidlo. Ani jedna z týchto klientských vlastností neobsahuje vek GPS, prevádzkovú zónu či zámky rezervácie. Platnosť `VerifiedReadiness` je **15 s od začiatku GET** a viaže sa na epochu, identitu, revíziu poverenia a pri príkaze aj generáciu a zhodu snímky. Predvolená periodická aktualizácia je 5 s, pri zapnutom Driver SSE sa readiness obnovuje spravidla po 10 s. [D1] [B1]

**Mutácie a I/O.** `command` synchronne volá `navigation.stop`, ruší pozorovateľa UI, označí akciu ako busy a vstupuje do `beginMutation`. `revalidate` čaká na starý `inFlight`, potom vyžiada čerstvé readiness. Každé načítanie má 8 s, takže staré a nové čítanie môžu postupne obsadiť dve takéto okná. Nová transportná oprava umožňuje jeden dodatočný GET po `NETWORK` vnútri druhého 8 s okna. `beginMutation` pozastavuje plánované čítania a odoberá `gpsAuthority` pre nové uploady, ale nezaručuje okamžité ukončenie už odoslaného uploadu. `endMutation` invaliduje readiness a obnoví zber projekcie. [D1] [D2]

**Úložisko a relácia.** `DriverCommands.locked` má `operations.tryLock` a druhý mutex pre úložisko. Môže čakať na existujúce čítanie úložiska GPS. `restore` používa blokujúce coroutine `withLock` a drží ho aj počas korelačných HTTP volaní. `execute` overí vlastníka uloženého zámeru, uloží ho, skontroluje rušenie, reláciu a autoritu a znova ich kontroluje pri odoslaní. HTTP chyba po odoslaní môže znamenať commit. ACCEPT/DECLINE nemajú automatický replay mutácie. ARRIVE/START čítajú aktívnu jazdu alebo dôkaz z histórie, COMPLETE ponecháva neistý zámer na potvrdenie a ABORT číta potvrdenie abortu. Refresh relácie je serializovaný a môže zopakovať bezpečné GET po overení identity, kým unsafe request sa automaticky neopakuje. [D3] [D4]

**REST, SSE a push.** Driver SSE dopĺňa readiness cez snapshot a overenie udalostí. Pri REST fallbacku stále platí serverový deadline ponuky. FCM vyvolá čítanie serverového stavu. Android Customer `RideViewModel` prerušuje pravidelný REST detail pri zdravom SSE a pri výpadku znovu číta detail so strážením epochy, vlastníka obrazovky a backoffu. Web `BookingDetail` používa rovnakú zásadu s browser session a Spring CSRF pre mutácie. Oba projekčné toky používajú active-v2 snapshot a dôkaz udalosti. Chránená poloha má vlastné prihlásenie a odobratie prístupu. Žiadny Driver POST nevyžaduje dostupný SSE stream. [D1] [C1] [W1] [W2] [B6]

**Autorizačná hranica.** Spring `SecurityConfiguration` obmedzuje Driver endpointy na rolu DRIVER a čítanie zákazníckeho trackingu na CUSTOMER. Doménové služby znova kontrolujú aktuálnu reláciu, oprávnenie a ownership odvodzované z účtu a rezervácie. Tieto kontroly sú potrebné aj pri priamom POST. [B1] [B2] [B6] [SecurityConfiguration](../../backend/src/main/java/eu/taxido/backend/configuration/SecurityConfiguration.java)

## Sekvencie a počet žiadostí

Diagramy zobrazujú prvý pokus normálnou cestou po explicitnej akcii. `R` znamená jeden nový readiness GET, prípadne najviac dva pokusy na transportnej chybe po oprave. Zobrazenie, push, plánované čítania, rotácia relácie a obnova po neistej odpovedi sú mimo základného počtu. Žiadny nový GPS upload ani route request nie je povinným HTTP krokom medzi platným gestom START/COMPLETE a POST. [D1] [D2] [D3]

### ONLINE

```mermaid
sequenceDiagram
  participant U as Driver setup / ViewModel
  participant R as Readiness coordinator
  participant S as Durable command store
  participant B as Spring / PostgreSQL
  participant L as DriverShift
  U->>R: R po súhlase a lokálnych kontrolách
  R->>B: GET readiness
  U->>S: uložiť PRESENCE(true)
  U->>B: PATCH presence online=true
  B->>B: Account → Driver; session, approval, capacity; audit
  B-->>U: serverová presence
  U->>L: samostatný viditeľný štart FGS podľa setupu
  L->>R: serverová autorita pre zber
  L->>B: platný fix → PUT dispatch location
```

**Pred PATCH 1 GET.** Samotný PATCH nevyžaduje úspešný GPS zápis ani aktívne schválené vozidlo. Klient ONLINE vyžaduje vozidlo, server `changeOnline` vyžaduje schválenie a oprávnenie. FGS sa aktivuje s viditeľnou akciou, povolením presnej polohy a platným štartovacím oprávnením v pamäti. [D2] [D5] [B4]

### OFFLINE

```mermaid
sequenceDiagram
  participant U as Driver ViewModel
  participant S as Command store
  participant B as Spring / PostgreSQL
  participant L as DriverShift
  U->>B: R — GET readiness
  U->>S: uložiť PRESENCE(false)
  U->>B: PATCH presence online=false
  B->>B: Account → Driver; blokovať zmenu pri aktívnej rezervácii
  B-->>U: potvrdené OFFLINE
  U->>L: zastaviť zber a súhlas v UI
```

**Pred PATCH 1 GET.** Potvrdená zmena a zákaz zmeny počas rezervácie sú serverové. Lokálne zmiznutie fixu alebo zastavenie služby nie je potvrdený OFFLINE. [D2] [D5] [B4]

### ACCEPT

```mermaid
sequenceDiagram
  participant U as Driver offer UI / ViewModel
  participant S as Command store
  participant B as Spring / PostgreSQL
  U->>B: GET detail pri otvorení, ak treba dôveryhodný detail
  Note over U: dostupnosť, deadline a podľa flagu serverový GPS receipt
  U->>B: R — GET readiness po kliknutí
  U->>B: GET detail rovnakej ponuky po kliknutí
  U->>S: uložiť ACCEPT s ID ponuky, jazdy a vozidla
  U->>B: POST offers/{id}/accept
  B->>B: Fleet → zoradené účty → Booking → Driver/Vehicle → GPS → Offers
  B->>B: rezervácia, ASSIGNED, audit, revokácia ostatných
  B-->>U: immutable acceptance receipt
```

**Pred POST 2 GET po kliknutí** a typicky ďalší detail pri otvorení. `offerDetail` deduplikuje súbežné čítania rovnakého kľúča, čítanie v `decideOffer` ide priamo cez repository. Opravný GPS flow je samostatný krok s prípadným PUT a čerstvým detailom. Posledné serverové overenie poradia a deadline chráni pred zásahom druhého klienta aj po úspešných GET. [D1] [D2] [D3] [D5] [B1] [B3]

### DECLINE

```mermaid
sequenceDiagram
  participant U as Driver ViewModel
  participant S as Command store
  participant B as Spring / PostgreSQL
  U->>B: R — GET readiness
  U->>B: GET detail
  U->>S: uložiť DECLINE
  U->>B: POST offers/{id}/decline
  B->>B: Fleet → účty → Booking → podmienene Driver/Vehicle → Offer
  B->>B: validity → DECLINED → audit → posledný deadline
  B-->>U: offer receipt
```

**Pred POST 2 GET po kliknutí.** Klient nemá ACCEPT GPS gate pre DECLINE, server `validity` však pri automatickej ponuke kontroluje čerstvú polohu a ostatnú oprávnenosť. Už potvrdený DECLINE sa obnovuje podľa ownership. [D2] [D3] [B1]

### ARRIVE

```mermaid
sequenceDiagram
  participant U as Driver slider / ViewModel
  participant S as Command store
  participant B as Spring / PostgreSQL
  U->>B: R — GET readiness s arrival outcome
  U->>S: uložiť zvolený STANDARD alebo MANUAL
  U->>B: POST bookings/{id}/arrive
  B->>B: Account → Booking → Driver; overiť rezerváciu
  B->>B: aktuálna geografia + explicitný režim; ARRIVED a audit
  B-->>U: potvrdenie alebo ARRIVAL_* konflikt
```

**Pred POST 1 GET.** Pri vyžiadanej obnove polohy môže obrazovka navyše čakať až 12 s na ďalší tracking receipt a až 8 s na refresh. Táto akcia je oddelená od samotného gesta. Server povoľuje explicitný MANUAL aj pri neúspešnej geografii. Klient aktuálne odmieta poslať MANUAL, keď nový readiness ukáže INSIDE_ZONE. Odstránenie preflightu mení tento okrajový kontrakt a vyžaduje výslovné rozhodnutie. [D2] [D5] [B1] [B2] [B5]

### START

```mermaid
sequenceDiagram
  participant U as Driver slider / ViewModel
  participant S as Command store
  participant B as Spring / PostgreSQL
  participant C as Customer
  U->>B: R — GET readiness
  U->>S: uložiť START
  U->>B: POST bookings/{id}/start
  B->>B: Account → Booking → Driver; ASSIGNED receipt a ARRIVED audit
  B->>B: IN_PROGRESS, started_at, audit a outbox
  B-->>U: korelované IN_PROGRESS
  B-->>C: overená SSE projekcia alebo REST detail
```

**Pred POST 1 GET.** Pri prvom vykonaní ViewModel poskytne `checkAuthority`, preto interný druhý active-ride GET v `DriverCommands.execute` nenastane. Pri replay pôvodného zámeru alebo pri volaní bez callbacku môže nastať. `BookingService.startRide` vracia pôvodné časy pri oprávnenom replay IN_PROGRESS. [D2] [D3] [B1] [B2]

### COMPLETE

```mermaid
sequenceDiagram
  participant U as Driver slider / ViewModel
  participant S as Command store
  participant B as Spring / PostgreSQL
  participant C as Customer
  U->>B: R — GET readiness
  U->>S: uložiť COMPLETE
  U->>B: POST bookings/{id}/complete
  B->>B: Account → Booking → Driver → Vehicle → Reservation
  B->>B: COMPLETED, release audit, platobný lifecycle a earnings
  B-->>U: completion receipt
  B-->>C: stav jazdy a neskorší potvrdený stav platby
```

**Pred POST 1 GET.** CAPTURED čerpá z platobného lifecycle, preto samotný COMPLETE receipt nepreukazuje úhradu. Replay overuje pôvodný release receipt a nepridáva druhý zárobok alebo capture. [D2] [D3] [B1] [B2]

### ABORT

```mermaid
sequenceDiagram
  participant U as Driver explicit abort
  participant S as Command store
  participant B as Spring / PostgreSQL
  U->>B: R — GET readiness po výbere dôvodu
  U->>S: uložiť ABORT s dôvodom a pôvodnou koreláciou
  U->>B: POST bookings/{id}/abort
  B->>B: Account → Booking → Driver → Vehicle → Reservation
  B->>B: vlastníctvo, dôvod, release audit, platby a dispatch terminal
  B-->>U: overený abort receipt
```

**Pred POST 1 GET.** Tento Driver endpoint povoľuje ASSIGNED alebo ARRIVED. Zachovať explicitný výber dôvodu a overenie očakávaného vodiča a vozidla. Pri neistote existuje samostatné read-only potvrdenie abortu. [D2] [D3] [B1] [B2]

### Automatický dispatch a doručenie ponuky

```mermaid
sequenceDiagram
  participant B as Booking / Dispatch worker
  participant P as PostgreSQL/PostGIS
  participant E as ETA matica
  participant D as Driver
  B->>P: SEARCHING, platobná autorizácia, claim a limit práce
  B->>P: najbližší oprávnení vodiči LIMIT 5 podľa defaultu
  B->>E: bounded ETA dávka pre shortlist
  E-->>B: ETA a vzdialenosť
  B->>P: transakcia vydania, revalidácia snapshotu a čerstvosti
  P-->>B: jediná otvorená ponuka a outbox s 15 s oknom
  B-->>D: FCM hint / SSE projekcia / REST zoznam
  D->>B: overenie detailu pri otvorení podľa zdroja
  B->>P: ďalší kandidát až po potvrdení exitu ponuky
```

Serverová ETA matica je mimo kritickej cesty Driver ACCEPT. Klient nerobí výber kandidátov a na vydanie ponuky neposiela business príkaz. [B1] [B3] [B5]

### Customer CANCEL a súbeh s ACCEPT

```mermaid
sequenceDiagram
  participant C as Customer Android / Web
  participant D as Driver
  participant B as Spring / PostgreSQL
  par Customer action
    C->>B: POST bookings/{id}/cancel
    B->>B: Account zákazníka → owned Booking; povolený prechod a audit
  and Driver action
    D->>B: POST offers/{id}/accept po klientskom preflighte
    B->>B: Fleet → zoradené účty → ten istý Booking → ďalšie zámky
  end
  B-->>C: potvrdené CANCELLED alebo konflikt a recovery detail
  B-->>D: potvrdené ASSIGNED alebo ponuka nedostupná
```

Doménový predpríkazový GET po potvrdení CANCEL nie je potrebný. Webový transport môže ešte obstarať CSRF a overiť vlastníka session. Zrušenie zákazníkom v tejto vetve patrí do SEARCHING. Ak vyhrá CANCEL, ACCEPT nesmie prideliť rezerváciu. Ak vyhrá ACCEPT, tento CANCEL nesmie prepísať ASSIGNED. Verejný push/SSE môže doraziť neskôr, ale stav rozhodla transakcia. [C1] [W1] [B1] [B2] [T1]

## Ponuka a GPS

### Od online stavu po prijatie

| Fáza | Aktuálny dôkaz a hranica |
|---|---|
| Výber | `GeographicDriverDiscovery.nearest` → `DispatchDiscoveryRepository.geographicSql` filtruje pred LIMIT. Vyžaduje platnú polohu, online/approval/rolu, vozidlo a kapacitu. PostGIS zoradí vzdušnú vzdialenosť a pri zhode ID. Limit je predvolene päť, konfiguračne 1–5, v predvolených rádiusoch 5/10/20 km. Presnosť vstupuje aj do priestorového okraja; po načítaní sa expirácia prekontroluje. [B5] |
| Poradie ponúk | `AutomaticDispatchEvaluation` po geografickom výbere vyhodnotí ETA cez maticu, zoradí podľa trvania, vzdialenosti a deterministického pokračovania. Päť najbližších znamená geografický shortlist na jedno vyhľadanie, ponúkanie je postupné, nie päť súčasných ponúk. [B5] [B3] |
| Vydanie | `createOffer` a `validateAutomatic` potvrdia claim, snapshot, vozidlo, polohu, ETA, booking deadline a kapacitu pod zámkami. Vytvára sa serverové okno presne 15 s. Aktuálny kód nevyžaduje, aby položka GPS ostala čerstvá ďalších 15 s. [B1] [B3] |
| Doručenie | `pushActionable` a `view/validity` ešte kontrolujú oprávnenosť a čerstvosť v okamihu vlastného čítania. FCM latencia a polling spotrebúvajú serverový čas. `OfferView.remaining` pri serverovom čase odpočítava čas od začiatku požiadavky monotónnymi hodinami. Obnovenie detailu nesmie predĺžiť deadline. [B1] [D1] [D6] |
| Prijatie | `accept` vyžaduje živú ponuku a kandidáta, zamyká polohu, znovu kontroluje jej čerstvosť po čakaní na Offers a pri záverečnom deadline. Zmena GPS počas okna môže zneplatniť prijatie. Už commitnutý ACCEPT sa z pôvodného potvrdenia môže obnoviť aj po TTL, pri zachovanom oprávnení a platnom výsledku. [B1] [B4] |
| Expirácia a zrušenie | `validity`, `reconcile` a V32 rozlišujú efektívny stav, persistovaný exit a kontrolu deadline v DB. V12 chráni jediný auditovaný exit, V32 jedinú otvorenú automatickú ponuku pre booking, vodiča a vozidlo. Klient konzervatívne zavrie panel aj bez realtime. [B1] [B3] [D5] |

**Môže prísť neprijateľná ponuka? Áno.** Príklad priamo z predikátov. Pri vydaní má potvrdený fix 24 s, zostáva mu približne 6 s z 30 s, zatiaľ čo ponuka žije 15 s. Ak nepríde nová vzorka, medzi 6. a 15. sekundou server odmietne ACCEPT. Pri inej kombinácii môže byť DB fix stále platný, ale po strate FGS, obnove relácie či strate lokálneho potvrdenia klient s automatickým trackingom ACCEPT zablokuje. Platný serverový receipt a lokálny stav uploadora merajú odlišné fakty. Tento príklad je analytický, bez tvrdenia o nameranej frekvencii. [B1] [B4] [D5]

**Sieťový rozpočet 15 s.** Pri typickom REST zobrazení príde GET zoznamu a GET detailu, potom 2 GET + POST po kliknutí. To je päť obchodných HTTP volaní od objavenia ponuky po rozhodnutie, prípadne šiesty pokus pri `NETWORK` na readiness. Súbežne môžu bežať periodické GET readiness/zoznamu, potvrdenie prijatia push, refresh session a GPS PUT. Pri SSE nahradí objavenie ponuky snapshot/udalosť a overenie, dva synchrónne GET po kliknutí ostávajú. Opravný krok GPS po kliknutí na výzvu čaká podľa `recoverOfferLocation` najviac min(6 s, zostávajúci čas), pri úspechu znovu číta detail. Súčet teda nie je pevný strop. [D1] [D2] [D5] [D6]

### Presné podmienky a vlastníci

| Účel | Aktuálna logika |
|---|---|
| Dispatch GPS server | `DriverLocationPolicy` predvolene 30 s, budúci posun ≤2 s, 0 < presnosť ≤100 m, min. 2 s medzi prijatými rôznymi vzorkami, retenčný prah 5 min. Expirácia = min(observed, received) + freshness, hranica je striktne pred expiráciou. `DriverLocationService.update` vyžaduje živú rolu, schválenie a ONLINE, bráni spätnému zápisu a opakovanie rovnakej vzorky nepredĺži platnosť. [B4] |
| Dispatch GPS Android | `LocationValidation` vek monotónnej vzorky 0 až <20 s, rozdiel od wall-clock veku najviac 2 s, presnosť 0 < a ≤100 m. `AndroidLocationSource` registruje GPS a network pod jedným listenerom, default 5 s. Základný min. rozostup pokusov PUT je 5 s; opt-in `DispatchMotion` požaduje 5/8 s sampling a 8/10 s min. pokus pri pohybe/státí. Státie po 15 s rýchlosti ≤1 m/s, návrat pri ≥2 m/s alebo po >16 s bez dôveryhodnej rýchlosti. Presnosť pre stav motion ≤35 m a rýchlosť musí spĺňať podmienku platformovej presnosti. `hasFreshDispatchFix` je serverový receipt s monotónne odvodenou expiráciou, konzervatívne max. 30 s od pokusu a kratšie podľa odpovede. [D5] |
| Ride tracking | Ten istý vlastník prepne účel na aktívnu jazdu a používa samostatné endpointy a úložisko. Predvolené serverové 45 s čerstvosť, 2 s skew, ≤100 m, min. 10 s medzi zápismi, retenčný prah 5 min. Klient po validácii používa prah pohybu max(25 m, súčet presností), približne ≥15 s pri pohybe, ≥30 s refresh bez pohybu a min. 10 s medzi pokusmi. Ak je zapnutý grant, prepare → confirm → renew/revoke, predvolená lease 45 s a konfiguračný interval obnovy 15 s. Session, booking, reservation a generation obmedzujú platnosť, fyzická strata fresh fixu znemožní ďalšiu obnovu podľa klientskych hraníc. [D7] [B6] |
| Navigácia | `GoogleDriverNavigationEngine` vytvára navigačné pokyny a spracováva arrival/progress/rerouting. V sledovanej implementácii sa callbacky ani road-snapped poloha nepoužívajú na upload koordinátov do dispatch/tracking. SDK môže interne vlastniť svoje location zdroje, preto jeden aplikačný vlastník negarantuje jeden hardvérový odber. `DriverNavigationOwner.arrival` mení stav guidance, technickú prípravu trasy a spracovanie callbacku drží oddelene od jazdy. [D8] [Google Navigation events](https://developers.google.com/maps/documentation/navigation/android-sdk/events) |
| ARRIVE geofence | `ArrivalSettings` default 100 m, max. 30 s a 50 m presnosť. `GeographicDriverDiscovery.arrival` vyberie najnovšiu dispatch alebo aktuálnu autorizovanú ride vzorku, najprv podľa observed a potom received. Posúdi časy a presnosť najnovšej vzorky, pri zlom výsledku nehľadá staršiu presnejšiu. Geografická vzdialenosť ≤100 m znamená INSIDE_ZONE. MANUAL ostáva explicitný a audit obsahuje výsledok a režim. [B2] [B5] [B6] |

Živá relácia, použiteľnosť presnej polohy a právo zákazníka vidieť bod majú vlastné časové hranice. Tabuľka vychádza zo zdrojových defaultov a príznakov. Aktivácia grantu, Driver/Customer SSE a platených providerov má vlastné brány. Runtime hodnoty deploymentu neboli merané.

## Potvrdené problémy a riziká odstránenia kontrol

| Zistenie a dôkaz | Rozhodnutie a riziko |
|---|---|
| **Povinný GET preruší akciu bez mutácie.** V párovom behu s trackingom bolo gesto dokončené, ViewModel prijal START, readiness skončilo EOF a PostgreSQL mal ARRIVED, nulový START audit a prázdny `started_at`. Rovnaká slabina sa prejavila pred ARRIVE ako `NETWORK`. [D1] [D2] [T2] | START/COMPLETE bez nového GET až po tom, čo lokálne guardy použijú presný booking, scope, session a stav. Inak oneskorený callback môže odoslať iný alebo starý zámer. Odmietnutie servera musí patriť k pôvodnej akcii a správnej UI generácii. |
| **Dve čítania v kritickej ceste ponuky.** `decideOffer` robí readiness aj `repository.offer` pred zápisom zámeru. Pri otvorení bol často už GET detail. Server všetko časovo citlivé overí znovu pod zámkami. [D1] [D2] [B1] | Použiť poslednú potvrdenú, korelovanú ponuku s časom servera. Push payload sám o sebe nesmie umožniť ACCEPT. Strata lokálnej korelácie, ownership alebo revízie session musí blokovať. Pri nový/stary offer ID treba korektne podať serverové odmietnutie. |
| **GET a POST majú TOCTOU aj pri krátkom RTT.** Úspešný `readiness`/detail nechráni pred expiráciou, CANCEL, suspendovaním, zmenou identít alebo obsadením kapacity. PostgreSQL lock a commit guard sú rozhodujúce. [B1] [B2] [B3] | Odstrániť klientské opakovanie autoritatívnych čítaní tam, kde rovnaký invariant chráni server. Zachovať transakčné revalidácie, zámky, unikátne indexy, session/ownership a časové kontroly pred zápisom. |
| **Nezhoda ONLINE kontraktu.** `presence` odmieta ONLINE bez aktívneho schváleného vozidla, `setOwnOnline/changeOnline` takú podmienku nemá. Serverový dispatch kandidát má ďalšie pravidlá. [D2] [B4] [B5] | Ponechať UX predpoklady alebo schváliť presun kontroly vozidla na server pre self-service; dohodnúť dopad na administráciu a historický ONLINE stav. Bez rozhodnutia by priamy PATCH zmenil integrovaný kontrakt. |
| **ARRIVE MANUAL má užší klientský kontrakt.** ViewModel má dodatočný zákaz po zmene na INSIDE_ZONE; server audituje explicitný MANUAL aj v tomto prípade. [D2] [B2] | Priamy STANDARD je bezpečný so serverovým 100 m a typovaným konfliktom. MANUAL bez GET až po rozhodnutí, či server vyžaduje mimozónový výsledok. Automatický prechod na MANUAL by obišiel používateľov zámer. |
| **Ponuka nemá garantovanú rezervu GPS.** Rozdiel expiry GPS vs expiry offer plynie priamo z `createOffer`, `validity` a `isLocationFreshAt`. Lokálny ACCEPT navyše závisí od stavu služby a revízie, ak je automatický tracking zapnutý. [B1] [B4] [D5] | Pred vydaním merať a vyskúšať predikát rezervy čerstvosti. Nenahrádzať okamžité odobratie oprávnenia, kapacitný lock ani geograﬁu cacheovaným booleanom. |
| **DECLINE dedí GPS validitu ponuky.** Backend môže zamietnuť DECLINE pri nečerstvom fixe, aj keď používateľ ponuku vedome odmieta. [B1] | Samostatne schváliť, či ešte otvorený a vlastnený OFFERED možno odmietnuť pri GPS výpadku. Chrániť už expirovaný alebo priradený výsledok a audit, neprepisovať existujúci exit. |
| **Synchronné zastavenie navigácie v generickom command wrapperi.** `DriverViewModel.command` vykoná `navigation.stop` pred spustením coroutine. Vlastník ukončuje listenery/guidance bez doménovej mutácie. Predstavuje spoločnú latenciu bez preukázaného vplyvu na incident EOF. [D2] [D8] | Odpojiť z bežnej kritickej cesty po adopcii scope fence. Cleanup pri strate session, zrušení a zmene fázy musí zostať striktne naviazaný na platný booking a vlastník musí zahodiť neskorý callback. |
| **Pauza GPS a polling majú spoločnú autoritu.** `gpsAuthority` je pri mutácii null, zachovanie jedného trackera závisí od správneho stop/resume a povolení. Trvalý store mutex zostáva dlhšie obsadený pri recovery HTTP. [D1] [D3] [D5] | Odlíšiť read freshness od admission operácie a neskôr zmerať čakacie doby. Zmenšenie rozsahu zámku až po teste procesu, paralelného príkazu, odvolania oprávnenia a zmeny identity. Právo uploadovať pri neistote z toho automaticky nevyplýva. |

## TO-BE

### Príkazy

```mermaid
sequenceDiagram
  participant U as Existujúce Driver UI
  participant M as DriverViewModel / DriverCommands
  participant S as Encrypted pending command
  participant B as Spring / PostgreSQL
  participant P as REST / SSE projekcie
  U->>M: explicitný zámer z korelovanej serverovej projekcie
  M->>M: scope, epoch/revision, phase/offer deadline, bez iného pending
  M->>S: durable save pôvodnej identity a operácie
  M->>B: jeden POST po poslednej lokálnej kontrole
  B->>B: live authorization, zámky, invariant a audit
  alt potvrdený výsledok
    B-->>M: korelovaný receipt alebo definitívny konflikt
    M->>S: odstrániť po uplatnení existujúcej recovery klasifikácie
    B-->>P: commitnutá projekcia
  else neistý výsledok
    M->>B: overiť výsledok pre ten istý zámer
    M->>S: ponechať, kým chýba dôkaz
  end
```

- **START a COMPLETE ako prvé.** Znižujú normálnu cestu z GET + POST na samotný POST. Zachovať podmienku zobrazeného autoritatívneho stavu a priradenej jazdy, živú reláciu pred uložením a tesne pred sieťou, aktívneho vlastníka obrazovky a jasný receipt. Po odoslaní držať starú projekciu alebo busy až do potvrdenia. Pri časovej neistote sa používa existujúca recovery, vrátane kontroly auditov pri ďalšom stave. [D2] [D3] [B1] [B2]
- **ACCEPT.** Znížiť počet requestov po kliknutí z troch na jeden, po overení že klient dokáže korelovať ponuku, jej expirácie a revíziu z REST/SSE projekcie a správne mapovať conflict/expiry/403/429. Zobraziť výsledok až po `AcceptanceView`. Ponechať serverové kontroly live fleet/vehicle/capacity, GPS, booking deadline a V32. Prioritou je odstrániť priame `repository.offer` v action flow, potom preflight readiness. [D1] [D2] [B1] [B3]
- **DECLINE a ABORT.** Rovnaký vzor príkazu po schválení uvedených rozdielov. ABORT zachová pôvodný dôvod. Ručný replay neistej mutácie musí mieriť na ten istý uložený zámer a opierať sa o existujúcu autorizáciu a koreláciu. [D3] [B1]
- **ARRIVE a presence v neskoršom kroku.** Najprv doplniť kontraktové testy pre režim MANUAL a aktívne vozidlo. OFFLINE má serverovú ochranu pred súbehom s aktívnou rezerváciou, preto vie prejsť na priamy PATCH po lokálnom uložení a kontrole relácie aj samostatne. Pri ONLINE treba najprv rozhodnúť o podmienke vozidla. Čítania pre UX môžu vopred vysvetľovať nedostupnosť. Server rozhodne o prechode v okamihu POST/PATCH. [D2] [B2] [B4]

### Čerstvosť GPS pri približne 200 ONLINE vodičoch

1. **Existujúci zber a monolit.** Zachovať jeden aplikačný owner + FGS, samostatné dispatch/ride zápisy s účelom a TTL a PostGIS výber. Google Navigation SDK poskytuje guidance. ARRIVE číta serverové meranie. Vlastná fúzia, dead reckoning, samostatná GPS služba alebo nový dátový tok nedávajú pre tento cieľ oporu v zisteniach. [D5] [D7] [D8] [B5]
2. **Rezerva platnosti pri vydaní.** V shadow režime merať `remainingFreshMs = expiresAt − clockAtIssue`, oneskorenie medzi discovery a commitom aj medzi vydaním a vykreslením, vrátane počtu kandidátov vyradených na jednotlivých rádiusoch. Variant pre prvý experiment je `expiresAt ≥ offerExpiresAt + malá meraná rezerva`. Pri 30 s freshness, 15 s okne a nulovej rezerve to v okamihu issue vyžaduje fix starý približne najviac 15 s. Prísnejšiu politiku vyhodnotiť aj v pred-LIMIT filtri, aby bolo možné vybrať päť najbližších z oprávnených vodičov. Overiť v transakcii po čakaní na zámky. Pri nedostatku vodičov pokračovať existujúcou bounded orchestration, bez zmeny algoritmu na broadcast. [B1] [B5]
3. **Krátky GPS výpadok počas ponuky.** Zobrazenie môže využiť posledný serverom potvrdený receipt do jeho skutočnej expirácie. Server pri ACCEPT použije aktuálne platnú vzorku, ktorá môže byť poslednou už potvrdenou, takže nový fix po kliknutí sa nevyžaduje. Návrh B experimentu je viazať pri vydaní identitu/čas serverového fixu do offer eligibility, ale akceptovať aj novší platný fix. Nepoužívať klientom dodané súradnice ani predĺženú platnosť bez samostatného schválenia. `15 s` ako hranica veku pri issue a `30 s` ako najvyšší vek pri ACCEPT sú experimentálne páry. Výsledok sa posúdi podľa GPS denial rate, coverage a P95 času do prvej ponuky. [B1] [B4] [D5]
4. **Adaptácia a obnova.** Vychádzať z existujúceho pohybového opt-in, ponechať konzervatívny návrat k rýchlejšiemu režimu pri neistej rýchlosti. Obnovovať existujúcu službu v rámci už udeleného oprávnenia, nenechať push štartovať GPS ani obnovovať sharing po stop/logout. Pri dočasnom výpadku udržať listener v rámci existujúceho vlastníka, zahodiť neaktuálne vzorky, použiť backoff a indikovať „bez potvrdenej polohy“. Pri grant revoke odobrať bod bez čakania na bežný TTL. [D5] [D7] [B6]
5. **Kapacitná hrubá kontrola.** 200 vodičov pri základnom min. odstupe 5 s znamená teoretický strop okolo 40 dispatch PUT/s. Pri 8/10 s je to 25/20 PUT/s pred reálnym načasovaním callbackov a backoffom. Pravidelné GET readiness po 5 s a GET ponúk po 5 s pre 200 spôsobilých čitateľov pridávajú rádovo 40 + 40 GET/s. Zdravé Driver SSE znižuje opakované čítanie ponúk, pri 10 s readiness zostáva približne 20 GET/s. Výpadok môže spôsobiť dočasný nábeh REST a reconnectov. Ide o dimenzovanie kontrolovanej skúšky, bez tvrdenia o prevádzkovej kapacite. Merať P95/P99 TX a lock waits, zlyhania TTL, age pri issue/delivery/accept, oneskorenie GPS, počty REST/SSE/PUT, outbox a pool/CPU pri 200 simulovaných vodičoch. [D1] [D5] [B6]

## Verejné správanie konkurencie

| Služba | Potvrdené verejné správanie | Hranica záveru |
|---|---|---|
| Uber Driver | Vodič sa prihlási ONLINE. Prijíma časovo obmedzené exkluzívne ponuky alebo vo vybraných trhoch prejaví záujem o zdieľaný Trip Radar. Návod pre UK opisuje samostatné gestá START a COMPLETE a voľbu spôsobu navigácie. Transparentný report uvádza polohu medzi vstupmi do matching. [Driver App](https://www.uber.com/us/en/drive/driver-app/) · [Trip Radar](https://help.uber.com/en/driving-and-delivering/article/trip-radar-feature?nodeId=c4631147-f3c7-4ea4-aadc-311487206bf5) · [UK návod](https://www.uber.com/gb/en/drive/basics/how-to-take-trips/) · [Transparentný report](https://tb-static.uber.com/prod/uber-static/uber-sites/_pdf/ai-on-uber/US-Algorithmic-Transparency-2026.pdf#page=9) | Dĺžka internej GPS lease, serverový deadline pri commite, počet HTTP volaní a interné zámky neboli overené. |
| Bolt Driver | Oficiálny návod pre partnerov potvrdzuje ONLINE/OFFLINE v aplikácii a prijímanie blízkych požiadaviek. Podmienky opisujú prijatie požiadavky cez Driver App. [Bolt Driver](https://bolt.eu/en/driver/earn/) · [Podmienky platformy pre UK](https://bolt.eu/api/public-documents/download/1GdlKTMpmGg0oH56uJwNn9N9k06UbLzLY/?sig=MjAyNi0wNS0wNFQxMTo0MDo1OS43NDha.a77fd3c8d6a8df0f#page=42) | GPS frekvencia, freshness a pravidlá interného prideľovania neboli overené. |
| Lyft Driver | Vodič dá Go Online, prijme notifikáciu, naviguje na pickup, označí príchod a gestami potvrdí nástup a drop-off. Queued Rides má voliteľný režim a krátke reakčné okno pre ďalšiu jazdu. [Návod pre vodiča](https://help.lyft.com/hc/en-ca/all/articles/115012926147-How-to-navigate-a-ride) · [Queued Rides](https://help.lyft.com/hc/en-us/all/articles/115013080268-How-to-use-pre-matching-for-Lyft-and-Lyft-Shared-rides) | Krátke okno queued ride nepreukazuje rovnaký limit pre bežnú ponuku ani spôsob spracovania GPS. |

Odporúčanie pre TAXIDO vyplýva z vlastnej implementácie a reprodukcie. Verejné návody podporujú rozlíšenie dostupnosti, spôsobu prijatia ponuky, explicitného štartu/dokončenia a voliteľnej navigácie. Nezakladajú technický dôkaz pre konkrétnu TTL alebo o počte preflightov.

## Integračná brána a poradie práce

| Poradie | Rozsah a akceptácia | Odhad |
|---|---|---|
| 0. Zmerať AS-IS | Reprodukčný pár a počty čítaní; meranie ages v discovery, issue, delivery, accept; žiadne tokeny, súradnice alebo identifikátory zákazníkov v evidencii. Určiť tarifu a rollout flagy pre referenčný syntetický beh. | 1–2 dni |
| 1. Priamy START/COMPLETE | Android približne 3–6 produkčných súborov a 3–5 testovacích. Otestovať nula preflight GET, 1 POST, durable save pred odoslaním, čerstvú revíziu a zmenu účtu. Po prerušení pred/po commite obnoviť správny stav aj pri neskorej odpovedi. Zachovať jediné `started_at`, audit, release, capture a earnings. | 2–4 dni |
| 2. Priamy ACCEPT/DECLINE | Po kroku 1. Android približne 4–7 súborov a 4–7 testov. Presný offer/booking/vehicle a autoritatívny deadline pri oneskorenej, duplicitnej a zrušenej push/SSE udalosti. ACCEPT vs CANCEL v oboch poradiach, GPS expirácia vo fáze wait, duplicitný ACCEPT/DECLINE a procesná obnova vrátane 404/409. Serverovú zmenu DECLINE posúdiť osobitne. | 3–5 dní |
| 3. GPS rezerva a skúška 200 | Po meraní z kroku 0, samostatný opt-in experiment. Backend približne 3–6 súborov plus výkonové a dispozičné testy, Android najviac malá úprava načasovania obnovy. Pokryť hranice čistým serverovým časom, päť najbližších, pohyb/státie, strata spojenia, rate limit, expiry, short outage a okamžitú revokáciu. Migrácia až pri schválení novej perzistovanej offer väzby. | 3–6 dní |
| 4. ARRIVE, ABORT, presence a nav housekeeping | Po schválení rozdielov kontraktu, zhruba 3–7 súborov klienta a podľa potreby 1–3 serverové. Geofence presne 100 m, prechod medzi STANDARD a MANUAL pred gestom aj počas deadline, ABORT reason replay, OFFLINE proti rezervácii, strata navigácie a session. | 2–4 dni |
| 5. Párová brána a schválenie | Dve APK a Spring/PostGIS, Web REST/SSE výpadok, Customer história a platby. Behy bez aktívneho trackingu aj s grantom, overlap s GPS, odpoveď stratená po commite, reštart procesu a zotavenie transportu. Na schválenom kandidátovi aspoň desať úspešných START s trackingom a nezmenené testy bezpečnosti. Fyzické GNSS/OEM, živý poskytovateľ, staging a opätovné schválenie DEMO samostatne. | 2–4 dni |

Odhad je **13–25 pracovných dní pre jedného vývojára** pri sekvenčnej práci vrátane overenia. Jednotlivé kroky majú vlastné rozhodnutie a vratné nasadenie. Úprava Web/Customer kontraktu sa predpokladá len v prípade preukázanej medzery v projekcii výsledku.

**Použiteľné existujúce brány.** Backend `RideStartIntegrationTest` pre replay, lock waits a rollback auditu, `DriverArrivalIntegrationTest`, `RideCompletionIntegrationTest`, `DriverAbortIntegrationTest`, `DispatchAcceptanceIntegrationTest`, `AutomaticDispatchAd02IntegrationTest`, `RideLocationIntegrationTest`, `RideTrackingGrantExpiryTest` a `RealtimeDeliveryIntegrationTest`. Klient `DriverSessionCoordinatorTest`, `DriverCommandsTest`, `ActiveRideViewModelTest`, `ActiveRideUiDeviceTest`, `DriverRealtimeCoordinatorTest`, `CustomerRealtimeTest` a cielené Web testy pre booking detail/realtime. Párový runner má bežať s vypnutým capture. Nové integračné asercie nech výslovne kontrolujú nulu preflight GET, jediný zápis, real lock wait pri overlap, rovnaké serverové časy a obe UI. [T1] [T2]

## Odkazy na kód

Odkazy smerujú na lokálny checkout. Metódy a názvy testov v texte sú navigačné body aj pri posune riadkov.

[D1]: ../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverSessionCoordinator.kt
[D2]: ../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverViewModel.kt
[D3]: ../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/offers/DriverCommands.kt
[D4]: ../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/auth/AuthRepository.kt
[D5]: ../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/DriverShift.kt
[D6]: ../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/offers/OfferModels.kt
[D7]: ../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/RideTracking.kt
[D8]: ../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/navigation/DriverNavigationOwner.kt
[B1]: ../../backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java
[B2]: ../../backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java
[B3]: ../../backend/src/main/resources/db/migration/V32__automatic_offer_response_window.sql
[B4]: ../../backend/src/main/java/eu/taxido/backend/drivers/application/DriverService.java
[B5]: ../../backend/src/main/java/eu/taxido/backend/dispatch/application/GeographicDriverDiscovery.java
[B6]: ../../backend/src/main/java/eu/taxido/backend/dispatch/application/RideLocationService.java
[C1]: ../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideViewModel.kt
[W1]: ../../web/src/features/booking/booking-detail.ts
[W2]: ../../web/src/features/booking/customer-realtime.ts
[T1]: ../../backend/src/test/java/eu/taxido/backend/CustomerDispatchDriverHttpLifecycleIntegrationTest.java
[T2]: ../../mobile/customer-android/scripts/run_cust03_cross_app.py

- Vstupné body a doplňujúce dôkazy pre Android Driver. [DriverWorkspace](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverWorkspace.kt), [DriverRepository](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverRepository.kt), [PendingCommand](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/offers/PendingCommand.kt), [DriverLocation](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/DriverLocation.kt), [AndroidLocationSource](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/AndroidLocationSource.kt), [DispatchMotion](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/DispatchMotion.kt), [GoogleDriverNavigationEngine](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/navigation/google/GoogleDriverNavigationEngine.kt).
- Výber vodičov a serverové konfiguračné hranice. [DispatchDiscoveryRepository](../../backend/src/main/java/eu/taxido/backend/dispatch/repository/DispatchDiscoveryRepository.java), [AutomaticDispatchEvaluation](../../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchEvaluation.java), [AutomaticDispatchSettings](../../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchSettings.java), [DriverLocationService](../../backend/src/main/java/eu/taxido/backend/drivers/application/DriverLocationService.java), [DriverLocationPolicy](../../backend/src/main/java/eu/taxido/backend/drivers/application/DriverLocationPolicy.java), [RideLocationPolicy](../../backend/src/main/java/eu/taxido/backend/dispatch/application/RideLocationPolicy.java), [TrackingGrantPolicy](../../backend/src/main/java/eu/taxido/backend/dispatch/application/TrackingGrantPolicy.java), [ArrivalSettings](../../backend/src/main/java/eu/taxido/backend/dispatch/application/ArrivalSettings.java).
- PostgreSQL a projekcie. [V12 audit exit](../../backend/src/main/resources/db/migration/V12__create_dispatch_offers.sql), [V57 tracking autorita](../../backend/src/main/resources/db/migration/V57__tracking_authorization.sql), [RealtimeDelivery](../../backend/src/main/java/eu/taxido/backend/realtime/application/RealtimeDelivery.java), [CustomerRealtime](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/CustomerRealtime.kt), [Web Spring booking API](../../web/src/lib/api/bookings.ts).

## Evidencia súvisiacej opravy START

Oprava vznikla pred auditom v `DriverRepository.readiness` a `DriverSessionCoordinator.revalidate/read/fetch`. Používa existujúci jednorazový GET retry po `NETWORK` iba pri vynútenom readiness. Celý fetch má pôvodných 8 s. Dva cielené testy overujú zotavenie po prvej chybe a dodržanie 8 s pri pomalom druhom pokuse. [D1] [DriverRepository](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverRepository.kt) · [DriverSessionCoordinatorTest](../../mobile/driver-android/app/src/test/java/eu/taxido/mobile/DriverSessionCoordinatorTest.kt)

**Časová os pred opravou**, relatívne od dokončenia START gesta v diagnostickom APK bez behaviorálnej zmeny. PostgreSQL a obe APK bežali v syntetickej fixture.

| Čas | Pozorovanie |
|---|---|
| 0 ms | Dokončený slider, `complete=true`. |
| +1 ms | `submitRide` prevzal START. |
| +3 ms | Začiatok `revalidate`, evidované čakanie na existujúce čítanie. |
| +9 ms | Readiness HTTP klient zaznamenal `IOException` s príčinou `EOFException`. |
| +13 ms | `command_failure NETWORK`, bez bodu `pending_saved` aj bez `POST /start` v relé. |
| Po vypršaní limitu asercie | Driver aj Customer nedosiahli IN_PROGRESS. Databáza mala ARRIVED, nulový START audit a prázdny `started_at`. START transakcia sa nemohla zablokovať na DB, pretože žiadosť sa neodoslala. |

Na nezmenenom kandidátovi prešiel aj kontrolný párový beh s trackingom. Zlyhanie bolo prerušované. Po oprave prešlo desať z jedenástich zameraných pokusov s aktívnym trackingom a autorizovanými GPS zápismi. V každom úspešnom pokuse obe APK videli IN_PROGRESS a PostgreSQL mal jediný START audit. Pri jednom pokuse zlyhalo pripojenie Driver inštrumentácie k ADB a rezervácia ostala SEARCHING. Samostatná kontrola vynútila PostgreSQL čakanie START na GPS zapisovača. Súbežný PUT skončil 429 a START následne prešiel. Výsledok dokazuje zvládnutý súbeh so zápisovou transakciou, pričom prijatú novú GPS vzorku overili ostatné párové behy. [T2]

| Scenár | Výsledok po oprave |
|---|---|
| A · Bez trackingu | Párový PASS s históriou a zárobkami. START HTTP 200 za 31 ms na relé. Customer následne zobrazil IN_PROGRESS. |
| B · S trackingom | 10 úspešných START z 11 pokusov. Jeden pokus zlyhal pri ADB pred pridelením vodiča. |
| C · Súbežný GPS upload | PASS pre lock wait a výsledok START. Súbežný PUT skončil 429. Prijaté GPS vzorky potvrdzuje B. |
| D · Stratená odpoveď po commite | PASS so súbežne zapnutým trackingom. Driver obnovil potvrdený START, obe APK videli IN_PROGRESS a DB zachovala jeden audit aj pôvodný čas. Backendový TCP replay overil zhodný timestamp. |
| E · Reštart Driver procesu | PASS. Trvalý zámer existoval pred force-stop po commite a pred prijatím odpovede. Nový proces ho zosúladil, obe APK videli IN_PROGRESS a DB zachovala jeden audit aj pôvodný čas. |
| F · Výpadok Customer SSE | PASS. Po otvorení streamu a dosiahnutí ARRIVED fixture zatvorila stream a blokovala ďalší SSE prístup. Customer získal IN_PROGRESS cez REST a dokončil celý runner. |
| G · COMPLETED a účtovanie | Plný párový PASS bez trackingu. Syntetické CAPTURED, história a zárobok po obnove procesu, návrat ONLINE a jeden START audit s pôvodným časom. |

Brány použili dva emulátory API 37 a izolovaný Spring/PostGIS s Flyway V1–V69. Rozdiely vo fixture umožnili kontrolovaný výpadok spojenia, procesnú obnovu a preukázaný databázový lock wait. [T2] [C1]

Identita bežného opraveného zdroja je dirty HEAD uvedený vyššie a SHA-256 manifestu súborov `backend`, `mobile` a `contracts` `0e3872a3ddcb1c8e266b45965a1280a5779f7f0af60f5cde94f96190b23f4bbd`. Zamerané párové behy použili Driver debug APK `68e8801c8acb565313e23b398a5e5ab482a66d27a1c570c729f0b46f3bb8a920` a dočasné testovacie APK s variantom obmedzeným na START. Plný runner a varianty SSE/reštart spracovali ďalšie fázy samostatne. Bežné JVM overenie Driver 556, Customer 303. Compose ActiveRide 8/8 na opravenom APK. Cielený backend po oprave 109 na PostGIS. Brána reálneho grantu a živého Navigation SDK ostáva otvorená. Compose test zapnutého automatického grantu sa v kontrolnom behu zastavil pri čakaní na potvrdenie grantu po prijatí, pred START. Fyzické zariadenia ani schválenie DEMO z tejto evidencie nevyplývajú.
