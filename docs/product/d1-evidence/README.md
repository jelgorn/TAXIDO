# D1 — evidencia integrovaného produktu

Základ: čistý `dev` aj `origin/dev` na `470a087a757629ba083c73c2cbdffadfe0785a01`, fetch bez rozdielu.
Windows / Java21 / Node24.22.1 / Docker Linux / Android API37, 28. 10. 2026.
Bez branch/worktree/PR/Actions, resetu a force push. V1–V26 a historické evidence ostávajú zachované.

[Runbook a konfigurácia](../d1-integrated-demo.md), [readiness a backlog](../d1-readiness-assessment.md),
[live/OEM/pilot checklist](../d1-pilot-gates.md), [sanitizované výsledky](gate-results.json),
[rozsah zmien](changed-files.md). Surové výpisy, buildy, manifests a test dáta patria iba do ignorovaného
`.cache/d1` a existujúcich `.cache/i21`, `.cache/i22`, `.cache/md01`, `.cache/md02`. Necommitovať logcat/DTO/secrets.

## Hlavný dôkaz dvoch skutočných klientov

`web/e2e-real/d1.spec.ts` ovláda React production build v skutočnom Edge/Playwright browseri.
`D1DeviceTest` ovláda MainActivity/Compose skutočnej Driver APK na API37. Oba klienty súčasne používajú
ten istý Spring kontext a tú istú prázdnu PostgreSQL17.11 s runtime taxido_app a oddeleným Flyway principalom.
Customer UI vykoná register/verify/login/profile/quote/CASH booking a SEARCHING refresh ešte pred odovzdaním
bookingId koordinátoru. Koordinátor iba prečíta už existujúci booking a overí invarianty.

Android UI vykoná login, ONLINE a MD02 START; platformové GPS má skutočný serverový receipt.
AD03 scheduler vytvorí SYSTEM ponuku bez evaluate/orchestrator call z hlavného testu a bez ADMIN offer.
MD01 worker odošle payload lokálnemu FCM contract serveru. Test APK injektuje práve prijatý payload do
produkčného Android handlera, vyvolá notification PendingIntent, čerstvý bearer GET a výslovný ACCEPT.
SQL v ASSIGNED potvrdí jedinú ACTIVE rezerváciu. MN01 spracuje PICKUP a VIA/DROPOFF cez označený fake;
výslovné Android ARRIVE/START/COMPLETE vrátia reálne serverové receipts. Customer UI potom overí
COMPLETED, pôvodné bookingId, CASH bez PAID a históriu po refreshi aj novom prihlásení.

Read-only SQL overí jediný booking a offer/ACCEPTED, SYSTEM audit bez ADMIN, jednu rezerváciu,
jeden RELEASED/RIDE_COMPLETED a release audit, nemenný pricing_quote, lifecycle integrity,
arrived≤started≤completed=released a naviazaný push_event/push_delivery ACCEPTED.
DB kapacitné constraints a regresie overujú nemožnosť dvoch ACTIVE pre rovnakého vodiča/vozidlo.
FCM ACCEPTED nie je dôkaz živého doručenia; fake guidance nie je Google route.

## Finálne aktuálne výsledky

