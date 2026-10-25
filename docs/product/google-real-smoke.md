# I03.1 – Real Google OAuth smoke

Stav: **preflight dokončený, reálne Google scenáre čakajú na manuálne prihlásenie používateľa**. Základ `52858e9`, vetva `dev`. Táto správa sa doplní iba podľa skutočne pozorovaných výsledkov. Historické simulátorové I02.1 testy nie sú real Google PASS.

**Historický preflight záznam:** stav a tabuľky nižšie zachovávajú pôvodné pozorovania. Neskoršie používateľom potvrdené výsledky sú v [doplnení z 26. 10. 2026](#neskoršie-potvrdené-výsledky--26-10-2026); pôvodné NOT TESTED nie sú aktuálnym hodnotením tam uvedených jednotlivých kontrol.

## Rozsah a izolácia

- Samostatný PostgreSQL 17.11 kontajner `taxido-i031-postgres`, iba nové DB `taxido_i031_login_test` a `taxido_i031_link_test`. Existujúca pracovná DB sa nepoužíva.
- Samostatná testovacia Docker sieť, Spring JAR z dokončenej I03, Vite HTTPS na `https://127.0.0.1:5173` a API proxy na loopback 8081. Callback presne `https://127.0.0.1:5173/api/v1/web/auth/google/callback`.
- Mailpit 1.32.0 slúži výhradne pre heslový fixture; žiadne reálne SMTP doručovanie. Host porty sú viazané iba na 127.0.0.1 (DB 55459, Mailpit 18059/11059).
- Google Client ID/secret načítané z používateľom určeného JSON výhradne do ignorovaných runtime env súborov s obmedzenými ACL. Hodnoty sa nevypisujú, nekopírujú do správy ani do frontend konfigurácie. Konfiguračný súbor sa nemení.
- Google prihlásenie prebieha v bežnom manuálnom Edge/InPrivate okne. Používateľ sám potvrdzuje lokálny certifikát, Google účet, autentifikáciu a súhlas. Google formuláre sa neautomatizujú; netreba zdieľať Google heslo/kódy. Dočasná same-origin kontrolná stránka a dev proxy zbierajú iba booleany, počty, cookie atribúty a jednosmerné digesty na porovnanie, bez hodnôt tokenov či OAuth URL.
- Dve DB umožňujú použiť jeden vyhradený Google testovací účet: nová Google-only identita v prvej a nezávislá heslová kolízna fixture v druhej. Nejde o zmazanie/prepis účtu v jednej DB.

## Preflight

| Kontrola | Stav | Dôkaz / obmedzenie |
|---|---|---|
| Vetva dev, čistý východiskový checkout | PASS | HEAD `52858e9` |
| Web OAuth client a povinné credentials | PASS | Overené iba booleany, bez hodnôt |
| Presný callback v dodanom JSON | PASS | Jeden redirect, presná požadovaná URI; živá Console sa tým ešte nepotvrdzuje |
| Migrácie V1–V22 v novej login DB a validate | PASS | Samostatný migration-role beh, žiadny Maven verify |
| Druhá nová link DB a validate | PASS | Aktívna login fixture zostala nezmenená |
| Backend health a Google capability | PASS | HTTP 200 a enabled=true |
| Google test-user/consent konfigurácia v reálnom Google | NOT TESTED | Overí až manuálny tok |
| Dôveryhodnosť lokálneho certifikátu v testovacom browseri | NOT TESTED | Prehliadač vyžaduje manuálne potvrdenie používateľa |

## Reálne scenáre

| # | Scenár | Stav | Dôkaz / dôvod |
|---|---|---|---|
| 1 | Nový zákazník cez skutočný Google | NOT TESTED | Čaká na manuálny návrat z Google |
| 2 | Jeden accountId a iba CUSTOMER | NOT TESTED | Vyžaduje serverové `/me` a DB kontrolu po #1 |
| 3 | Logout a opätovný Google login do rovnakého accountId | NOT TESTED | Vyžaduje druhý manuálny Google tok |
| 4 | HttpOnly/Secure cookies a CSRF | NOT TESTED | Vyhodnotí sa v autentifikovanom browseri |
| 5 | Reload a skutočná refresh rotácia | NOT TESTED | Vynúti sa expirácia iba konkrétnej session v izolovanej DB |
| 6 | Kolízia s registrovaným heslovým účtom | NOT TESTED | Druhá samostatná fixture, žiadne automatické merge |
| 7 | Explicitné prepojenie Google | NOT TESTED | Platná heslová session a manuálny Google dôkaz |
| 8 | Odpojenie a následný password login | NOT TESTED | Vyžaduje úspešné #7 |
| 9 | Zákaz odpojenia poslednej metódy | NOT TESTED | Overí sa v Google-only fixture #1 |
| 10 | Žiadne pozorované úniky tokenov | NOT TESTED | Kontroly JS storage, SPA URL a lokálnych logov po reálnych tokoch |

## Hranice hodnotenia

Prvý pokus cez viditeľný Playwright Edge profil skončil pred heslom hlásením používateľa „This browser or app may not be secure“: **FAIL testovacieho browser prostredia**, nie potvrdený aplikačný OAuth FAIL. Google login ani token exchange sa tým nepreukázal. Príčina automatizovaného profilu je pracovná hypotéza; následný úspech v bežnom manuálnom prehliadači ju môže podporiť. Nepoužili sa stealth úpravy ani vypínanie Google ochrán. [Google OAuth browser policy](https://developers.google.com/identity/protocols/oauth2/policies).

Automatické otvorenie náhradného bežného Edge okna cez Start-Process odmietla nástrojová kontrola s dôvodom „blocked by policy“, bez ďalšieho odôvodnenia. Používateľ preto otvára okno manuálne. To nemení konfiguráciu OAuth klienta ani backendu.

PASS sa pridelí iba po skutočnom serverovom výsledku a príslušnej DB/browser kontrole. Google redirect/consent sám nie je úspešný login. Pri nedostupnom testovacom účte alebo chybnej konfigurácii zostáva závislý scenár NOT TESTED; skutočne odmietnutý alebo nesprávny aplikačný výsledok sa uvedie ako FAIL s necitlivým dôvodom.

OAuth authorization code/state a jednorazový start ticket patria do príslušného krátkodobého protokolového toku. Nepublikujú sa ich URL/hodnoty. V cieľovej SPA URL nesmú zostať code ani Google/TAXIDO tokeny. Session/refresh sú povolené iba v HttpOnly cookies, nie v localStorage/sessionStorage/IndexedDB. Kontrola logov nezahŕňa interné Google logy.

Zatiaľ nevznikla oprava produkčného kódu ani nová OAuth implementácia. Celý Maven verify, GitHub Actions a PR sa nespúšťajú. Lokálne testovacie env/profile/collector súbory ostávajú ignorované Gitom.

## Neskoršie potvrdené výsledky — 26. 10. 2026

Zdroj: používateľom potvrdený reálny Google test, výslovne uvedený v zadaní I04. Tento dodatok zaznamenáva potvrdené pozorovania; pri implementácii I04 sa ďalší reálny Google login, OAuth smoke ani prístup do jeho DB nevykonal. Pôvodná preflight história zostáva vyššie bez prepisovania jej výsledkov.

| Kontrola | Aktuálny výsledok | Rozsah potvrdenia |
|---|---|---|
| Prvý login cez skutočný Google | PASS | Používateľ potvrdil úspešný prvý login |
| Jeden účet s rolou CUSTOMER | PASS | Potvrdený jeden CUSTOMER účet; nevznikol duplicitný účet |
| Jedna Google väzba, bez heslových credentials | PASS | Potvrdená Google-only identita s jedinou Google väzbou |
| Secure/HttpOnly session a refresh cookies | PASS | Potvrdené atribúty cookies; hodnoty cookies sa neuvádzajú |
| Cieľová SPA URL bez OAuth kódu | PASS | Potvrdená neprítomnosť kódu v cieľovej SPA URL |
| Reload a skutočná refresh rotácia | NOT TESTED | Prvý úspešný login tento scenár nepreukazuje |
| Logout a opätovný Google login do rovnakého účtu | NOT TESTED | Ďalší manuálny tok nebol potvrdený |
| Kolízia s heslovým účtom a explicitný link | NOT TESTED | Samostatné scenáre zostávajú otvorené |
| Unlink a následný password login | NOT TESTED | Samostatný scenár zostáva otvorený |
| Zákaz odpojenia poslednej prihlasovacej metódy | NOT TESTED | V reálnom toku nebolo potvrdené |
| CSRF a úplná kontrola storage/logov | NOT TESTED | Potvrdenie cookie atribútov a SPA URL nenahrádza tieto kontroly |

**Celé reálne Google OAuth overenie nie je dokončené.** PASS platí iba pre konkrétne potvrdené kontroly vyššie. Lokálne mock/simulátorové regresné testy I04 nie sú dôkazom ďalších reálnych Google scenárov. V tejto etape sa v OAuth smoke nepokračuje.
