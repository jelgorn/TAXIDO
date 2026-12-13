# Customer Android — serverový stav a detail jazdy

## Storno a terminálny stav DEMO-07

Pôvodný `POST /api/v1/bookings/{bookingId}/cancel` platí v stave SEARCHING. Potvrdenie a stav
prebiehajúcej požiadavky sú viazané na pôvodné UUID. Po odpovedi, konflikte aj strate
odpovede sa číta serverový detail. CANCELLED, EXPIRED a ABORTED používajú vlastné terminálne
obrazovky a návrat na Úvod. `abortedByDriver=true` označuje predštartové ukončenie vodičom.
Historický ABORTED bez tohto poľa má všeobecný text.

Terminálny detail skryje marker, ukončí čítanie polohy a odpojí jazdu od tracking SSE.
Účtový stream ďalej prijíma invalidácie, vrátane zmien platby. Platobný receipt sa overuje
pri obnove detailu. AUTHORIZED pri terminálnej jazde zobrazuje čakajúce uvoľnenie,
UNKNOWN alebo REVIEW zobrazuje overovanie a VOIDED potvrdené uvoľnenie rezervovanej sumy.
[Stavový kontrakt](../migration/booking-state-machine.md#storno-a-ukončenie-podľa-dec-04)

## Obnova po storne CLIENT-FIX-04

Potvrdenie v čerstvom `SEARCHING` detaile odošle jeden cancel POST pre pôvodný booking.
Úspech, business denial aj strata odpovede sa overujú autorizovaným GET detailom.
Pri vypršaní deadline pokračuje viditeľný výber cez GET. Ak stav zostane neoverený,
klient zobrazí neistý výsledok a umožní znovu načítať stav. Návrat, retry čítania,
reconnect ani rotácia poverenia POST automaticky nezopakujú.

Back, Úvod, zoznam a iný detail môžu zmeniť výber aj počas čakania na server. Po skončení
mutácie načíta existujúci koordinátor iba aktuálny viditeľný výber. Aj návrat k tomu istému
UUID po medzizastávke má nový výber a vlastný GET. Kým trvá overenie poverení, čítanie
čaká na platnú reláciu. Logout, zmena účtu a zánik ViewModelu zahodia čakajúce čítanie
aj výsledok starej mutácie.

[Vlastníctvo v APK](../architecture/customer-android.md#8-detail-história-a-zrušenie) ·
[Overenie #45](../STATUS.md#client-fix-04).

## Aktuálny kontrakt DEMO-05 (V43)

Customer otvára vlastnú jazdu z aktívneho zoznamu alebo histórie cez `GET /api/v1/bookings/{bookingId}`.
Po priradení číta meno a fotografiu vodiča, značku, model, farbu, EČV a kategóriu vozidla
zo snapshotu v `BookingView`. Priemer a počet hodnotení poskytuje server pre vodiča zo snapshotu.
Terminálny stav COMPLETED a ABORTED použije
zodpovedajúcu ukončenú rezerváciu, ak existuje snapshot. Neskoršia zmena profilu, fotografie
alebo auta nemení uložené priradenie. SEARCHING identitu nezobrazuje. Starší detail môže pri
aktívnej jazde doplniť vozidlo z autorizovaného assignment čítania.

`GET /api/v1/bookings/{bookingId}/driver-image` overuje rolu a vlastníctvo jazdy. Android posiela
Customer bearer.
Klient akceptuje referenciu viazanú na to isté UUID a veľkostne ohraničené PNG. Zobrazenie používa
pamäť aktuálneho detailu, s avatarom pri chýbajúcom alebo nedostupnom obrázku. Chýbajúcu adresu
nahrádza názov bodu alebo jeho potvrdené súradnice. Nedostupné polia identity zostávajú prázdne
alebo označené ako nedostupné.

`BookingView.payment` a `GET /api/v1/bookings/{bookingId}/payment` používajú existujúci owner receipt
aj s voliteľným `reconciliation`.
Konečná serverová suma v EUR vrátane DPH a platobná metóda sú oddelené od platobného stavu.
AUTHORIZED čaká na inkaso, CAPTURED potvrdzuje inkaso, VOIDED označuje zrušenú autorizáciu
a REFUNDED vrátenú platbu. Pri UNKNOWN, REVIEW alebo prebiehajúcej reconciliácii úhrada
zostáva nepotvrdená. Sandbox a historické DEMO majú vlastné označenia.

Dokončený detail môže dostať voliteľné `routeGeometry` s plánovanou cestnou geometriou.
Pri jej neprítomnosti používa potvrdené body a dostupný textový detail. Potvrdené body a cena
prichádzajú z bookingu. [Kontrakt V63](google-routes-pricing.md#aktuálny-kontrakt-v2).

`POST /api/v1/bookings/{bookingId}/rating` prijíma `{"stars":1}` až `{"stars":5}`.
Backend overuje rolu, vlastníctvo, COMPLETED, priradeného vodiča a jedinečnosť. Zákazník
vyberie počet hviezdičiek a výslovne ho potvrdí. Preskočenie platí v otvorenom detaile.
Po odoslaní alebo strate odpovede sa stav odvodzuje z autoritatívneho detailu. Automatický
POST replay sa nevykonáva. Po uložení je hodnotenie zobrazené iba na čítanie.

„Pomoc a podpora“ z detailu otvára existujúce FAQ a návrat otvorí pôvodnú jazdu.
Presný kontakt vodiča, schválený kontakt podpory, incidentový postup a retencia sú PENDING
pod DEC-07. [Kontroly a aktivačné brány](../STATUS.md#demo-05).

## Historický kontrakt I25-B

Home → Moje jazdy otvára ACTIVE zoznam. Podporuje viac samostatných objednávok a detail podľa bookingId.
História používa HISTORY, limit20 a opaque nextCursor. Nový refresh zahodí pôvodnú query generation;
stránky sa deduplikujú podľa bookingId a opakovaný cursor je protokolová chyba. Zoznam neobsahuje adresy,
vodiča ani ETA, pretože BookingListItem ich neposkytuje. Detail sa vždy načíta autorizovaným GET.
Žiadne serverové jazdy ani ich presné body sa neukladajú do Room, DataStore alebo Bundle.

Jediný shell vlastní destination, vybraný bookingId a návratový scope. Activity vlastní RideViewModel.
Odchod zo screen, ON_PAUSE/STOP alebo session boundary zastavia jeho jedinú GET slučku.
ON_RESUME najskôr prejde existujúcou serverovou revalidáciou relácie. Viditeľný detail potom obnovuje
autorizovaný BookingView po5s; pri chybe interval rastie10/20/30s. Terminálny alebo neznámy status
polling ukončí. Zlyhané čítanie označí posledný potvrdený stav ako neaktuálny a vypne business akcie.
List sa obnovuje explicitne, bez background service alebo Customer FCM.

| Server | Prezentácia |
|---|---|
| SEARCHING | Hľadáme dostupného vodiča. |
| ASSIGNED | Vodič prijal jazdu. |
| ARRIVED | Vodič dorazil. |
| IN_PROGRESS | Jazda prebieha. |
| COMPLETED | Jazda bola dokončená. |
| CANCELLED | Objednávka bola zrušená. |
| EXPIRED | Hľadanie vodiča sa skončilo. |
| ABORTED | Jazda bola ukončená. |
| WAITING_PAYMENT | Objednávka čaká na platbu; mimo CASH create flow. |
| Budúci neznámy | Stav jazdy zatiaľ nepoznáme; bez business akcií. |

Mapa zobrazuje iba potvrdené booking stops, bez dopočítanej cestnej geometrie alebo live polohy vodiča.
Pri default-off Google zostáva pravdivý fallback a čitateľný prehľad súradníc. BookingView neobsahuje adresy.
Spodný C2/Lato panel uvádza stav, serverovú cenu, kategóriu, čas vytvorenia a Hotovosť (nikdy PAID).
Pri veľkom písme/landscape sa celý obsah posúva, aby sa akcie dali dosiahnuť.

Assignment sa žiada iba po ASSIGNED/ARRIVED/IN_PROGRESS. Strict parser overí identitu bookingu,
status, driverId a skutočné VehicleIdentification polia. Zobrazuje značku/model/EČV/kategóriu;
pri chybe sa vozidlo skryje a potvrdený booking status zostane. Žiadne telefóny, fotografie, rating,
garantovaný príchod, fake vozidlo alebo tracking endpoint.

Zrušenie je dostupné len z čerstvého SEARCHING a po dialógu. Process-wide BookingCommands
odošle presne jeden prázdny POST /cancel, bez Idempotency-Key a bez automatického refresh/retry replay.
Po odpovedi, konflikte aj response loss nasleduje GET detail. Výsledok môže byť CANCELLED alebo napríklad
ASSIGNED, ak ACCEPT vyhral. Pri nedostupnom GET zostáva výsledok zrušenia neznámy a dostupné je overenie.
Back ani dismiss dialógu nerušia serverovú objednávku. Po process death sa jazdy načítajú cez list/detail;
cancel command sa automaticky neobnovuje ani neopakuje.

[Oddelené gates a evidencia](../design/cust03-evidence/README.md). Vizuálne schválenie PENDING,
fyzický TalkBack/OEM OPEN, D2B/D2-LIVE BLOCKED. I26: produkčná prevádzka a ďalšie explicitne schválené integrácie.
