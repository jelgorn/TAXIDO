# I24 — Customer route/quote evidence

28. 10. 2026, existujúci `dev`. Čistý baseline a čerstvý `origin/dev`:
`0227d282130e1aa5d88ec5e8164ebc678f3ee8bf`. Bez branch/worktree/PR/Actions, bez reset/force push.
Finálne počty a verdikty sú v `gate-results.json`; historická I23 evidencia ostáva nezmenená.

## Rozsah dôkazu

Skutočné Customer debug/release APK obsahujú Maps20.1.0, Maps Compose9.0.1 a Places(New)6.0.2.
Release DEX/manifest audit overuje ich triedy a absenciu Driver Navigation, FCM, background location,
location FGS a test providerov. Datatransport interná JobService zo SDK nie je zákaznícky GPS FGS.
Samostatný Customer applicationId/Keystore/no-backup, release bez cleartext a bez Google key.

Map/Places live konfigurácia je vypnutá. Device UI fake používa explicitne označený test adapter,
nie Google výsledok. Screenshoty `quote-light-384dp.png` a `route-dark200-384dp.png` zobrazujú
syntetický UI fixture, nie live Google či reálnu ulicu. Overený viewport384 dp, scroll a200% font;
žiadny horizontal overflow na kontrolovaných obrazovkách. Rotácia a process death sa overujú
samostatným skutočným MainActivity/Spring testom. Fyzický TalkBack/IME a OEM sú NEOVERENÉ.

## Reprodukcia

Finálne dostupné gates:

| Oblasť | Výsledok |
|---|---|
| Customer build | Debug, unsigned release, lint: PASS |
| Customer JVM | 79 testov, vrátane všetkých pôvodných 50 I23; 0 failures/errors/skipped |
| Customer API 37 | I23 UI 5, I24 UI 5, reálny I23 E2E a dvojfázový I24 E2E: PASS |
| Driver | Zdroj/testy nezmenené; debug/release/lint, JVM 139, UI/security 20: PASS |
| Driver reálne gates | I20/I21/I22, MD01/MD02/MN01 a celý D1 cross-client: PASS |
| Backend | `sh mvnw -B -ntp verify`: 1913 testov, 0 failures/errors/skipped, BUILD SUCCESS; vrátane 4 multi-JVM testov |
| Web | Typecheck/lint/build, unit 560 a browser 314: PASS; zdroje nezmenené |
| D2A | Offline 21 testov a lokálny PostgreSQL TLS/grants gate: PASS; staging bez konfigurácie správne BLOCKED |
| Google live, D2B/D2-LIVE | BLOCKED/NEOVERENÉ; lokálny PASS ich nenahrádza |

Finálny celý backend beh trval 16:54 min so zastaveným emulátorom/browserom/fixtures.
Strojovo čitateľné výsledky a SHA-256 APK/screenshotov: [gate-results.json](gate-results.json).

JDK21, Docker Linux, Gradle wrapper/SDK37, Git sh, PowerShell7, Node24 a vlastný API37 emulator.
Unicode checkout: voľný ASCII `subst` alias **tohto** checkoutu (tu T:),
`GRADLE_USER_HOME=C:\Android\Gradle\user-home`, JDK socket workaround
`JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=C:\Android`. Neobsadiť cudzí alias.
Ignorované Customer properties: presne `taxido.debug.baseUrl=http://127.0.0.1:18140`,
oba Google keys prázdne a enabled=false. Žiadne live credentials ani production `.env`.

