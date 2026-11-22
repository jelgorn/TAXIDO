# I02 authentication: test evidence

25. 10. 2026, Europe/Bratislava; vetva `dev`, nadväzuje na `2a3cb16`. [Implementácia a bezpečnostné hranice](../web-authentication.md).

| Kontrola | Výsledok |
|---|---|
| Typecheck | PASS, vrátane oboch Playwright konfigurácií a reálneho testu |
| Lint | PASS |
| Unit testy | PASS, 98 testov v 3 súboroch |
| Build | PASS, Vite 8.3.5 |
| Browser regresia s mockovaným backendom | PASS, 43 testov |
| Reálny browser/backend E2E | PASS, 1 samostatný test, 2.6 s |

Node 24.19.0, npm 10.9.0, headless Edge 156.0.4314.42. Závislosti sa nemenili. Bežný Playwright suite spúšťa produkčný preview na loopback 4173; mock fixture nahrádza iba backend API.

## Mockované a unit overenie

Session unit testy pokrývajú dynamické CSRF metadata a cookie, 204 kontrakt, rotáciu, login error 400/401/403/429/503, neplatné role/metadata, obnovu session, dve súbežné 401 s jedným refreshom, refresh failure, druhú 401 bez slučky, zákaz opakovania business mutácie, logout/retry, oneskorenú odpoveď po logout, refresh počas logout a zmenu rolí/účtu počas bootstrapu.

22 browser auth testov overuje validáciu, správny/nesprávny login, 403/429/503/network stavy, obnovu stránky, expirujúcu session, logout failure/retry, account switch, role guards všetkých existujúcich chránených routov, cross-tab invalidáciu a login pri piatich šírkach (320/375/768/1024/1440) v oboch témach, klávesnicu, axe kontrast a 200 % text.

Zachovaná foundation/brand sada tvorí ďalších 21 testov: 150 kombinácií všetkých routov/šírky/témy, 60 axe auditov, 90 kontrol pri 200 % texte, menu/Escape/history, SVG/fonty a metadata. Pre routovú maticu je použitá explicitná serverová fixture so všetkými tromi rolami; samostatné guard testy overujú aj správne zamietnutia. Žiadne business API volanie ani horizontálne pretekanie. [Úplná matica](responsive-checks.json).

Prvý browser beh našiel 35 px široký cieľ odkazu „Účet“; bol opravený na minimum 44 px. Pri druhom behu súbežne spustený reálny Playwright test zmazal zdieľaný output priečinok a spôsobil ENOENT pri zatváraní trace. Reálna konfigurácia už má samostatný ignorovaný output. Finálny celý 43-testový beh prešiel bez týchto chýb.

## Reálny E2E

Samostatný `e2e-real/authentication.spec.ts` bežal bez API mockov proti rovnakému Spring JAR-u a novým izolovaným účtom, PostgreSQL a Mailpit. Testovacie účty sa skutočne registrovali a overili cez doručené tokeny v lokálnom Mailpit. Žiadne externé emaily alebo existujúce DB sa nepoužili. Reálny tok používal lokálny HTTPS frontend proxy a Secure/HttpOnly backend cookies.

Overené: nesprávne heslo → úspešný login → nové CSRF → `/me` → neprístupnosť session/refresh cookie v JS → žiadne tokenové storage → chybný CSRF 403 bez revokácie → reload so session → vynútená expirácia access session v disposable DB → presne jeden refresh a rotácia session cookie → logout → zmazanie cookies → odmietnutie replay starej session 401 → iný účet s DRIVER → skrytie starého emailu a CUSTOMER prístupu → povolená driver routa → logout.

Reálne refresh success, cookies, CSRF, revokácia a account switch sú týmto potvrdené. Súbežné 401, simulované výpadky/429 a stale-response races sú pokryté unit/mock testami; tento jeden reálny test ich nepredstiera. Reálne credentials/cookies sa neukladajú do evidence, trace alebo screenshotov. Windows JVM socket problém a kontajnerový postup sú popísané v integračnom zázname; nejde o zmenu backendu.

Po overení boli všetky tri vlastné `taxido-i02-*` kontajnery zastavené a HTTPS preview ukončený. Automatická kontrola odmietla odstraňovací príkaz s dôvodom „blocked by policy“; kontajnery, sieť a lokálne testovacie súbory preto zostali zachované. Credentials a jednorazový certifikát sú iba v ignorovanom `.cache/i02`, mimo commitu.

## Screenshoty loginu

Všetky štyri prázdne formuláre boli vizuálne prezreté. Zámerne zachytávajú aj klávesnicový focus na hesle, bez reálnych credentials.

| Viewport | Light | Dark |
|---|---|---|
| Desktop, 1440 × 960 | [login-1440-light.png](login-1440-light.png) | [login-1440-dark.png](login-1440-dark.png) |
| Mobile, 375 × 960 | [login-375-light.png](login-375-light.png) | [login-375-dark.png](login-375-dark.png) |

Nové regresné screenshoty home/ride a mobilného menu sú v rovnakom priečinku. Pôvodná brand evidencia sa neprepisuje. Desktopová Edge automatizácia nenahrádza reálny iOS/Android ani manuálny screen reader audit.
