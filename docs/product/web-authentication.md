# I02: React web authentication

25. 10. 2026, `dev`, nadväzuje na brand commit `2a3cb16`. Zdroj pravdy: `WebIdentityController`, `WebCookiePolicy`, `SecurityConfiguration`, `OpaqueTokenAuthenticationFilter`, identity DTO a existujúce backendové integračné testy. Backendový zdroj, konfigurácia a migrácie sa nemenili.

## Implementácia

`web/src/features/auth/session.ts` vlastní jednu session na React aplikáciu. `AuthProvider` poskytuje tento stav cez `useSyncExternalStore`; roly ani identita sa neukladajú do browser storage. Prvé načítanie a obnova stránky začínajú bez identity a bez chráneného obsahu.

1. GET `/api/v1/web/auth/csrf` načíta `headerName` a `cookieName`. Plain token sa číta iba z presne pomenovanej JS-readable cookie; chýbajúca/duplicitná cookie a neplatné metadata zlyhajú pred mutáciou. Session/refresh cookie sa v aplikačnom JS nečíta.
2. POST `/api/v1/web/auth/login` používa `{ email, password }`, same-origin cookies a aktuálny CSRF header. Rozšírenie existujúceho HTTP adaptéra `expectedStatus` vynucuje **204**. Odpoveď s JSON tokenom alebo iným úspešným statusom sa nepovažuje za login.
3. Po login aj refresh nasleduje nový GET csrf a GET `/web/auth/me`. Runtime overenie prijíma UUID účtu, email a iba backendové roly `CUSTOMER`, `DRIVER`, `ADMIN`. Žiadne klientské odvodenie rolí, bearer fallback alebo tokeny v localStorage/sessionStorage.
4. Bootstrap najprv overí `/me`; pri 401 skúsi jednu refresh operáciu a znova csrf/me. Anonymný browser bez session/refresh cookie preto môže vykonať jeden neúspešný refresh, pretože HttpOnly cookie sa v JS nesondovala. Invalid refresh pri čerstvom boote znamená anonymný stav; zlyhanie obnovy známeho prihlásenia má stav vypršanej platnosti.
5. `AuthSession.request<T>()` je hranica pre budúce autentifikované feature volania nad pôvodným `apiRequest`. Má jednu spoločnú refresh promise. Neskorá 401 z predchádzajúcej verzie session nespustí ďalšiu rotáciu. GET/HEAD sa môžu zopakovať raz, len pri nezmenenom overenom účte. Druhá 401 ukončí klientsku session. Business POST/PUT/PATCH/DELETE sa **neopakujú**, ani po úspešnom refreshe, ani po 403/CSRF chybe. Každý explicitný ďalší pokus mutácie načíta nový CSRF.
6. Cookie meniace operácie sú serializované. V browseroch s Web Locks API zdieľajú zámok rovnakého originu; refresh pod zámkom znovu preverí `/me`, aby zbytočne nerotoval session obnovenú inou kartou. Bez Web Locks zostáva koordinácia v rámci jednej aplikácie.
7. Logout najprv odstráni klientsku identitu a odpojí chránený obsah, potom POST `/web/auth/logout` požiada backend o revokáciu a zmazanie cookies. Pri nedostupnom serveri UI netvrdí úspešné odhlásenie: ponechá citlivý obsah skrytý, zakáže ďalší login do potvrdeného retry a zobrazí „Zopakovať odhlásenie“. 401 pri logout znamená, že server už neuznáva session/refresh credential. Neúspešná sieťová revokácia sa nepovažuje za potvrdenú serverovú revokáciu.

Pri logout, login, opätovnom bootstrape a zmene identity sa mení generácia, abortujú sa staré feature požiadavky a key chráneného Outletu odpojí jeho lokálny stav. Výsledok starej požiadavky sa odmietne aj vtedy, keď transport ignoroval abort. Pri zmene serverových rolí/emailu/účtu po refreshe sa generácia zmení tiež. V tejto etape neexistuje globálna business cache; budúce feature dáta musia používať túto account boundary, nie globálny nezávislý store.

BroadcastChannel odovzdáva iným kartám len oznámenie o zmene, bez identity alebo credentials. Iná karta skryje starý obsah a znovu overí server. Focus okna a návrat z BFCache spúšťajú nový bezpečný bootstrap. Test pokrýva aj zmenu účtu počas rozpracovaného bootstrapu.

## UI a routy

`/prihlasenie` má prístupný formulár Email/Heslo, autocomplete, validáciu, loading, neplatné credentials, 403, 429 a network chybu. Heslo nie je v React state a po každom platnom pokuse sa DOM pole vyprázdni. Chyby sa mapujú na lokálne texty, neskladajú sa z neovereného serverového HTML. Po overení účtu stránka ukáže email, odkazy iba podľa serverových rolí a logout.

