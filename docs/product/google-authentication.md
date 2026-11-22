# I02.1 – Google OIDC a prihlasovacie metódy

Implementované na `dev`, nad I02 (`13047cc`). Google je ďalší dôkaz identity pre existujúci TAXIDO `accountId`. Doménové profily, jazdy a roly nemenia vlastníka. Android ani booking/dispatch/pricing pravidlá sa nemenia.

## Audit a rozhodnutia

Audit zahŕňal IdentityService/Repository/Account, RefreshSessionService, PasswordResetService, web controller/cookie policy, oba security chains, V2/V3/V20 a React auth/HTTP adaptér. Zachované invarianty z [I02](web-authentication.md): opaque TAXIDO credentials, hashed serverové tokeny, WEB/MOBILE oddelenie, CSRF na cookie mutáciách, refresh family/replay ochrana, serverové roly, revokácia a invalidácia klientskych generácií.

Konkrétny blocker bol `INNER JOIN identity_credentials` pri zamknutom čítaní účtu. Zmenil sa na `LEFT JOIN` a `Account.hasPassword()` explicitne odlišuje účet bez credentials. Heslový login aj reautentifikácia taký účet odmietajú neutrálnou chybou; používajú dummy password hash. Google-only účet funguje v session/refresh čítaní. Registrácia s kolidujúcim aktívnym účtom ani password reset nevytvárajú chýbajúce credentials. Nastavenie prvého hesla je samostatná budúca etapa.

Použitý Boot-managed `spring-boot-starter-security-oauth2-client` prináša Spring Security 7.1.2 kompatibilný s existujúcim Boot 4.1.2. Spring vykonáva authorization code exchange, PKCE S256, state, nonce a ID-token podpis/JWK, issuer, audience a časové kontroly. Aplikačný handler navyše vyžaduje `email_verified=true`. Produkčná registrácia je pevne Google (`CommonOAuth2Provider.GOOGLE`); testovací issuer možno dosadiť iba testovým Spring beanom.

## HTTP a OAuth sekvencia

Všetky nižšie uvedené cesty majú prefix `/api/v1`.

| Endpoint | Kontrakt |
|---|---|
| GET `/web/auth/google` | `{enabled:boolean}`, bez secrets |
| GET `/web/auth/methods` | Autentifikovaný vlastník, `{password:boolean,google:boolean}` |
| POST `/web/auth/google/login` | CSRF, `{returnTo?:string}`; aktuálna platná identita znamená 409 |
| POST `/web/auth/google/link` | CSRF, platná session a aktuálne `{password:string}` |
| GET `/web/auth/google/authorize?ticket=…` | Jednorazový serverom vydaný ticket + browser binding; redirect na Google |
| GET `/web/auth/google/callback` | Spring callback; nikdy SPA fallback |
| POST `/web/auth/google/unlink` | CSRF + aktuálne heslo; 204 a nová TAXIDO session/refresh/CSRF |

1. React najprv dokončí I02 session bootstrap. Capability sa načíta až potom, aby stará cookie nevyvolala falošné skrytie tlačidla.
2. Používateľ explicitne spustí LOGIN alebo LINK cez CSRF POST. Backend uplatní limit a pri LINK overí heslo aj aktuálnu session. Vráti len relatívne `authorizationUrl` s náhodným jednorazovým ticketom.
3. Backend nastaví päťminútovú HttpOnly browser-binding cookie. React invaliduje generáciu, odošle BroadcastChannel `changing` a naviguje celé okno na overenú backend cestu.
4. Resolver atomicky spotrebuje ticket a vytvorí štandardný Spring authorization request (`openid email`, PKCE, nonce, `prompt=select_account`). Uloží ho krátkodobo do DB, bez použitia HttpSession.
5. Callback musí obsahovať správny jediný state aj browser binding. Atomické označenie `consumed_at` odmietne replay pred ďalšou výmenou kódu. Spring vymení code server-to-server a overí ID token. Nepoužíva sa UserInfo ani `offline` access.
6. LINK znovu kontroluje presný pôvodný accountId/sessionId, aktívny účet, živú session a expiráciu toku. LOGIN nepripojí Google k práve prihlásenému účtu.
7. Dokončenie toku zamkne jeho DB záznam a atomicky vykoná account/binding/audit/session operáciu. Password login a logout rušia tok toho istého browser bindingu; ak callback už vydal session, revokujú ju. Aj callback pozastavený počas token exchange je po zrušení odmietnutý.
8. LOGIN vydá obvyklú TAXIDO WEB session a refresh credential cez zdieľanú existujúcu logiku. LINK nemení internú identitu, rotuje CSRF. Odpoveď 303 vedie iba na allowlist interných ciest s pevnou stavovou značkou. Code, provider tokeny ani provider error text sa do SPA URL nekopírujú.
9. Nové SPA znovu overí `/web/auth/me`, CSRF metadata/cookie a oznámi zmenu ďalším kartám. Žiadna rola sa neodvodzuje z Google claims.

