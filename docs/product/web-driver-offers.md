# I17 — Driver Web: profil, dostupnosť a ponuky

Dátum: 26. 10. 2026. I17 je používateľský web vodiča nad existujúcimi DRIVER HTTP hranicami. I16 zostáva interný manuálny fallback a integračný nástroj. Cieľový automatický matching a distribúcia ponúk sú samostatnou budúcou backendovou etapou; UI nepredpokladá človeka pri každom pridelení.

## Audit, skutočné kontrakty a hranice

Audit vychádzal z aktuálnych DriverController/DriverService, DriverOfferController/DispatchService, DriverBookingController, Java recordov DriverView/VehicleView/AssignedVehicleView/OfferView/OfferPage/AcceptanceView/DriverBookingView, SecurityConfiguration a driver/dispatch/identity integračných testov. Porovnané boli roadmap, gap analýza, presence, authentication, I16 a fulfillment dokumenty. Java je zdroj pravdy.

Zistené dokumentačné rozdiely:

- Historická I12 dokumentácia tvrdí, že verejný ADMIN create-offer endpoint ešte neexistuje; dnes je implementovaný I14 a používa ho I16. Historické I12/I16 dôkazy sa neprepisujú.
- DRIVER OfferPage je `{items,page,size,hasNext}` s page 0–10000 a size 1–100 (default 20); nepoužíva I16 opaque cursor. Medzi stránkami nie je garantovaný konzistentný snapshot.
- `GET /drivers/me/active-vehicle` pri chýbajúcom assignment vracia 404 ACTIVE_VEHICLE_NOT_FOUND, nie null/204. Pri chýbajúcom profile je 404 DRIVER_NOT_FOUND. VehicleView JSON neobsahuje pomocnú Java metódu `eligible()`.
- DriverBookingView obsahuje aj presné stops. I17 z tohto response uchová iba bookingId, status, driverId, vehicleId, arrivedAt a startedAt; stops ani zákaznícky kontakt nezobrazuje a nepersistuje. Contact endpoint z I15 sa vôbec nevolá.
- Accept a decline pripúšťajú prázdne telo. I17 neposiela body ani Idempotency-Key; backend replay sa riadi pôvodným offerId a živým vlastníctvom.

Nevznikol nový produkčný endpoint, auth systém, migrácia, dependency, matching engine alebo lifecycle writer.

## Obrazovky a organizácia

`/vodic` zobrazuje vlastný profil, schválenie a časy, samostatnú dostupnosť ONLINE/OFFLINE, aktuálne vozidlo a assignment históriu. Vozidlo má vlastné approval, activity, category, EČV a kapacitu; žiadne vymyslené vodičské meno. Chýbajúci profil alebo aktívne vozidlo má explicitný stav. Samotný ONLINE nevyjadruje eligibility ani voľnú kapacitu. Pre ONLINE UI vyžaduje čerstvý APPROVED profil a server podmienky znovu overuje; vozidlo nie je serverovou podmienkou samotného presence.

`/vodic/ponuky` má samostatnú stránku ponúk a detail. Pagination mení page pri size=20, prvá stránka sa obnoví ručne. Detail sa číta až po otvorení konkrétnej ponuky, je keyed podľa offerId a invaliduje výber pri zmene kontextu. Zobrazuje uložený aj efektívny stav, actionable, všetky serverové časy/dôvody a približný textový prehľad trasy. `APPROXIMATE_0_01_DEGREE` je výslovne zaokrúhlená oblasť, nie presný pickup ani navigácia. Žiadna mapa/GPS/ETA sa nepridáva.

Iba čerstvý detail s actionable=true a známym OFFERED/effective OFFERED sprístupní prípravu accept/decline. Každé rozhodnutie vyžaduje vlastný pomenovaný confirmation panel s offerId/bookingId a samostatné potvrdenie. Čas expirácie je serverový timestamp; žiadny countdown ani timeout neautorizuje rozhodnutie a klient neprepisuje stav.

