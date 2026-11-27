# I15 — Secure Booking Fulfillment Details

Základ `dev` / `5e64d00`. Dva nové read-only endpointy dopĺňajú údaje potrebné pri vyzdvihnutí.
Existujúce BookingView, BookingListItem, DriverBookingView, OfferView a AdminOfferReceipt zostávajú nezmenené.
Nevzniká nový stavový writer, GPS/tracking, matching ani frontend.

## HTTP kontrakty a DTO

`GET /api/v1/bookings/{bookingId}/assignment`, iba živý CUSTOMER vlastniaci Booking:

```json
{
  "bookingId": "uuid",
  "status": "ASSIGNED",
  "driverId": "uuid",
  "vehicle": {
    "vehicleId": "uuid",
    "registrationNumber": "BA123AB",
    "brand": "Test",
    "model": "Car",
    "category": "ECONOMY"
  }
}
```

Príklad používa iba syntetické hodnoty. bookingId/driverId/vehicleId sú UUID; ostatné polia sú strings.
`status` je skutočný serverový ASSIGNED, ARRIVED alebo IN_PROGRESS.
DriverId identifikuje resource, nie verejný osobný profil. Backend nemá driver meno;
nevzniká displayName odvodený z e-mailu. Žiadny driver accountId, kontakt, online flag,
Fleet membership, approval audity, financie, GPS alebo ETA.

`GET /api/v1/drivers/me/active-booking/customer-contact`, iba vlastný schválený DRIVER s aktívnou prijatou jazdou:

```json
{
  "bookingId": "uuid",
  "customer": {"name": "Test Customer", "phoneNumber": "+421900000000"}
}
```

bookingId je UUID; name/phoneNumber sú strings z immutable Booking snapshotu. Žiadny customer
accountId, e-mail, quote JSON, cena, história alebo auditné ID. Presné zastávky sa neduplikujú:
existujúci `/api/v1/drivers/me/active-booking` má svoj pôvodný kontrakt.
Contact endpoint neprijíma bookingId/driverId/offerId ako oprávnenie; vždy sám vyhľadá vlastnú ACTIVE rezerváciu.

## Authorization a status politika

| Booking status | Customer assignment | Driver customer-contact |
|---|---|---|
| SEARCHING | 404 | 404 bez vlastnej aktívnej jazdy |
| ASSIGNED | áno, iba vlastník | áno, iba prijímajúci schválený vodič |
| ARRIVED | áno, iba vlastník | áno, iba prijímajúci schválený vodič |
| IN_PROGRESS | áno, iba vlastník | áno, iba prijímajúci schválený vodič |
| COMPLETED | 404 | 404 pre skončenú jazdu |
| CANCELLED | 404 | 404 pre zrušenú jazdu |
| EXPIRED | 404 | 404 pre expirovanú jazdu |
| ABORTED | 404 | 404 pre prerušenú jazdu |
| WAITING_PAYMENT | 404 | 404 pre tento stav |

Driver contact je endpoint aktuálnej vlastnej jazdy: po dokončení A a prijatí B vracia iba B.
Historický ACCEPTED offer po release nezakladá oprávnenie na kontakt A. Pokiaľ vodič má inú aktívnu
jazdu, jeho `/me/.../customer-contact` prirodzene patrí tejto jazde, nie zadanému starému UUID.
WAITING_PAYMENT nie je implementovaný creation/transition flow; oba nové Booking dotazy používajú
výslovný whitelist troch aktívnych stavov, preto sa ani prípadná legacy WAITING_PAYMENT história nesprístupní.

SecurityConfiguration má explicitné GET matchery: assignment → CUSTOMER, contact → DRIVER.
Žiadna ADMIN/Fleet-manager výnimka. ADMIN bez požadovanej vlastnej CUSTOMER/DRIVER identity nemá prístup.
GET nepridáva CSRF výnimku; cookie aj Bearer používajú existujúce živé serverové sessions a mixed-credential guard.

Application authorization je nezávislá od matcherov:

- Bookings ownFulfillmentStatus odvodí skutočný účet cez CustomerService.currentAccountId:
  živá session, aktívny overený účet a aktuálna CUSTOMER rola; SQL navyše filtruje owner_account_id.
- Drivers currentApprovedDriver odvodí vlastný účet zo živej session, vyžaduje aktuálnu aktívnu DRIVER rolu
  a vlastný APPROVED profil. Neprijíma klientsky driverId.
- Neexistujúci/cudzí Booking, nesprávny stav, chýbajúca rezervácia alebo chýbajúci receipt majú rovnaké 404.

## Accepted reservation invariant

Dispatch vlastní kapacitu a accepted offer receipt. Čítanie vyžaduje:

1. Skutočnú ACTIVE rezerváciu vybranú podľa Booking ID alebo serverového vlastného Driver ID.
2. Existujúci DispatchRepository.acceptedReceipt: rovnaké offerId, bookingId, driverId a vehicleId,
   offer v ACCEPTED, responded_at = reservation.created_at a zodpovedajúci DRIVER ACCEPTED audit.
