# Customer authentication — bearer sessions a AUTH-UX-01

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT |
| owner | Customer Android maintainer; Backend maintainer pre Identity |
| scope | Customer bearer lifecycle, registrácia s overením e-mailu, password recovery a App Links konfigurácia |
| sources | [Identity](../../backend/src/main/java/eu/taxido/backend/identity), [Customer auth](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/authentication), [V83](../../backend/src/main/resources/db/migration/V83__login_protection_and_refresh_retry.sql) |

Backend IdentityController a PasswordResetController zostávajú autoritou. Customer nepoužíva web cookies/CSRF ani web Google OAuth.

| Endpoint | Očakávaný úspech | JSON vstup |
|---|---|---|
| POST `/api/v1/auth/registration` | 202, registrationToken | email |
| POST `/api/v1/auth/registration/resend` | 202 | registrationToken, email |
| POST `/api/v1/auth/registration/verify` | 200, completionToken | registrationToken, email, code (6 ASCII číslic) |
| POST `/api/v1/auth/registration/complete` | 200, prihlásenie | registrationToken, completionToken, email, password |
| POST `/api/v1/auth/login` | 200 | email, password |
| GET `/api/v1/auth/me` | 200 | iba bearer header |
| POST `/api/v1/auth/refresh` | 200 | refreshToken, bez bearer |
| POST `/api/v1/auth/logout` | 204 | refreshToken, bez bearer |
| POST `/api/v1/auth/password-reset/request` | 202 | email |
| POST `/api/v1/auth/password-reset/confirm` | 204 | token, newPassword |

Login/refresh vracia accessToken, tokenType Bearer, expiresAt, refreshToken, refreshExpiresAt.
Prihlásenie posiela a vracia aj `X-Device-Token` známeho zariadenia: súbor `customer-device.v1` v `noBackupFilesDir`,
prežije odhlásenie a nikoho neprihlasuje.
Oba opaque tokens majú43 URL-safe znakov; UUID/roles/email/timestamps sú typovo overené.
`/me` vracia accountId, email a živé serverové roles. CUSTOMER sa vyžaduje pred workspace/profil
requestom; DRIVER-only/ADMIN-only dostanú iba bezpečnú zamietnutú obrazovku a logout.
CUSTOMER s ďalšími rolami môže používať Customer funkcie; žiadne Driver/ADMIN akcie nevznikajú.

Registrácia vyžaduje Java `@Size(min=12,max=128)` na String: UTF-16 code units, rovnako ako
Kotlin String.length, nie počet Unicode codepoints/graphemes. Login má iba max128/NotBlank.
Bez nových pravidiel na veľké písmená, číslice alebo symboly. Server má posledné slovo.
Generické 202 odpovede neodhaľujú existenciu účtu. 429 zobrazí wait stav bez auto retry.
Server text ani error body sa nepremietajú do UI/exception/logov.

## Session a bezpečnosť

Nezávislá adaptácia I20 security core vo vlastnom projekte, bez runtime/build závislosti na Driver.
Jeden AuthRepository, access iba v pamäti. Refresh AES256-GCM, čerstvý96-bit IV,
neexportovateľný AndroidKeyStore kľúč `taxido.customer.refresh.v1`, vlastné AAD
`TAXIDO/customer-refresh/v1`, atomic ciphertext v `noBackupFilesDir/customer-refresh.v1`.
Backup aj device transfer sú vypnuté a explicitne vylúčené. Password, access a identity sa neukladajú.
Odlišné Android UID/private storage platia aj keby používateľ prihlásil rovnaký účet v oboch APK.

Mutex serializuje login/refresh/logout; concurrent401 používa jednu rotation. Durable ROTATING
marker sa zapíše pred odoslaním one-use refresh. Spolu s ním sa uloží náhodné tajomstvo rotácie. Po neistom
výsledku alebo process death sa rovnaká rotácia zopakuje s tým istým tajomstvom (`X-Refresh-Attempt`);
záznam bez tajomstva zo staršej verzie sa znova nepoužije. READY bootstrap vykoná refresh + `/me`, až potom workspace.
Account/role/email zmena posunie epoch a zruší staré HTTP calls; neskoré odpovede neobnovia starý účet.

`AuthRepository` vlastní všetky operácie s refresh úložiskom. Mutex drží poradie bootstrapu,
loginu, rotácie a logoutu. Keystore, šifrovanie a zápis vrátane fsync bežia na `Dispatchers.IO`.
Po príprave zašifrovaného `READY` v pamäti krátky auth monitor zoradí povolenie na zápis so
zmenou epochy. Ak vyhrá zmena epochy, writer nesmie začať zápis. Ak vyhrá povolenie,
nový vlastník prevezme súbor až po uvoľnení mutexu. Zmena epochy ihneď odoberie prístup
a trvalá invalidácia sa potvrdzuje samostatne. Začatý prechod dokončí lokálnu invalidáciu aj pri
zrušení formulára. Chyba invalidácie blokuje ďalší login do výslovného vyriešenia.
Trvalé body prechodu a bootstrap.

### Obnova relácie pri výpadku

