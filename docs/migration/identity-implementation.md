# TAXIDO 1.0 – Identity, etapy 2A až 2A.3

Aktualizácia 3S.2B (24. 10. 2026): Pricing používa úzky `IdentityAccountAccess.lockActiveCustomerForQuote`
s Account **FOR NO KEY UPDATE**, kontrolou aktuálneho ACTIVE/CUSTOMER po čakaní a ďalšou živou
session/role kontrolou v QuoteService po tariff locku. Tento režim stále serializuje Account writery,
ale povoľuje FK KEY SHARE z tarifnej administrácie. Interný repository názov je
`lockAccountWithoutKeyUpdate`; existujúce Dispatch aplikačné rozhranie a jeho SQL správanie sa nemenia.
Customers/Booking, login, password reset, refresh/logout a ostatné FOR UPDATE cesty ostávajú nezmenené.
Podrobnosti a regresné dôkazy: [stabilization-f01-fix.md](stabilization-f01-fix.md). Pôvodné výsledky
jednotlivých Identity etáp nižšie sú historické, nie výsledok nového verify.

Dátum: **24. 10. 2026**. Stav: implementovaný a overený **mobilný bearer aj webový cookie/CSRF flow**.
Web používa existujúce opaque sessions; etapa 2A.2 pridáva V3 pre refresh credentials.
Etapa 2A.3 pridáva V4 a obnovu hesla s atómovou globálnou revokáciou.
Pôvodné architektonické dokumenty zostali zachované;
tento dokument spresňuje aktuálny rez Identity, bez Customer/Driver profilov a bez ďalších domén.

## Implementované rozhodnutia

- Jeden modul `eu.taxido.backend.identity`: `api`, `application`, `domain`, `repository`, `infrastructure`.
  Controller mapuje DTO a HTTP; pravidlá účtu, overenia, loginu a revokácie vlastní IdentityService.
- Spring Security 7.1.2 spracúva autentifikáciu a RBAC. Serverové sessions sú v PostgreSQL;
  `SessionCreationPolicy.STATELESS` znamená, že filter nepoužíva servlet HttpSession, nie absenciu DB sessions.
- Explicitný Authorization Bearer transport zostáva pre mobil; web má samostatné cookie auth endpointy.
  URL query ani klientské accountId nemôžu vybrať autentifikovanú identitu. Žiadne JWT,
  externý IdP ani predvolený používateľ. Oba transporty volajú rovnakú IdentityService a repository.
- Identity používa konkrétny JdbcTemplate repository: riadkové zámky a podmienené zápisy sú pri tomto reze
  priamo viditeľné. TransactionTemplate používa existujúci Spring transaction manager/datasource.
  Nepribudol generický persistence framework ani duplicitný ORM model k každej tabuľke.
- Nové Identity ID sú UUID; legacy účty sa zatiaľ neimportujú. Budúce mapovanie legacy ID zostáva samostatná úloha.

## API kontrakt

| Metóda a cesta | Vstup | Úspech / ochrana |
|---|---|---|
| POST `/api/v1/auth/register` | email, password | 202, rovnaký text pre novú aj existujúcu adresu; vždy iba CUSTOMER |
| POST `/api/v1/auth/verify-email` | email, token | 204; jednorazové serverové overenie |
| POST `/api/v1/auth/login` | email, password | 200: accessToken, tokenType=Bearer, expiresAt, refreshToken, refreshExpiresAt |
| POST `/api/v1/auth/logout` | Authorization header alebo samostatný JSON refreshToken | 204; revokuje príslušnú family |
| GET `/api/v1/auth/me` | Authorization header | 200: vlastné accountId, email, roles |

Prvé tri POST sú verejné, ale limitované. Vstup je application/json a Bean Validation;
neznáme polia vrátane role/roles sú odmietnuté. Email je ASCII, oreže sa a celý normalizuje na lowercase.
Neoveruje sa DNS ani produkčné doručenie: lokálny tok overuje token zachytený Mailpitom.
Heslo má 12–128 znakov; žiadny trim alebo tiché skracovanie UTF-8.

Chyba má JSON `{status, code, message}` bez interných entít, SQL, stacktrace alebo rejected values.
400 INVALID_REQUEST/INVALID_VERIFICATION, 401 INVALID_CREDENTIALS/UNAUTHENTICATED,
400 AMBIGUOUS_CREDENTIALS, 403 FORBIDDEN/CSRF_INVALID, 415 UNSUPPORTED_MEDIA_TYPE,
429 RATE_LIMITED, 503 IDENTITY_UNAVAILABLE;
neočakávaná chyba má všeobecné 500. Auth odpovede vrátane chýb majú Cache-Control: no-store.

Verejný presný GET `/actuator/health` zostal bez detailov. Management sa ostatným klientom
nesprístupňuje. CUSTOMER dostane 403 pre `/api/v1/admin/**` a `/api/v1/driver/**`;
požadované roly sú ADMIN/DRIVER, pričom tieto controllery ešte neexistujú.
Ostatné neimplementované API zostáva denyAll. Me vyžaduje platnú access session; logout môže použiť aj refresh verifier.

## Dátový model a oprávnenia

Aktuálny kontrakt F04/V20: [úplná pred/po matica](stabilization-f04-fix.md). Table-wide Identity UPDATE
je odobraté; account mení iba state/email_verified_at, session/family iba revoked_at, refresh credential
iba consumed_at, credentials iba password_hash. Account/session/family/credential identity a immutable
expiry/verifier nemajú UPDATE grant. Metadata je SELECT-only. Technický DELETE cleanup zostáva.
Verification challenge a reset delivery hash sú zámerne mutable kvôli obnoveniu/doručeniu tokenu;
nejde o access/refresh credential. Session má family_id už pri INSERT. Nový reset challenge vzniká
DELETE eligible starého + INSERT nového v rovnakej Account-first transakcii, bez UPDATE id/expiry.