`NullSecurityContextRepository`, `STATELESS`, vypnutý request cache a `NullAuthenticatedSessionStrategy` na OAuth login filtri zabraňujú paralelnému JSESSIONID prihláseniu. Authorized-client repository úmyselne nič neukladá; Google access/ID/refresh tokeny sa nepersistujú. Spring OIDC principal sa po handleri odstráni. Každá HTTP odpoveď novej integračnej sady sa kontroluje na neprítomnosť JSESSIONID.

## Účty, linking a unlinking

| Situácia | Výsledok |
|---|---|
| Nový sub + nový jedinečný overený e-mail | Jeden ACTIVE/verified účet bez credentials, väzba GOOGLE a iba CUSTOMER atomicky |
| Existujúca GOOGLE/sub väzba | Pôvodné accountId, pôvodný TAXIDO e-mail a serverové roly |
| Nový sub + existujúci e-mail (aj pending/disabled) | `GOOGLE_LINK_REQUIRED`; žiadne automatické zlúčenie ani získanie účtu |
| Explicitný LINK | Platná session, čerstvé heslo pri štarte; maximálne 5 minút, tá istá session pri callbacku |
| Sub patrí inému účtu alebo účet už má Google | Konflikt bez prepísania väzby |
| DISABLED/inak neaktívny účet | Odmietnutie bez vydania session |
| Google-only UNLINK | `LAST_LOGIN_METHOD`; UI vysvetľuje, že najprv bude potrebné nastaviť heslo v ďalšej etape |
| Heslo + Google UNLINK | Aktuálne heslo, CSRF a vlastníctvo; zmazanie väzby, audit, revokácia všetkých starých sessions a nová WEB session |

Jedna GOOGLE väzba na účet je zámerná politika. Prepojenie nevyžaduje zhodu e-mailov: vlastník preukázal TAXIDO heslo aj kontrolu zvoleného Google účtu. Provider subject je nemenná identita; meno/fotografia/e-mail sú meniteľné claims a neprepisujú existujúci customer profil. Súbeh sa rieši transakciami, advisory zámkom subjectu, account zámkami a DB unikátnosťou. Znovunačítanie väzby po account locku chráni login pred súbežným unlinkom.

Budúca zmena kontaktného e-mailu musí byť samostatná explicitná operácia: čerstvé overenie existujúcej metódy, challenge na nový e-mail, unique kontrola pod zámkom, audit, oznámenie na pôvodný kontakt a revokácia starých sessions. Google zmena e-mailu tento proces nespúšťa ani nenahrádza. V I02.1 nie je endpoint na zmenu kontaktu alebo prvé heslo.

## V21 a least privilege

V1–V20 zostávajú nezmenené. V21 pridáva:

- `identity_external_identity`: PK `(provider,subject)`, UNIQUE `(account_id,provider)`, `created_at`, `last_authenticated_at`. Runtime môže vkladať/zmazať väzbu a aktualizovať iba last-auth timestamp; nemôže prepísať subject/account/created timestamp.
- `identity_auth_method_audit`: append-only ACCOUNT_CREATED/LOGIN/LINKED/UNLINKED, accountId, provider, SHA-256 subjectu s provider prefixom, čas. Runtime má SELECT/INSERT, bez UPDATE/DELETE.
- `identity_oauth_transaction`: päťminútový serverový authorization request, zámky/spotreba/dokončenie, LOGIN/LINK intent a account/session korelácia. Browser binder a ticket sú iba hashované; state lookup je hashovaný, pôvodný state je aj súčasťou krátkodobého Spring request JSON spolu s nonce/PKCE verifierom. JSON sa pri úspešnom dokončení vymaže; neúspešné/zvyšné záznamy expirujú a job ich maže každých 60 s. Ledger sessionId umožňuje bezpečne zrušiť súbežne dokončený tok. Nepatrí do logov ani diagnostických dumpov.
- Nové úzke rate-limit scopes GOOGLE_IP (60/15 min), REAUTH_IP (30/15 min) a REAUTH_EMAIL (5/15 min). Počítadlá zamietnutých pokusov sa commitujú.

Nový účet používa existujúcu `grant_customer_role`. Nepribudlo priame runtime INSERT na `identity_account_role`, SECURITY DEFINER funkcia ani ADMIN provisioning oprávnenie. Upgrade z V20, opakované migrate/validate, zachovanie password accountu a odmietnutie nepovolených runtime zápisov sú testované.

## React a ochrana identity

