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
respondedAt?, reasonCode?, unavailabilityReason?, vehicleCategory, routePrecision, routePreview.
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
úspech obnoví základ. Nejde o garantované doručenie v 20 s response window. Bez siete sa ponuka
môže zmeškať; aplikácia nemení response window ani nevytvára background poll.

PAUSE/STOP, logout, role/epoch zmena a disposal rušia loop aj command job. Návrat spúšťa nové čítanie.
Mutácie/reconciliation pozastavia read loop; návrat revaliduje zoznam/detail/active. Aktuálny offerId,
page, foreground generácia a session epoch bránia oneskorenému výsledku znovu povoliť akciu.
Prvý read failure zneplatní fresh detail a confirmation. DRIVER 403 zastaví GPS a overí `/me`.

UI má empty/error/refreshing stav, skutočné stránkovanie, uložený aj efektívny status a expiry countdown.
Countdown nič neautorizuje. Príprava ACCEPT/DECLINE načíta detail; samostatný pomenovaný confirmation
panel uvádza konkrétnu ponuku aj booking. Potvrdenie znovu číta tú istú ponuku a vyžaduje actionable.
Double tap alebo opačné rozhodnutie nemôže obísť process-wide command mutex. Počas neistoty je
možný iba read reconciliation alebo výslovný retry pôvodného intentu.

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
| DECLINE | GET pôvodného offeru; iba skutočný DECLINED vyrieši decline, EXPIRED/REVOKED nie |
| ACCEPT | GET pôvodného offeru + active-booking; ACCEPTED a zhodný booking/driver/vehicle s respondedAt potvrdia pôvodné prijatie |

404, iná aktívna jazda alebo iný terminálny stav zostávajú neisté. Uložený intent sa nemení pri
výbere inej ponuky. Výslovný retry musí byť rovnaký PendingCommand; posiela rovnakú operáciu a offerId.
Prvé definitívne HTTP odmietnutie môže intent uvoľniť; odmietnutie retry už neistého intentu ho
neprehlási za úspech. NETWORK/503/PROTOCOL sa automaticky nereplayujú, iba čítajú.

Po reštarte najprv prebehne I20 bootstrap/refresh/`/me`, až potom account-scoped pending restore.
Samotný bootstrap neposiela business POST/PATCH. Súhlas GPS sa neobnoví. Host gate overuje nový PID,
nezmenený ciphertext pôvodného pending intentu a nezmenený počet business mutácií počas bootstrap.
Obnova neúspešnej/ROTATING auth session zostáva pôvodným I20 fail-closed postupom.

## Otvorené hranice

I22 doplní vlastný bezpečný fulfillment UI a lifecycle príkazy nad aktívnou jazdou. I21 nevolá
ARRIVE/START/COMPLETE ani contact endpoint. Background GPS, FCM/device registration, spoľahlivé
doručovanie pri zamknutej obrazovke, OEM power policies a živé Google kvóty sú samostatné kontrakty.
