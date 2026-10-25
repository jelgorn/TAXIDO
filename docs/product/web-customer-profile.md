# I04 — Zákaznícky profil

26. 10. 2026, vetva `dev`. `/profil` implementuje skutočný read/create/update tok nad existujúcim Customers API. Nepridáva autentifikačný systém, databázovú migráciu ani objednávky. Brand Kit v3, Inter/Inter Display, Petrol/Coral/Ivory a systémový light/dark režim zostávajú zachované.

## Endpointy a DTO

Všetky operácie idú výhradne cez existujúci `AuthSession.request`, same-origin cookie transport s `cache: no-store`. DTO a validácia boli overené proti `CustomerController`, `CustomerProfile`, `CustomerService`, `CustomerExceptionHandler` a existujúcej dokumentácii Customers.

| Operácia | Význam |
|---|---|
| GET `/api/v1/customers/me` | 200 načíta profil; iba 404 s kódom CUSTOMER_NOT_FOUND otvorí vytvorenie. Iná 404 je chyba služby |
| POST `/api/v1/customers/me` | Explicitné vytvorenie, 201 pri novom alebo 200 pri existujúcom profile. UI vždy prijme vrátené serverové údaje; opakovaný POST existujúci profil neprepisuje |
| PATCH `/api/v1/customers/me` | 200, body obsahuje iba skutočne zmenené profilové polia. Bez explicitných null; nezmenený formulár neposiela request |

Povolené vstupy sú `firstName`, `lastName`, `phoneNumber`, `preferredLanguage`. Mená sú povinné, po orezaní najviac 100 znakov, bez control znakov. Telefón má presnú backendovú E.164 syntax `\+[1-9][0-9]{6,14}`; nevzniká medzinárodný parser ani overenie existencie či vlastníctva čísla. Jazyk prijíma iba `sk` a `en`. Nový formulár explicitne zvolí a pošle `sk`; backendový default pri vynechaní zostáva `en`. Výber ukladá jazyk komunikácie, neprepína jazyk celého UI.

Odpoveď obsahuje `customerId`, `accountId`, štyri profilové polia a `createdAt`/`updatedAt`. Feature runtime overí DTO, platnosť kontaktov a zhodu vráteného accountId s overenou session. Do body sa vyberajú iba štyri povolené polia; ani údaje z response nemôžu preniesť IDs, rolu, email alebo credentials do mutácie.

## Životný cyklus a chyby

1. Overenie Identity session a roly CUSTOMER predchádza načítaniu profilu. Počiatočné načítanie zobrazuje stav bez formulára; nezakladá profil.
2. GET 200 otvorí úpravu, GET 404 CUSTOMER_NOT_FOUND prázdny formulár na vytvorenie. Pri obnovení stránky sa všetko načíta zo servera.
3. Klientská validácia pripojí chybu ku konkrétnemu labelu a presunie focus na prvé chybné pole. Backend zostáva autoritou a jeho 400 zobrazí bezpečnú spoločnú správu bez vymyslených fieldErrors.
4. Počas ukladania sú polia a odoslanie zablokované. Po úspechu sa zobrazuje vrátený serverový profil a potvrdenie, vrátane idempotentného POST 200 z druhej karty.
5. 400 a 403 ponechajú formulár s jasnou chybou; CSRF_INVALID má vlastné vysvetlenie. 401 spravuje existujúca session hranica: bezpečné čítanie sa môže raz obnoviť pre rovnaký účet, mutácia sa nikdy nezopakuje. Neobnoviteľná session skryje profil a vedie na login. 403 nie je onboarding ani dôvod na autentifikačný retry.
6. Pri 404 počas mutácie, 409, 503, chybe siete, timeoute alebo neplatnej odpovedi sa mutácia neopakuje. UI odstráni neistý draft a načíta aktuálny serverový stav; vysvetlí neistý výsledok a umožní ďalší výslovný krok. Ak zlyhá aj čítanie, zobrazuje iba chybu a tlačidlo načítania. Profilové requesty majú 15-sekundový timeout.