Z `mobile/customer-android/`:

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lint :app:assembleDebugAndroidTest
.\gradlew.bat :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=eu.taxido.customer.CustomerUiSuite'
.\gradlew.bat :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=eu.taxido.customer.RouteUiDeviceTest'
.\scripts\Run-RouteDeviceGate.ps1 -Serial emulator-5554
```

UI suites spúšťať samostatne: runner pri kombinácii Suite a ďalšej triedy nepreukázal spustenie
oboch; vždy kontrolovať skutočné počty v XML/`OK(n tests)`. Device gates jednej inštalácie sú sériové.
Bežné gates nemenia lockfiles. `--write-locks` bolo použité iba pri vedomej novej SDK dependency sade.

Route gate kompiluje test fixture, spustí nový PostgreSQL17.11/Mailpit/Spring runtime `taxido_app`,
Flyway V1–V26 a lokálny GoogleRoutesMock. ECONOMY aj BUSINESS aktívna tarifa vzniknú cez legitímne
ADMIN HTTP, nie business SQL seed. Účty vzniknú cez register/doručený Mailpit kód/verify HTTP.
Customer login, body, VIA, kategória a quote idú cez skutočné Android UI/bearer.
Server fixture aj kontrolný relay sú iba v `backend/src/test`, fake Android provideri iba v test APK.
Privátne synthetic credentials sa prenášajú stdin do no_backup, nie adb argumentmi alebo logmi.

Reálny scenár kontroluje ECONOMY **2,46 EUR** a BUSINESS **4,92 EUR** pre2 km/120 s a jednu VIA,
vlastníctvo, route snapshot a net+VAT=gross read-only SQL. Category edit ruší starý quote, GET
známeho ID nevytvára nový POST. Server TTL20 s testuje reálnu expiráciu bez SQL časového posunu.
Response loss sa vloží až po skutočnom Pricing commite: ponuka je v DB, Android neistý výsledok
neopakuje. Šesť explicitných quote POSTov, tri uložené quotes, žiadny POST `/bookings`.
Invalid91° zastaví Android; outside coverage, no-route a routing unavailable vracia reálny backend.
Logout/account switch zmaže návrh. PID z oboch instrumentation behov preukazuje nový proces;
host medzi nimi vykoná force-stop. Session sa obnoví cez I23, citlivý draft/quote sa neobnoví.

Počas pôvodného celého Maven verify bola nová fixture kompilovaná `javac` do oddeleného
`.cache/i24/fixture-classes`, bez prepisu bežiaceho Maven targetu. Štandardný route launcher je
reprodukovateľná cesta od čistého test-compile. Nespúšťať Maven kompiláciu rovnakého targetu počas
iného fixture gate. Logy/manifests ostávajú ignorované v `.cache/i24`; nepublikovať secrets/PII.

## Vývojové zlyhania a opravy

- Preklep deklarácie nového JVM testu: compile FAIL, opravený; assertions bez oslabenia.
- Lint našiel3 API28/30 volania pri minSdk26: nahradené AndroidX compatibility API, bez zvýšenia minSdk.
- I24 test sa pokúšal scrollovať tlačidlo v dialógu: test helper opravený na priamy click.
- Prvý pripravený Spring gate dokončil všetky route/price/error assertions, host potom očakával
  živý PID po ukončení instrumentation. Launcher používa skutočné zaznamenané PID oboch procesov.
- I23 prvý host pokus na čerstvom emulátore nenašiel Driver no_backup. Normálny štart Driver app
  inicializoval jeho privátny adresár; následný celý I23 gate prešiel a store hashes ostali rovnaké.
- Prvý celý Maven verify:1913 testov,2 FAIL v `AutomaticDispatchMultiJvmIntegrationTest`
  (`hardProcessCrashAfterOfferCommitRecoversOriginalActiveOffer`,
  `twoActualJvmSchedulersCreateOneOfferAndDeclineContinuesToOtherDriver`) pri orchestrácii/čakaní
  počas súbežných náročných buildov. Žiadna zmena timeoutov/assertions ani globálny skip.
- Druhý, sériový Maven verify:1913 testov,0 FAIL,1 ERROR. Všetky4 multi-JVM testy prešli;
  cookie transport test narazil na rozdiel hodín JVM a Docker PostgreSQL. HTTP vytvoril session
  časom JVM, testové `revoked_at=now()` v DB bolo skoršie než `created_at` a porušilo existujúci
  constraint. Jediná oprava existujúceho backend testu používa `revoked_at=created_at`, rovnako
  ako iné auth fixtures. Constraint aj následná401 assertion ostávajú nezmenené. Cielený
  cookie test prešiel; konečný celý verify a jeho počty uvádza `gate-results.json`.
- I22 bol najprv nesprávne spustený s historickou `AndroidActiveRideDeviceFixture`: timeout
  v `hold_actual_old_contact`, pri ďalšom pokuse aj `accepted_active_snapshot`. Starý fixture nebol
  prispôsobený MD02 stop-at-active-ride GPS pravidlu. Správny existujúci
  `AndroidShiftRideRecoveryFixture` už dokončuje starú jazdu pred novým dispatch GPS sample a
  zachováva held contact response aj pôvodné assertions. Pokus o duplicitnú testovú úpravu bol
  celý vrátený; Driver runtime, testy aj existujúce fixtures zostávajú byte-for-byte nezmenené.
  Finálny verdikt uvádza JSON, nie čiastkový výsledok historického fixture.
- Prvý D1 cross-client pokus: Driver Compose timeout pod širokým stage `d1-login-result`
  po serverovo potvrdenom GPS a SYSTEM offer/outbox; následný browser connection-refused vznikol
  pri cleanup už neúspešného device gate. Nová kompletná D1 fixture prešla oboma klientmi bez
  zmeny zdrojov, assertions alebo timeoutov. Host failure log bol zbavený expirovaného synthetic
  control bearer; test credentials sa nepublikujú.
- Review doplnil race testy foreground `/me` počas POST/expiry a bezpečné opakované GET známeho ID;
  parser VAT precision4 a numeric(18,2) sú priamo z V9. Toto nie je klientský pricing engine.

## Sedem samostatných Google live gates

| Gate | Stav |
|---|---|
| Maps SDK initialized proti schválenému projektu | BLOCKED/NEOVERENÉ |
| Skutočne vykreslené Google tiles | BLOCKED/NEOVERENÉ |
| Živé Places autocomplete odpovedá | BLOCKED/NEOVERENÉ |
| Živé Place Details vrátia platné súradnice | BLOCKED/NEOVERENÉ |
| Android package/SHA-1/API restrictions overené v Cloud | BLOCKED/NEOVERENÉ |
| Serverový živý Google Routes vypočítal trasu | BLOCKED/NEOVERENÉ |
| Maps/Autocomplete/Details/Routes billing SKU pozorované v Console | BLOCKED/NEOVERENÉ |

Chýba schválený projekt, Customer keys/SHA-1, billing, kvóty a live opt-in. Nevzniklo platené volanie.
D2B/D2-LIVE a komerčný pilot ostávajú BLOCKED. Bezplatný allowance nie je garancia nulovej faktúry.
Pred live distribúciou chýbajú verejné TAXIDO Terms/Privacy, release signing a fyzické/OEM gates.

Cleanup: zastaviť iba vlastné fixture control endpointy, nechať cleanup ich disposable kontajnerov,
odstrániť vlastné test credentials z app storage, vymazať dáta test APK a zastaviť iba vlastný emulátor.
Žiadny Docker prune alebo zásah do cudzej DB. I25 follow-ups: guest flow, booking/recovery/história,
pickup entrance/approximate confirmation, fyzická accessibility a privacy rozhodnutie pre draft recovery.
