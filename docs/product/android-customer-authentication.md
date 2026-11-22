# I23 — Customer bearer authentication

Backend IdentityController a PasswordResetController zostávajú autoritou. Nevzniká nový endpoint
ani serverová password policy. Customer nepoužíva web cookies/CSRF ani web Google OAuth.

| Endpoint | Očakávaný úspech | JSON vstup |
|---|---|---|
| POST `/api/v1/auth/register` | 202 | email, password |
| POST `/api/v1/auth/verify-email` | 204 | email, code (6 ASCII číslic) |
| POST `/api/v1/auth/verification/resend` | 202 | email |
| POST `/api/v1/auth/login` | 200 | email, password |
| GET `/api/v1/auth/me` | 200 | iba bearer header |
| POST `/api/v1/auth/refresh` | 200 | refreshToken, bez bearer |
| POST `/api/v1/auth/logout` | 204 | refreshToken, bez bearer |
| POST `/api/v1/auth/password-reset/request` | 202 | email |
| POST `/api/v1/auth/password-reset/confirm` | 204 | token, newPassword |

Login/refresh vracia accessToken, tokenType Bearer, expiresAt, refreshToken, refreshExpiresAt.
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
marker sa zapíše pred odoslaním one-use refresh. Po neistom výsledku alebo process death s markerom
sa starý token znova nepoužije. READY bootstrap vykoná refresh + `/me`, až potom workspace.
Account/role/email zmena posunie epoch a zruší staré HTTP calls; neskoré odpovede neobnovia starý účet.
Na RESUME sa workspace skryje počas čerstvého `/me`; pri zlyhaní ostáva skrytý.
Jeden bounded retry je dovolený iba pre transientný foreground `/me` GET pri nezmenenom epoch/revision.

401 môže viesť k refreshu a jednému replay iba bezpečného GET pri rovnakej serverovej identite.
POST/PATCH, register, verify, reset, refresh a logout sa nikdy automaticky neopakujú.
Logout najprv zapíše LOGOUT_PENDING. Stratená odpoveď nesmie pri reštarte zobraziť profil;
UI ponúka explicitný refresh-only logout retry alebo pravdivo označené lokálne vymazanie.
Odmietnutý credential, serverom potvrdený logout a local-only sú odlíšené stavy.

Transport: systémový TLS trust, release HTTPS, debug loopback-only HTTP, no cookies,
no redirects/authenticator/logging interceptor, retryOnConnectionFailure=false a one-shot mutation
bodies aj proti503 Retry-After:0. Response limit64KiB, connect10s/read15s/write15s/call25s,
typed failure, epoch cancellation. Žiadny trust-all SSL, provider key alebo DB secret.

## Obnova hesla

Audit IdentityEmailDispatcher potvrdil **existujúci použiteľný kontrakt**: e-mail obsahuje
jednorazový43-znakový token a inštrukciu vložiť ho do reset formulára. Customer preto podporuje
manuálne vloženie skutočne doručeného tokenu a nové heslo cez existujúci mobile confirm204.
Token sa nesyntetizuje, nečíta z DB a neukladá do SavedState. Deep link nie je na tento flow potrebný.
Budúce verified Android App Links by vyžadovali schválený HTTPS domain/assetlinks a lifecycle kontrakt;
teraz sa nevymýšľa ani nepridáva exported token receiver. OAuth zostáva mimo I23.

Testy a vývojové chyby: [evidencia](android-customer-evidence/README.md).
