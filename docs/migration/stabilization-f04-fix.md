# TAXIDO 1.0 – F04 Runtime Least Privilege & ADMIN Provisioning Isolation

24. 10. 2026. Root: `C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0`.
Git pred implementáciou: **No commits yet on main**, bez HEAD; otvorené F08. Žiadny staging/commit.
Manifest: `backend/target/f04-baseline.json`; baseline testov: 30 sád / 1 263 prípadov.
Historický audit, F01–F03 reporty a V1–V19 zostávajú nemenné.

## Predimplementačný efektívny inventár a rozhodnutie

Izolovaný dočasný PostgreSQL 17.11 aplikoval V1–V19; spojenie malo current_user=taxido_app.
Katalógový export `backend/target/f04-before-permissions.json` používa has_table_privilege,
has_column_privilege, has_function_privilege, pg_roles/pg_has_role a ACL vlastníkov/PUBLIC.
33 aplikačných tabuliek; žiadna nie je vlastnená runtime. Migration vlastník je taxido_migration.
Zistených 9 table-wide UPDATE grantov vrátane nepotrebného metadata CRUD. INSERT role umožňuje ADMIN
bez grant auditu. Žiadny runtime TRUNCATE/REFERENCES/TRIGGER na týchto tabuľkách; žiadny schema CREATE,
public schema CREATE alebo DB TEMP; runtime nie je členom migration roly. PUBLIC nemá user-schema
EXECUTE; jediný vykonateľný existujúci helper je booking_lifecycle_violation(uuid), ostatné trigger
funkcie sú revokované. Systémové pg_catalog builtins sa plošne nemenia; ich interné práva platia ďalej.

Matica vznikla **pred implementáciou V20**. S/I/U/D = table-level SELECT/INSERT/UPDATE/DELETE,
stĺpce znamenajú column-level grant. Neuvádzané TRUNCATE/REFERENCES/TRIGGER sú všade NEPOVOLENÉ.
SELECT zostáva na všetkých 33 aplikačných tabuľkách; Flyway história zostáva runtime neprístupná.
Riziko odobratia zachovaných práv: zlyhanie uvedenej produkčnej cesty; preto ich regresia musí prejsť.