`/prihlasenie` pridáva voliteľné „Pokračovať cez Google“, loading a bezpečné lokálne správy pre zrušenie súhlasu, provider failure, konflikt či potrebu heslového prihlásenia. Chýbajúca konfigurácia tlačidlo skryje. Úspech URL sám neautentifikuje: autoritou je `/me`.

`/ucet` zobrazuje vlastný serverový stav metód a explicitné potvrdenie aktuálnym heslom. Táto routa teraz vyžaduje ľubovoľný autentifikovaný serverový účet, aby ju vedel použiť aj DRIVER/ADMIN bez CUSTOMER. `/moje-jazdy` a `/jazdy/:id` zostávajú CUSTOMER, vodičské/admin routy majú pôvodné guards. Obsah business shells sa nerozširuje.

Používa sa existujúci HTTP adaptér a session koordinátor; nové auth mutácie sa automaticky neopakujú. `/web/auth/methods` je jediné nové auth čítanie povolené cez wrapper s koordinovaným refreshom. Generácie, abort, remount account outletu, BroadcastChannel, focus/pageshow bootstrap a zákaz replay mutácií ostávajú zachované. Po unlinku sa klientské dáta invalidujú a identita aj metódy načítajú nanovo. Žiadne access/refresh bearer credentials v JS storage, bearer fallback ani Google profilové fixtures v produkte.

Pri strate callbacku alebo browser Back sa nič nepotvrdzuje z URL; bootstrap/focus opäť načíta server. Rotácia TAXIDO session počas LINK spôsobí bezpečné odmietnutie a potrebu nového potvrdenia. Browser binding povoľuje jeden aktuálny tok v jednom cookie jar; súbežné spustenie v ďalšej karte môže zneplatniť predchádzajúci callback. Odporúčaná obnova je spustiť tok znovu.

## Externá konfigurácia a Google Cloud Console

Backend číta iba serverové env premenné (šablóna `backend/.env.example`):

```dotenv
TAXIDO_GOOGLE_ENABLED=false
TAXIDO_GOOGLE_CLIENT_ID=
TAXIDO_GOOGLE_CLIENT_SECRET=
TAXIDO_GOOGLE_REDIRECT_URI=
```

Zapnutie vyžaduje `true` a všetky tri hodnoty. Chýbajúca/čiastočná konfigurácia funkciu vypne bez startup chyby. Úplná konfigurácia s nebezpečným URI zlyhá uzavreto. Secret nepatrí do `VITE_*`, source, npm buildu, logov ani Git. `.env` Java/Maven automaticky nečíta; hodnoty preneste do prostredia backend procesu bezpečne z ignorovaného súboru alebo secret managera podľa [backend README](../../backend/README.md).

V Google Cloud Console / Google Auth Platform:

1. Zvoľte projekt určený pre TAXIDO. Vyplňte Branding (názov, support/developer contact); produkčné domény vložte až po ich skutočnom určení a overení vlastníctva.
2. Audience: Internal len pre oprávnenú Workspace organizáciu, inak External. Pri Testing pridajte výhradne vyhradené testovacie Google účty. Vyžiadajte iba `openid` a `email` (žiadne offline/Google API scopes).
3. Clients → Create client → **Web application**. Backend vykonáva exchange; nevytvárajte SPA/Android klienta pre tento tok. Authorized JavaScript origins tento serverový tok nevyžaduje.
4. Authorized redirect URIs pre lokálny same-origin HTTPS vývoj: presne `https://127.0.0.1:5173/api/v1/web/auth/google/callback`. Používajte konzistentne tento origin v prehliadači, env aj Console; odlišný host/port, trailing slash alebo HTTP je iné URI.
5. Nastavte rovnakú hodnotu `TAXIDO_GOOGLE_REDIRECT_URI`, serverové client ID/secret a potom enabled=true. Nikdy nepoužívajte wildcard ani frontend `/prihlasenie` ako provider callback.
6. Budúca produkcia dostane samostatný Web application klient/secret a presný `https://<skutočne-schválený-origin>/api/v1/web/auth/google/callback`. Placeholder nie je produkčná doména. Zabezpečte TLS, správne proxy routing pravidlá `/api/**` a spravované secrets; dokončite prípadnú Google verifikáciu pred publikovaním consent aplikácie.

Pre lokálny HTTPS Vite použite certifikát platný pre `127.0.0.1` (a dôveryhodný v používanom prehliadači), uložený s private key v ignorovanom `.cache`, mimo web/public. V PowerShell z koreňa repozitára, s vlastnými existujúcimi cestami:

```powershell
$env:TAXIDO_DEV_HTTPS_CERT = (Resolve-Path '.cache/local-https/cert.pem').Path
$env:TAXIDO_DEV_HTTPS_KEY = (Resolve-Path '.cache/local-https/key.pem').Path
Set-Location web
npm run dev
```

