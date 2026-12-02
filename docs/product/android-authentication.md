# I20 — MOBILE bearer authentication

27. 10. 2026. Zdroj pravdy: `IdentityController`, `IdentityService`, `RefreshSessionService`,
`OpaqueTokenAuthenticationFilter`, `SessionTransport.MOBILE`, aktuálny `configuration/SecurityConfiguration`
a `IdentityIntegrationTest` / `RefreshSessionIntegrationTest`. Web cookie kontrakt sa neportoval.

## HTTP kontrakt

| Operácia | Request | Success |
|---|---|---|
| Login | POST `/api/v1/auth/login`, JSON `email`, `password`; bez Authorization/Cookie/CSRF | **200** `accessToken`, `tokenType: Bearer`, `expiresAt`, `refreshToken`, `refreshExpiresAt` |
| Refresh | POST `/api/v1/auth/refresh`, iba JSON `refreshToken`; bez Authorization/Cookie | **200**, oba nové tokeny a ich timestamps |
| Me | GET `/api/v1/auth/me`, iba `Authorization: Bearer <access>` | **200** `accountId` UUID, `email`, `roles` zo servera |
| Logout v klientovi | POST `/api/v1/auth/logout`, iba JSON `refreshToken`, bez Authorization | **204**, revokácia rodiny |
| Alternatívny serverový logout | POST `/api/v1/auth/logout`, platný bearer, bez refresh body | **204**; overený backend testom, klient používa predchádzajúci variant |

Opaque access aj refresh majú 43 base64url znakov. Nie sú JWT a roly sa z nich nečítajú.
Access má serverový TTL 15 minút; refresh má vlastnú aj family absolute expiráciu.
Refresh revokuje predchádzajúci access. Replay spotrebovaného refreshu vedie k 401 a revokácii rodiny.

Overené negatívne kontrakty: login 401 `INVALID_CREDENTIALS`; refresh 401 `INVALID_REFRESH`;
chýbajúca/neplatná bearer session 401 `UNAUTHENTICATED`; malformed request 400; bearer + refresh
body pri logout alebo Authorization pri refresh 400 `AMBIGUOUS_CREDENTIALS`; cookie na MOBILE
auth 401, bearer + auth cookie 400; neoprávnený business prístup 403 `FORBIDDEN`; rate limit
429 `RATE_LIMITED`; identity store outage 503 `IDENTITY_UNAVAILABLE`. Adapter rozlišuje aj 409
pre budúce business requesty; I20 si nevymýšľa auth endpoint s 409.