Pri prechodnom refreshe AuthSession odpojí chránenú stránku. Malý WeakMap marker scoped na session/account/generation zachová iba informáciu, že výsledok uloženia treba skontrolovať. Neuchováva kontakt, draft ani credentials. Nová inštancia stránky načíta serverový profil a zobrazí upozornenie; pri zmene účtu alebo generácie sa starý marker nepoužije.

Profilové čítanie sa počas tohto prechodného odpojenia zdieľa iba ako in-flight promise v rovnakej session/account/generation. Tak môže AuthSession dokončiť jediný povolený GET retry a pri druhej 401 ukončiť session, bez cyklu nových čítaní z opakovane pripájanej stránky. Po dokončení sa promise ihneď odstráni; výsledky sa necachujú. GET ruší session invalidácia alebo 15-sekundový deadline; odchod zo stránky sám výsledok ignoruje. Mutácia je navyše viazaná na abort signál stránky.

## Bezpečnostné hranice a viac kariet

- `/profil` používa existujúci CUSTOMER guard z `/web/auth/me`. DRIVER/ADMIN bez CUSTOMER nevyvolajú ani Customers request. `/ucet` zostáva pre všetkých prihlásených a zachováva správu Google/heslových metód; profilový odkaz sa zobrazí iba CUSTOMER.
- E-mail je informatívny text výhradne z overenej Identity session. Customers neobsahuje duplicitný e-mail ani heslo. Formulár nežiada dátum narodenia, adresu, platobné údaje alebo fotografiu.
- Session/refresh ostávajú HttpOnly; platný CSRF header pre každý POST/PATCH dodáva AuthSession po načítaní metadát a pomenovanej CSRF cookie. Bez bearer fallbacku, feature cache, automatických business retry alebo offline queue.
- Guard kľúčuje chránený obsah generáciou session a accountId. Logout, invalidácia, zmena role či účtu okamžite odpoja formulár. Requesty sa zrušia a oneskorené odpovede sa ignorujú. Osobné údaje profilu sa neukladajú do localStorage/sessionStorage ani URL.
- Existujúci AuthSession BroadcastChannel rieši zmeny identity medzi kartami. Pri focus/pageshow a návrate viditeľnej profilovej karty sa session znovu overí a profil načíta. Toto odpojenie zahodí aj neuložený draft; UI ho neobnovuje pre potenciálne iný účet.
- Nový `taxido-profile` BroadcastChannel prenáša iba konštantný signál `changed`, bez osobných údajov. Uloženie v druhej otvorenej karte zablokuje starý formulár do výslovného načítania s upozornením na nahradenie draftu.
- Backend nemá ETag/verziu pre podmienený PATCH: pri súbehu rovnakého poľa platí posledný serverom serializovaný zápis. Čiastkový PATCH zachová iné nezmenené polia, no signalizácia medzi kartami nie je serverová optimistic concurrency ochrana ani koordinácia iných zariadení.

## Google-only kompatibilita a návratové cesty

Profil závisí iba od overenej CUSTOMER session; nečíta a nevyžaduje heslové credentials ani prihlasovaciu metódu. Google-only CUSTOMER má rovnaký profilový tok. `/ucet` naďalej blokuje odpojenie jedinej Google metódy bez hesla.

`/profil` sa doplnil do oboch existujúcich frontendových zoznamov bezpečných návratových ciest. Jediná produkčná backendová zmena je pridanie tejto presnej cesty do `GoogleOidcFlow.safeReturn`; inak by existujúci Google login odmietol návrat z profilu. Customers, Identity session, OAuth mechanizmus a migrácie sa nemenia. Návrat overuje lokálny OIDC simulátor, žiadny nový reálny Google tok. Historický a neskorší používateľom potvrdený smoke sú oddelené v [Google reporte](google-real-smoke.md).

