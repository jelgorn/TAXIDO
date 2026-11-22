# MD02 — evidencia a reprodukcia

Základ čistý `dev`, bezpečný fetch/fast-forward na MD01
`f2b1cc13351b89a45a2a992000d85039b7091e66`. Bez novej vetvy/worktree/PR/Actions, force push alebo reset.
V1–V26 a historické I20–I22/AD01–AD03/MD01 evidence zostávajú byte-identické.
Web browser testy regenerovali historické obrázky; iba tieto vlastným behom vytvorené zmeny boli obnovené.
Aktuálne merania prebehli 27.–28. 10. 2026 na Windows, Java21/Node24.22.1/API37.

[Architektúra](../android-driver-shift-service.md), [Android/Play audit](../android-background-location.md),
[availability a battery plán](../android-driver-availability-operations.md).
Raw build/test logy a privátne manifests sú ignorované v `.cache/md02`, bez commitovaných credentials/GPS.
Publikačný SHA a push sú v Git histórii a záverečnom reporte.

## Výsledky

| Gate | Výsledok |
|---|---|
| Gradle wrapper JAR + cached distribution ZIP integrity | PASS |
| Android assembleDebug/assembleRelease/test APK | PASS; release unsigned |
| Android JVM | PASS — 123 testov, 0 failures/errors/skips |
| Android lintDebug | PASS — 0 errors, 2 pôvodné warnings |
| MD02 Full API37 Android/Spring | PASS — main + 5 samostatných recovery assertions |
| Host force-stop/Task Manager Stop/kill -9/reboot/location revoke | PASS — každý začal živou FGS a novým serverovým uploadom; žiadny auto-restart |
| Location GPS/locked fresh/AD03/expiry/active-ride privacy | PASS — serverové assertions, nie iba UI |
| Dark/200% UI a STOP semantics | PASS — 1 connected test |
| Celý backend verify | PASS — 1 909 testov, 0 failures/errors/skips |
| Web typecheck/lint/build | PASS — Node24.22.1 |
| Web unit/browser | PASS — 560 / 314 testov |
| I22 Android Full, pending COMPLETE A počas novej B | PASS — 7 prepare + 1 recovery, ciphertext/GET-only bootstrap/PII log invariants |
| MD01 Android Full | PASS — main 1 + dark/200% UI 1 + recovery 1, process-death a privacy logs |
| I21 Android Full | PASS — 14 testov, pending process-death, žiadny bootstrap mutation replay, privacy logs |
| Release APK / backend JAR bez test fixture | PASS |
| Historické migrácie/evidence a credential signature scan | PASS |
| Fyzický/OEM, dlhá battery/thermal spotreba | NEOVERENÉ |
| Live Firebase / Play Console / podpísaná distribúcia | NEOVERENÉ |

Machine-readable výsledky sú v [gate-results.json](gate-results.json), súbory v [changed-files.txt](changed-files.txt).
Finálny MD02 Full gate trval približne 5 min vrátane host UI setupu/rebootu. Samotný hlavný E2E
test so sprísnenou post-keyguard timestamp hranicou trval 115,048 s; locked interval pred novým serverovým assertion bol 12 s, Doze úsek 12 s
a STOP→expiry čakanie 31 s. Sú to skutočné krátke testy, nie 15-minútové battery merania.
Reboot nezachová logcat buffer; privacy scan preto spojí pre-reboot aj post-reboot logy.
Pôvodné priame API26–36/OEM testy sa nepredstierajú API37 emulátorom.

## Prostredie a bezpečné fixture

`AndroidShiftDeviceFixture` z `src/test` rozširuje existujúcu MD01/I22 fixture. Používa skutočný Spring Boot,
disposable PostgreSQL17.11 s V1–V26 a runtime taxido_app, lokálne Routing/Matrix/FCM HTTP stubs,
syntetické účty a API37 emulator ScandiTrack_API_37. Onboarding, approval, vehicle assignment,
ONLINE, CASH booking, ACCEPT a lifecycle idú existujúcim HTTP. SQL iba kontroluje freshness, jediný
current location record, matchability a rezervácie/audity. Hlavný offer vzniká skutočným AD03 schedulerom;
žiadny ADMIN offer alebo priame evaluate().

Test APK injektuje minimálny payload skutočne odoslaný lokálnemu MD01 provider stubu do toho istého
in-process push handlera. Následná notification/tap/GET/explicitný ACCEPT používa produkčný Android flow.
**Nie je to live Firebase delivery.** GPS je test-only `adb emu geo fix`, doručený produkčnému
LocationManager; v release APK nie je fake GPS source, HTTP injection ani exported test receiver.