Nová [V2 migrácia](../../backend/src/main/resources/db/migration/V2__create_identity.sql)
nadväzuje na nedotknutú V1; aplikácia má stále Flyway vypnuté a Hibernate validate.
Samostatný Maven migration profil používa taxido_migration, runtime iba taxido_app.
Hibernate validuje technické metadáta V1, nie duplicitné JPA mapovanie Identity tabuliek;
V2 schému overujú Flyway a integračné testy. Migračný/validate krok musí predchádzať štartu runtime.

| Tabuľka v schéme taxido | Význam a obmedzenia | Runtime DML |
|---|---|---|
| identity_account | UUID PK, UNIQUE normalizovaný email, PENDING_VERIFICATION/ACTIVE/DISABLED, časy; ACTIVE vyžaduje email_verified_at | SELECT, column INSERT; UPDATE iba state/email_verified_at |
| identity_credentials | account_id ako PK/FK, iba verzovaný password hash | SELECT, INSERT; od V4 iba UPDATE(password_hash) |
| identity_account_role | PK account_id+role, FK na účet, CHECK CUSTOMER/DRIVER/ADMIN | SELECT; CUSTOMER/DRIVER iba cez úzke V20 funkcie, bez priameho INSERT |
| identity_session | UUID PK, FK na účet, UNIQUE 32-byte token hash, created/expires/revoked; expiry > creation | SELECT, column INSERT, UPDATE revoked_at, DELETE cleanup |
| identity_email_verification | Jeden current challenge na účet, FK/UNIQUE; 32-byte hash, expiry/consumption, 0–5 failed a 0–3 send attempts; queue časy | SELECT, INSERT, UPDATE, DELETE |
| identity_rate_limit | PK scope+32-byte subject hash, atómový počet a expiry; CHECK povolených scopes a počtu | SELECT, INSERT, UPDATE attempts/expires_at, DELETE cleanup |

Fyzické FK sú ON DELETE CASCADE; runtime nemá DELETE account ani credentials/roles.
V20 roly zapisuje izolovaný NOLOGIN function owner. Runtime má EXECUTE iba konštantných CUSTOMER
a auditovaných DRIVER operácií; nemá INSERT rolí ani grant auditu. First-ADMIN funkciu môže vykonať
iba samostatný provisioning principal, nikdy bežný runtime. Runtime nemá CREATE/ALTER/DROP/TRUNCATE
ani prístup k Flyway histórii/migračnej/provisioning/writer role.
Nepridávajú sa plošné default grants. Všetky SQL hodnoty sú parametre, stavové/role konštanty určuje server.

## Heslá a sessions

Použitý je Spring Security DelegatingPasswordEncoder s prefixom `pbkdf2@SpringSecurity_v5_8`:
štandardný PBKDF2-HMAC-SHA256 encoder, náhodná 16-byte soľ, 310 000 iterácií a 256-bit výstup.
Nepoužíva sa rýchly SHA hash hesiel. Výber PBKDF2 nevyžaduje ďalšiu kryptografickú knižnicu a nemá
bcrypt limit 72 UTF-8 bajtov. Produkčný work factor treba zmerať na cieľovom hardvéri;
zmena parametrov musí dostať nový encoder ID, nie zmeniť význam existujúceho prefixu.
Pozri [oficiálny PasswordEncoder model](https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html).

Session aj verification token vznikajú zo SecureRandom 32 bajtov, Base64URL bez paddingu (43 znakov).
SHA-256 sa používa **iba na vysokoentropické tokeny** a limit kľúče, nie na heslá.
V aplikačnej DB nie je plaintext token; raw session dostane klient iba pri úspešnom logine,
raw verification token iba adresát v lokálnom e-maile. Nikdy sa nepridáva do URL, auth registračnej odpovede ani logov.

Login kontroluje heslo aj ACTIVE stav. Pre neexistujúci účet sa vykoná PasswordEncoder.matches
proti internému náhodnému dummy hashu; nesprávne heslo, pending a disabled účet majú rovnakú odpoveď.
Rovnaký password work pri registrácii sa robí aj pre duplicate. E-mail sa doručuje mimo HTTP requestu,
aby odpoveď neprezradila existenciu účtu cez čakanie na SMTP. Nie je to formálny dôkaz konštantného času.

Každý login vytvorí novú session, bez preberania JSESSIONID alebo klientom dodaného identifikátora.
TTL je pevne 15 minút, bez sliding expiration. Filter pri každej požiadavke číta hash session,
revokáciu, expiráciu, stav účtu a aktuálne roly. Deaktivácia účtu zastaví ďalšie použitie všetkých sessions;
logout revokuje aktuálnu family bez globálneho odhlásenia. Súbežne už autorizovaná požiadavka sa spätne neruší.
Po expirácii access je dostupný refresh flow; po skončení refresh platnosti treba login. Obnova zabudnutého hesla je uvedená nižšie.

## Overenie e-mailu a doručenie

Registrácia a založenie challenge/delivery jobu sú jedna transakcia. Duplicitná registrácia nikdy
neprepíše heslo ani roly účtu. Aktívny/disabled účet nedostane nový overovací mail.
Challenge žije najviac 15 minút od vytvorenia, povoľuje najviac 5 chybných tokenov.
Verify zamkne account a challenge, porovná hash cez MessageDigest.isEqual a atómovo spotrebuje token
aj aktivuje účet. Chybný pokus sa commitne pred vyhodením HTTP chyby; rollback neobnoví počet pokusov.
Súbežné použitie platného tokenu môže uspieť iba raz.