| Stav | Správanie Customer APK |
|---|---|
| `AUTHENTICATED` | Server potvrdil aktuálny účet a rolu. Workspace a chránené požiadavky používajú tento kontext. |
| `REVALIDATING` | Pri RESUME alebo vedomom retry prebieha čerstvé `/me`. Workspace je skrytý a nové chránené požiadavky sú zablokované. |
| `UNAVAILABLE` | Transportný výpadok alebo timeout, HTTP 429 alebo 5xx pri `/me` alebo rotácii ponechá epochu a kontext v pamäti bez zverejnenia identity. Ďalší RESUME alebo tlačidlo Skúsiť znova vykoná nové overenie. |
| `REFRESHING` | Jeden vlastník rotuje jednorazový refresh credential. Pred odoslaním zapíše `ROTATING`, prijatú náhradu uloží ako `READY` pred overením `/me`. |
| `ROTATION_UNCERTAIN` | Neoveriteľná (protokolovo chybná) odpoveď refreshu ukončí pôvodnú epochu. Rovnako skončí štart so záznamom rotácie bez tajomstva. Stratená odpoveď vedie do `UNAVAILABLE`. |
| `SESSION_EXPIRED` / `ROLE_DENIED` | Definitívne zamietnutie, protokolové zlyhanie alebo strata roly uzavrie prístup. Zmena účtu, roly alebo e-mailu zahodí kontext predchádzajúcej epochy. |

Pri NETWORK môže foreground `/me` vykonať jeden ďalší GET v rovnakom kontexte. HTTP 429 a 5xx
čakajú na ďalší RESUME alebo vedomé overenie. Po potvrdenej rotácii s dočasne nedostupným `/me`
ostáva nový access token v pamäti na ďalší GET. HTTP 401 z pôvodného `/me` môže spustiť jednu rotáciu.
HTTP 401 zo `/me` s práve vymeneným tokenom ukončí reláciu.

Potvrdený pickup, dropoff, poradie VIA, kategória, quote a navigácia prežijú výpadok v rámci epochy.
Quote ďalej expiruje a nový výpočet vyžaduje explicitnú akciu. Po čerstvom `/me` Booking a Ride owner
čítajú pôvodný PaymentIntent a vlastnú jazdu cez GET. Android ukryje tracking pri neoverenej relácii.
[Rozsah overenia](../STATUS.md).

401 môže viesť k refreshu a jednému replay iba bezpečného GET pri rovnakej serverovej identite.
POST/PATCH, register, verify, reset, refresh a logout sa nikdy automaticky neopakujú.
Logout najprv zapíše `LOGOUT_PENDING`. Ak je súbor nečitateľný alebo zápis zlyhá, aplikácia
skúsi nezávisle zmazať súbor a refresh kľúč. S dostupným tokenom stále skúsi refresh-only
revokáciu. Pri jej výpadku môže v pôvodnom procese použiť zachytený token na výslovný retry
aj po náhradnom zmazaní súboru. Po reštarte s `LOGOUT_PENDING` profil ostáva skrytý.
UI rozlišuje odmietnutý credential, serverom potvrdený logout, lokálne vymazanie a neistý výsledok.

Transport: systémový TLS trust, release HTTPS, debug loopback-only HTTP, no cookies,
no redirects/authenticator/logging interceptor, retryOnConnectionFailure=false a one-shot mutation
bodies aj proti503 Retry-After:0. Response limit64KiB, connect10s/read15s/write15s/call25s,
typed failure, epoch cancellation. Samostatný coroutine deadline 25 s pokrýva aj frontu a čakanie
na callback po zrušení pri blokujúcom DNS. Rozbehnutá rotácia a prijatý logout môžu dokončiť
durable stav po zrušení volajúceho. Čakajúci odberateľ refreshu sa môže zrušiť a zrušený vlastník
po rotácii nevykoná GET replay. Spoločný lifecycle kontrakt Android.

## Registrácia a overenie e-mailu

Customer login ponúka prihlásenie, registráciu a zabudnuté heslo. Samostatný vstup „Mám overovací kód“
a manuálny reset token boli odstránené. Podporované Android alternatívne prihlásenie pred zmenou neexistovalo;
webový Google OAuth zostáva zachovaný vo webovom klientovi.