| Tabuľka | Pred S/I/U/D | Výsledný INSERT | Výsledný UPDATE | Výsledný DELETE | Produkčný writer / regresia |
|---|---|---|---|---|---|
| application_metadata | ÁNO/ÁNO/ÁNO/ÁNO | — | — | — | technická JPA metadata/Bootstrap read; BootstrapIntegrationTest |
| booking | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | status,arrived_at,started_at,completed_at,aborted_at | — | BookingRepository INSERT/lifecycle/audit; Booking + F02 SQL sady |
| booking_creation_idempotency | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | — | — | BookingRepository INSERT/lifecycle/audit; Booking + F02 SQL sady |
| booking_stop | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | — | — | BookingRepository INSERT/lifecycle/audit; Booking + F02 SQL sady |
| booking_transition_audit | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | — | — | BookingRepository INSERT/lifecycle/audit; Booking + F02 SQL sady |
| customer_profile | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | first_name,last_name,phone_number,preferred_language,updated_at | — | CustomerRepository JPA profile; CustomerIntegrationTest |
| dispatch_capacity_release_audit | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | — | — | DispatchRepository INSERT/close/checked/release/audit; Offers/Acceptance/Complete/Recovery sady |
| dispatch_capacity_reservation | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | status,released_at,release_reason | — | DispatchRepository INSERT/close/checked/release/audit; Offers/Acceptance/Complete/Recovery sady |
| dispatch_offer | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | status,responded_at,closed_at,reason_code,last_checked_at | — | DispatchRepository INSERT/close/checked/release/audit; Offers/Acceptance/Complete/Recovery sady |
| dispatch_offer_audit | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | — | — | DispatchRepository INSERT/close/checked/release/audit; Offers/Acceptance/Complete/Recovery sady |
| driver_administration_audit | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | — | — | DriverRepository/DriverVehicleAssignmentRepository/DriverAuditRepository JPA; Drivers/Onboarding sady |
| driver_profile | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | approval_status,online,approved_by,approved_at,updated_at | — | DriverRepository/DriverVehicleAssignmentRepository/DriverAuditRepository JPA; Drivers/Onboarding sady |
| driver_vehicle_assignment | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | ended_by,ended_at | — | DriverRepository/DriverVehicleAssignmentRepository/DriverAuditRepository JPA; Drivers/Onboarding sady |
| fleet | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | active,updated_at | — | FleetRepository create/activity/member/affiliation/audit; FleetIntegrationTest |
| fleet_audit | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | — | — | FleetRepository create/activity/member/affiliation/audit; FleetIntegrationTest |
| fleet_driver_affiliation | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | ended_by,ended_at | — | FleetRepository create/activity/member/affiliation/audit; FleetIntegrationTest |
| fleet_membership | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | ended_by,ended_at | — | FleetRepository create/activity/member/affiliation/audit; FleetIntegrationTest |
| fleet_vehicle_affiliation | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | ended_by,ended_at | — | FleetRepository create/activity/member/affiliation/audit; FleetIntegrationTest |
| identity_account | ÁNO/ÁNO/ÁNO/— | id,email_normalized,state,created_at | state,email_verified_at | — | IdentityRepository register/verify/login/delivery/cleanup; IdentityIntegrationTest |
| identity_account_role | ÁNO/ÁNO/—/— | iba grant_customer_role / grant_driver_role | — | — | IdentityRepository.insertAccount/grantDriverRole; DriverOnboarding + nový ACL test |
| identity_credentials | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | password_hash | — | IdentityRepository register/verify/login/delivery/cleanup; IdentityIntegrationTest |
| identity_email_verification | ÁNO/ÁNO/ÁNO/ÁNO | id,account_id,token_hash,created_at,expires_at,next_attempt_at | token_hash,created_at,expires_at,consumed_at,failed_attempts,send_attempts,next_attempt_at,last_sent_at | ÁNO – technický cleanup | IdentityRepository register/verify/login/delivery/cleanup; IdentityIntegrationTest |
| identity_password_reset | ÁNO/ÁNO/ÁNO/ÁNO | id,account_id,token_hash,created_at,expires_at,next_attempt_at | token_hash,consumed_at,failed_attempts,send_attempts,next_attempt_at | ÁNO – technický cleanup | PasswordResetRepository createIfAvailable/claim/consume/cleanup; PasswordResetIntegrationTest |
| identity_password_reset_notice | ÁNO/ÁNO/ÁNO/ÁNO | id,account_id,created_at,next_attempt_at | send_attempts,next_attempt_at,delivered_at | ÁNO – technický cleanup | PasswordResetRepository createIfAvailable/claim/consume/cleanup; PasswordResetIntegrationTest |
| identity_rate_limit | ÁNO/ÁNO/ÁNO/ÁNO | všetky pôvodné stĺpce | attempts,expires_at | ÁNO – technický cleanup | IdentityRepository register/verify/login/delivery/cleanup; IdentityIntegrationTest |
| identity_refresh_credential | ÁNO/ÁNO/ÁNO/— | id,family_id,token_hash,created_at,expires_at | consumed_at | — | RefreshSessionRepository insert/consume/revoke; IdentityRepository.cleanup; RefreshSessionIntegrationTest |
| identity_refresh_family | ÁNO/ÁNO/ÁNO/ÁNO | id,account_id,transport,created_at,expires_at | revoked_at | ÁNO – technický cleanup | RefreshSessionRepository insert/consume/revoke; IdentityRepository.cleanup; RefreshSessionIntegrationTest |
| identity_role_grant_audit | ÁNO/ÁNO/—/— | iba grant_driver_role (ADMIN cez provisioning) | — | — | IdentityRepository.insertAccount/grantDriverRole; DriverOnboarding + nový ACL test |
| identity_session | ÁNO/ÁNO/ÁNO/ÁNO | id,account_id,token_hash,created_at,expires_at,family_id | revoked_at | ÁNO – technický cleanup | IdentityRepository register/verify/login/delivery/cleanup; IdentityIntegrationTest |
| pricing_quote | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | — | — | PricingRepository tariff/quote SQL; PricingIntegrationTest |
| pricing_tariff_version | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | status,activated_by,activated_at,retired_by,retired_at | — | PricingRepository tariff/quote SQL; PricingIntegrationTest |
| vehicle | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | approval_status,active,approved_by,approved_at,updated_at | — | VehicleRepository/VehicleAuditRepository; Drivers/Onboarding sady |
| vehicle_administration_audit | ÁNO/ÁNO/—/— | všetky pôvodné stĺpce | — | — | VehicleRepository/VehicleAuditRepository; Drivers/Onboarding sady |