Challenge riadok obsahuje aj minimálny **trvalý delivery job**, bez tela mailu a raw tokenu.
Worker claimuje jeden splatný job cez FOR UPDATE SKIP LOCKED, vytvorí nový token a commitne jeho hash,
send counter a minútový retry termín. Až potom volá SMTP, bez DB zámkov. Úspech potvrdí iba pri zhode
aktuálneho hash; pád/SMTP chyba nechá job na retry. Celkovo najviac 3 pokusy, nikdy nepredlžujú pôvodný TTL.
Po úspešnom doručení môže opakovaná registrácia po 60 sekundách požiadať o nový mail, stále v rovnakom
limite challenge. Po expirácii vznikne nová generácia challenge podľa registračných rate limitov.

**Dôležitá sémantika retry:** každé nové doručenie rotuje hash. Pri nejasnom SMTP výsledku môže byť
predošlý mail doručený, ale po retry už neplatný; používateľ má použiť najnovší token.
Systém nesľubuje exactly-once e-mail. Táto voľba zachováva atomický trvalý job bez ukladania plaintext
verification secretu alebo zavádzania šifrovacieho kľúča/outbox frameworku v tejto etape.

Compose aj testy používajú iba **Mailpit 1.32.0**, bez relay a forwarding konfigurácie.
UI aj SMTP port sú localhost. Delivery scheduler je defaultne vypnutý, local profil ho zapne;
testy ho volajú deterministicky cez internú metódu. Samostatný JAR bol navyše overený s automatickým schedulerom.
Mail health indicator je vypnutý, aby verejný minimálny health z etapy 1 nevyžadoval SMTP v test profile;
sledovanie nedoručených jobov treba doplniť pred produkciou.

## Limity a retencia

| Operácia | E-mail | Priamy zdrojový IP |
|---|---|---|
| Register | 3/hodinu | 20/15 minút |
| Login | 5/15 minút | 30/15 minút |
| Verify | 10/15 minút + 5 chýb/challenge | 60/15 minút |

Počítajú sa všetky validované pokusy vrátane úspešných; 429 je generické a má konzervatívne Retry-After 3600.
PostgreSQL UPSERT je atómový a counter transakcia sa commitne nezávisle od neskoršieho auth výsledku.
Po prekročení IP limitu sa už nevytvárajú nové email buckets. Reštart aplikácie limity nevynuluje.
`server.forward-headers-strategy=none`: X-Forwarded-For sa nepovažuje za dôkaz IP.
Pri nasadení za proxy treba pred verejným spustením navrhnúť dôveryhodnú proxy hranicu; inak klienti zdieľajú limit proxy.

Hodinový cleanup odstráni rate buckets a challenges expirované viac než deň a sessions expirované viac než 7 dní.
Account/credentials sa automaticky nemažú. Account-targeted limity môžu dočasne zablokovať aj oprávneného
používateľa pri cielenom útoku; pred produkciou treba zmerať limity a doplniť prevádzkové riešenie zneužitia.
Request-size/global edge limity a ochrana proti distribuovanému DoS nie sú týmto malým limiterom vyriešené.

## Webový transport a CSRF (etapa 2A.1)

| Metóda a cesta | Kontrakt |
|---|---|
| GET `/api/v1/web/auth/csrf` | Verejný, nastaví natívnu JS čitateľnú CSRF cookie; JSON obsahuje iba headerName a cookieName |
| POST `/api/v1/web/auth/login` | Rovnaké email/password DTO a IdentityService.login ako mobil, vyžaduje CSRF, 204 bez tela a session cookie |
| GET `/api/v1/web/auth/me` | Cookie identita, rovnaké vlastné accountId/email/roles ako mobil |
| POST `/api/v1/web/auth/logout` | Cookie identita + CSRF; revokácia v DB, zmazanie session a CSRF cookie, 204 |

Session cookie `__Host-TAXIDO_SESSION` má HttpOnly=true, Secure=true, SameSite=Lax, Path=/,
bez Domain. Browser __Host prefix obmedzuje cookie na HTTPS host a koreňovú cestu.
Jej Max-Age je zostávajúca DB platnosť zaokrúhlená nadol na celé sekundy; DB expirácia sa nemení.
CSRF cookie `__Host-XSRF-TOKEN` je tiež Secure/host-only/Path=/SameSite=Lax, ale HttpOnly=false.
Session sa nevracia v JSON, neprenáša v URL ani neukladá do localStorage. V DB ostáva len SHA-256 hash.
Všetky citlivé odpovede majú no-store a rovnaké bezpečné JSON chyby bez redirectu.

Používa sa natívne Spring Security 7 `csrf.spa()` s `CookieCsrfTokenRepository` a hlavičkou X-XSRF-TOKEN.
SPA handler prijíma raw hodnotu cookie v hlavičke a zachováva natívnu ochranu maskovaného request atribútu.
Nejde o vlastný CSRF algoritmus ani o DB uložený CSRF secret. Pred loginom treba GET csrf a header;
po úspešnom login/logout natívne CsrfAuthenticationStrategy/CsrfLogoutHandler zmažú starý token.
Klient urobí nový GET csrf pred ďalšou mutáciou. Bez tokenu alebo pri nezhode cookie/header dostane 403.
Starý header proti novej cookie zlyhá; natívny cookie repository nemá serverový register už použitých CSRF tokenov.
Pozri [Spring Security CSRF pre SPA](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html).