Anonymný prístup do chráneného priestoru smeruje na login a po úspechu sa vráti na konkrétnu internú routu. Návratová cesta sa prijíma iba z pevne povolených existujúcich routov; nevzniká otvorený redirect.

| Rola z `/me` | Chránené routy |
|---|---|
| CUSTOMER | `/ucet`, `/moje-jazdy`, `/jazdy/:bookingId` |
| DRIVER | `/vodic`, `/vodic/ponuky`, `/vodic/aktivna-jazda` |
| ADMIN | `/admin`, `/admin/dispecing` |

ADMIN automaticky nezískava CUSTOMER/DRIVER prístup. Viac serverových rolí povoľuje príslušné oblasti. Pri nesprávnej role sa zobrazí 403 bez vykreslenia chráneného Outletu. Backend ostáva autoritou pre každú API operáciu; React guard nenahrádza serverové oprávnenia.

Homepage, `/jazda` a verejné informačné stránky zostali verejné. `/jazda` je stále neaktívny objednávací priestor. Registrácia a email verification nemajú nové UI; I03 sa nezačalo. Žiadne objednávky, mapy, dispečing či business dáta sa nepridali.

Brand Kit v3, SVG logá, fonty, tokeny a light/dark témy zostali zachované. Login používa existujúce surfaces, petrol text a coral CTA. Kratší header odkaz „Účet“ má minimálny klikací cieľ 44 × 44 px.

## Overenie a opakovanie

`npm run typecheck`, `npm run lint`, `npm run test`, `npm run build`, `npm run test:browser`. Podporovaný Node je 24.19.0, npm 10.9.0; závislosti a lockfile sa nemenili.

- Unit testy session overujú login success/failure, dynamické CSRF metadata/cookie a rotáciu, neplatné DTO/role, restore, dva súbežné 401, refresh success/failure, zákaz replay business mutácie, logout, neúspešnú revokáciu, staré odpovede, zmenu rolí a bootstrap race.
- Bežná browser sada používa **explicitný mock backend kontraktu**. Overuje formulár, guards vrátane zákazov naprieč rolami, návrat na routu, reload/refresh, chyby, logout/account switch, oznámenie inej karty a responzívny brand. Mock sa nikdy neoznačuje za reálny backend E2E.
- Samostatný opt-in reálny test: `node ./node_modules/@playwright/test/cli.js test --config=playwright.real.config.ts`. Vyžaduje `TAXIDO_REAL_E2E_ORIGIN` s loopback originom a `TAXIDO_REAL_ACCOUNTS_FILE` s lokálnym ignorovaným JSON `{ customer: { email, password }, driver: { email, password } }`. Pri chýbajúcich fixtures sa preskočí, nie predstiera úspech. Konfigurácia nezapína server a nemieri mimo loopbacku. Trace, video a screenshot pri reálnych credentials sú vypnuté; má vlastný output priečinok.

Reálny test je určený výhradne pre disposable PostgreSQL kontajner **`taxido-i02-postgres`**, databázu **`taxido_i02_test`**, s bootstrap používateľom `test_bootstrap`. Cez `psql` expirovaním iba sessions overeného testovacieho accountId vyvolá refresh. Tieto názvy neprebindovať na existujúcu pracovnú DB. Účty končia `@example.test`; vytvoriť ich cez register/verify s izolovaným Mailpit, prvý s CUSTOMER a druhý iba s DRIVER rolou (fixture grant v tejto disposable DB). Test používa reálne POST login/logout a GET csrf/me cez browser cookies.

Pre vykonaný test vznikli vlastné PostgreSQL 17.11 a Mailpit kontajnery s náhodnými credentials, vlastná Docker sieť a izolované porty 55439/11039/18039. Migrácie V1–V20 sa aplikovali iba do novej testovacej DB; backend sa zabalil cez `-DskipTests package`, bez zmien zdroja. Natívny Windows Java proces narazil na `Unable to establish loopback connection` v NIO a nespustil Tomcat ani po IPv4 JVM voľbe. Rovnaký JAR úspešne bežal v izolovanom Temurin 21 JRE kontajneri, publikovanom len na host loopback 8081. Cookies zostali v Secure produkčnom režime; lokálny Vite HTTPS preview na 5174 používal jednorazový testovací certifikát a proxy `/api`. Žiadna zmena systémového trust store, CORS ani backendovej cookie politiky.

Backendový kód nevyžadoval opravu. Natívny Windows JVM problém bol obídený testovacou infraštruktúrou a neblokuje I02. Reálny HTTP development-cookie režim v natívnej Windows JVM nebol týmto testom potvrdený; reálny overený tok používal HTTPS/Secure cookies. Výsledky, presné počty a screenshoty: [evidence index](web-auth-evidence/README.md).

Práca prebehla iba na `dev`, bez nového worktree, GitHub Actions a PR. Produkčné nasadenie sa nevykonávalo.
