# I02.1 – evidencia Google autentifikácie

25. 10. 2026; vetva `dev`, základ `13047cc`. [Architektúra, kontrakty a konfigurácia](../google-authentication.md).

| Kontrola | Výsledok |
|---|---|
| Web typecheck / lint | PASS |
| Web unit | PASS, 100 testov v 4 súboroch |
| Web build | PASS |
| Browser regresia | PASS, 55 testov; explicitné API mocky |
| Voliteľný HTTPS dev server | PASS, lokálny TLS štart a HTTP 200 na `/prihlasenie` |
| Nové backend Google testy | PASS, 23 HTTP/DB integračných + 3 konfiguračné testy |
| Kompletný backend Maven verify | PASS, 1 380 testov, 0 failures/errors/skipped; BUILD SUCCESS, 15:31 min |
| Skutočný Google OAuth smoke | NESPÚŠŤANÝ – chýba konfigurácia/testovací účet; používateľ zvolil lokálny simulátor |

Web: Node 24.19.0, npm 10.9.0, Vite 8.3.5, Playwright/Edge headless. Backend: Maven wrapper 3.9.12, Temurin 21 v Linux kontajneri, Boot 4.1.2/Security 7.1.2, Testcontainers PostgreSQL 17.11. Google client secret ani reálne Google účty neboli použité.

Finálny nefiltrovaný `mvnw -B -ntp verify` zahŕňa všetkých pôvodných 1 354 testov a 26 nových Google testov, vrátane 30 existujúcich WebAuthentication testov. Nepoužil skip, retry ani vylúčenie security/concurrency sád. Backend runner skončil s exit code 0 o 21:11 UTC; lokálne diagnostické logy sú v ignorovanej `.cache`. Testcontainers spravuje disposable služby; testovacie Maven runner kontajnery zostali zastavené. GitHub Actions neboli spustené, PR nevznikol.

## Čo bolo overené

Nová backend OIDC sada posiela reálne HTTP požiadavky do Spring security chainu a používa disposable PostgreSQL s runtime rolou. **Provider je lokálny simulátor**, ktorý overuje PKCE a client authentication a podpisuje ID tokeny testovým RSA kľúčom. Žiadny Google endpoint sa v týchto testoch nepoužíva.

Scenáre: nový Google-only účet/CUSTOMER, existujúci sub so zmeneným e-mailom, email collision bez zlúčenia, explicitné link/unlink, zachovanie DRIVER/ADMIN, odmietnutie provider ADMIN claimu, posledná metóda, Google-only reset/register bez credentials, issuer/audience/signature/nonce/expiry/email_verified, state/browser/expiry/replay, one-use ticket, safe returnTo, consent cancellation, disabled account, súbežné vytvorenie/link race/dvojitý unlink, account switch/revokácia počas LINK, password login počas rozpracovaného token exchange, cookies/CSRF/refresh/logout, audit/DB grants a upgrade V20→V21. Testy kontrolujú neprítomnosť JSESSIONID a provider tokenov/secrets v zachytených logoch.

Webová sada zachováva predchádzajúcich 43 testov a pridáva 12 Google scenárov. Overuje deaktiváciu bez konfigurácie, CSRF štart a backend navigáciu, callback bootstrap, chyby/zrušenie/konflikt, password confirmation, unlink, Google-only blokáciu poslednej metódy, driver správu vlastného účtu, axe a 200 % text. Session unit testy ďalej overujú jeden refresh pri súbežných 401, stale responses, cross-tab invalidáciu a zákaz replay business mutácií. [Responzívna matica](responsive-checks.json).

Natívna Windows JVM má už známy problém s NIO loopback pipe. Linux test runner zachováva skutočný Spring HTTP stack. Tri staršie lokálne admin-bootstrap test suites používajú test-only TCP loopback bridge do vlastnej Testcontainers DB; produkčný bootstrap ani jeho loopback obmedzenie sa nemení. Diagnostické behy odhalili tento infraštruktúrny rozdiel a staré očakávanie callback správy po novom zrušení toku; očakávanie bolo opravené na bezpečné odmietnutie. Tieto neúspešné/prerušené diagnostické behy sa nepovažujú za finálny PASS; finálny výsledok uvádza tabuľka vyššie.

HTTPS dev smoke používal existujúci jednorazový certifikát z ignorovanej `.cache/i02`, port 5175 a validoval TLS odpoveď lokálne s vypnutým overením certifikátu iba v tomto testovacom klientovi. Potvrdzuje zapojenie cert/key v Vite, nie Google consent, systémovú dôveru certifikátu ani reálny Google browser cookie lifecycle. Server bol po overení zastavený.

## Screenshoty

Aktuálnych osem Google login/metódy screenshotov bolo vizuálne prezretých. Ide o UI s explicitnými testovými API fixtures; syntetický e-mail na stránke účtu nepredstavuje reálny Google profil. Prázdny login nezobrazuje credentials. TAXIDO logo, fonty, farby a témy zostali zachované.

| Rozhranie | Light | Dark |
|---|---|---|
| Login desktop 1440 × 960 | [PNG](google-login-1440-light.png) | [PNG](google-login-1440-dark.png) |
| Login mobile 375 × 960 | [PNG](google-login-375-light.png) | [PNG](google-login-375-dark.png) |
| Metódy desktop 1440 × 960 | [PNG](methods-1440-light.png) | [PNG](methods-1440-dark.png) |
| Metódy mobile 375 × 960 | [PNG](methods-375-light.png) | [PNG](methods-375-dark.png) |

Tento priečinok obsahuje aj novú regresnú home/ride/menu a password-login evidenciu. Historické I02/brand/foundation screenshoty sa neprepisujú. Automatizácia desktop Edge nenahrádza fyzický mobil ani manuálny screen reader audit.

Pred skutočným použitím Google zostáva smoke s bezpečne dodanou lokálnou konfiguráciou a vyhradeným testovacím účtom podľa [návodu](../google-authentication.md#externá-konfigurácia-a-google-cloud-console). I02 heslový HTTPS E2E je zachovaný ako [historický výsledok](../web-auth-evidence/README.md), neoznačuje sa za nové Google overenie.