Role a audit INSERT sa odoberú runtime úplne. CUSTOMER a DRIVER budú iba cez dve funkcie s konštantnou
rolou; DRIVER grant a nový audit sú jedna transakčná operácia. ADMIN má samostatnú funkciu iba pre
oddeleného provisioning principalu; runtime EXECUTE nebude mať. Žiadny parameter neurčuje cieľovú rolu.

## Mutable polia a potrebné minimálne zmeny

- IdentityRepository.verifyAccount potrebuje iba state/email_verified_at; id/email/created_at sa neaktualizujú.
- Credentials.password_hash zostáva povolený pre PasswordResetRepository; account_id ostáva nemenné.
- Session vznikne už s family_id; preto sa odstráni neskoršie attachSession UPDATE. Revokácia potrebuje
  iba revoked_at. Family identity/transport/created/expiry a refresh credential identity/verifier/expiry sa zmrazia UPDATE ACL.
- Password reset dnes pri obnove mení id cez UPSERT. Namiesto toho Account-first transakcia odstráni iba
  consumed/expired challenge a vloží nový riadok, čím id/account/purpose/created/expiry nepotrebujú UPDATE.
- Email verification je opakovane používaný challenge/delivery slot. replaceChallenge legitímne mení
  token_hash/created_at/expires_at, každé doručenie opäť rotuje token_hash. Reset delivery tiež rotuje
  svoj challenge hash. Tieto **mutable challenge** polia nie sú immutable access/refresh credential;
  ich UPDATE sa nesmie slepo odobrať. Id/account/purpose sa nemenia.
- DELETE pre session/family/challenge/notice/rate cleanup sa zachová; refresh credential sa čistí FK
  CASCADE pri family DELETE. Nepovoľuje sa nový DELETE credentials, account, role alebo auditu.
- Role-grant audit bude runtime SELECT-only. Driver/ADMIN INSERT vykoná len príslušná úzka funkcia;
  ostatné auditné tabuľky potrebujú pôvodné SELECT/INSERT.

## Zvolená hranica provisioning pred implementáciou

Samostatné NOLOGIN roly taxido_role_writer (vlastník troch úzkych funkcií) a taxido_admin_provisioner
(EXECUTE iba first-ADMIN funkcie). Writer dostane iba SELECT nevyhnutných Account polí, UPDATE(state)
kvôli Account FOR UPDATE/NOKEYUPDATE row locku, SELECT/INSERT rolí a INSERT grant auditu; nemá
superuser/CREATEROLE/CREATEDB/BYPASSRLS/LOGIN. Runtime ani provisioning login nesmú byť členmi writer roly.
Migration má SET členstvo writer s INHERIT FALSE iba kvôli DDL vlastníctvu. CREATE schema pre writer
je len počas zmeny vlastníka funkcií, potom sa odoberie.