Poradie je e-mail → kód → heslo → prihlásenie; pravidlá a limity vlastní [backend](backend.md#registration).
Natívny Verify Email zobrazuje adresu read-only a šesť vizuálnych buniek nad jedným logickým vstupom:
ASCII kód, numerická IME, full paste/selection a jeden TalkBack focus. „Zmeniť e-mail“ začne novú registráciu.
Po vypršaní práva na nastavenie hesla sa aplikácia vráti na krok s kódom, po vypršaní registrácie na zadanie e-mailu.
Ak účet medzitým vznikol, otvorí prihlásenie. Žiadny krok sa automaticky neopakuje.

Rozpracovaná registrácia (e-mail, oba tokeny, čas ďalšieho poslania, koniec platnosti) je šifrovaná kľúčom z Android
Keystore v `noBackupFilesDir/pending-registration.v1`, najviac do konca platnosti zo servera. Reštart aplikácie pokračuje
v tom istom kroku. Heslo, kód ani reset token sa neukladajú. Prihlásenie alebo odhlásenie záznam odstráni.
Driver používa rovnaký postup aj uloženie; meno, telefón, súhlas a dokumenty dopĺňa až prihlásený účet.

## Obnova hesla a Android App Links

Login → Forgot Password → Check Your Email → HTTPS odkaz → Set New Password → Success → Login.
Žiadosť a resend majú rovnaké 202 pre existujúci/neexistujúci/neoprávnený účet. UI má validáciu,
loading/offline/error stav, otvorenie e-mailovej aplikácie s fallback hlásením a countdown.
Server V42 ukladá poslednú požiadavku: resend po 60 s rotuje verifier a zachováva expiráciu a počty pokusov.
Zachovaná defaultná TTL je **15 minút** (prísnejšia existujúca politika než odporúčaných 30), konfigurovateľná.

`TAXIDO_PASSWORD_RESET_PUBLIC_ORIGIN` musí byť explicitný bare HTTPS origin bez path/query/fragment,
credentials alebo portu. Pri prázdnej konfigurácii má reset jednotné 503 a nič sa neodosiela.
Odkaz je `/nove-heslo#token=<opaque credential>`: fragment sa neposiela HTTP serveru/access logu/referreru.
Samotný GET nič nespotrebúva; až confirm POST atomicky mení heslo, spotrebuje token, revokuje všetky
access/refresh sessions a vloží durable bezpečnostné oznámenie. Nové heslo má backendové 12–128 UTF-16
jednotiek a musí sa zhodovať s potvrdením. Po úspechu sa lokálny refresh vymaže; automatický login nevzniká.
Neplatný/použitý/expirovaný odkaz ponúka novú žiadosť. Token je v pamäti ViewModelu, mimo SavedState/store/logov;
MainActivity po prijatí odstráni URI zo svojho Intentu. Po strate procesu možno znovu otvoriť pôvodný e-mailový odkaz.

Manifest má autoVerify HTTPS App Link iba pre `/nove-heslo`. `taxido.auth.linkHost` v privátnom local.properties
zodpovedá backend public origin a nasadeniu; default pre existujúci konfiguračný sandbox je `sandbox.taxido.eu`
z `ops/staging/nginx-gopay-sandbox.conf.example`. Žiadna nová doména ani podpisová identita nevzniká.
Parser vyžaduje presnú schému/host/path, žiadny port/userinfo/query a presný jednorazový fragment.
Cold aj singleTop vstup vedie do natívneho formulára; otvorenie počas prihlásenia prekryje business obsah.

Next.js poskytuje funkčný formulár na rovnakej ceste, prijíma fragment a zachováva legacy query odkazy;
credential z URL ihneď odstráni a drží ho len v pamäti. Používa existujúce cookie/CSRF Spring endpointy,
backend password policy pre nové heslo a no-referrer/noindex metadata. `/.well-known/assetlinks.json`
generuje iba nakonfigurované Customer release/debug certifikáty z `TAXIDO_CUSTOMER_RELEASE_SHA256` /
`TAXIDO_CUSTOMER_DEBUG_SHA256` (uppercase SHA-256, viac hodnôt oddelených čiarkou).
Bez certifikátov vracia prázdny zoznam, nikdy vymyslený fingerprint. Debug association je samostatný opt-in.
HTTPS hosting vlastníka domény, zhodu certifikátu a OS `verified` treba preukázať zvlášť:
`adb shell pm verify-app-links --re-verify eu.taxido.customer[.debug]`, potom `pm get-app-links`.
Manuálne nastavenie OS stavu na approved nie je dôkaz vlastníctva.

Live doména, TLS/assetlinks publikovanie a release signing: **CONFIGURATION_REQUIRED**.
Pre SMTP/Mailpit zostáva existujúci konfigurovateľný dispatcher s HTML aj plain-text slovenským e-mailom
pre OTP, reset link a bezpečnostné oznámenie; žiadne heslo sa neposiela. Výsledky behov, vrátane obmedzení
browserového overenia a vizuálneho schválenia, vlastní [STATUS](../STATUS.md).

## AUTH-UX-02 — viditeľnosť hesla

Customer používa existujúci AccountPasswordField a trailing icon v TaxidoTextField.
Každé heslové pole má nezávislý `remember` stav, ktorý sa neukladá do SavedState.
Po návrate na obrazovku je heslo skryté. Driver vlastní rovnaký lokálny stav
v existujúcom DriverTextField; jediný aktuálny heslový formulár je login.
PasswordVisibilityToggle v každej APK kreslí stabilné 24 dp oko s 1,8 jednotky
hrubými čiarami a animuje iba dĺžku diagonály cez animateFloatAsState/tween(200).
48 dp IconButton mení transformáciu textu okamžite a nežiada ani neruší focus.
Compose používa systémový motion duration scale. Kontrakty, validácia, autofill,
IME a AUTH-UX-01 recovery navigácia zostávajú zachované.
Overenie, source identity a hranice: [STATUS](../STATUS.md).
