# TAXIDO 1.0 – stabilizácia F01, etapa 3S.2B

Dátum: **24. 10. 2026**, Europe/Bratislava. Root: `C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0`.
Rozsah: výhradne F01 z historického `backend-stabilization-audit.md`, sekcie 7/10/14/15.
Auditný report zostáva nezmenený. F02–F10 sa neopravovali.

**Výsledok:** reprodukovaný cyklus F01 je odstránený; kompletný Maven verify prešiel s **1 116 testami,
0 failures, 0 errors a 0 skipped**. Ide o lokálny regresný dôkaz, nie potvrdenie pripravenosti celého pilotu.

## Git checkpoint a reprodukovateľnosť

Pred implementáciou: správny samostatný Git root, branch `main`, **No commits yet**; `git log -3` nemá HEAD.
**Bezpečný Git checkpoint neexistuje**, preto nie je možné uviesť commit hash opravy ani jej východiska.
Nevykonal sa commit ani staging. Pred zmenami vznikol SHA-256 manifest pôvodných súborov mimo `.git`/`target`
a kópie troch dotknutých produkčných súborov v ignorovanom `backend/target/`.
Tento lokálny manifest nenahrádza verzovaný checkpoint. Odporúčanie F08 z auditu zostáva otvorené.

## Príčina a reprodukcia pred opravou

`QuoteService.create` po routingu získaval Account **FOR UPDATE**, následne vybranú aktívnu tarifu **FOR SHARE**.
`TariffService.retire` cez `PricingRepository.retire` aktualizuje tarifný riadok a nastavuje `retired_by`.
FK `pricing_tariff_version.retired_by -> identity_account.id` pri tejto zmene potrebuje **KEY SHARE** na aktérovi.
Ak CUSTOMER aj ADMIN sú ten istý účet, môže vzniknúť:

```text
A Quote:  vlastní Account U ---------- čaká Tariff S
                 ^                          |
                 |                          v
B Retire: čaká Account FK KEY SHARE -- vlastní Tariff write lock
```

Nový test `PricingIntegrationTest.quoteAndRetireBySameCustomerAdminHaveNoAccountTariffFkDeadlock`
bol najprv spustený nad **pôvodným produkčným kódom**. Ide o skutočné HTTP Quote/retire endpointy,
Spring transakcie a PostgreSQL 17.11/Testcontainers. Spy hooky iba pozastavujú reálne repository volania;
nenahrádzajú ich výsledky ani SQL. Latches a `pg_blocking_pids` určia požadovaný interleaving.

**Red beh:** 24. 10. 2026 18:22:29 CEST, 2 scenáre, 1 failure, 0 errors/skipped; vetva Quote-first zachytila
skutočné **SQLSTATE 40P01** z repository exception chain. Retire-first prešiel už pred opravou.
Dôkaz: `backend/target/f01-red.log`, `f01-red-pricing.xml`. To potvrdzuje audit voči aktuálnemu kódu,
nie iba voči pôvodným auditným SQL sondám.

## Zvolená oprava a zamietnutá širšia alternatíva

Zvolený je úzky Quote-specific Account **FOR NO KEY UPDATE** cez
`IdentityAccountAccess.lockActiveCustomerForQuote`. Po čakaní sa kontroluje aktuálny ACTIVE stav a CUSTOMER rola.
`IdentityRepository.lockAccountWithoutKeyUpdate` je premenovaný pôvodný identický SQL primitív používaný Dispatchom;
`lockExistingAccountForDispatch` ho naďalej volá bez zmeny SQL režimu alebo verejného aplikačného kontraktu.

Bežný `lockActiveCustomer` používaný Customers/Booking zostáva **FOR UPDATE**. Login, reset, refresh/logout,
správa profilov, oprávnenia a všetky existujúce migrácie zostali nezmenené. Cena sa počíta pôvodným
`PriceCalculator`, quote je naďalej immutable a výber tarify stále používa **FOR SHARE**.

Alternatíva by bola pridávať actor Account zámky do tariff create/activate/retire a zjednocovať širšie poradie
Account/advisory/Tariff. To má väčší dosah na administráciu a stále vyžaduje analýzu všetkých actor FK ciest.
Existujúci NO KEY UPDATE protokol rieši konkrétnu inkompatibilitu s menším zásahom. Account lock sa neodstránil,
tariff lock sa neoslabil a nepribudol retry, nový datasource, závislosť, produkt ani API.

## PostgreSQL kompatibilita

Tabuľka uvádza konflikt požadovaného row locku s už držaným row lockom; „áno“ znamená čakanie medzi transakciami.