SECURITY DEFINER je potrebné: column ACL nevie rozlíšiť hodnotu CUSTOMER/DRIVER/ADMIN. Funkcie budú
mať pevný pg_catalog,taxido,pg_temp search_path, kvalifikované tabuľky, žiadne dynamické SQL, PUBLIC
EXECUTE odobraté v rovnakej transakcii. Obmedzený NOLOGIN vlastník bráni použitiu širokej migration
autority pri runtime volaní. Návrh vychádza zo
[SQL GRANT v PostgreSQL 17](https://www.postgresql.org/docs/17/sql-grant.html) a
[bezpečných SECURITY DEFINER funkcií](https://www.postgresql.org/docs/17/sql-createfunction.html#SQL-CREATEFUNCTION-SECURITY).

ADMIN bootstrap zostane samostatný offline main, potvrdenie flagom, loopback URL a *_local názov DB.
Bude používať oddelený LOGIN účet člena taxido_admin_provisioner, nie app/migration/bootstrap credentials.
DB funkcia overí session_user, bezpečné atribúty principalu, *_local DB, absenciu existujúceho ADMIN a
ACTIVE/verified cieľ. Zachová existujúci bootstrap advisory kľúč 728104891214 a Account → role → audit
poradie; nie je pridaný nový runtime globálny lock, REQUIRES_NEW ani druhé pripojenie v business TX.

Nové roly vyžadujú pri staršom V19 explicitný bootstrap-owner preparačný krok; migration nie je CREATEROLE.
Nová prázdna inštancia ich dostane v aktualizovanom bootstrap SQL. Existujúce dáta/role sa nebackfillujú.
Nové heslá nevznikajú v repozitári: privilege group je NOLOGIN, skutočný operátor login/heslo sa vytvára
explicitne mimo backendu. Príklady konfigurácie budú bez secrets.

## Implementácia, dôkazy a konečné overenie

## Implementácia V20 a presná hranica funkcií

`V20__runtime_least_privilege.sql` odoberá deväť table-wide UPDATE, metadata INSERT/UPDATE/DELETE,
priame INSERT do identity_account_role a identity_role_grant_audit a sedem širokých Identity INSERT.
Namiesto nich povoľuje presné stĺpce uvedené v matici. SELECT/INSERT credentials a existujúce
UPDATE(password_hash), technické DELETE a práva ostatných business modulov ostávajú.
Table-wide UPDATE sa nezachováva popri column grantoch; testuje sa efektívne právo, nie iba ACL text.

Tri nové funkcie vlastnené NOLOGIN taxido_role_writer:

| Funkcia | EXECUTE | Účinok |
|---|---|---|
| grant_customer_role(uuid) | taxido_app | iba INSERT konštanty CUSTOMER, bez parametra cieľovej roly |
| grant_driver_role(uuid,uuid,timestamptz) | taxido_app | Account target FOR NO KEY UPDATE → aktuálny ACTIVE/verified ADMIN actor check → konštantný DRIVER INSERT ON CONFLICT → čerstvý ADMIN_ONBOARDING audit iba pri novej role |
| bootstrap_initial_admin(text) | taxido_admin_provisioner | skutočný session_user/member/atribúty, *_local DB, pôvodný bootstrap advisory lock → absencia ADMIN → ACTIVE verified Account FOR UPDATE → ADMIN + LOCAL_BOOTSTRAP audit v jednej TX |

PUBLIC EXECUTE je odobraté; funkcie sú statické bez dynamického SQL, search_path je
`pg_catalog,taxido,pg_temp` a tabuľky sú kvalifikované. Privátny vlastník nemá LOGIN, schema CREATE
(po dokončení DDL), SELECT credentials/session alebo table-wide Account UPDATE. UPDATE(state)
je iba minimálne právo potrebné na Account row lock; tieto funkcie stav účtu nemenia.
Runtime/provisioning nemajú writer/migration členstvo; testovaný provisioning login nemá role
INSERT ani EXECUTE CUSTOMER/DRIVER funkcií. Vlastník funkcií nevyužíva širokú migration autoritu.

IdentityRepository volá CUSTOMER/DRIVER funkcie v pôvodnej transakcii. Login/rotation vkladajú
family_id spolu so session, bez neskoršej zmeny identity. Reset createIfAvailable vymaže iba
expired/consumed challenge a vloží nový; Caller stále drží Account lock. Delivery token rotation,
verification a cleanup majú zachované skutočne potrebné polia. REST payloady a business lifecycle
sa nemenia. Actor v DRIVER funkcii sa preveruje po prípadnom čakaní na target Account.

## Bootstrap a upgrade postup

Nový docker bootstrap vytvorí obe NOLOGIN roly bez hesiel. Existujúca V19 inštancia musí pred V20
explicitne spustiť `docker/postgres/prepare-v20-roles.sql` ako bootstrap owner. Skript iba pripraví
bezpečné group roly, migration SET členstvo s INHERIT FALSE/ADMIN FALSE a provisioning CONNECT;
nevytvára login ani ADMIN. Unsafe existujúce atribúty/členstvá odmietne. Flyway účet nie je CREATEROLE.

V20 pri chýbajúcej/nesprávnej príprave odmietne pokračovať bez čiastočnej zmeny ACL. Nový integračný
test odstráni nové skupiny ešte na V19, overí odmietnutie a identický efektívny katalóg, spustí skutočný
psql preparačný skript a úspešne aplikuje V20. Zachová porovnaním JSON metadáta a všetkých 11 Identity
tabuliek vrátane existujúcich historických ADMIN/DRIVER rolí; nevymýšľa staré auditné záznamy.

Lokálny operátor vytvorí samostatný neprivilegovaný LOGIN člena taxido_admin_provisioner a nastaví
heslo interaktívnym psql `\password`, nie plaintext v SQL/zdrojoch. `admin-bootstrap.env.example`
má iba prázdne credentials; skutočný `.admin-bootstrap.env` je ignorovaný. Credentials patria iba do
oddeleného offline operator procesu, nikdy do backend kontajnera/procesu alebo verejného startupu.
LocalAdminBootstrap nemá fallback na app heslo, používa nové explicitné username/password a jednu
transakciu s DB funkciou. Pôvodný flag, loopback URL, lokálny názov DB, refusal druhého ADMIN,
audit aj všeobecné bezpečné CLI hlásenia zostávajú. SQLSTATE 55000 mapuje na pôvodnú business refusal;
skutočné audit/DB permission chyby zostávajú SQLException a rollback. Postup je v aktualizovanom README.
Žiadny provisioning ani migrácia sa tu nevykonali proti produkcii alebo trvalému Compose volume.

## SQL, migračné a aplikačné dôkazy

Nová RuntimeLeastPrivilegeIntegrationTest používa samostatné fyzické TCP spojenia so skutočnými
app/migration/provisioning credentials, žiadne Mockito či iba Java authorization predikáty.
Má **86 prípadov**: 32 zakázaných immutable UPDATE, 24 povolených mutable column zápisov,
3 metadata DML denials, 7 role/audit DML denials, 9 escape/DDL/EXECUTE denials, kompletný katalóg,
CUSTOMER bez možnosti zmeny na ADMIN cez GUC, DRIVER audit/idempotencia/neplatný actor/audit rollback,
DRIVER vs ADMIN revoke počas Account wait, reset identity/delivery/revoke, verification/delivery/activation,
skutočný cleanup/rate UPSERT, izolovaný prvý ADMIN a priama DB refusal na ne-lokálnej databáze.
Pri negatívnych príkazoch kontroluje SQLSTATE 42501, pokus o COMMIT ak by príkaz prešiel, rollback a
identickú uloženú históriu. Post-lock ADMIN revalidation je riadená cez pg_blocking_pids a dve spojenia.

Katalóg overuje table/column privilégia, PUBLIC cez aclexplode, EXECUTE, vlastníka a pevný search_path,
role atribúty/členstvá, DDL/TEMP/schema práva aj minimálne oprávnenia writer principalu. Writer export
vzniká cez oprávnené migration SET ROLE, provisioning export cez jeho samostatný login.
Pred/po dôkazy: `backend/target/f04-v19-effective-acl.json`, `f04-v20-effective-acl.json`,
`f04-writer-effective-acl.json`, `f04-provisioning-effective-acl.json`. Úvodný nezávislý V1–V19
runtime inventár je `f04-before-permissions.json`; dočasný inventory kontajner bol odstránený.

Štyri nové V19 → V20 business upgrade varianty v HistoricalClosureIntegrityIntegrationTest zachovávajú
21 tabuliek pri ASSIGNED/COMPLETED/ABORTED aj starej RELEASED/NULL histórii, runtime ADMIN denial a
V18/V19 guardy. Čistý V1→V20, repeat validate/migrate a startup s runtime credentials pokrývajú nové
aj pôvodné sady. Pôvodné historické V17→V18 a V18→V19 testy majú explicitné pôvodné targety.

Zachovaných je 1 263 predchádzajúcich prípadov. Zmena kontraktu jedného Bootstrap metadata testu
je zámerná: pôvodné úspešné nepotrebné CRUD sa teraz očakáva ako odmietnuté, SELECT ostáva.
DriverOnboarding bootstrap fixtures dostali oddelený minimálny testovací provisioning login;
audit-failure test odoberá INSERT izolovanému writeru a obnoví ho, nikdy nevracia INSERT runtime.
Ostatné pôvodné business fixtures sa neobchádzajú. Osemnásť sád má aktuálne verzie/počty/checksum
aktualizované na V20. Nových je 90 prípadov: 86 security + 4 business upgrade; očakávaný súčet 1 353.

Cielené behy pred úplným verify: Identity/refresh/reset/web/onboarding/bootstrap **204/204** (2:00 min),
F03 + security **186/186** (57.193 s; vtedy 85 security), finálny ACL recheck **85/85** (17.777 s),
priama non-local DB provisioning hranica **1/1** (10.092 s). Všetky BUILD SUCCESS a 0 failures/errors/skipped.
Nedokazujú samy úspech úplného verify; ten sa vyhodnocuje samostatne.

## Hranice a zostávajúce riziká

Toto je hranica DB principalov a operácií, nie tenant RLS či všeobecný IAM. Runtime stále potrebuje
SELECT auth dát, password_hash/state/verification mutácie a technický DELETE cleanup. Kompromitované
app credentials môžu zneužiť tieto zostávajúce legitímne primitíva (vrátane DELETE/INSERT technických
riadkov); samotný column ACL nie je dôkaz celého auth workflow. DRIVER funkcia kontroluje existujúceho
ACTIVE ADMIN aktéra, ale odovzdané actor UUID samo nedokazuje držbu HTTP session; tú overuje pôvodná
Java Identity hranica. DRIVER audit nie je kryptografický podpis. Prvý ADMIN má naopak oddelenú
nefalšovateľnú session_user/EXECUTE hranicu a runtime sa k nej nedostane ani cez session GUC.

Migration/bootstrap owner zostáva dôveryhodný a môže vedome meniť schému/audity. Historické roly
bez auditu sa spätne neoznačujú vymysleným rozhodnutím. Produkčný ADMIN provisioning/recovery nad
first-local pravidlom, secret management a ostatné auditné F05–F10/product brány zostávajú otvorené.
F08 stále platí: celý root je bez Git HEAD; manifest je dôkazom tejto pracovnej kópie, nie náhradou
verzionovaného checkpointu. Pricing výpočty, Booking state machine, F01 lock primitiva, V18/V19 a
Android/React/legacy sa nemenia. Nepribudli REST endpointy, globálny runtime lock alebo REQUIRES_NEW.

## Konečný úplný verify – 24. 10. 2026, 23:46:49 CEST

**BUILD SUCCESS, exit 0, 1 353 testov, 0 failures, 0 errors, 0 skipped**, 11:17 min.
Prešli JAR aj Spring Boot repackage. Tento F04 beh bol jeden celý verify, nie súčet recheckov;
Windows/JDK socket-directory workaround z README bol aktívny. Timeouty ani OS nastavenia sa nemenili.

| Dôkaz | Výsledok |
|---|---|
| Surefire | 31 sád / 1 353 prípadov, všetky úspešné |
| Pôvodný baseline | všetkých 1 263 prípadov; 29 pôvodných sád s rovnakými počtami a historická sada rozšírená o 4 nové prípady, 0 neočakávaných count rozdielov |
| Prírastok | 86 nových security + 4 V19→V20 business upgrade scenáre = 90 |
| Identity / refresh / reset / web | 39/39, 31/31, 39/39, 30/30; nové immutable session/reset identity nemenia legitímne flow |
| Onboarding / Bootstrap | 43/43 a 22/22, vrátane oddeleného lokálneho ADMIN, refusal druhého a audit rollbacku |
| F01 / F02 / F03 | Pricing 83/83, receipt SQL 50/50, closure/history 101/101 (97 pôvodných + 4 F04 upgrade) |
| Acceptance / Complete / ABORT | 67/67, 91/91, 129/129; pôvodné riadené súbehy a retry bez regresie |
| Efektívny runtime policy | 0 table-wide UPDATE; EXECUTE iba booking_lifecycle_violation, grant_customer_role, grant_driver_role; bootstrap_initial_admin nepovolené |
| Ostatné moduly | katalógové table/column ACL všetkých 21 ne-Identity business tabuliek pred/po zhodné |
| Hikari / Spring | 19 štartov, 19 riadnych shutdownov, kontexty sa zatvárali po triedach |
| JVM / kontajnery | žiadny forced shutdown, nový Surefire dump/dumpstream, zvyšný backend Maven/Surefire proces alebo Testcontainers; potvrdené aj o 23:48:14 CEST po Ryuk cleanupu |
| BindException | 0 v úplnom F04 verify; historická systémová príčina zo staršieho F02 behu sa týmto neopravuje ani nepotvrdzuje |
| Chránené súbory | 142 pôvodných súborov, 0 SHA-256 zmien: V1–V19, historický audit/F01–F03 reporty a všetky ostatné produkčné Java súbory mimo šiestich cielených Identity úprav |

Strojové dôkazy v ignorovanom target: `f04-verify.log`, `f04-verify-results.json`,
`f04-verify-summary.json`, `f04-protected-hashes.json`, `f04-policy-check.json`, `f04-cleanup.json`,
`f04-changed-paths.json`, katalógové exporty a Surefire XML. Cielené logy: f04-identity-recheck,
f04-security-recheck, f04-final-acl-recheck a f04-provisioning-boundary-recheck.

## Zmenené súbory a odovzdanie

Nové: `backend/src/main/resources/db/migration/V20__runtime_least_privilege.sql`,
`backend/docker/postgres/prepare-v20-roles.sql`, `backend/admin-bootstrap.env.example`,
`backend/src/test/java/eu/taxido/backend/RuntimeLeastPrivilegeIntegrationTest.java`,
`backend/src/test/resources/security/runtime-permissions.sql` a tento report.
Produkčné Identity zmeny: IdentityRepository, RefreshSessionRepository, PasswordResetRepository,
IdentityService, RefreshSessionService, LocalAdminBootstrap. Ďalej bootstrap.sql, compose.yaml,
.gitignore, README, Identity/onboarding implementačné dokumenty a 18 existujúcich testových tried
(migračné očakávania/checksum, opísané metadata/provisioning fixtures a 4 nové upgrade varianty).

F04 je implementačne uzavreté pre zdokumentovaný bootstrap/runtime kontrakt. Pred skutočným
nasadením treba vykonať read-only efektívny inventár aj na danej inštancii: neočakávané externé
PUBLIC granty, členstvá alebo DBA zmeny sa nesmú odvodzovať iba z úspešného lokálneho testu.
Katalógový SELECT je v test resources a dá sa vykonať pod príslušným skutočným DB principalom.
Produkčné DB operácie ani privilegované povýšenie reálneho používateľa sa nevykonali.

Git ostáva **No commits yet on main**, bez stagingu/commitu; F08 a predimplementačný manifest sú
explicitne zachované. Demo Readiness môže nasledovať ako samostatná kontrola. Vyžaduje posúdenie
neuzavretých auditných, prevádzkových a produktových brán; tento build sám nie je produkčné schválenie.
Práca sa po F04 zastavuje, F05–F10 ani nové moduly sa automaticky nezačínajú.