Hlavný MD02 scenár overuje:

1. Login, backendom potvrdený APPROVED profil/vozidlo/ONLINE, vedomý START a location FGS notification.
2. Activity recreate zachová rovnaký owner. HOME + KEYCODE_SLEEP; PowerManager.isInteractive=false
   a KeyguardManager.isKeyguardLocked=true sú povinné assertions.
3. Až po potvrdení screen-off/keyguard sa na serveri vytvorí časová hranica a counter baseline.
   Po 12 s zamknutia musí pribudnúť upload s **observedAt aj receivedAt po tejto hranici**.
   SQL overí freshness oboch timestamps, accuracy,
   jeden current record a skutočnú MatchableDriverLocations projekciu.
4. CUSTOMER CASH booking počas zamknutia → SYSTEM OFFERED/atomic push event → local FCM acceptance.
   Žiadny autoaccept. Po odomknutí test otvorí viditeľnú aplikáciu a vyvolá skutočný notification PendingIntent;
   čerstvý vlastný GET a explicitný ACCEPT
   vytvoria jedinú rezerváciu. MD02 zber sa skončí.
5. Android ARRIVE/START/COMPLETE a jediný release/audity; žiadny automatický restart GPS po COMPLETE.
6. Skutočný deviceidle IDLE a požiadavka low_power=1 na krátky úsek, potom obnova prostredia.
   Test potvrdzuje aktívny lifecycle služby; samostatné PowerManager/batériové/thermal meranie sa nerobilo.
7. 503 read outage odpojí upload, obnovenie siete/read lease čaká na novú GPS vzorku.
8. Notification STOP, žiadne nové PUT, po 31 s prirodzená serverová expiry, nematchable projekcia
   a nový CASH booking bez SYSTEM offeru zo stale GPS.
9. Background START guard, logout a účet A→B bez obnovenia GPS súhlasu.

Host systémové gates začínajú službu **mimo instrumentation procesu** cez normálnu viditeľnú Activity.
Overia foreground Service a nový serverový upload ešte pred kill. Až potom force-stop/Task Manager Stop,
abrupt process kill/reboot/revoke a nová aplikácia musia ponechať GPS vypnuté. Ukončenie instrumentation
samo zabíja cieľový proces, preto nestačí považovať starý Service objekt z testu za živý pred host killom.

## Reprodukcia

U: je iba lokálny ASCII `subst` alias tohto checkoutu, nie worktree. Nepoužiť T: bez overenia:
v tomto prostredí smeruje na iný checkout. JDK21, Docker Linux engine, Android SDK/API37 a Node24 sú nutné.
Ignorovaný `mobile/android/local.properties` obsahuje `sdk.dir=C\:/Android/Sdk`
a presne `taxido.debug.baseUrl=http://127.0.0.1:18130`. Firebase fields zostávajú prázdne.

```powershell
$env:ANDROID_HOME='C:\Android\Sdk'
$env:GRADLE_USER_HOME='C:\Android\Gradle\user-home'
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\Android'
U:\mobile\android\gradlew.bat -p U:\mobile\android :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest
```

Wrapper JAR a cached distribution ZIP sa porovnali s oficiálnymi Gradle SHA256; distribution hash
`9c0f7faeeb306cb14e4279a3e084ca6b596894089a0638e68a07c945a32c9e14` zostáva v wrapper properties.
Unsigned release build nie je podpísaná distribúcia ani Play approval. Alias vytvoriť z koreňa checkoutu
napríklad `subst U: (Get-Location).Path`, ak U: ešte nie je obsadené.

Z backend/, **nekompilovať rovnaký target počas verify**:

```powershell
& 'C:\Program Files\Git\bin\sh.exe' mvnw -B -ntp test-compile dependency:build-classpath '-Dmdep.includeScope=test' '-Dmdep.outputFile=target/md02-device-classpath.txt'
$env:TAXIDO_MD02_DEVICE_FIXTURE='yes'
$fixtureClasspath='U:\backend\target\test-classes;U:\backend\target\classes;'+(Get-Content target/md02-device-classpath.txt -Raw).Trim()
java -Xmx512m -cp $fixtureClasspath eu.taxido.backend.AndroidShiftDeviceFixture
```

Po `ISOLATED_MD02_DEVICE_FIXTURE_READY` v druhom termináli:

```powershell
U:\mobile\android\scripts\Run-ShiftDeviceGate.ps1 -FixtureFile U:\.cache\md02\device-fixture.json
```

Po dokončenom main scenári možno na **tej istej živej fixture** zopakovať iba host systémové gates cez
`-SystemStopsOnly`; harness predtým vyžaduje uložené serverové PASS invariants hlavného scenára.
Nie je to preskočenie chýbajúceho hlavného E2E. Finálny gate sa spúšťa celý nad fresh fixture.

Použiť fresh fixture pre celý Full beh. Harness dočasne zapne emulator keyguard a deep Doze,
ak boli vypnuté; pôvodné nastavenia obnoví. Nekontroluje len „screen off“ pri disabled keyguarde.
GPS vstup/manifest ide iba cez test-only fixture a privátny stdin transfer. Žiadne secrets v CLI.
Po teste kontrolovaný `/shutdown` s key z privátneho manifestu zavrie iba jeho vlastné kontajnery/stubs.
Harness odstráni iba vlastný fixture súbor, UI dump, GPS job a adb reverse. Žiadny Docker prune.

Pôvodné I21/I22/MD01 Full harnessy bežia každý nad vlastnou čerstvou fixture podľa ich historických runbookov.
Pre MD02 I22 regresiu je pripravená `AndroidShiftRideRecoveryFixture`: zachováva všetky pôvodné
Android I22 testy/assertions. Druhé zariadenie cez existujúci HTTP vloží novú syntetickú GPS až po COMPLETE A,
aby server mohol prideliť B počas neistého COMPLETE v tejto Android inštalácii. Held contact A sa zachytí pred
ukončením A; nový foreground GPS súhlas sa vyžiada až po ukončení jazdy, pred replacement D.
Tým sa neobchádza zákaz Android GPS počas aktívnej jazdy/pending command a nemení sa I22 pending ciphertext.
Dodatočný `ShiftUiDeviceTest` kontroluje dark/200% text, klikateľný STOP a vysvetlenie consent/expiry.
Celý backend: `sh mvnw -B -ntp verify`. Web s Node24: `npm ci`, typecheck, lint, test, build, test:browser.

## Vývojové pokusy a hranice dôkazu

Skoršie neúspechy nie sú finálne PASS: Kotlin delegated smart-cast, JUnit void návrat test helpers,
lokálny properties escape/Node22 wrapper, prechodný OFF počas consentu na Main.immediate,
disabled emulator keyguard/Doze, host PID kontrola po ukončení instrumentation a attach race pri notification tap.
SystemUI accessibility tap fixture nedokázala spoľahlivo otvoriť drawer; finálny MD02 gate používa uvedený
PendingIntent vo viditeľnej aplikácii. Nepredstiera tým samostatný dôkaz locked-screen systémového user tap/BAL.
Opravený main-dispatcher race má samostatné JVM regression testy. Prvý backend verify mal päť
NoClassDefFoundError po súbežnej kompilácii do rovnakého target; následný celý verify bez tejto kolízie prešiel 1 909 testov.
Prvý I22 follow-up contact scenár skončil UI timeoutom, hoci server potvrdil prijatie aj ownership;
čerstvý finálny Full beh so spresnenými sanitizovanými test stages prešiel všetky pôvodné assertions.
Po finálnom MD02 Full behu pribudla iba ochrana zrušenia foreground-only súhlasu pri aktívnej jazde
potvrdenej z iného zariadenia; jej vlastný JVM regression a finálne Android/I21/I22/MD01 gates sú oddelené.

NEOVERENÉ až do samostatného pilotu: fyzický telefón/OEM, hardvérová GPS a spotreba, thermal throttling,
skutočný Android low-memory killer, API26–36 runtime parita, TalkBack speech/focus na nainštalovanom readeri,
15+15+15+15 min battery meranie, live Firebase, Play Console declaration/video/privacy policy,
podpísaný release a produkčné TLS/provider/kvóty. Krátky Doze test a abrupt kill tieto gates nenahrádzajú.
Actual OS promotion/channel/start-timeout fault injection a POST_NOTIFICATIONS revoke počas aktívnej FGS
sa na device samostatne nevykonali; startup ticket/visible/permission/timeout guards majú JVM pokrytie,
location revoke a background START guard majú device dôkaz. Neoznačujú sa za tie isté fault scenáre.
MD02 nezavádza navigáciu MN01 ani customer tracking API.