| Požadovaný / držaný | KEY SHARE | SHARE | NO KEY UPDATE | UPDATE |
|---|---|---|---|---|
| KEY SHARE | nie | nie | nie | áno |
| SHARE | nie | nie | áno | áno |
| NO KEY UPDATE | nie | áno | áno | áno |
| UPDATE | áno | áno | áno | áno |

Quote Account N teda povoľuje tariff actor FK K, ale naďalej blokuje konkurenčné Account U/N writery.
Tariff S naďalej blokuje jeho retirement/update. Zámky trvajú do ukončenia transakcie.
Zdroj: [PostgreSQL 17 – Explicit Locking](https://www.postgresql.org/docs/17/explicit-locking.html).
READ COMMITTED po čakaní umožňuje nové statement čítanie aktuálne commitnutých údajov;
zamykajúci SELECT znova posúdi aktualizovaný kandidátsky riadok.
Zdroj: [PostgreSQL 17 – Transaction Isolation](https://www.postgresql.org/docs/17/transaction-iso.html).

## Nová lock hierarchy a rozhodovacia hranica

```text
Predtým: HTTP routing mimo TX -> Account U -> Tariff S -> quote INSERT/FK -> commit
Teraz:   HTTP routing mimo TX -> Account N -> Tariff S -> živá revalidácia -> quote INSERT/FK -> commit
Retire:  tariff advisory -> Tariff write -> actor Account FK KEY SHARE -> commit  (bez zmeny)
```

Pri pôvodnom F01 interleavingu môže retire dokončiť FK kontrolu aj počas držania Account N.
Quote môže následne čakať na Tariff, ale nevznikne spätné čakanie Retire na tento Account lock.
Po commitnutom retire sa tarifa s `status='RETIRED'` nevyberie; bez platného fallbacku Quote vráti 409 a nič nevloží.
Ak Quote získal Tariff S skôr, jeho platná cenová ponuka môže commitnúť pred čakajúcim retirementom.

`QuoteService.create` po získaní Account aj Tariff zámku **znova overí live session, identitu vlastníka a CUSTOMER**.
Aktuálny serverový čas sa vezme až po tomto čakaní, znova sa skontroluje interval `[validFrom,validUntil)`
a tým istým časom sa stampuje quote aj jeho TTL. Tým sa nepreberajú predchádzajúce kontroly session/role/platnosti
spred dlhého account/tariff waitu. Výberové SQL má pôvodné filtre ACTIVE, scope, služby, meny a platnosti.

**Rozhodovacia hranica Quote create** je úspešná finálna revalidácia pod oboma zámkami pred výpočtom/INSERT.
**Vonkajší linearizačný bod úspechu je commit** immutable riadka. Account writery používajúce rodičovský lock
sa serializujú pred alebo za touto transakciou; Tariff S chráni vybranú verziu pred retirementom do commitu.
Časová platnosť a session TTL sa posudzujú na rozhodovacej hranici, nie podľa ľubovoľného neskoršieho okamihu
odoslania odpovede. Nejde o záruku, že časovo obmedzené oprávnenie nemôže po kontrole prirodzene expirovať.

## Identity a tarifný lifecycle

| Súbeh | Zachovaná sémantika |
|---|---|
| Deaktivácia Account | UPDATE stavu a Quote N si konfliktujú. Deaktivácia commitnutá prvá znamená odmietnutie Quote; Quote prvý môže commitnúť skôr, než sa deaktivácia stane účinnou. |
| Password reset | Skutočný reset drží Account U, mení credentials a revokuje sessions v jednej TX. Reset-first zneplatní čakajúci starý Quote; Quote-first commitne pred resetom. Overuje sa nový password hash, consume resetu aj globálna revokácia. |
| Refresh/logout | Pôvodné Account U -> family/session zmeny ostávajú. Pri identity-first Quote po čakaní odmietne starý access; pri quote-first sa zmena session commitne následne. Refresh nechá jednu novú živú family session, logout family revokuje. |
| Zmena rolí | Re-read po account wait a finálny CUSTOMER guard odmietnu odobratú rolu. Operátorské role zmeny majú používať rodičovský Account lock. Aj explicitné privilegované odobratie roly počas tariff waitu pred finálnou kontrolou sa testuje. |
| Aktivácia tarify | Quote použije iba commitnutú platnú verziu. Commitnutá regionálna aktivácia pred výberom má prednosť; necommitnutá aktivácia neprepisuje dovtedy platný global snapshot. Dve ACTIVE tarify v rovnakom scope naďalej odmieta UNIQUE. |
| Booking create | Pôvodný Account U, quote advisory a immutable quote consumption sa nemenili; overuje ho celý existujúci suite. |

Priame SQL, ktoré obchádza account protokol a zmení role/session až **po** finálnej kontrole, nie je týmto
zámkom automaticky serializované. Taký writer nebol garantovaný ani pôvodným rodičovským FOR UPDATE voči
každému samostatnému child-row DELETE/UPDATE. F01 nepridáva univerzálny DB authorization trigger ani neopravuje
F02–F04. Bežné reset/refresh/logout cesty Account lock používajú; testujú sa reálne služby.

## Regresné testy

V existujúcom `backend/src/test/java/eu/taxido/backend/PricingIntegrationTest.java` pribudlo **21 scenárov**;
62 pôvodných zostáva zachovaných. Používajú skutočný PostgreSQL/HTTP, riadené latches, pozorovanie
`pg_blocking_pids`, samostatné transakcie a stavové kontroly DB. Pozorovacie spojenia sa v nových testoch
recyklujú cez SingleConnectionDataSource s explicitným uzatvorením; pôvodná fixture infraštruktúra sa neprepisovala.

| Nový test | Varianty | Overovaný výsledok |
|---|---:|---|
| quoteAndRetireBySameCustomerAdminHaveNoAccountTariffFkDeadlock | 2 | Quote-first/Retire-first, bez SQL exception/40P01, retire 200, Quote 409 pri neprítomnosti inej platnej tarify, 0 quotes, správny retired_by |
| quoteAndIdentityMutationSerializeAndRecheckAfterActualAccountWait | 10 | deactivate/role/reset/refresh/logout × oba poradia; skutočný lock wait, 403 alebo legitímny skorší 201, korektný stav účtu/rolí/credentials/sessions |
| quoteAndRegionalTariffActivationUseOnlyCommittedValidVersion | 2 | oba riadené interleavings, presná vybraná regionálna/global verzia a commitnutá aktivácia |
| sameCustomerQuotesWaitOnAccountAndBothCommitConsistentSnapshots | 1 | druhý Quote skutočne čaká na Account, potom dva rôzne ID a zhodný cenový breakdown |
| quoteRechecksAuthorityAndTariffValidityAfterTariffLockWait | 4 | odobratá rola, revoked/expired session alebo tarifa expirovaná počas čakania; 403/409 a 0 quotes |
| failureAfterRealQuoteInsertRollsBackAndNextRequestCanAcquireLocks | 1 | fault až po reálnom INSERT, rollback na 0 quotes, ďalší request 201 bez uviaznutého zámku |
| quoteSnapshotRemainsExactAfterSameOwnerAdministratorRetiresTariff | 1 | pôvodný HTTP/DB JSON snapshot zostáva presný, nové Quote na vyradenej tarife 409 |

Neplatné/future/expired/DRAFT/RETIRED tarify, integrity constraints, klientské price override, owner access,
Booking spotreba a tarifná administrácia majú navyše zachované pôvodné integračné scenáre.
Testovacie clocky pre nové Identity súbehy sú zosúladené s DB created_at fixture sessions; nesimuluje sa
revokácia pred vytvorením session. Nové čakania nie sú založené iba na Thread.sleep a nepridávajú produkčné timeouty.

**Zelený cielený Pricing beh:** 24. 10. 2026 **18:25:36 CEST**, `mvnw.cmd -B -ntp -Dtest=PricingIntegrationTest test`,
**BUILD SUCCESS, 83 testov, 0 failures, 0 errors, 0 skipped**, 44.369 s. Pôvodný F01 test už nemá 40P01 v žiadnom poradí.
Log `backend/target/f01-pricing-recheck.log`, zachované XML `f01-pricing-green.xml`.
Pred týmto zeleným behom nové testy odhalili nesúlad fixed Clock/DB now v nových fixtures; ten bol opravený
iba v nových testoch. Nešlo o úpravu Identity runtime časových CHECK ani opravu pôvodnej DriverArrival fixture.

## Kompletný Maven verify a BindException

`mvnw.cmd -B -ntp verify`, dokončené **24. 10. 2026 18:33:43 CEST**:

- **BUILD SUCCESS**, procesný exit **0**, trvanie **7 min 51 s**; Spring Boot JAR úspešne zabalený.
- **1 116 testov = 1 095 pôvodných + 21 nových**, **0 failures, 0 errors, 0 skipped** v 28 testovacích triedach.
- Plný beh obsahoval Pricing **83/83**, Identity **39/39**, PasswordReset **39/39**, Refresh **31/31**,
  BookingCreation **49/49**, RoutingQuote **20/20**, ModuleBoundary **13/13** a všetky ostatné pôvodné moduly.
  DriverArrival prešiel **46/46**, vrátane triedy s pôvodným auditným fixture problémom.
- V plnom logu sa nevyskytuje **BindException ani 40P01**. Predchádzajúci Windows/fixture problém sa v tomto
  konkrétnom behu nereprodukoval; jeho systémová príčina sa neopravovala a nezávislá diagnostika ostáva otvorená,
  ak sa znovu objaví. Zelený výsledok nevyplýva z retry/skip alebo prepisu DriverArrival fixture.
- **19 Hikari pool starts / 19 shutdown initiated / 19 shutdown completed**, riadny graceful shutdown
  Spring kontextov, bez nového Surefire dump/dumpstream alebo núteného ukončenia JVM. Maven a jeho fork JVM skončili.
- Po návrate verify nezostali kontajnery s labelom `org.testcontainers=true`; iné lokálne kontajnery a volumes
  sa nemenili. Samostatný lokálny Compose nebol spustený ani migrovaný.

Dôkazy: `backend/target/f01-maven-verify.log`, `target/surefire-reports/TEST-*.xml`,
`target/f01-verify-results.json`. Cielený zelený/red dôkaz je zachovaný osobitne, takže nejde o interpretáciu
starých XML zo zlyhaného auditného behu ako nového úspechu.

Všetky behy používajú existujúci Windows/JDK postup z `backend/README.md`:

```powershell
New-Item -ItemType Directory -Path target/nio -Force | Out-Null
$f01Fs = New-Object -ComObject Scripting.FileSystemObject
$f01ShortPath = $f01Fs.GetFolder((Get-Location).Path).ShortPath
$env:JAVA_TOOL_OPTIONS = ($env:JAVA_TOOL_OPTIONS + " -Djdk.net.unixdomain.tmpdir=$f01ShortPath\target\nio").Trim()
.\mvnw.cmd -B -ntp verify
```

Premenná bola menená iba pre spustený shell proces, zachovali sa prípadné existujúce prepínače.
Neboli preskočené testy, zvýšené timeouty, vypnutá security ani pridaný retry maskujúci neúspech.
Predchádzajúci auditný BindException nie je touto zmenou implementačne opravený.

## Zmenené súbory a kontrola rozsahu

1. `backend/src/main/java/eu/taxido/backend/identity/repository/IdentityRepository.java` – premenovanie existujúceho NO KEY UPDATE primitívu na všeobecný názov, bez zmeny SQL.
2. `backend/src/main/java/eu/taxido/backend/identity/application/IdentityAccountAccess.java` – Quote-specific guard; Dispatch odkaz na premenovaný identický primitív.
3. `backend/src/main/java/eu/taxido/backend/pricing/application/QuoteService.java` – nový guard, finálna živá revalidácia a časová kontrola tarify po čakaní.
4. `backend/src/test/java/eu/taxido/backend/PricingIntegrationTest.java` – 21 vyššie uvedených scenárov a ich lokálna synchronizácia.
5. `docs/migration/pricing-implementation.md` – aktuálny locking kontrakt a odkaz na výsledky F01.
6. `docs/migration/identity-implementation.md` – úzka Quote výnimka a zachované Identity/Booking protokoly.
7. `docs/migration/stabilization-f01-fix.md` – tento nový report.

SHA-256 kontrola východiskových **211 súborov** mimo `.git`/`target` potvrdila iba šesť vyššie uvedených
zmien existujúcich súborov a jeden nový report. **V1–V17, historický audit, PriceCalculator, BookingService,
TariffService, build/dependency konfigurácia, ostatné testy a klientské súbory zostali nezmenené.**
Pomocné logy, XML, manifest a predchádzajúce kópie Java súborov sú iba v ignorovanom `backend/target/`.
Žiadne operácie sa nevykonali nad legacy TAXIDO ani produkčnou DB; lokálny trvalý Compose volume sa nepoužil.

## Zostávajúce riziká a ďalší krok

- Odstránenie reprodukovaného F01 nedokazuje absenciu všetkých deadlockov. Pri novom writeri treba zahrnúť implicitné FK zámky aj účty aktérov.
- Account zostáva serializačný bod pre Quotes rovnakého zákazníka a Identity zmeny; throughput sa tu nemeral ani neoptimalizoval.
- Čistý lokálny verify nenahrádza produkčné TLS/proxy, reálny OSRM/coverage/tarify, prevádzkové timeouty ani pilotné brány z auditu.
- Git checkpoint a pôvodná Windows/fixture BindException problematika ostávajú nezávislé oblasti; žiadny automatický commit alebo plošná fixture oprava sa nevykonali.
- F02–F10 sú nezmenené. Odporúčaný ďalší stabilizačný krok je samostatne schváliť DB status/receipt a historický kontrakt F02/F03 spolu s least-privilege rozsahom F04, najprv s regresnými testami a novou doprednou migráciou. Pred ďalšími implementačnými zmenami vytvoriť používateľom riadený bezpečný Git checkpoint.

Etapa 3S.2B sa týmto reportom končí; žiadna z ďalších opráv sa automaticky nezačína.