`/vodic/aktivna-jazda` obnovuje minimálnu aktívnu rezerváciu a vysvetľuje hranicu I18. Po potvrdenom accept je k dispozícii ASSIGNED receipt a odkaz na túto routu. UI nemá arrive/start/complete ani contact ovládanie. Historický AcceptanceView opisuje ASSIGNED v čase potvrdenia; aktuálny stav sa nezávisle číta z active-booking.

`web/src/features/driver/` obsahuje API/parsing, DriverWorkspace s lokálnym feature kontextom, dashboard/active panel, offers/detail, `useDriverRead`, `useDriverCommands`, striktne parsované pending metadata a CSS nad existujúcimi tokenmi. Nevzniká druhá globálna server cache alebo session. DriverWorkspace je vnorený pod pôvodným DriverLayout/RequireRole.

## Použité HTTP API

| Metóda a cesta pod `/api/v1` | Úloha |
|---|---|
| GET `/drivers/me` | DriverView, approval/presence a recovery po strate PATCH |
| GET `/drivers/me/vehicles` | AssignedVehicleView[] s vnoreným VehicleView |
| GET `/drivers/me/active-vehicle` | Aktuálne priradené vozidlo alebo dokumentovaný 404 |
| PATCH `/drivers/me/presence` | Presne `{online:boolean}`, 200 DriverView |
| GET `/drivers/me/offers?page=0&size=20` | Vlastný page/size zoznam |
| GET `/drivers/me/offers/{offerId}` | Čerstvý OfferView a command reconciliation |
| POST `/drivers/me/offers/{offerId}/accept` | Bez body/key, 200 AcceptanceView |
| POST `/drivers/me/offers/{offerId}/decline` | Bez body/key, 200 OfferView |
| GET `/drivers/me/active-booking` | Minimálna projekcia aktívnej jazdy, 404 ACTIVE_BOOKING_NOT_FOUND |

Runtime validácia vyžaduje mandatory polia, UUID, booleany, explicitné nullable timestamps, UTC Instant vrátane kalendárnych dní, page/size/hasNext, kategórie a poradie/range približných bodov. AcceptanceView musí zodpovedať pôvodnému acceptedOfferId, bookingId, driverId aj vehicleId. Nesúlad je nepotvrdený protokolový výsledok, nikdy optimistický ASSIGNED. Neznáme offer stavy/dôvody sa bezpečne zobrazia ako text a nevytvoria nové povolené akcie.

## Foreground polling a konzistencia

Klientska voľba je **10 sekúnd po dokončení predchádzajúceho čítania** pre offer list, otvorený offer detail a active-booking. Nie je to backend SLA/kontrakt. Každý resource má vlastný synchronický single-flight guard, controller a cleanup. Na offers stránke sú najviac tri nezávislé read streamy; profil/vozidlá sa automaticky načítajú pri otvorení a po príkaze, inak majú ručný refresh.

Hidden tab ruší GET, zastaví timer a zneplatní freshness. Visibility návrat a online/reconnect spustia nové čítanie po ukončení predchádzajúceho flight. 503/network má backoff 20/40/60 sekúnd, maximum 60; úspech ho resetuje. 401/403 zastavia citlivý workspace; detail 404 zastaví automatický poll daného chybného resource a má ručný refresh. Serverom definované empty active/profile/vehicle 404 sú odlíšené od iných HTTP chýb.

Počas mutácie alebo reconciliation sa feature reads pozastavia a potom znova načítajú. Oneskorené odpovede sa ignorujú aj pri transporte, ktorý ignoruje abort. Zmena loader/resource/offer/account okamžite odpojí staré hodnoty od fresh ovládania. Pri chybe čítania sa staré dáta nepovažujú za aktuálne. Polling nikdy neposiela POST/PATCH.

## Idempotency, neisté výsledky a recovery

Pred príkazom sa uloží minimálny account-scoped sessionStorage intent: operation, accountId, driverId, čas; pri ponuke offerId/bookingId/vehicleId, pri presence boolean. Žiadne coordinates, kontakty, payload snapshots, cookies ani credentials. Storage hint nie je dôkaz commitu. Ak úložisko nemožno bezpečne prečítať/zapísať, nové mutácie zlyhajú closed pred HTTP.

