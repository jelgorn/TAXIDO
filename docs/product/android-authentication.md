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

- Zmena epochy pod auth monitorom okamžite odoberie oprávnenie v pamäti a zruší staré HTTP
  volania. Poradie pri súbehu je dané tým istým monitorom pre bootstrap, login/výmenu účtu,
  logout/zabudnutie, expiráciu, revokáciu a zmenu serverom overenej identity alebo roly.
- Mutex `operations` vlastní všetok prístup k refresh súboru v rámci procesu. Login aj refresh
  pripravia ciphertext `READY` v pamäti. Pred prvou mutáciou súboru storage vyžiada jednorazové
  povolenie pod auth monitorom. Návrat z úspešnej kontroly pod monitorom je bod linearizácie
  voči zmene epochy. Pri nesúlade epochy alebo zrušenom cancellable loginu sa ciphertext zahodí
  pred volaním `AtomicFile.startWrite()`. Táto hranica platí aj na starom `AtomicFile` API 26,
  ktorý pri prvom zápise môže otvoriť priamo cieľový súbor.
- Povolený writer dokončí najviac jednu náhradu cez `AtomicFile` pod `operations`.
  Fyzická publikácia nastane pri platformovom commite súboru, na API 37 pri premenovaní
  `.new` na base v `finishWrite`. Úspech potvrdí explicitný fsync a následný readback.
  Nová epocha môže odobrať prístup počas I/O. Nepreberie súbor, kým predchádzajúci writer uvoľní mutex.
  Kontrola po I/O bráni publikovaniu zastaranej identity v pamäti.
- Poradie zámkov je `operations` → auth monitor → transport monitor. Cesta so zmenou epochy
  uvoľní auth monitor pred čakaním na `operations`. Transport pri enqueue nevstupuje do auth mutexu.
  Main nečaká na fsync, Keystore ani súborovú operáciu pod auth monitorom.
- Trvalú invalidáciu potvrdzuje uložený a prečítaný `LOGOUT_PENDING` alebo úspešné lokálne
  vyčistenie. Pri logoute sa mazanie súboru a kľúča skúša nezávisle. Na nový login treba úspešné
  vyčistenie pôvodnej lokálnej relácie. Serverové potvrdenie logoutu je samostatný výsledok.
  Ak vyhrala invalidácia počas rotácie, refresh z `ROTATING` sa môže použiť na výslovný logout,
  pretože server pri revokácii akceptuje aj spotrebovaný credential tej istej rodiny.

| Hranica ukončenia procesu | Obnoviteľný diskový stav | Bootstrap po reštarte |
|---|---|---|
| A. Starý `READY(A)` existuje pred invalidáciou. Epocha sa zmení a proces skončí pred trvalým markerom, zmazaním alebo potvrdenou revokáciou. | Pôvodný `READY(A)`. | A sa môže obnoviť, ak je credential stále platný a server potvrdí identitu/rolu. |
| Zápis `ROTATING(A)` prebieha alebo zlyhá pred refresh POST. | Predchádzajúci `READY(A)` alebo `ROTATING(A)`, prípadne nečitateľný záznam pri chybe úložiska. | Podľa čitateľného markeru. Pôvodný proces ešte neodoslal refresh. |
| Trvalý `ROTATING(A)` pred POST, POST bez overiteľnej odpovede alebo prijatá náhrada pred začatím prípravy. | `ROTATING(A)`. | Nula refresh POST. Customer prejde do `ROTATION_UNCERTAIN`, Driver do `SESSION_EXPIRED`. |
| Pripravený ciphertext pred povolením. | `ROTATING(A)` pri refreshi, prázdny súborový stav pri logine po vyčistení. | Nula refresh POST. |
| B. Logout, switch, iná zmena epochy alebo zrušenie loginu vyhrá pred povolením. Starý writer pokračuje a proces skončí pred akoukoľvek nápravou. | Writer nevykonal náhradu. Pri refreshi ostáva `ROTATING(A)`, po vyčistení pre login ostáva prázdne úložisko. | A sa v tomto poradí neobnoví. Nula refresh POST pre `ROTATING` alebo prázdne úložisko. |
| C. Writer získa povolenie pred konkurenčnou zmenou epochy. Proces skončí pred fyzickým commitom. | Predchádzajúci `ROTATING(A)` alebo prázdne úložisko. Prerušený prvý zápis môže zanechať nečitateľný záznam, ktorý sa spracuje ako chyba úložiska. | Žiadna obnova z rozpracovaného platformového zápisu na API 37. |
| C. Povolený writer dokončí fyzický commit, proces skončí pred potvrdenou trvalou invalidáciou. | Nový `READY(A)`. | A môže byť ešte obnovený jednou novou rotáciou a overením na serveri, aj keď starý proces už odobral prístup v pamäti. |
| Logout potvrdil marker alebo lokálny fallback, prípadne server revokoval rodinu. | `LOGOUT_PENDING`, neprítomný/nečitateľný záznam alebo serverom revokovaný `READY`. | A sa neobnoví. Marker a prázdny/nečitateľný záznam nevykonajú refresh POST. `LOGOUT_PENDING` umožňuje výslovný logout retry. |
| Výmena A → B dokončila vyčistenie A, B sa ešte neuložil alebo jeho zápis bol odmietnutý. | Prázdne úložisko. | Žiadna obnova A ani B. |
| Výmena A → B fyzicky uložila `READY(B)`. | `READY(B)`. | Bootstrap môže obnoviť iba B po rotácii a serverovom overení. |
| Zrušenie coroutine počas vlastnenej rotácie alebo prijatej invalidácie. | Rozhoduje poradie povolenia a posledný trvalý zápis. Vlastnená rotácia a invalidácia môžu dobehnúť. | Zrušený caller neposiela GET replay. Zrušenie pred povolením pri bežnom logine nepovolí zápis. |
| Chyba pri príprave alebo náhrade `READY`. | Stará hodnota, prázdny/nečitateľný stav, prípadne nový `READY`, ak autorizovaná výmena nastala pred chybou overovacieho čítania. | Starý `ROTATING` sa nereplayuje. Platný nový `READY` môže byť obnoviteľný po už povolenom commite. Proces, ktorý dostal chybu, nepridelí prístup. |
| Všetky lokálne mechanizmy invalidácie zlyhajú a revokácia je neistá. | Posledný platný `READY` môže prežiť. | Výsledok invalidácie je neistý. Nový proces môže overiť a obnoviť ešte platný credential. |

Pri prvom zápise na staršom `AtomicFile` môže byť celý ciphertext čitateľný už pred návratom
z `finishWrite`. Aj táto publikácia vyžaduje predchádzajúce povolenie podľa prípadu C.
Hranicou je ukončenie procesu na bežiacom systéme. Gate API 37 neoveruje stratu napájania,
garancie hardvéru ani runtime API 26–36. Identita z `READY` vždy vyžaduje serverové overenie.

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
