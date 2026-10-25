# TAXIDO V2 – doménové moduly a životný cyklus

Dátum: 23. 10. 2026. **Stav: návrh, bez implementácie.** Fakty a dôkazy E01–E10 sú v [cieľovej architektúre](target-architecture.md#1-podklady-a-hranice-istoty). Nasledujúce entity, operácie a stavy sú cieľový návrh; nejde o existujúce Java API.

## 1. Moduly, vlastníctvo dát a pravidiel

Verejné operácie sú návrhové use cases, nie kompletný katalóg endpointov. Identity dodáva overený ActorContext; doménové moduly znovu preverujú oprávnenia k objektu. Šípka závislosti znamená volanie verejnej application služby, nikdy cudzieho repository.

| Modul | Zodpovednosť, entity a vlastnené pravidlá | Priame závislosti | Hlavné operácie API |
|---|---|---|---|
| Identity | Account, Role/Permission, Credential, Session, VerificationChallenge; prihlasovanie, OTP, obnova, revokácia, limity pokusov. Profil osoby nie je credential | Žiadny doménový modul; Notifications na doručenie výzvy | registrovať/overiť, prihlásiť, obnoviť token, odhlásiť, resetovať heslo |
| Customers | Customer, kontaktné a fakturačné údaje, preferencie; validácia profilu. Historický snapshot objednávky sa nemení editáciou profilu | Identity (account ID), Fleet pre overenie členstva | vlastný profil, zmena kontaktu, správa preferencií |
| Drivers | Driver, Vehicle, DriverVehicleAssignment, dostupnosť a schválenie; spôsobilosť, aktívne vozidlo, platnosť dokumentov. Obsadenosť jazdou nepatrí sem | Identity, Fleet | vodič/vozidlo, schválenie, online/offline, zoznam oprávnených vozidiel |
| Fleet | Fleet, Membership; rozsah správy a oprávnenia organizácie | Identity | členstvá, fleet scope, správa oprávnení |
| Pricing | TariffVersion, PriceQuote, PromoRedemption, PackageEntitlement; výpočet, expirácia ponuky, mena, sadzba a zaokrúhľovanie. Spotreba promo/paušálu pod transakčnou ochranou | Žiadny doménový modul; routing/geocoder adaptér. Vstupy zákazníka/vodiča dodá Bookings | kalkulácia, získanie quote, neskôr správa taríf/promo/paušálov |
| Dispatch | Offer, ActiveAssignment; výber oprávnených kandidátov, TTL, odmietnutie, vypršanie a rezervácia kapacity vodiča/vozidla. Zákazník môže navrhnúť vodiča, ale výber nie je akceptácia | Drivers, Tracking | oprávnené taxi, vlastné ponuky, odmietnutie. Accept príkaz je vstup do Bookings |
| Bookings | Booking, BookingStop, BookingPriceSnapshot, TransitionAudit; jediný životný cyklus, vlastník zákazníka, payment gate, záväzná cena, storno. Koordinuje use case a transakciu | Customers, Drivers, Pricing, Dispatch, Rides, Payments | vytvoriť, načítať vlastnú/pridelenú, prijať ponuku, príchod, nástup/štart, dokončiť, zrušiť |
| Rides | Ride, StopCheckpoint, Invoice/Receipt v podbalíku billing; fakty vykonania, čas, vzdialenosť, final fare breakdown a jedinečné vystavenie dokladu. Nevlastní druhú kópiu stavu objednávky | Žiadny doménový modul; snapshoty dostane od Bookings | história/doklad oprávneného aktéra, neskôr hodnotenie; zápis vykonania iba cez Bookings |
| Payments | PaymentAttempt, ProviderEvent, Refund, CashSettlement, PaymentMethod; provider stav, súlad sumy/meny, deduplikácia, refund, vlastníctvo uloženej metódy. Splnenie platobnej podmienky odlišné od súhlasu so záväzkom | Žiadny doménový modul; GoPay/Fio adaptéry | platba viazaná na oprávnenú objednávku, stav, webhook, neskôr uložené metódy a refund |
| Tracking | LatestPosition, TrackPoint, ShareGrant; príjem GPS, poradie vzoriek, rozsah zdieľania a retencia. Poloha je meranie, sama nesmie dokončiť jazdu | Žiadny doménový modul; oprávnený scope dodá API vrstva Bookings/Drivers | vlastná poloha vodiča, autorizovaný snapshot jazdy, revokácia zdieľania |
| Notifications | Delivery, TemplateVersion; doručenie a retry, bez zmeny objednávky/platby | Žiadny doménový modul; SMTP adaptér | interné naplánovanie doručenia a stav, používateľské notifikácie podľa scope |

Fleet je malé jadro členstva; komplexné vyúčtovania sú neskoršie rozšírenie. Billing zatiaľ netvorí samostatný modul. Chat, reklamácie, Bolt/GTFS a ML nevytvárajú prázdne moduly. O ich oddelení rozhodne konkrétna implementačná etapa.

**DAG závislostí:** Bookings → Customers/Drivers/Pricing/Dispatch/Rides/Payments; Dispatch → Drivers/Tracking; Customers/Drivers → Fleet/Identity; Fleet → Identity; Identity → Notifications. Bez spätných volaní. Pri platobnom callbacku Payments zapíše fakt a outbox; worker zavolá Bookings.applyPaymentResult. Identitu a rozsah čítania polohy overí koordinačná služba pred čítaním Tracking; Tracking nevolá Bookings. DTO entít nevystavovať ako REST modely.

Outbox je technická tabuľka s vlastníkom udalosti a verziou payloadu. Kritické zápisy sa vykonávajú synchronizovane v spoločnej DB transakcii. Email a PSP požiadavky sú doručované aspoň raz; cieľový efekt musí mať vlastný deduplikačný kľúč.

## 2. Jediný životný cyklus objednávky

**Odporúčaná sémantika:** Booking určuje fázu služby. Ride vznikne pri prvom prijatí ako záznam vykonania, najviac jeden na Booking, a dopĺňa časové/trasové fakty. Platba a Offer majú vlastný stav, ktorý sa nesmie vydávať za stav jazdy. Odhad ceny nie je objednávka.

```mermaid
stateDiagram-v2
  [*] --> WAITING_PAYMENT: potvrdenie quote / predplatba
  [*] --> SEARCHING: potvrdenie quote / CASH alebo schválený kredit
  WAITING_PAYMENT --> SEARCHING: overená platobná podmienka
  WAITING_PAYMENT --> CANCELLED: storno
  WAITING_PAYMENT --> EXPIRED: časový limit
  SEARCHING --> ASSIGNED: vodič prijme platnú ponuku
  SEARCHING --> CANCELLED: storno
  SEARCHING --> EXPIRED: bez prijatia do limitu
  ASSIGNED --> ARRIVED: pridelený vodič oznámi príchod
  ASSIGNED --> CANCELLED: oprávnené storno pred štartom
  ARRIVED --> IN_PROGRESS: overený nástup a štart
  ARRIVED --> CANCELLED: oprávnené storno / no-show
  IN_PROGRESS --> COMPLETED: dokončenie prideleným vodičom
  IN_PROGRESS --> ABORTED: predčasné ukončenie s dôvodom
  COMPLETED --> [*]
  CANCELLED --> [*]
  EXPIRED --> [*]
  ABORTED --> [*]
```

Každý prechod vlastní Bookings; neznámy stav alebo preskočená hrana sa odmietne. Žiadna automatická reaktivácia terminálneho záznamu. Znovuobjednanie vytvorí novú objednávku s odkazom na pôvodnú. Prvé MVP po zrušení vodičom ukončí objednávku; automatické opätovné priradenie je samostatné neskoršie rozhodnutie.

| Príkaz | Predpoklady, oprávnenie | Atómový výsledok |
|---|---|---|
| Vytvoriť | Overený zákazník; platný quote vlastníka pre rovnakú trasu/stops/triedu, neexpirovaný a nepoužitý; aktuálna spôsobilosť preferovaného taxi | Booking, snapshot ceny a podmienok, stops, audit, rezervácia promo/paušálu ak podporované, idempotency výsledok. WAITING_PAYMENT alebo SEARCHING podľa politiky |
| Ponúknuť | SEARCHING, platobná podmienka splnená, oprávnený kandidát, nepoužitá kapacita | Offer PENDING s expires_at; idempotentné opakovanie úlohy nevytvorí duplicitnú aktívnu ponuku |
| Prijať | Prihlásený vodič je adresát neexpirovanej PENDING ponuky; objednávka SEARCHING; vodič aj vozidlo spôsobilí a voľní | ASSIGNED, jediná ActiveAssignment, Offer ACCEPTED, ostatné ponuky uzavreté, práve jeden Ride, audit |
| Odmietnuť / timeout ponuky | Len adresát / serverový job, Offer PENDING | REJECTED/EXPIRED; Booking ostáva SEARCHING, Dispatch môže ponúknuť ďalej. Až celkový timeout objednávky mení Booking na EXPIRED |
| Príchod | Len pridelený vodič, ASSIGNED | ARRIVED a serverový arrived_at; GPS je podporný údaj, nie autorizačný dôkaz |
| Nástup a štart | Len pridelený vodič, ARRIVED, potvrdený nástup | IN_PROGRESS, boarded_at a started_at. Zákaznícke potvrdenie môže uložiť súhlas, samo neukončuje jazdu. Potvrdiť produktový variant pred implementáciou |
| Dokončiť | Len pridelený vodič, IN_PROGRESS; validné údaje výkonu | COMPLETED, Ride end/fare breakdown, uvoľnenie ActiveAssignment, audit a outbox na vyúčtovanie/doklad. Úhrada môže byť stále PENDING |
| Zrušiť pred štartom | Vlastník zákazník, pridelený vodič alebo oprávnený dispečer podľa fázy; dôvod povinný | CANCELLED, zavreté ponuky, uvoľnená kapacita, storno položka/kompenzácia podľa potvrdenej politiky, refund request cez outbox |
| Prerušiť počas jazdy | Pridelený vodič alebo dispečer so zvláštnym právom, IN_PROGRESS; dôvod | ABORTED, koniec výkonu, uvoľnená kapacita, audit, návrh vyúčtovania podľa pravidiel. Zákaznícka sťažnosť nie je priame prepisovanie ceny |

Konečná cena zachová záväzný základ; povolené čakanie/storno/iné doplatky tvoria oddelené auditované položky podľa vopred prijatej verzie pravidiel. Bez potvrdenej politiky sa klientom dodaná suma neúčtuje. Osobitne potvrdiť, kto je vystavovateľ dokladu a aký záznam potrebuje neuskutočnená/čiastočná jazda; nejde o právne posúdenie.

## 3. Transakcie a súbežnosť

Accept v jednom @Transactional use case zamkne Booking, potom stabilný riadok kapacity vodiča a vozidla (v tomto poradí); znovu overí stav, ponuku, platbu a spôsobilosť, rezervuje slot a zapíše výsledok. Všetky príkazy meniace tieto zdroje používajú rovnaké poradie; viac ID rovnakého typu sa zamyká vzostupne. Online/offline zmena zamyká ten istý vodičský riadok. Slot/zámkový riadok musí existovať vopred, zámok neexistujúcej väzby nestačí.

DB poistka v ActiveAssignment: UNIQUE booking_id a čiastočné UNIQUE driver_id i vehicle_id pre neuvoľnené priradenia. [PostgreSQL podporuje čiastočné unikátne indexy](https://www.postgresql.org/docs/current/indexes-partial.html). Samotný COUNT alebo iba @Version na rôznych Booking riadkoch nestačí. Rezervácie budúcich jázd sa nesmú nesprávne blokovať týmto aktívnym slotom; plánovanie je mimo prvého MVP.

READ COMMITTED + explicitné [riadkové zámky](https://www.postgresql.org/docs/current/explicit-locking.html) a constraints sú odporúčaný začiatok. Zámky sú krátke, bez HTTP. Cena je vypočítaná pred transakciou a pri potvrdení sa validuje uložený quote; spôsobilosť/kapacita sa overujú pri prijatí. Storno, štart, dokončenie a payment gate zamykajú ten istý Booking. Pri súbehu start/cancel vyhrá jeden platný commit, druhý dostane 409; deadlock/serialization retry iba obmedzene a s idempotency kľúčom.

**Povinné testy budúcej implementácie:** dvaja vodiči/jedna objednávka → jeden úspech; jeden vodič/dve objednávky → jeden úspech; dve vozidlá/jeden vodič a dvaja vodiči/jedno vozidlo → žiadna dvojitá kapacita; accept proti timeout/storno; start proti storno; finish retry → jeden výsledok a doklad. Testy musia používať oddelené spojenia a synchronizačnú bariéru na PostgreSQL.

## 4. Idempotencia, platby a chyba siete

- Mutácie vytvorenia, prijatia, štartu, dokončenia a platby majú Idempotency-Key. UNIQUE je nad actor + operácia + kľúč, uloží sa hash vstupu a výsledok v rovnakej transakcii ako doména. Rovnaký kľúč/iný vstup → 409; paralelný rovnaký request čaká alebo dostane retryable konflikt. Opakovanie po strate odpovede vráti pôvodný výsledok, bez ďalšej jazdy/platby. Retenciu kľúčov stanoviť podľa retry okna; finančný business UNIQUE musí pretrvať dlhšie.
- Quote viaže vlastníka, tarifnú verziu, menu, trasu/stops/triedu, cenu, čas a expires_at. Booking preberie immutable snapshot, klientská price/driver/customer ID nie sú autorita. Suma sa neprijíma ako náhrada quote pri chybe routingu.
- Pre CASH je platobná podmienka dispatchu splnená voľbou povolenej metódy, nie zaplatením. Pre predplatbu až serverovým overením požadovanej sumy a meny. Paušál/kredit majú vlastnú atómovú rezerváciu; timestamp súhlasu so záväzkom nie je úhrada (E08 a audit markOrderReadyForDispatch).
- PaymentAttempt sa zapíše s provider request identitou a outboxom, potom worker vykoná externé volanie. Timeout má stav UNKNOWN/PENDING_RECONCILIATION. Pred novým create sa použije provider idempotencia alebo lookup pôvodnej operácie, ak to aktuálny kontrakt umožňuje; bez nich nevytvárať slepo ďalšiu platbu. Kontrakt providera ešte nie je overený pre V2.
- Callback je verejná technická výnimka s provider overením, deduplikáciou a načítaním autoritatívneho stavu mimo zamknutej business transakcie. Skontrolovať priradenie payment ID, sumu a menu. Redirect klienta nepotvrdzuje platbu. ProviderEvent a zmena platby sú atómové, udalosti mimo poradia nesmú vrátiť PAID na PENDING.
- Worker aplikuje overený payment výsledok cez Bookings: len WAITING_PAYMENT → SEARCHING. Ak už CANCELLED/EXPIRED, stav ostáva terminálny a vznikne refund/ručné vyrovnanie. Automatické refund pravidlá a provider možnosti vyžadujú potvrdenie. Opakovaný callback nevytvorí ďalší refund.
- Dokončenie jazdy nemení neoverenú platbu na PAID. Cash príjem zaznamená oprávnený vodič; ide o deklarované prevzatie hotovosti, nie bankový dôkaz. Vystavenie dokladu má vlastný UNIQUE business kľúč a retry doručenia nevystaví nový doklad. Presne-jeden email sa nesľubuje.

Po výpadku klient načíta autorizovaný snapshot vrátane verzie a dostupných akcií. Android offline fronta uchová pôvodný kľúč, ale neprehrá starý príkaz proti ľubovoľnému novému stavu. Neplatná/spätná GPS vzorka sa neprepíše do latest-position; uchovať client timestamp/sequence aj server received_at, označiť stale polohu. GPS ani UI navigácia nesmú nahradiť serverový prechod.

## 5. Rozhodnutia API a legacy stavov

API opisuje príkazy, nie `PATCH status=...` alebo SQL CRUD. Príklady návrhu: `POST /api/v1/quotes`, `POST /api/v1/bookings`, `POST /api/v1/bookings/{id}/accept`, `/arrive`, `/start`, `/complete`, `/cancel`. Read snapshot podľa oprávnenia; zoznamy stránkované. 401 chýbajúca identita, 403 nedostatočné právo, 404 pri nesprístupnenom objekte podľa jednotnej politiky, 409 konflikt stavu/idempotencie, 400 nevalidný vstup, 503 nedostupná závislosť. Klient dostane stabilný error code a correlation ID, nikdy SQL stacktrace.

**Migračné mapovanie je návrh, nie automatický prevod:** CAKA_NA_PLATBU → WAITING_PAYMENT len po určení platobnej politiky; NOVA → SEARCHING; PRIJATA → ASSIGNED; NA_MIESTE → ARRIVED; UKONCENA → COMPLETED; EXPIRED → EXPIRED. VYKONAVANA môže v PHP znamenať už príchod, preto treba dôkazy datum_nastupu/datum_startu a eventy; bez nich manuálny konflikt. ZRUSENA/STORNOVANA potrebujú aktéra, dôvod a fázu pre CANCELLED/ABORTED. Označenie historického záznamu môže zostať pôvodné, ak sa význam nedá bezpečne obnoviť.

Aktívne legacy jazdy sa odporúča dokončiť pôvodným systémom a neprevádzať za jazdy. Plánované objednávky sú budúci záväzok, musia sa pred cutover osobitne zmapovať alebo zostať celé v legacy vrátane vodičskej kapacity.