3. Existujúci BookingRepository.assignmentTime: ASSIGN audit pre bookingId, driverId a reservationId
   s rovnakým časom ako prijatá rezervácia.
4. Booking v podporovanom aktívnom stave; customer navyše vlastní tento Booking.

Nevzniká druhý význam ACCEPTED. V13 composite FK, unikátne ACTIVE indexy a V18 deferred receipt
integrita ostávajú autoritou. V19 chráni historický offer/assignment context; V23 ADMIN creation audit sa nemení.
Samotná ponuka OFFERED alebo historický ACCEPTED záznam bez ACTIVE kapacity nestačia.

## Zdroje dát, OFFLINE a administratívne zmeny

Contact vyberá iba `booking.contact_name/contact_phone`, žiadny aktuálny Customer profil.
Neskoršie editovanie profilu nemení existujúci snapshot. Customer assignment query kontakt vôbec nenačítava.

Vehicle ID pochádza iba z prijatej rezervácie. Vehicles vystaví úzky application read
VehicleIdentification: vehicleId, registrationNumber, brand, model, category. Runtime identifikačné
polia vozidla nevie prepisovať; existing V6 grants/HTTP commands menia iba prevádzkový stav.
Nový vehicle snapshot ani migrácia nie sú potrebné. Súčasný driver_vehicle_assignment sa pri fulfillment čítaní nepoužíva.

OFFLINE ani výmena súčasného assignment na vozidlo B neodstránia oprávnenie schváleného vodiča
k stále ACTIVE prijatej jazde s vozidlom A. Zákazník vidí A. Dnešná Fleet/vehicle operational eligibility
sa nezamieňa za identitu už prijatej rezervácie. Suspendovaný Driver kontakt nedostane (404), no GET
neuvoľní kapacitu ani nezmení Booking. Deaktivovaný účet/revokovaná rola/session zablokujú vlastný prístup.
Zákazník môže na stále aktívnej jazde naďalej identifikovať rezervované vozidlo aj počas Driver suspension.
Zmena oprávnenia zákazníka sama neruší aktívnu jazdu: kontakt pre stále autorizovaného prideleného vodiča
sa riadi jeho vlastným oprávnením a aktívnou rezerváciou; administratívne ukončenie patrí existujúcemu abort.

## Konzistencia, moduly a žiadne mutácie

BookingFulfillmentReads v Dispatch orchestruje iba owning application rozhrania Bookings/Drivers/Vehicles
plus vlastný DispatchRepository. Controller je tiež v Dispatch, hoci customer URL je pod /bookings.
Bookings, Drivers ani Vehicles nezískavajú reverse dependency na Dispatch repository.

Obe operácie sú v jednej read-only REPEATABLE_READ transakcii. Nie sú v nich explicitné row/advisory locky,
rezervovanie, audit INSERT, zmena stavu alebo spúšťanie workerov. SQL sú bounded single-resource lookupy
cez Booking/Vehicle/Driver PK a existujúce ACTIVE reservation/receipt indexy. Žiadne listovanie všetkých účtov.

Prístupová politika sa vyhodnocuje v snapshote požiadavky. Ak GET začal pred accept, môže vrátiť 404
aj keď accept počas neho commitol. GET začatý pred complete/abort môže dokončiť konzistentný aktívny
snapshot; nový GET po terminálnom commite už vráti 404. Rovnaký limit sa týka in-flight zmien oprávnenia.
Už odoslaný kontakt sa nedá spätne odvolať; klient musí rešpektovať terminal/401/403/404 pri ďalšom čítaní.
Read nesmie skombinovať starú ACTIVE rezerváciu s novým Booking statusom alebo kontaktom inej jazdy.

## Privacy, chyby a kompatibilita

Všetky úspešné aj chybové odpovede majú `Cache-Control: no-store`.
Chyby používajú len `{status,code,message}`:

- 401 UNAUTHENTICATED: chýbajúca/neplatná/revokovaná session alebo neaktívny účet podľa existujúceho filtra.
- 403 FORBIDDEN: chýbajúca alebo revokovaná CUSTOMER/DRIVER rola.
- 404 FULFILLMENT_NOT_FOUND: neexistujúci/cudzí/neprístupný detail, chýbajúci accepted/assignment receipt,
  žiadna ACTIVE rezervácia alebo neschválený/missing vlastný Driver profil.
- 503 DISPATCH_UNAVAILABLE: bezpečne spracovaný výpadok Bookings/Dispatch/Drivers/Vehicles read store.
  Identity filter si zachováva vlastné IDENTITY_UNAVAILABLE pri výpadku ešte pred controllerom.
- 400 INVALID_REQUEST: neplatný path UUID; existing mixed cookie/Bearer používa AMBIGUOUS_CREDENTIALS.

404 body je rovnaké pre cudziu aj neexistujúcu objednávku. Nie je 200 s prázdnym kontaktom.
Nové DTO majú redacted toString; handler nevypisuje SQL, kontakty alebo celé payloady.
Queue, Candidate DTO, orientačný OfferView ani AdminOfferReceipt nedostávajú nový kontakt či presný pickup.
Pôvodný owner Booking detail/história ostávajú podľa pôvodných práv dostupné aj po skončení jazdy.

