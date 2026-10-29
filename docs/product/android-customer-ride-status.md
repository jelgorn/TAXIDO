# Customer Android — serverový stav jazdy (I25-B)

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
