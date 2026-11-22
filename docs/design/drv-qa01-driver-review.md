# DRV-QA-01 — spoločný Driver Android QA checkpoint

| Pole | Hodnota |
|---|---|
| type | EVIDENCE |
| status | HISTORICAL |
| owner | Driver Android maintainer |
| scope | Pôvodný DRV-QA-01 audit z 30. 10. 2026; nie aktuálna P4 readiness |
| sources | [DRV-02C evidencia](drv02c-evidence/README.md), [aktuálny STATUS](../STATUS.md#cleanup-15) |
| checked_at | 2026-10-30 |
| checked_ref | a5bd7b8e4644fecd9e7fc905eeaae0de1e0266e2 |

Historický QA záznam; neskoršie P4 a Full-App výsledky ani prípadné následné opravy sa nevydávajú za tento beh.

Dátum: 30. 10. 2026. **Pripravené na riadené manuálne UAT v izolovanom testovacom prostredí s nižšie uvedenými obmedzeniami. Production readiness: BLOCKED. Vizuálne schválenie: PENDING.**

## Git baseline a rozsah

- Repo `jelgorn/TAXIDO`, origin `https://github.com/jelgorn/TAXIDO.git`, branch `dev`.
- Očakávaný aj skutočný HEAD: `a5bd7b8e4644fecd9e7fc905eeaae0de1e0266e2`. Pracovný strom bol na začiatku čistý. `git ls-remote origin refs/heads/dev` potvrdil rovnaký vzdialený HEAD aj na konci kontroly.
- Predchádzajúce checkpointy: DRV-01 `73af8a1`, DRV-02A `d3782cf`, DRV-02B `697cbee`, DRV-02C `97f6616`; HEAD pridáva screenshot policy.
- Žiadny reset, rebase, zmena branche, runtime implementácia, business kontrakt, backend, Customer ani závislosť. Zmeny tohto checkpointu: tento report, opt-in capture v piatich existujúcich instrumentačných helperoch a úzka úprava `scripts/run_drv02c_device.py`. Bez commitu/pushu; zistené chyby sa tu neopravujú.
- Issue [#16](https://github.com/jelgorn/TAXIDO/issues/16) overené cez `gh issue view`: **OPEN**, posledná aktualizácia `2026-10-29T23:07:45Z`. Záver zostáva **OPEN / INCONCLUSIVE**.

## Historický baseline — nejde o nové behy

Použité textové reporty a výsledkové JSON, bez otvorenia historických obrázkov:

| Checkpoint | Historická evidencia |
|---|---|
| [DRV-02A](drv02a-evidence/README.md) | 162 JVM, 33 device; 4 offer process-death testy; Android cross-app ACCEPT aj samostatný CANCEL checkpoint |
| [DRV-02B](drv02b-evidence/README.md) | 167 JVM, 322 focused backend, 47 device; I22 10+1; cross-app oba race výsledky |
| [DRV-02C](drv02c-evidence/README.md) | 173 JVM, 322 focused backend, 65 UI executions; MN01 1, I22 11, I21 4, MD01 2, cross-app 6; lokálne provider adaptéry |

Nový real-backend end-to-end ani process-death beh sa neopakoval: produkčné zdroje sú oproti DRV-02C nezmenené. Historické PASS nepotvrdzuje aktuálne live Google/Firebase ani nevyriešilo intermitentné I22.

## Kontrolované toky a integrácia

`DriverWorkspace` prepája jeden `DriverAppShell`, epoch-owned ViewModel a existujúce callbacky. Login/session panely majú rovnaký dizajnový systém; navigácia je samostatný fullscreen host s vlastným STOP/Back a lifecycle. Nevzniká druhý command owner.

| Tok | Čo bolo skontrolované a hranica dôkazu |
|---|---|
| Login → Home | `MainActivity`, `HomeScreen`, `LoginScreen`, auth/session presentation; nové auth JVM a syntetické login/logout UI. Bez nového živého login E2E. |
| Home → Offers → Detail → ACCEPT → Active Ride | Shell/workspace prepojenie, presný výber, server GET pred potvrdením aj odoslaním, receipt a explicitné otvorenie Active Ride. Nové owner/presentation JVM a UI potvrdenia; celý real-backend reťazec je historický. |
| ARRIVE → START → COMPLETE → Home | Fázové guardy a samostatné pomenované potvrdenia, receipt A oddelený od aktuálnej B, shell Back na Home. Nové JVM a UI; navigačný arrival nič z toho neposiela. |
| ONLINE/OFFLINE, readiness, GPS/FGS | Prítomnosť ostáva serverová, pripravenosť zahŕňa vozidlo/assignment; GPS consent a explicitný štart služby sú samostatné. Nové shift/location JVM a consent UI; reálny OEM/background GPS sa tu nemeral. |
| Expirácia a FCM → konkrétna ponuka | `actionable/effectiveStatus` zo servera; odpočet nepovoľuje POST. Tap ide cez revalidáciu účtu a presný offer GET, pending nesmie obísť. Nové expiry/selection/push JVM, expirované UI; MD01 tap/process-death a cross-app sú historické. Reálne Firebase doručenie neoverené. |
| Neistý príkaz, loading/stale/error/pending | Pôvodný encrypted intent, GET-first recovery, explicitný retry s originálnou identitou. Nové JVM/UI pre všetkých 6 operácií; nový Back nález QA01-01 nižšie. |
| Back, pause/resume, logout/relogin, account switch, expiration | Epoch key, likvidácia ownera, zrušenie oneskorených publikácií, skrytie kontaktu/obsahu, žiadny automatický replay. Nové auth/owner JVM a syntetické Back/logout UI; account switch nebol nový device E2E. Cudzí pending sa nesprístupní a blokuje mutácie nového účtu. |
| Navigation start/stop | Explicitný štart, revalidácia ride, route dedup, lease a generačné fencing, STOP/Back/pause/revoke/logout cleanup. Audit ownera, Google enginu a lifecycle viewportu + nové fake-engine JVM/UI; live SDK guidance neoverené. |

Hlavné obrazovky používajú jednotný shell a vlastný scroll viewport. Starý `DriverScreen` je dostupný cez rozbalenú **Rozšírenú diagnostiku** v Operations; nie je ďalšou hlavnou obrazovkou. Tam sa opakujú technické GPS detaily, ale retry je už delegovaný do Recovery. Home má navyše technické mapové kódy (QA01-02). Žiadny nový bypass bezpečnostných hraníc sa v kontrolovanom rozsahu nepotvrdil.

## Bezpečnostné hranice

Zdrojový audit: `feature/driver/DriverViewModel.kt`, `DriverRepository.kt`, `feature/offers/DriverCommands.kt`, `PendingCommand.kt`, `core/auth/AuthRepository.kt`, `core/push/AndroidPush.kt`, `core/location/DriverShift.kt`, `DriverLocationService.kt`, `core/navigation/DriverNavigationOwner.kt` a `google/GoogleDriverNavigationEngine.kt`, `GoogleNavigationViewport.kt`.

- **Server authority a explicitné úkony:** UI nepovažuje countdown, navigačný arrival, active 404 ani novú B za receipt COMPLETE A. Pred mutáciou ostáva čerstvý GET a korelácia identity; ARRIVE/START/COMPLETE majú samostatné potvrdenia.
- **Mutex a durable intent:** aplikácia zdieľa jeden `DriverCommands`; `tryLock`, durable zápis pred HTTP, AES-GCM v1/AAD a pôvodných osem polí zostávajú zachované. Corrupt/foreign storage zlyhá bezpečne.
- **GET-first/no unsafe replay:** restore iba číta; pôvodný retry je explicitný a kontroluje celý intent aj vo workspace. Auth automaticky opakuje iba bezpečný GET, nie POST/PATCH. COMPLETE A zostáva neisté, kým nie je presný receipt A.
- **Epoch/account/contact:** repository kontroluje účet/epoch pred aj po transporte, shell likviduje feature owner; kontakt sa číta iba pre aktuálnu Active Ride a skrýva pri strate freshness, pending, odchode či zmene identity. `FLAG_SECURE` a backup exclusions ostávajú.
- **GPS/Navigation ownership:** UI a FGS zdieľajú jeden location owner, služba vyžaduje vedomý štart a lease, nereštartuje sa z uloženého consentu. Navigácia nenahrádza dispatch GPS ownera; engine má generation/callback fencing a cleanup. Viewport forwarduje lifecycle, odregistruje observer/provider a neobnovuje trasu bez nového štartu.

Toto je audit klienta podporený vybranými testami; nepredstavuje nový audit všetkých serverových kontraktov ani live provider certifikáciu.

## Skutočne vykonané kontroly DRV-QA-01

| Nová kontrola | Výsledok |
|---|---|
| `testDebugUnitTest` s filtrom 16 tried, `--rerun-tasks` | **140 PASS / 0 failures/errors/skips**; nejde o cached baseline |
| `assembleDebug assembleDebugAndroidTest` | **PASS**, nové APK po úprave test helperov; release/lint sa teraz neopakovali |
| API37 `emulator-5580`, AVD `taxido_cust03_driver_api37`, density320 | **26 PASS**, bez skips: portrait720×1600 22, native font200 2, landscape1600×768 2 |
| Cielená dočasná JVM sonda QA01-01 | **1 PASS**, reprodukuje nežiaduci výsledok Back pre ACCEPT aj DECLINE s pôvodným pending, bez mutácie; nie je to PASS správneho Back správania |
| Runner/screenshot policy | **PASS**: všetky pôvodné Kotlin test statements zachované okrem vloženého capture guardu; AST porovnanie zachovalo host assertions aj všetkých 10 gate volaní. Mock dry-run default vetvy neposlal capture=true, neťahal PNG, nevytvoril manifest ani nepísal historickú evidenciu. Nie je to nový celý 65-testový beh. |
| `git diff --check`, rozsah diffu | **PASS**; žiadne runtime/historické evidence zmeny |

JVM triedy: `DriverShellOwnerTest`, `DriverPresentationTest`, `DriverOffersPresentationTest`, `ActiveRidePresentationTest`, `NavigationRecoveryPresentationTest`, `DriverViewModelTest`, `ActiveRideViewModelTest`, `NavigationViewModelTest`, `DriverCommandsTest`, `ActiveRideCommandsTest`, `EncryptedCommandStoreTest`, `AuthRepositoryTest`, `PushTest`, `DriverShiftTest`, `DriverNavigationTest`, `DriverLocationTest` (prefix `eu.taxido.mobile.`).

Device výber: 3 shell testy (consent/Back, menu/Back, login/logout), 3 Offers testy (paging/refresh, confirmation/Back/double-click, stale/pending/receipts), 7 Active Ride testov (všetky okrem render matice), 2 Recovery testy (všetkých 6 retry potvrdení, shell Back/recomposition), celé SecureStorage/ShiftUi/NotificationUi/NavigationUi. Navyše skutočné systémové font200 potvrdenia ride aj recovery; landscape navigation geometry/status matrix a long-contact/eight-VIA scroll. Zachované 48dp, reachability, identity, accessibility semantics a viewport non-overlap assertions. Dedikovaný emulátor mal po teste obnovené pôvodné size/density/font nastavenia.

Nové lokálne logy a krátke súhrny sú iba v ignored `.cache/drv-qa01/` (`jvm-smoke.json`, `device-smoke.json`, tri device logy a reprodukčný `device-smoke.py`). Dočasná JVM sonda je tam tiež; zo `src/test` bola odstránená. Prvý Gradle pokus mal nesprávne umiestnené `--tests` za assemble taskom; opravený beh prešiel. Tri prvé pokusy sondy mali chybnú injekciu už načítaného store/cleanup dispatchera; po korektnom foreground restore prešla bez zmeny aplikácie. Tieto pokusy sa nepočítajú ako produktová regresia ani ako PASS.

Reprodukcia JVM: z `R:\mobile\driver-android` (existujúci alias tohto checkoutu), `GRADLE_USER_HOME=C:\Android\Gradle\user-home`, `JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=C:\Android`; `gradlew.bat testDebugUnitTest` s opakovaným `--tests eu.taxido.mobile.<trieda>` pre uvedených 16 tried **pred** `assembleDebug assembleDebugAndroidTest`, následne `-Pkotlin.incremental=false --max-workers=2 --console=plain --rerun-tasks`. Lokálny presný device výber: `python -B .cache/drv-qa01/device-smoke.py`. Celý historický runner sa tu nespúšťal.

**Screenshot policy:** nevznikol žiadny nový screenshot, galéria, hash manifest ani vizuálny report. Historických 612 obrázkov sa neotváralo ani neanalyzovalo; nič historické sa nevymazalo. Päť capture helperov vyžaduje explicitný instrumentation argument `captureScreenshots=true`, inak sa preskočí iba zápis bitmapy. V DRV-02C host runneri je `--capture-screenshots` opt-in; default výsledky idú do `.cache/drv02c/device`, bez zápisu historických výsledkov/manifestu. Device smoke argument zámerne vynechal a pred/po porovnal iba file metadata PNG v aplikácii: bezo zmeny. Opt-in obrazová vetva sa nespúšťala.

## Nálezy

**P0: 0 nových potvrdených. P1: 0 nových potvrdených. P2: 1. P3: 1.** Existujúce Issue #16 sa tým neuzatvára ani neznižuje jeho release riziko.

### QA01-01 — P2: Back z detailu pri pending nevykoná návrat

- Súbory: `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverScreen.kt:130` (najmä riadok 134), `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverViewModel.kt:157` (guard 158), `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/home/DriverPresentation.kt:21` (pravidlo OFFERS → OFFERS pri selectedId).
- Reprodukcia: otvoriť detail ponuky; ACCEPT/DECLINE musí zostať neisté a pending nevyriešené čítaním. Keď už nie je busy, stlačiť systémový Back alebo „Späť na ponuky“. Workspace volá `selectOffer(null)`, ktorý pending guard odmietne; `selectedId` ostane rovnaké aj pri opakovanom Back. Cielená sonda použila reálny ViewModel a destination policy, s rovnakou vetvou workspace Back; nejde o nový device/backend lost-response E2E.
- Dopad: používateľ zostane v detaile napriek dostupnému Back. **Workaround:** Menu → Domov alebo „Overiť pôvodný príkaz“ → Recovery. Žiadna strata intentu, replay ani mutácia sa v sonde nestala; preto P2, nie blocker riadeného UAT.
- Odporúčanie: v samostatnej oprave oddeliť bezpečný návrat/deselekciu od zákazu výberu novej ponuky počas pending, prípadne smerovať pending Back na Home. Zachovať zákaz mutácií a pôvodný intent; pridať integrovaný Back test pre obe operácie. Tu neopravené.

### QA01-02 — P3: technické mapové kódy na Domove

- Súbor: `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/home/DriverAppShell.kt:133` a 134.
- Reprodukcia: po login otvoriť Home bez navigation key; `DriverMapViewport` pod slovenským vysvetlením zobrazuje `MAP_NOT_CONFIGURED`. Konfigurovaná vetva používa `MAP_UNAVAILABLE`.
- Dopad: technický placeholder zaberá prvý pracovný viewport a prináša implementačný kód bez ďalšej používateľskej akcie. Zistené čítaním zdroja; bez vizuálneho schválenia.
- Odporúčanie: ponechať stručné pravdivé slovenské vysvetlenie a technický kód presunúť do existujúcej rozšírenej diagnostiky. Nepridávať mapovú obrazovku ani predstieranú mapu. Tu neopravené.

## Otvorené release gates a ďalší postup

| Gate | Aktuálny stav |
|---|---|
| Issue #16, intermitentná I22 receipt navigácia | **OPEN / INCONCLUSIVE**; žiadny nový dôkaz RCA/opravy, nezatvárať |
| Vizuálne schválenie používateľom | **PENDING** |
| Live Google project/restricted key/billing/Terms/native viewport/guidance | **BLOCKED / NOT RUN**; aktuálny debug navigation key prázdny |
| Reálne Firebase doručenie na zariadenie | **NOT RUN**; aktuálne debug Firebase hodnoty prázdne; lokálny tap baseline nie je live FCM |
| Fyzický Android: TalkBack/Switch Access, OEM/background GPS, outage/tunnel, in-motion | **NOT RUN**; API úrovne mimo API37 tiež neoverené |
| Signed production artifact, D2B/D2-LIVE, production release | **BLOCKED**; debug build používa lokálny loopback API; dnešný build nie je produkčný distribučný balík |
| Full Maven/web/legacy orchestration | Teraz **NOT RUN**; bez nového runtime dôvodu sa neopakovalo |

1. Začať riadené manuálne UAT na testovacích účtoch s bežiacim izolovaným backendom; overiť celý hlavný reťazec, resume, pending, logout/relogin/account switch a zaznamenať prípadnú I22 reprodukciu. Pri QA01-01 používať uvedený workaround. Dnešné syntetické UI testy samy nepotvrdzujú dostupnosť živého testovacieho backendu.
2. Samostatne naplánovať úzku opravu QA01-01, prípadne textové upratanie QA01-02; nezačínať ich týmto checkpointom. Ak sa I22 zopakuje, zbierať cielené nescreenshotové údaje o receipt/booking identite a UI navigácii.
3. Pred live pilotom doplniť provider konfiguráciu/overenie a fyzické accessibility/GPS/road-use skúšky; pred produkciou aj podpísanie, D2 gates a explicitné vizuálne schválenie.

**Záver:** Driver je pripravený na kontrolované manuálne testovanie lokálneho používateľského toku s priznanými obmedzeniami. Chýba live provider a fyzická/release validácia, vizuálny súhlas a uzavretie I22 gate; P2 Back má známy workaround. Tento checkpoint nie je schválenie live pilotu ani produkčného vydania.