| Gate | Výsledok / skutočný počet |
|---|---|
| D1 launcher: React + Android + Spring + PostgreSQL | PASS — 1 spoločný E2E; browser aj Android skutočné, iba providery testovacie |
| D1 scheduler A decline→B accept / no-GPS + ETA outage | PASS — 2 focused; tie isté 2 aj v úplnom verify |
| Backend `sh mvnw -B -ntp verify` | PASS — 1 911, failures/errors/skips 0/0/0; 62 čerstvých XML, 15:34 min |
| Web typecheck / lint / build | PASS |
| Web unit / browser | PASS — 560 / 314, bez failures/errors/skips |
| Wrapper JAR + cached Gradle ZIP + pin integrity | PASS — porovnané s oficiálnymi SHA256 |
| Android assembleDebug / assembleRelease / bundleRelease / lintDebug | PASS — lint 0 errors, 2 pôvodné warnings; release unsigned |
| Android JVM / API37 UI-security suite | PASS — 139 / 20, bez failures/errors/skips; JVM vynútene vykonané nanovo |
| I21 Full | PASS — 14 + host pending process-death invariant |
| I22 Full | PASS — 7 prepare + 1 recovery; ciphertext a GET-only bootstrap, COMPLETE A neovplyvní B |
| MD01 Full | PASS — 1 main + 1 UI + 1 recovery, lokálny HTTP FCM contract |
| MD02 Full | PASS — 1 main + 5 recovery; lock/fresh/expiry/force-stop/Task Manager/kill/reboot/revoke |
| MN01 v D1 | PASS — NOT_CONFIGURED + fake adapter, 2 requests/3 destinations; Google calls 0 |
| Produkčný JAR/APK/AAB fixture exclusion a licencie | PASS — JAR 26 migrácií/0 fixtures, Google Navigator prítomný v APK/AAB, fake neprítomný |
| Release byte reprodukcia | PASS — vynútený nový APK aj AAB build má rovnaké SHA256 |
| Historické evidence/migrácie a credential signature scan | PASS — 258 historických súborov a V1–V26 nezmenené; 0 nálezov v 22 menených súboroch |
| Live Google/Firebase, fyzický/OEM/15–60 min, Play/signing/pilot | BLOCKED/NEOVERENÉ — žiadny live opt-in ani fyzický telefón; nie FAIL za chýbajúce schválenie |

Po behu: žiadny vlastný Testcontainers kontajner ani demo listener 18130/18131/4192;
vyčistené dáta test app a ukončený iba emulátor spustený touto prácou. Cudzie kontajnery zostali nedotknuté.
Web testy obnovili 36 historických obrazových/JSON súborov; tieto vlastné zmeny boli vrátené na pôvodné bajty.

`D1DispatchIntegrationTest` oddelene overuje dva oprávnené HTTP vodičské účty a rozdielne ETA.
Skutočný scheduler vyberie A, A odmietne, B dostane ďalšiu ponuku a prijme. Pôvodný pár A sa neopakuje,
customer assignment API potvrdí B a vznikne jedna rezervácia. Po dokončení dostane ten istý vodič ďalšiu
jazdu; starý explicitný COMPLETE replay ju neuvoľní. Druhý test pokrýva chýbajúcu GPS, ETA outage a recovery
plánovaným workerom. Žiadny GPS/business SQL seed ani priame spustenie orchestration.

## Fault/recovery matica a presná hranica dôkazu

| Scenár | Aktuálny zdroj overenia | Očakávaný invariant / limit |
|---|---|---|
| Customer refresh SEARCHING | D1 browser | Rovnaký booking zo servera, nevytvorí druhý |
| Expired push | MD01 Full | Čerstvý GET vráti EXPIRED, ACCEPT disabled, bez automatického POST |
| GPS prestane byť čerstvé / FGS STOP | MD02 Full | Žiadny nový PUT; po prirodzenej expiry nie je matchable a nevznikne SYSTEM offer |
| ETA provider zlyhá | D1DispatchIntegrationTest + AD03 regresie | SEARCHING bez ponuky/rezervácie; bounded retry, recovery workerom |
| Android response loss pri ACCEPT | I21 Full | Durable pending, bez automatického unsafe replay pri bootstrap/reštarte |
| Process death s pending COMPLETE | I22 Full | Pôvodný ciphertext/intent A, GET-only bootstrap; active404 nepotvrdí COMPLETED |
| COMPLETE A replay počas B | D1 scheduler test + I22 Full | Jediný release A; B ostáva ACTIVE, až vlastný COMPLETE B ju uvoľní |
| Strata session / account switch | Backend security + I21/I22/MD01/MD02 | Žiadne staré kontakty/GPS/push ani neoprávnené mutácie |
| ADMIN fallback/takeover | D1 pending takeover assertions + AD03 | Živá SYSTEM ponuka odmietne takeover aj novú ADMIN ponuku 409; samostatný auditovaný takeover |
| Vypnutý push | I22 Full nad AndroidShiftRideRecoveryFixture s default-off push; backend regresie | Celý lifecycle/recovery funguje s disabled send; hlavný D1 lokálny send worker je naopak enabled |
| Vypnutý Navigation SDK | D1 Android | NOT_CONFIGURED neblokuje I22; fake sa injektuje iba v test APK |
| Locked screen / FGS / force-stop/reboot/revoke | MD02 Full | Nový observedAt aj receivedAt po lock hranici; bez automatického GPS reštartu |
| Fyzický OEM/15–60 min/batéria/audio | Manuálny plán, zatiaľ NEOVERENÉ | Krátky API37 locked test nie je fyzický PASS ani battery SLA |