## Overenie

Príkazy sa spúšťajú z `web/` s Node 24.19.0, v rozsahu engines projektu:

| Kontrola | Výsledok |
|---|---|
| `npm run typecheck` | PASS |
| `npm run lint` | PASS |
| `npm run test` | PASS, 127 testov |
| `npm run build` | PASS |
| `npm run test:browser` | PASS, 114 testov (43 profilových + 71 existujúcich), 1,9 minúty |
| Backend `sh mvnw -B -ntp -Dtest=GoogleOidcIntegrationTest,GoogleOidcConfigurationTest test` | PASS, 27 testov, 0 failures/errors/skipped |

Unit testy používajú reálnu AuthSession nad syntetickým fetch kontraktom: GET 200/404, odmietnutie inej 404/403/409/503, POST 201/200, čiastkový PATCH, E.164 hranice, limity mien/jazyk, cudzí alebo neplatný DTO, aktuálny CSRF a zákaz retry POST aj PATCH po 401/403/409/503, response loss a timeoute.

Browser testy používajú explicitné mock HTTP fixtures, vrátane ukladania serverového stavu. Pokrývajú formuláre, loading/saving, validácie/focus, 400/401/403/404/409/503, sieť, neistý výsledok po commite, reload, Google-only účet, DRIVER/ADMIN odmietnutie, logout/invalidáciu/prepnutie účtu a oneskorené odpovede. Test s dvomi skutočne otvorenými browser kartami overuje signalizáciu uloženia. Axe WCAG A/AA kontroly a 200 % text bez horizontálneho overflow bežia pri 320/375/768/1440 px v light aj dark režime.

Finálny kompletný beh prešiel bez retry a bez vynechaných testov. Predchádzajúci diagnostický beh odhalil vnorený label výberu jazyka a prerušované kontrolné čítanie pri trvalej 401; oba problémy sú opravené. Regresný test trvalej 401 overuje dve Customers čítania a návrat na login. Všetkých šesť nových screenshotov bolo vizuálne skontrolovaných. Regenerované screenshoty starších etáp sa neprepisujú, aby sa zachovala ich historická evidencia.

Backendový úzky beh je potrebný iba pre rozšírenie návratovej cesty. Bežal v Linux Maven/Temurin 21 runneri s novými Testcontainers PostgreSQL databázami a lokálnym OIDC simulátorom. Nevstupuje do pracovnej ani Google smoke DB. Celý Maven verify, skutočný Customers browser/backend E2E, ďalší reálny Google smoke, GitHub Actions a produkčné nasadenie sa nespúšťali. Browser mocky nepotvrdzujú živú end-to-end integráciu. Manuálny screen reader a fyzické mobilné zariadenie zostávajú ďalším overením.

## Screenshoty a zmenené súbory

[Evidencia a screenshoty](web-customer-profile-evidence/README.md) obsahujú iba označené syntetické testovacie údaje.

Implementácia: `web/src/features/profile/api.ts`, `ProfilePage.tsx`, `web/src/app/router.tsx`, `web/src/features/auth/GoogleLoginButton.tsx`, `web/src/pages/LoginPage.tsx`, `AccountPage.tsx`, `web/src/shared/styles/layouts.css`.

Testy: `web/src/features/profile/api.test.ts`, `web/e2e/helpers/profile.ts`, `web/e2e/profile.spec.ts`, `backend/src/test/java/eu/taxido/backend/GoogleOidcIntegrationTest.java`. Backend: `backend/src/main/java/eu/taxido/backend/identity/infrastructure/GoogleOidcFlow.java`.

Dokumentácia: tento dokument, doplnený existujúci preflight `docs/product/google-real-smoke.md` a nový priečinok `docs/product/web-customer-profile-evidence/` s indexom a šiestimi PNG. Preflight bol pred začiatkom práce neversionovaný; jeho pôvodný obsah zostal zachovaný.