Webový security chain nemá CSRF výnimky pre mutácie. Druhý chain ponecháva pôvodné mobilné
auth výnimky a vynecháva CSRF pre spoločné API až po úspešnom overení Bearer tokenu vo filtri.
Prítomnosť hlavičky sama nestačí. Mobilné `/api/v1/auth/**` odmietnu session cookie a webové
`/api/v1/web/auth/**` odmietnu Bearer. Na budúcom spoločnom API rezervovaná session cookie vyberie
webový chain; bez nej sa použije bearer chain. Rovnaká identita a RBAC pravidlá nepotrebujú druhý controller.
Kombinácia Authorization s rezervovanou session cookie, aj chybnou, alebo duplicitné session cookies
vrátia 400 AMBIGUOUS_CREDENTIALS pred CSRF/operáciou. Samotná CSRF cookie nie je autentifikácia.
Expirovaná/revokovaná session dostane na chránenom API 401; verejné GET csrf/POST login ju vymažú
a dovolia nový login, stále s CSRF kontrolou. Verejný minimálny health zostáva bez cookie side effects.

Development HTTP je explicitný: local profil nastaví `taxido.identity.web.development-http=true`.
Guard vyžaduje aktívny local, nanajvýš ďalší test a bind 127.0.0.1 alebo ::1.
Iná kombinácia (vrátane local+prod/production/staging) alebo verejný bind odmietne štart.
Dev cookies sa volajú TAXIDO_DEV_SESSION/TAXIDO_DEV_XSRF_TOKEN, majú Secure=false, session stále HttpOnly.
Default a všetky ostatné profily vydávajú Secure __Host cookies; produkcia odmieta dev session názov.
Secure nie je voľne prepínateľné nastavenie odvodené z requestu ani forwarded headers.