## Testy a HTTP E2E

BookingFulfillmentIntegrationTest má vlastnú disposable PostgreSQL 17 Testcontainers DB, runtime taxido_app,
syntetické identity/session bootstrap, testovaciu tarifu a lokálny OSRM stub. Produktové profile/quote/CASH
booking, I13 discovery, I14 create, DRIVER accept aj ARRIVE/START/COMPLETE idú cez HTTP.
Pred accept sú fulfillment detaily nedostupné; po accept ich dostane iba správny customer/driver;
po completion sú nedostupné a pôvodný owner detail/história fungujú. Žiadny interný offer bridge alebo platený Google.

Testy pokrývajú aktívne aj terminálne stavy, foreign/unknown parity, cookie/Bearer a role/session revocation,
Driver suspension, OFFLINE/reassignment, immutable contact pri zmene profilu, Fleet colleague/losing offer,
release a jazdu A→B, missing/nesúlad receiptov, no-store, minimálne JSON polia, bezpečné 503 a no-write snapshoty.
Pri súbehoch sa GET pozastaví po čítaní v skutočnej REPEATABLE_READ transakcii, HTTP writer medzitým
commitne a GET musí zostať konzistentný; ďalší GET vidí nový stav. Testuje sa aj application role hranica bez HTTP matcherov
so skutočnou serverom overenou ADMIN session, bez zmeny produkčných authorization pravidiel.

Výsledky cielených sád, úplného verify, E2E a zoznam súborov: [evidencia](booking-fulfillment-evidence/README.md).
Reprodukcia používa existujúci [Linux Maven runner](google-routes-pricing.md) s anonymným Linux target volume;
po cielených testoch `sh mvnw -B -ntp verify` bez skip flags vrátane JAR repackage.
Žiadna migrácia, nový grant ani zmena V1–V23. Historické dôkazy sa neprepisujú.

<a id="driver-ride-history"></a>
## DEMO-04-H Driver história jázd

| Read | Kontrakt |
|---|---|
| `GET /api/v1/drivers/me/bookings/history?page=0&size=10` | `{items,page,size,hasMore}`. Veľkosť 1–10, stránka 0–10000, poradie `released_at DESC, booking_id DESC`. Každá položka obsahuje identifikátor, stav, časy, kategóriu, `grossTotal`, menu, metódu a štítky pickup/dropoff. Prázdna história vracia `items:[]`. |
| `GET /api/v1/drivers/me/bookings/history/{bookingId}` | `{ride,vehicle,payment}`. `ride` pridáva zoradené VIA zastávky, ak boli uložené. `vehicle` je V41 snapshot popisu a EČV alebo `null`. `payment` je `{status,mode,environment,reconciliation}`, s `UNRECORDED` pri chýbajúcom potvrdení a voliteľným `UNKNOWN` alebo `REVIEW` pri otvorenej CAPTURE/VOID/REFUND operácii. |

Obe čítania používajú existujúcu autorizáciu DRIVER, schválený profil odvodený zo session
a `Cache-Control: no-store`. Neplatná stránka vracia 400, chýbajúca autentifikácia 401,
iná rola alebo neschválený profil 403. Cudzí alebo neexistujúci booking vracia rovnakú 404
`BOOKING_NOT_FOUND`. ONLINE a aktuálne pridelené vozidlo sa na čítanie nevyžadujú.

`BookingFulfillmentReads` používa read-only repeatable-read transakciu. Dispatch vyžaduje
vlastnú RELEASED rezerváciu s dôvodom RIDE_COMPLETED alebo RIDE_ABORTED a zhodný ACCEPTED
receipt. Bookings potvrdzuje rovnaký driver/reservation/time cez ASSIGN receipt a terminálny
stav COMPLETED alebo ABORTED. `endedAt` je čas uvoľnenia rezervácie. Údaje kategórie, ceny
a metódy sú zo zmrazených údajov bookingu. Zmena vozidla alebo administratívne preradenie
pred jazdou preto spätne nezmení atribúciu. Neprijaté ponuky, CANCELLED a EXPIRED rezervácie
sú mimo histórie. Dostupná jazda zostáva čitateľná počas potvrdenia platby.

Platby dodáva vlastná application hranica Payments z uloženého receiptu a interného stavu
reconciliation. Páruje sa až po overení vlastníctva. AUTHORIZED, CAPTURED, VOIDED a historické
DEMO majú vlastné významy. Odpoveď neobsahuje kontakty, identity zákazníka, GPS, súradnice,
identifikátory providera ani platobné odkazy. Earn-01 číta historický ledger vlastným API.
Implementácia a overenie nasadenia majú samostatné brány. [Evidencia](../STATUS.md#demo-04-h).

## Otvorené obmedzenia

I16/I17/I18 frontend zostáva mimo scope. Klient má načítať detaily až po potvrdenom accept/aktívnom stave,
pri 401/403/404 kontakt odstrániť a neukladať ho do trvalej cache. I15 neposkytuje Driver meno, GPS, ETA,
push ani historický kontakt vodičovi. Nová contact URL vždy patrí aktuálnej vlastnej jazde.