`MobileHttpApi` je jediný transport: OkHttp, JSON, connect 10 s, read/write 15 s, call 25 s,
response limit 64 KiB. Redirects a connection retry sú vypnuté; cookie jar je `NO_COOKIES`.
Všetky request bodies sú `one-shot`: samotné vypnutie connection retry nestačí proti OkHttp
503 `Retry-After: 0` follow-up. Auth aj business mutácie sú chránené HTTP kontraktovým testom;
rozhodnutie vychádza aj z [implementácie OkHttp 5.5.1](https://github.com/square/okhttp/blob/parent-5.5.1/okhttp/src/commonJvmAndroid/kotlin/okhttp3/internal/http/RetryAndFollowUpInterceptor.kt).
Žiadny OkHttp authenticator ani refresh interceptor. Success musí mať správny status, JSON MIME,
štruktúru, Bearer tokenType, neprázdne známe role, striktne zapísané UUID a platné budúce timestamps.
Nesprávna success odpoveď je `PROTOCOL`, nie session. Serverové message/body sa nezobrazujú
a nedostanú sa do exceptions/logov. Chyby sú normalizované do pevného `Failure` enumu.

## Session a generácie

| Stav | UI a povolený ďalší krok |
|---|---|
| BOOTSTRAPPING | Bez identity; načítanie secure storage |
| ANONYMOUS | Login; busy substate počas explicitného loginu |
| AUTHENTICATED | Len serverom potvrdená identita a Home |
| REFRESHING | Chránený subtree sa odpojí; rotácia + nové `/me` |
| SESSION_EXPIRED | Bez identity; nový login, žiadny automatický retry neistého refreshu |
| LOGGING_OUT | Okamžite skryté chránené UI; serverová revokácia |
| LOGOUT_UNCONFIRMED | Bez Home; explicitný retry alebo výslovné lokálne zabudnutie |

Access, identity a credential revision sú iba v pamäti. Jediný process-wide mutex serializuje
login/bootstrap/refresh/logout. Keystore, šifrovanie a disk bežia na `Dispatchers.IO` pod mutexom,
so samostatnou krátkou kontrolou epochy pred a po operácii. Zmena epochy nečaká na fsync. Nová disková
operácia môže začať až po dokončení starej. Prijatý login pri zrušení formulára ešte vymaže starý
lokálny credential. Odoslanie loginu vyžaduje aktívny formulár.
Login/logout/nový bootstrap posunú epoch a zrušia staré OkHttp calls. Každá odpoveď kontroluje epoch;
funguje to aj keď testovací transport cancellation ignoruje. `/me` po rotácii je povinné.
Zmena accountId, rolí alebo e-mailu posunie epoch a odpojí starý feature state.

Pri 401 sa pod mutexom porovná epoch aj credential revision pôvodného requestu. Ak iný request
už refreshol, použije sa jeho výsledok. Úspešné `/me` s rovnakým tokenom nemení credential revision.
Inak sa vykoná jedna rotácia a `/me`. Iba GET s nezmenenou identitou môže mať jeden nový pokus. Druhá 401 ukončí reláciu, ak odmietnutý credential stále patrí aktuálnej relácii. Business POST/PUT/PATCH/DELETE
sa nikdy automaticky neprehrá, hoci koordinátor môže session obnoviť pre ďalší explicitný krok.
Oneskorená 401 predchádzajúceho účtu neodhlási novú session. I21/I22 musia všetky feature HTTP
operácie viesť cez túto hranicu; command idempotency/reconciliation patrí ich serverovým kontraktom.

<a id="android-session-lifecycle"></a>
### Spoločný Android session lifecycle pre budúce SSE

- Odber patrí existujúcemu ownerovi autentifikovanej epochy, serverovej identity a roly.
  Customer používa na publikovanie aj revíziu overenia, Driver revíziu credentials. Aktuálny stav
  musí autorizovať zachytenú epochu a revíziu pri pripájaní aj pri publikovaní eventu.
- Logout, výmena účtu, expirácia, zistená revokácia, strata roly alebo ownership a zrušenie
  lifecycle ownera ukončia odber. Nový owner má samostatný scope. Vstupy od starého ownera
  sa zahodia aj po oneskorenom doručení. Dáta na UI sa publikujú iba do aktuálneho owner scope.
- Počas refreshu pozastaviť spracovanie a zavrieť odber s pôvodným bearerom. Rovnaká identita
  po uložení `READY` a novom `/me` ponechá epochu. Nové spojenie získa aktuálny bearer a revíziu.
  Autoritu jazdy, príkazov a readiness naďalej poskytuje server. Event môže vyžiadať čítanie cez
  existujúceho ownera. Neudeľuje command authority, readiness lease, GPS consent ani FGS štart.
- HTTP posúva monotónnu minimálnu epochu pod tým istým monitorom ako enqueue. Driver `requestChecked`
  kontroluje pri enqueue aj existujúci UI owner alebo GPS lease, cez synchrónne snapshoty bez vstupu
  do auth mutexu. Lock poradie je auth guard → transport guard. Pred prijatím sa neaktuálny request
  neodošle. Prijaté queued/running calls sa zrušia a oneskorené odpovede sa zahodia pri kontrole
  epochy. Už odoslaná mutácia môže na serveri prebehnúť aj po klientskom zrušení. Jej výsledok sa
  zisťuje existujúcim recovery postupom.

Overenie REST hraníc eviduje [CLIENT-FIX-08](../STATUS.md#client-fix-08). Pripojenie a reconnect
budú súčasťou [#54](https://github.com/jelgorn/TAXIDO/issues/54) a [#55](https://github.com/jelgorn/TAXIDO/issues/55).

## Keystore a crash consistency

### Trvalé prechody relácie v oboch APK

Zmena epochy ihneď odoberie oprávnenie v pamäti a zruší staré HTTP volania. **Trvalý bod
invalidácie** je úspešný zápis `LOGOUT_PENDING` po fsync, výmene a čítaní záznamu, alebo
úspešné vymazanie lokálneho záznamu a jeho refresh kľúča. Serverové potvrdenie logoutu
je samostatný výsledok. Kým predchádzajúci vlastník drží mutex, nová operácia zobrazuje
prebiehajúci prechod a čaká na disk. Ak zápis `READY` medzitým zistí zmenu epochy, pod tým
istým mutexom sa pokúsi preklopiť záznam na `LOGOUT_PENDING`. Nový login stále vyžaduje
úspešné vyčistenie pôvodnej lokálnej relácie pred odoslaním.

| Prechod | Pamäť a potvrdenie | Disk a nasledujúci bootstrap |
|---|---|---|
| Bootstrap | Bez oprávnenia až do rotácie a úspešného `/me` pre príslušnú rolu. | Prázdne úložisko otvorí login. `READY` umožní rotáciu. `ROTATING` ani `LOGOUT_PENDING` sa nepoužijú na refresh. |
| Login alebo výmena A → B | Okamžitá nová epocha a stav prebiehajúceho loginu. B sa zobrazí po zápise jeho credentialu a serverovom overení. | Najprv invalidácia A. Pred uložením B je úložisko prázdne. `READY(B)` bootstrap vždy znovu overí na serveri. |
| Refresh | Chránené akcie sa pozastavia. Po novom `/me` vznikne aktuálna revízia. | `ROTATING` je trvalý pred POST. Po úspešnej rotácii môže bootstrap použiť výlučne novo uložený `READY`. |
| Logout alebo lokálne zabudnutie | Nová epocha ihneď. Potvrdený serverový logout, odmietnutý credential, výslovné lokálne vymazanie a nepotvrdený výsledok majú samostatné stavy. | `LOGOUT_PENDING` pred sieťou alebo lokálne vymazanie ako fallback. Po potvrdenom dokončení je úložisko prázdne. |
| Expirácia alebo revokácia | Zistené definitívne zlyhanie odoberie oprávnenie. | Bootstrap vyradí lokálne expirovaný záznam. Server odmietne revokovanú rodinu aj v prípade, že na disku zostal `READY`. |
| Chyba úložiska | Neistá invalidácia blokuje login do výslovného vyriešenia. Pri logoute sa použije dostupný refresh credential na pokus o revokáciu. | Neznámy stav čítania je chyba. Vymazanie súboru a invalidácia príslušného kľúča sa skúšajú nezávisle. |
| Zrušenie coroutine | Začatá invalidácia a vlastnená rotácia môžu dokončiť zápis. Zrušený caller neposiela ďalší login alebo GET replay. | Platí posledný dokončený trvalý zápis. |
| Ukončenie procesu | Rozpracovaný prechod v pamäti zanikne. | Pred prvým trvalým dôkazom invalidácie môže bootstrap obnoviť posledný platný `READY`. Od trvalého bodu môže obnoviť iba novú overenú reláciu. |

`SessionStore`, `AtomicBlob` a `SecretKeyProvider` tvoria samostatnú test boundary.
Produkčne: neexportovateľný AndroidKeyStore AES-256 kľúč, platformové `AES/GCM/NoPadding`,
providerom náhodne generovaný 96-bit IV a 128-bit authentication tag. AAD viaže ciphertext na
formát `TAXIDO/mobile-refresh/v1`. Súbor má verziu, IV a ciphertext/tag. Zašifrovaný payload obsahuje
iba refresh token, refresh expiráciu a recovery stav READY/ROTATING/LOGOUT_PENDING.
AccountId, e-mail, role, password ani access sa doň neukladajú.

App-private `noBackupFilesDir/refresh.v1`, Android `AtomicFile`, explicitný fd sync a readback po
finishWrite. Nový credential aj READY recovery stav sa nahradia jedným zápisom. Pred každým refresh
HTTP musí byť dokončený samostatný durable ROTATING zápis. Chybné ciphertext/tag, chýbajúci alebo
invalidovaný kľúč znamenajú zmazanie lokálneho credentialu a nový login; nikdy plaintext fallback.
`null` pri čítaní znamená potvrdenú neprítomnosť base, `.bak` aj `.new` cesty. Samotná
`FileNotFoundException` to nedokazuje. Driver na min API 26 používa `Files.notExists` bez nasledovania
symlinkov: neistota/prístupová chyba nepotvrdí neprítomnosť. Zachovaný AtomicFile backup ani
nečitateľný súbor sa nesmú zmeniť na `null`; pôvodná I/O príčina prejde do `Failure.STORAGE`.
Vlastník naďalej serializuje prístup k rovnakému súboru; klasifikácia nič nemaže. Rovnaké potvrdenie
neprítomnosti kontroluje výsledok mazania. Pri neistom čítaní existujúci encrypted-store cleanup
skúsi súbor aj samostatný refresh kľúč; logout zachová zachytený token pre pokus o serverovú revokáciu.
Poškodený súbor má bounded read. Plain byte buffers sa po použití nulujú, JVM String nezaručuje
okamžitú fyzickú zeroizáciu. Hardware backing/StrongBox sa nepredpokladá a nevyžaduje bez device dôkazu.

| Zlyhanie / pád | Trvalý výsledok | Recovery |
|---|---|---|
| Pred markerom, bez odoslania HTTP | READY | Starý token sa ešte smie použiť pri ďalšom explicitnom bootstrap |
| Zápis markeru zlyhá | Predchádzajúci READY, HTTP sa neposlal | Session sa lokálne uzavrie; žiadny spotrebovaný token sa nereplayoval |
| Marker dokončený, proces padne pred/po odoslaní | ROTATING | Nový login; žiadne hádanie serverového commitu |
| Server commitne, response sa stratí/reset/timeout | ROTATING | SESSION_EXPIRED; žiadny retry starého tokenu |
| Neplatný refresh success DTO | ROTATING | Rovnaký fail-closed výsledok |
| Nový token doručený, atomic replacement zlyhá | ROTATING | Nový login po reštarte |
| Nový token + READY uložené, proces padne pred `/me` | Nový READY | Nová rotácia a skutočné `/me`, nikdy stará identita |
| Nové `/me` odmietne credential / zmení roly | Bez chráneného starého state | Expired alebo nový overený epoch |
| ROTATING načítané po reštarte | Marker sa vymaže | Login bez refresh HTTP |

## Pravdivý logout

Logout najprv posunie epoch, zahodí pamäťový access/identity a zruší staré requesty. Pod mutexom sa
pokúsi uložiť `LOGOUT_PENDING` pred refresh-only logoutom, ktorý funguje aj pri expirovanom access.
Po 204 a lokálnom vyčistení UI potvrdí odhlásenie. Po 401 a lokálnom vyčistení UI oznámi, že server
credential už neakceptuje. Pri neistom sieťovom výsledku sa credential s uloženým `LOGOUT_PENDING`
môže použiť iba na výslovný logout retry, aj po reštarte.

Pri zlyhaní zápisu `LOGOUT_PENDING` Driver najprv skúsi zmazať šifrovaný refresh súbor. Ak zlyhá aj
mazanie, skúsi zneplatniť jeho samostatný Keystore kľúč `taxido.refresh.v1`. Každý úspešný lokálny
postup zablokuje obnovu pôvodného `READY` záznamu. Driver aj po lokálnom zlyhaní skúsi serverovú revokáciu
s pôvodným refresh tokenom, ktorý načítal pred zápisom. Ak zlyhajú všetky tri lokálne kroky a revokácia
zostane nepotvrdená, aktuálny proces skryje chránený obsah a ohlási chybu úložiska. Nový proces však môže
načítať pôvodný `READY` záznam a obnoviť reláciu, ak credential ostal platný.

„Vymazať iba lokálne prihlásenie“ odstráni lokálnu možnosť obnovy bez tvrdenia o serverovej revokácii.
Po nepotvrdenom logout nie je dovolený ďalší login, kým používateľ nedokončí retry alebo výslovné
lokálne zabudnutie. Logout nevytvára žiadny nový auth endpoint či migráciu.