Presné počty a skutočný stav každého vykonaného gate sú v JSON; historické MD01/MD02/MN01 počty
sa nekopírujú ako výsledky D1. Connected UI suite je existujúca MN01UiDeviceSuite; zariadlové integračné
testy sa vykonávajú samostatnými Full harnessmi s fresh fixture, nie cez assumption SKIP celej sady.
Tieto pôvodné Full fixtures si zachovávajú svoj pôvodný izolovaný identity bootstrap; dokazujú konkrétne
recovery kontrakty, nie druhý celý D1 produktový stack. Nový hlavný D1 stage aj nové D1 scheduler testy
používajú HTTP registráciu/verifikáciu a existujúci LocalAdminBootstrap s následným NOLOGIN provisionera.

## Vývojové pokusy a integrita

Prvé tri D1 pokusy zastavila poškodená diakritika nových Android selektorov pri zápise testového súboru.
Opravené explicitným UTF-8; produkčný login sa nemenil. Ďalší pokus očakával neexistujúci text „hľadá“
namiesto skutočného „čaká na pridelenie vodiča“. Android už dokončoval prípravu, browser assertion ho zastavil.
Nasledujúce dva pokusy prešli Androidom aj SQL, ale nový browser harness nedokončil logout/relogin;
opravené čakanie na potvrdený 204 logout a výber História po refreshi. Vývojové pokusy nie sú vydávané za PASS.

Prvý web regression mal 313 PASS a jednu navigation network chybu počas súbežných buildov `dist`;
po ukončení rebuildov plný opakovaný beh 314 PASS. Príčina súbehu je odhad podľa časovania,
nie preukázaná oprava produkčného webu. Prvý backend verify našiel jeden nový D1 test s nadbytočným
GPS uploadom pred uplynutím throttle; 429 bolo správne správanie. Test používa stále čerstvú pôvodnú vzorku.
Prvý compile pokus nového Testcontainers SPI mal nesprávny typ host portu (String namiesto int);
skončil pred testami. Opravené podľa pripnutého Docker Java API, následný focused gate prešiel 2/2.

Audit portov odhalil aj default wildcard Ryuk binding. D1-only Testcontainers SPI, aktivované
výlučne procesným TAXIDO_D1_TECH=yes, viaže publikované test porty vrátane Ryuk na loopback.
Nie je vypnutý resource reaper a nemení sa Docker daemon ani cudzia infraštruktúra.
Predchádzajúce čiastkové PASS bez tejto úpravy samy osebe nesplnili finálnu požiadavku všetkých portov.

Žiadne produkčné P0/P1 správanie nebolo opravované na základe týchto testových chýb. Všetky implementačné
zmeny sú v harnessoch/test sources, launcher a dokumentácia. Výsledný JAR/APK sa kontroluje na fixture exclusion.
Sanitizovaná evidencia neobsahuje náhodné účty/bookingId, credentials, control key, telefóny ani GPS body.