Vite vyžaduje obe cesty, načíta ich len na serveri a ponechá `/api` proxy na `http://127.0.0.1:8081`. Backend musí už bežať s bežnými Secure cookies, bez development-http výnimky. Frontend HTTPS a API tak používajú jeden origin; query callback prejde priamo backendu. Bez týchto env premenných ostáva pôvodný HTTP dev režim. Vite preview neplní produkčný reverse proxy. Tento návod nemení systémový trust store automaticky.

HTTP loopback callback povoľuje backend iba pri už existujúcej explicitnej local/test development-cookie politike; nie je odporúčaný ani použitý ako dôkaz Google HTTPS smoke. Produkcia vyžaduje HTTPS, host-only Secure/HttpOnly session a refresh cookies, SameSite=Lax a JS-readable Secure CSRF cookie. OIDC binder má rovnaké pravidlá a max-age 5 minút. Serverom odvodený/request supplied návratový host sa nepoužíva; povolený returnTo je relatívny allowlist.

Referencie: [Google OIDC](https://developers.google.com/identity/openid-connect/openid-connect), [Google web-server OAuth klient](https://developers.google.com/identity/protocols/oauth2/web-server#creatingcred), [Spring authorization code a PKCE](https://docs.spring.io/spring-security/reference/servlet/oauth2/client/authorization-grants.html), [Spring OAuth login konfigurácia](https://docs.spring.io/spring-security/reference/servlet/oauth2/login/advanced.html). Konkrétne správanie bolo kontrolované aj v zdrojoch použitých Spring Security 7.1.2 závislostí.

## Validácia a zostávajúci externý krok

Finálny backend `./mvnw -B -ntp verify`: BUILD SUCCESS, 1 380 testov, 0 failures/errors/skipped. Web typecheck/lint/build: PASS, 100 unit a 55 mockovaných browser testov: PASS. Podrobnosti a screenshoty sú v [I02.1 evidence](web-google-auth-evidence/README.md). Príkazy z `web`: typecheck, lint, test, build, test:browser. Backend vyžaduje Docker/Testcontainers.

`GoogleOidcIntegrationTest` používa skutočný Spring HTTP/security stack, runtime DB oprávnenia a disposable PostgreSQL 17.11. Lokálny OIDC simulátor vydáva RSA-signed tokeny; jeho token endpoint kontroluje jednorazový code, client authentication a PKCE verifier. Pokrýva úspešné i chybné claims, nonce/state/binding/expiry/replay, účty/link/unlink/races, session/CSRF/refresh/logout, audit a migráciu. Ide o backend integračné overenie s **lokálnym simulátorom**, nie o Google OAuth E2E. Frontend Playwright používa explicitné API mocky, takisto nie reálny Google.

Na tejto Windows stanici natívna Java pri HTTP integračných testoch zlyháva pri vytváraní NIO loopback pipe (známe už z I02). Testy preto bežia v Maven/Temurin 21 Linux kontajneri s Docker socketom a Testcontainers host override. Tri existujúce bootstrap test suites používajú transparentný test-only `LoopbackTestDatabase` TCP hop k svojej jednorazovej DB, pretože produkčný LocalAdminBootstrap zámerne dovoľuje len 127.0.0.1. Produkčný loopback invariant ani DB/bootstrap oprávnenia sa neuvoľnili.

Rovnaký kontajnerový beh z koreňa repozitára (PowerShell; nespúšťajte súbežne s iným Maven buildom nad rovnakým `backend/target`):

```powershell
docker run --env TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal `
  --mount type=bind,source=/var/run/docker.sock,target=/var/run/docker.sock `
  --mount "type=bind,source=$((Get-Location).Path),target=/workspace" `
  --mount "type=bind,source=$env:USERPROFILE/.m2,target=/root/.m2" `
  --workdir /workspace/backend maven:3.9.9-eclipse-temurin-21 sh mvnw -B -ntp verify
```

Runner sa po skončení zastaví; Testcontainers spravuje vlastné dočasné služby cez Ryuk. Maven beží s runtime/migration heslami generovanými testami, nie s lokálnou aplikačnou `.env`.

**Skutočný Google smoke nebol spustený.** Používateľ nemá lokálnu Google konfiguráciu/testovací účet a výslovne zvolil simulátor. Pred použitím s Google ostáva overiť Console consent/test user, skutočnú presnú redirect registráciu, HTTPS/browser cookies a end-to-end login → link → unlink → refresh → logout s vyhradenými účtami. Simulátor nepotvrdzuje konfiguráciu Google projektu ani reálne zariadenia. Žiadne Google credentials neboli prijaté ani uložené.