Globálny feature flight lock zabráni dvojitému submitu aj náhradnému rozhodnutiu počas neistého výsledku. Konkrétny offerId a druh príkazu sa nemenia pri navigácii alebo pri novom výbere. Pending intent prežije reload v tej istej karte/účte; po obnove sa automaticky robí iba read reconciliation.

- **Accept response loss:** GET pôvodného offeru a active-booking. Iba ACCEPTED offer a zodpovedajúca aktívna jazda s rovnakým booking/driver/vehicle potvrdia prijatie cez reads. 404 alebo iná aktívna jazda výsledok nepotvrdzujú. Ak výsledok ostáva neistý, operátor/vodič môže overiť čítaním alebo explicitne zopakovať pôvodný accept. Žiadny accept inej ponuky ako náhrada.
- **Decline response loss:** DECLINED pôvodného offeru potvrdí odmietnutie. Inak zostáva pôvodný intent, prípadne sa terminálny serverový stav zrozumiteľne odlíši od úspechu pôvodného príkazu.
- **Presence response loss:** Pred ďalším rozhodnutím sa číta vlastný DriverView. Iba overený aktuálny online stav sa zobrazí ako potvrdený; neexistuje lokálne preklopenie checkboxu ani automatický PATCH retry.
- **409:** Reconciliation obnoví offer detail a active-booking; invalidácia následne obnoví list/profil. Prvé definitívne odmietnutie môže uvoľniť nový vedomý výber; už nepotvrdený recovery intent ostáva naviazaný na pôvodnú operáciu do overenia. Persistovaný terminálny stav sa odlíši od iba efektívnej dočasnej nedostupnosti.

OFFLINE neukončí prijatú jazdu a neuvoľní kapacitu. Accepted replay zostáva serverovou operáciou nad pôvodnou ponukou, aj keď sa neskôr zmení eligibility. Klient nevytvára rezerváciu ani druhý stavový automat.

## Security a UX

Všetky doménové requesty používajú existujúci AuthSession.request: same-origin cookie session, CSRF bootstrap/rotáciu, no-store, koordinovaný refresh, session generation a AbortSignal. Unsafe príkazy sa po refreshi automaticky nereplayujú. Feature nenastavuje Authorization/CSRF a nečíta HttpOnly cookies. Každý request naďalej kontroluje serverová živá DRIVER authorization; ADMIN-only/CUSTOMER/anonymous nezískajú DRIVER zónu. Navigácia vychádza zo serverovej `/me` identity.

Logout, account/role switch, unmount a 401/403 odpoja citlivý obsah aj požiadavky. Pending hinty sú izolované účtom. Chyby používajú lokálny text + skutočný HTTP status/code, bez serverového HTML. Zachovaný je light/dark, focus, keyboard, status/alert, pomenované potvrdenia a 44 px ovládanie; testované sú aj malé viewports a 200 % text.

## Dôkazy a limity

[Samostatná I17 evidencia](web-driver-evidence/README.md) oddeľuje mock browser testy od skutočného Spring/PostgreSQL/browser E2E. Reálne provisioning operácie používajú existujúce HTTP, I14 ADMIN offer je iba integračný fallback. Testuje sa druhý vodič, jedna ACTIVE rezervácia, reload, decline a strata skutočnej odpovede až po commite. Neexistuje interný DispatchService.offer bridge.

Lokálny pending hint nie je cross-device command register. Po vymazaní storage klient pôvodný zámer nevie rekonštruovať; serverové reads však zostávajú autoritou. Bez aktuálnej aktívnej jazdy nemusí ACCEPTED offer sám potvrdiť dnešný ASSIGNED stav; bezpečný pôvodný POST replay môže obnoviť historický receipt. I18 lifecycle/fulfillment a I19 úplný gate zostávajú samostatné etapy. Produkčné Google, matching ani dispatch nastavenia sa neaktivovali.