React má používať same-origin HTTPS a lokálny Vite proxy pre /api, `credentials: 'same-origin'`,
iba CSRF cookie čítať cez document.cookie a jej hodnotu pridať k mutáciám. Príklad je v
[backend README](../../backend/README.md#web-cookie-session-a-csrf). Backend nemá otvorený credentialed CORS;
ľubovoľný cross-origin preflight sa odmieta. Žiadne React/Vite súbory nevznikli.

## Refresh sessions (etapa 2A.2)

Presné HTTP kontrakty, cookie politika a príklady sú v [README](../../backend/README.md#refresh-sessions-etapa-2a2).
Login vytvorí novú family s rovnakým účtom, PBKDF2 a limitmi. Nevzniká nový systém identity.

| Model | Dôležité invarianty | Runtime práva |
|---|---|---|
| identity_refresh_family | UUID, account FK, MOBILE/WEB, created_at, pevné expires_at, revoked_at; UNIQUE id/account | SELECT/INSERT/UPDATE/DELETE |
| identity_refresh_credential | UUID, family FK, UNIQUE 32-byte SHA-256 verifier, created/expires/consumed; partial UNIQUE family WHERE consumed_at IS NULL | SELECT/INSERT/UPDATE |
| identity_session.family_id | Nullable pre staré access-only sessions; composite FK family_id/account_id bráni cudziemu účtu; index | Pôvodné session DML |

[V3 migrácia](../../backend/src/main/resources/db/migration/V3__create_refresh_sessions.sql) nemení V1/V2.
FK majú ON DELETE CASCADE, aby family retention odstránila aj verifiery. Runtime nemá priamy DELETE
credentials ani DDL/Flyway práva. Migration účet vlastní nové objekty; automatický runtime Flyway zostáva vypnutý.

Tokeny sú náhodné 256-bitové opaque hodnoty cez existujúci SecureRandom/TokenSecrets; v DB je iba SHA-256.
Access TTL zostáva 15 minút. Refresh má predvolene 7 dní a family absolútne 30 dní od loginu.
`taxido.identity.refresh.token-ttl`/`absolute-ttl` sú Duration; kladné token TTL musí byť <= absolute TTL.
Nová expirácia je min(now + token TTL, pôvodný absolútny koniec). Absolútny limit sa ukladaním novej
generácie nemení. Limit sa týka obnovovania; posledný access má svojich 15 minút.
Absolútny limit sa zachytí pri loginu, existujúce family držia uložený absolútny koniec.
Token TTL z aktuálnej konfigurácie sa použije pri vydaní každej novej generácie.

POST `/api/v1/auth/refresh` prijíma iba validovaný JSON refreshToken bez Authorization/auth cookies.
Vracia rovnaký rozšírený LoginResponse ako mobilný login; žiadne accountId ani roly ako autoritatívny vstup.
POST `/api/v1/web/auth/refresh` číta iba samostatný HttpOnly `__Host-TAXIDO_REFRESH` a vyžaduje natívny
SPA CSRF. Vracia prázdne 204 a rotované cookies. Refresh cookie má Secure, HttpOnly, SameSite=Lax,
Path=/, bez Domain a Max-Age najviac jej serverovú platnosť. Dev `TAXIDO_DEV_REFRESH` má rovnaký
local/loopback guard ako access cookie. Nesprávny dev názov a duplicity sa v produkčnej politike odmietnu.
Raw web refresh nikdy nie je v JSON, URL ani JS úložisku. Refresh cookie sama neautentifikuje doménové API.
Family je viazaná na pôvodný MOBILE/WEB transport a nesprávny transport ju nerotuje.

GET csrf funguje aj po expirácii access a ponechá refresh cookie; neplatný access odstráni.
Úspešný web refresh natívnou CsrfAuthenticationStrategy zmaže CSRF cookie a React musí pred mutáciou
zavolať nový GET csrf. Chýbajúci/nesprávny token dá 403 bez rotácie; web nie je CSRF výnimka.
Authorization + ktorákoľvek rezervovaná auth cookie sa odmietne 400 ešte pred CSRF/rotáciou.
Mobilný refresh je samostatná JSON výnimka bez cookie fallbacku, bežné Bearer pravidlá zostali zachované.
Refresh pokusy majú trvalý limit 60/priamy IP/15 minút zdieľaný oboma transportmi, bez dôvery v X-Forwarded-For.

Transakcia zamyká účet a potom family, po zámku znovu číta consumed stav. Spotrebuje starý token,
revokuje doterajšie access sessions family a vloží novú access aj refresh credential. Unique index je
druhá ochrana proti dvom nespotrebovaným následníkom. Ak sa transakcia nepodarí, nevznikne čiastočná rotácia.
Replay revokácia sa commitne pred generickou 401 INVALID_REFRESH; výnimka ju nesmie rollbacknúť.

| Situácia | Výsledok |
|---|---|
| Dva legitímne paralelné refresh requesty | Najviac jeden 200; ďalší je replay 401 a revokuje aj následníka. Klient potrebuje nový login |
| Opakované použitie spotrebovaného tokenu | Revokácia celej príslušnej family aj access sessions; ostatné zariadenia ostanú aktívne |
| Stratená úspešná HTTP odpoveď | Retry starého tokenu má rovnakú prísnu replay politiku, bez grace okna či uloženého plaintext následníka |
| Logout prvý v súbehu | Nasledujúci refresh je 401 |
| Refresh prvý v súbehu | Logout cez refresh verifier revokuje aj práve vydaného následníka |
| Expirácia tokenu/family | Nový refresh 401; rotácia nikdy neposúva absolútny limit. Family expiry pri pokuse revokuje aj access |
| Disabled účet | Access sa odmieta; refresh pokus revokuje family. Interná globálna revokácia je pripravená pre budúce security udalosti |
| Neznámy alebo nesprávny transport tokenu | Generické 401 bez revokácie cudzej family |

Logout s pôvodným platným Bearer access zostáva podporovaný. Mobil môže po jeho expirácii použiť
JSON refreshToken bez Authorization na existujúcom logout endpoint; oba údaje naraz sú 400.
Web logout použije session alebo refresh cookie a vždy CSRF; vymaže access/refresh/CSRF cookies.
Aj známy spotrebovaný/expirujúci verifier môže iba revokovať vlastnú family; nikdy vytvoriť session.
Táto možnosť rieši odhlásenie počas rotácie. Ak klient trvá na už revokovanom access v Authorization,
filter ho odmietne 401; logout retry má použiť samostatný refresh credential.
Interná `RefreshSessionService.revokeAllForAccount(UUID)` zamkne účet a revokuje všetky jeho family/access,
bez verejného globálneho logout/admin endpointu; password-reset confirm ju od etapy 2A.3 využíva v tej istej
transakcii ako zmenu hesla. Staré pre-V3 access-only sessions majú naďalej pôvodný logout.

Consumed verifiery ostávajú až do absolútneho konca family + 7 dní, aj keď samy dávno expirovali.
Cleanup potom odstráni family kaskádou; samostatne čistí staré access sessions ako predtým.
Server nedokáže odlíšiť útočníka od legitímneho opakovania. Držiteľ starého verifiera tak môže vynútiť
logout vlastnej family; prísna politika je zámerná. Ukradnutý aktuálny token môže uspieť pri prvom
použití, kým nenastane replay. Klienti musia serializovať refresh aj medzi kartami a koordinovať logout.
Rozhodnutie vychádza z [RFC 9700 §4.14.2](https://www.rfc-editor.org/rfc/rfc9700.html#section-4.14.2),
bez zavádzania OAuth providera.

## Password reset a account recovery (etapa 2A.3)

Existujúci e-mail verification model je viazaný na PENDING_VERIFICATION, aktiváciu účtu a vlastné retry
pravidlá. Preto ho recovery nemení ani nerecykluje. [V4](../../backend/src/main/resources/db/migration/V4__create_password_reset.sql)
pridáva samostatnú PASSWORD_RESET výzvu a trvalý job oznámenia, stále v tom istom Identity module.
TokenSecrets, PasswordEncoder, rate limiter, JavaMailSender/IdentityEmailDispatcher a revokácia z 2A.2 sa zdieľajú.

| Model | Invarianty / oprávnenia |
|---|---|
| identity_password_reset | Jedna výzva/účet, UUID, account FK CASCADE, účel PASSWORD_RESET, UNIQUE 32-byte hash, created/expires/consumed, 0–5 chýb, 0–3 SMTP pokusy, retry čas; konkrétne runtime CRUD |
| identity_password_reset_notice | UUID event, account FK CASCADE, created, 0–3 SMTP pokusy, retry/delivered čas, bez hesla/tokenu/tela mailu; konkrétne runtime CRUD |
| identity_credentials | V4 pridáva iba stĺpcové UPDATE(password_hash), nie UPDATE(account_id) ani DELETE |
| identity_rate_limit | Pridané RESET_REQUEST_IP/EMAIL a RESET_CONFIRM_IP/TOKEN scopes |

CHECK, UNIQUE, FK a indexy chránia stav aj lookup/delivery. V1/V2/V3 zostali nedotknuté; DDL iba migration
účtom. Runtime Flyway/SQL init sú stále vypnuté, Hibernate validate. Pred ďalším lokálnym runtime štartom
treba explicitný migrate/validate príkaz z README; existujúci Compose volume sa automaticky nemenil.

API je `POST /api/v1/auth/password-reset/request` (email) a `/confirm` (token, newPassword), s rovnakými
cestami pod `/api/v1/web/auth/password-reset`. Oba transporty volajú PasswordResetService.
Request je generické 202 s rovnakým textom pre existujúci/neexistujúci/pending/disabled účet. Iba ACTIVE
s overeným e-mailom dostane challenge/delivery; ACTIVE má DB constraint na email_verified_at.
Confirm je 204 bez tela/novej session alebo generické 400 INVALID_RESET. Neznáme JSON polia sa odmietnu;
token neurčuje klientské accountId ani roly. Heslo má rovnaké @NotBlank/12–128 znakov ako registrácia,
bez trimovania, musí sa líšiť od aktuálneho a zostáva v existujúcom PBKDF2 formáte.

Reset token má 256 bitov SecureRandom, v DB iba SHA-256 verifier; účel je samostatný od overenia emailu,
access a refresh tokenov. Kladná konfigurovateľná Duration `taxido.identity.password-reset.token-ttl`
predvolene PT15M beží od requestu. Opakovaný request pred expiráciou nič neprepisuje/nepredlžuje/neposiela
znovu; zmena hesla neexistuje, kým nie je platný confirm. Expirácia/spotrebovanie umožní novú generáciu
v rámci request limitov. Úspech spotrebuje všetky nepoužité výzvy účtu; UNIQUE account aktuálne povoľuje len jednu.

Request má 3/email/hodinu a 20/priamy IP/15 minút, confirm 10/verifier a 30/IP/15 minút.
Existujúce aj neexistujúce emaily dostávajú rovnaké buckets. Aj úspešné pokusy sa počítajú; counter
transakcia sa commitne samostatne. Neznámy náhodný token obmedzuje IP; známy token pri totožnom hesle
spotrebuje jeden z 5 chybných pokusov výzvy. Vyčerpanie challenge nemení ACTIVE stav a neblokuje login.
Malformed vstupy sú 400, rate limit 429 s existujúcim Retry-After; klientské forwarded IP sa ignoruje.
Request vykonáva rovnakú dummy PBKDF2 prácu pre všetky validné adresy a SMTP až worker. Je to praktické
tlmenie timing rozdielov, nie dôkaz konštantného času DB vetiev; meranie a edge ochrany zostávajú potrebné.

Web vždy používa natívny SPA CSRF, aj anonymne. Po expirácii access môže získať CSRF a vykonať recovery;
neplatná access cookie sa vymaže. Mobilné JSON cesty majú explicitnú výnimku a odmietajú auth cookies;
Authorization + auth cookie je naďalej 400 pred operáciou. Cookie guard/atribúty ani CORS sa neuvoľnili.
Úspešný web confirm vymaže access/refresh/CSRF cookies; klient obnoví CSRF a ide na bežný login.
Po mobilnom confirm klient odstráni uložené credentials. Auth odpovede/chyby majú no-store.

Confirm zamkne účet, až potom konkrétnu reset výzvu a znovu skontroluje hash/consumed/expiry/pokusy.
V jednej transakcii zmení password hash, spotrebuje výzvu, zaradí notice a cez existujúce
RefreshSessionService.revokeAllForAccount revokuje všetky access sessions aj refresh families vrátane
ostatných zariadení a pre-V3 sessions. Chyba revokácie rollbackne aj password/challenge/notice.
Login číta credentials samostatným READ COMMITTED SQL príkazom až po získaní zámku účtu; spojený query
snapshot pred čakaním by mohol zachovať starý password hash. Refresh používa ten istý account lock.
Login/refresh pred resetom má výsledok revokovaný resetom; po resete staré credentials neuspejú.
Dve potvrdenia rovnakého tokenu majú najviac jeden úspech. Už autorizovanú rozbehnutú operáciu nemožno
spätne zrušiť. Login s novým heslom po úspešnom resete je dovolený.

Doručenie využíva rovnaký lokálny Mailpit a delivery-enabled ako verification. Trvalý challenge job sa
claimne/commitne pred SMTP, raw token je iba v pamäti workeru a texte mailu na manuálne vloženie.
Žiadny URL odkaz, dôvera v Host, referrer token ani frontend úložisko. Retry rotuje verifier, nepredlžuje
TTL; najviac 3 SMTP pokusy, minútový odstup. Pri nejasnom SMTP výsledku platí najnovší token.
SMTP už rozbehnutý pri confirm môže doručiť starý mail, ale token sa po spotrebovaní nedá použiť.

Notice sa odosiela až po potvrdenom resete, samostatným trvalým jobom, bez tokenu/hesla. SMTP zlyhanie
nemôže vrátiť heslo späť; retry najviac 3 pokusy po minúte. Pád medzi SMTP a DB ack môže dať duplicitu,
exactly-once sa nesľubuje. Reset výzvy sa čistia deň po expirácii, notice joby po 7 dňoch. Job zaznamenáva
account/čas úspešného resetu; generické aplikačné audity neobsahujú email, heslá, tokeny ani provider exception.
Monitoring vyčerpaných jobov, produkčné SMTP/TLS, timing merania a dôvera v mailbox ostávajú otvorené.
Politika nadväzuje na [OWASP Forgot Password](https://cheatsheetseries.owasp.org/cheatsheets/Forgot_Password_Cheat_Sheet.html).
Detailné kontrakty a lokálny manuálny príklad sú v [README](../../backend/README.md#obnova-zabudnutého-hesla-etapa-2a3).

## Ďalšie otvorené body

Ďalšie úlohy: hromadná správa sessions/oprávnení,
overený produkčný SMTP/TLS a email deliverability, meranie hash cost/limitov, trusted proxy, observabilita queue.
TLS je nutná transportná hranica pred použitím mimo izolovaného localhost prostredia.
Žiadny ADMIN/DRIVER účet alebo privilegovaný prihlasovací údaj sa automaticky nevytvára.

## Skutočné overenie etapy 2A (historický výsledok)

- `mvnw.cmd -B -ntp verify`: **BUILD SUCCESS**.
- **61 testov: 22 regresných z etapy 1 + 39 Identity; 0 failures, 0 errors, 0 skipped**.
  Reálny PostgreSQL/Testcontainers, Mailpit SMTP/API; kontrolované SMTP zlyhanie a DB výpadok sú mockované,
  úspešné doručenie používa skutočný lokálny SMTP server. Žiadne externé e-maily.
- Testované sú validácia, duplicate/race registrácia, prefix/soľ/Unicode heslá, generic login chyby,
  expiry/replay/limit a súbeh overenia, SMTP retry/cooldown/rotácia, hash/expiry/revokácia sessions,
  me scope, RBAC/live role zmeny, malformed/duplicitný bearer, odmietnutie cookie/query auth,
  IP/email limity vrátane spoofed forwarded headers, safe 503 a kontrola logov.
- V1+V2 na prázdnej test DB, repeat migrate, checksum mismatch regresia a pôvodné DDL/DML testy prešli.
  Nové runtime práva overené aj na Identity tabuľkách.
- Samostatný Flyway Maven príkaz aktualizoval existujúci izolovaný Compose volume **z V1 na V2**;
  následné validate prešlo. V1 SHA-256 zostal
  `06ceb16190ff7da64c694bf824c758917afb1b11a242e8610e9acb166f90cc74`.
- Samostatný local JAR: register 202 → automatický lokálny mail → verify 204 → login/me 200 →
  CUSTOMER admin request 403 → logout 204 → opakované me 401; health 200. Smoke účty boli po teste odstránené.
- Použitý zostal zdokumentovaný Windows JVM socket-directory workaround z README. Linux/WSL wrapper,
  cookie/CSRF web flow v etape 2A, refresh/reset a produkčné integrácie sa vtedy neoverovali.

Lokálne dôkazy: `backend/target/identity-verify.log`, `identity-runtime.log` a surefire XML reporty.
Úmyselné failure testy môžu v logu obsahovať všeobecné upozornenie SMTP alebo Identity store unavailable;
ide o očakávané scenáre s úspešnými assertions. Tokeny a heslá sa v aplikácii ani smoke logu nezistili.

Legacy TAXIDO, Android/React, V1 aj štyri pôvodné migračné dokumenty sa nemenili. Historický
`backend/verification.md` ostáva reportom etapy 1. Git commit sa nevykonal. Ďalšia etapa sa nespúšťa automaticky.
Po overení boli samostatný JAR a vlastné Compose služby zastavené; lokálny volume s V2 zostal zachovaný.

## Skutočné overenie etapy 2A.1

- `mvnw.cmd -B -ntp verify`: **BUILD SUCCESS, 100 testov, 0 failures, 0 errors, 0 skipped**.
- Pôvodných **61 testov zostalo zachovaných**: 22 Bootstrap + 39 Identity. Pribudlo 30 webových
  HTTP integračných a 9 kontrol cookie politiky/konfigurácie. Použitý rovnaký Windows JVM workaround.
- Reálny PostgreSQL/Testcontainers, migrácie V1/V2 a runtime účet; webové HTTP testy overujú login,
  cookie atribúty, me, expiry/deaktiváciu, logout/replay, nové sessions, CSRF odmietnutia a obnovu,
  zmiešané/duplicitné údaje, oddelenie transportov, spoločný POST s RBAC, CORS a absenciu secretov v logoch.
- Spoločný admin POST existuje iba v testovom controllery; nepribudlo produkčné doménové API.
  Produkčná cookie politika je testovaná aj pri HTTP requeste a pokusoch o downgrade konfigurácie.
- HTTP klient v integračných testoch posiela Secure cookies explicitne. Nie je to test správania
  reálneho prehliadača na HTTPS. TLS termináciu/proxy, cookie prijatie browserom a budúci Vite proxy
  treba overiť pred nasadením; žiadny frontend ani produkčný SMTP nebol použitý.
- Nevznikla nová migrácia; V1/V2, PBKDF2, IdentityService a DB pravidlá zostali zachované.
  Legacy, Android/React a pôvodné architektonické dokumenty sa nemenili. Commit sa nevykonal.
- Aktuálny build log je `backend/target/web-verify.log`, XML reporty v `backend/target/surefire-reports/`.
  Testcontainers služby sa po teste odstránili; existujúci Compose volume sa v tejto etape nemenil.

Týmto bola etapa 2A.1 ukončená; nasledujúci výsledok patrí samostatnému zadaniu 2A.2.

## Skutočné overenie etapy 2A.2

- `mvnw.cmd -B -ntp verify`: **BUILD SUCCESS; 136 testov, 0 failures, 0 errors, 0 skipped**.
- Zachovaných 100 regresných testov: 22 Bootstrap, 39 Identity, 30 web HTTP, pôvodných 9 cookie policy.
  Bootstrap assertions teraz očakávajú V3 a checksum fixture obsahuje aj nezmenenú V3, aby naďalej
  overovala konkrétne poškodenie V1. Žiadna pôvodná bezpečnostná kontrola sa neodstránila.
- Pribudlo 31 refresh integračných scenárov, 4 kontroly TTL konfigurácie a 1 kontrola refresh cookie politiky.
- Skutočný Tomcat na náhodnom lokálnom porte + JDK HttpClient + PostgreSQL 17.11/Testcontainers.
  HTTP testy vykonali mobilný aj webový login → refresh → me → logout/replay vrátane expirovaného access,
  CSRF obnovy/odmietnutia, transport mixu, paralelných requestov, straty odpovede, globálnej internej
  revokácie, izolácie zariadení/účtov, limitov a logov. Žiadna externá služba/produkčná DB sa nepoužila.
- Flyway V2→V3 upgrade aj čistý V1/V2/V3 install, opakované migrate, validate, partial UNIQUE,
  32-byte CHECK, composite account/family FK a zákaz runtime DDL/TRUNCATE/Flyway/priamy credential DELETE prešli.
  Cleanup ponechá consumed verifiery počas živej family a po retencii ich odstráni kaskádou.
- V1 SHA-256 `06ceb16190ff7da64c694bf824c758917afb1b11a242e8610e9acb166f90cc74` a V2
  `434dc97e45381004de5863ebb7ff520bcce2787977f84af9d785c1f145b88361` zostali nezmenené,
  rovnako štyri pôvodné migračné dokumenty. Legacy TAXIDO, Android a React sa nemenili. Commit nevznikol.
- Použitý zostal Windows JVM socket-directory workaround z README. Log: `backend/target/refresh-verify.log`;
  surefire XML reporty sú v `backend/target/surefire-reports/`. Testcontainers služby sa odstránili,
  existujúci Compose volume ostal nezmenený. Runtime Flyway je naďalej vypnutý; lokálny Compose treba pred
  ďalším spustením runtime explicitne aktualizovať migration príkazom z README.
- Testy cookies overujú response atribúty a posielajú Secure cookies manuálne cez HTTP; browser HTTPS/proxy
  integrácia sa tým nepredstiera. Produkčný výber TTL, proxy hranica, monitoring replay a ochrana klientského
  úložiska zostávajú pred nasadením otvorené. Prísna replay politika môže vynútiť login pri legitímnom súbehu.

Odporúčaný ďalší krok: overiť cookie flow v reálnom prehliadači cez HTTPS/proxy a koordináciu refreshov
budúceho klienta; potom samostatne navrhnúť password reset s globálnou revokáciou. Reset ani ďalší modul
sa v tejto etape nezačína automaticky.

## Skutočné overenie etapy 2A.3

- `mvnw.cmd -B -ntp verify`: **BUILD SUCCESS; 178 testov, 0 failures, 0 errors, 0 skipped**.
- Pôvodných 136 scenárov zostalo zachovaných: 22 Bootstrap, 39 Identity, 31 refresh HTTP,
  30 web HTTP, 10 cookie policy a 4 refresh config. Verzia/počet migrácií a checksum fixture sú rozšírené
  na V4. Pôvodná kontrola všeobecného zákazu UPDATE credentials je po novom column grante kontrolou
  zákazu UPDATE(account_id); neplatný hash/CHECK a nové stĺpcové práva overuje reset integračný test.
- Pribudlo **39 reset integračných scenárov a 3 kontroly konfigurácie TTL**. Reálny Tomcat/HTTP,
  PostgreSQL 17.11 a Mailpit 1.32.0 cez Testcontainers; request → skutočné SMTP → token z Mailpit API →
  confirm → notice SMTP → nový login. Úspešné doručenia sú reálne; SMTP zlyhania a chyba revokácie sú
  explicitné testové fault injections, bez produkčných služieb.
- Overené sú jednotné odpovede pre existujúci/neexistujúci/pending/disabled účet, dummy password work,
  verifier/purpose/expiry, replay, totožné/slabé/chýbajúce heslá, opakovaný request, limits, CSRF/transport
  mix, globálna revokácia všetkých zariadení a izolácia cudzieho účtu, logy, bounded delivery a rollback.
- Súbehy: dve potvrdenia dajú jeden 204/jeden 400; deterministické testy pozorujú skutočný PostgreSQL
  lock wait loginu aj refreshu za rozbehnutým resetom. Čakajúci starý login/refresh dostane 401.
  Ďalší súbeh potvrdzuje revokáciu prípadného refresh výsledku vytvoreného pred resetom.
- Čistý V1–V4 install a V3→V4 upgrade, repeat migrate/validate a runtime zákaz DDL/TRUNCATE/Flyway,
  account_id update a neplatných hash/purpose/verifier prešli. V1, V2, V3 aj štyri pôvodné architektonické
  dokumenty ostali hashmi nezmenené. Legacy TAXIDO, Android a React sa nemenili; commit nevznikol.
- Použitý Windows JVM socket-directory workaround. Dôkazy: `backend/target/password-reset-verify.log`
  a `backend/target/surefire-reports/`. Testcontainers sa odstránili; lokálny Compose volume sa nemenil.
  Pred jeho ďalším použitím aplikujte V4 explicitným migration príkazom z README.
- Browser HTTPS/proxy integrácia, produkčný SMTP, meranie timing rizika, ochrana mailboxu a monitoring
  nedoručených jobov nie sú predstierané ako hotové. Reset hesla nerieši kompromitovanú e-mailovú schránku.

Odporúčaný ďalší krok: samostatné overenie recovery/login/refresh v reálnom prehliadači cez HTTPS/proxy
a prevádzkový monitoring doručovania pred nasadením. Etapa 2B sa automaticky nezačína.
