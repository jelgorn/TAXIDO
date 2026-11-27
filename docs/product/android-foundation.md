# I20 — Android foundation

27. 10. 2026, existujúci `dev`, východisko `a3104f9e61157c9a8cc8932a52912736ea45ec73`.
Nový samostatný Kotlin/Compose projekt je v `mobile/driver-android`. Backend production zdroje,
web production zdroje a Flyway V1–V25 zostávajú nezmenené. Výsledky: [evidencia](android-auth-evidence/README.md).

## Architektúra a scope

Jeden Gradle application modul `app`, packages `app`, `core/model`, `core/network`, `core/security`,
`core/auth`, `core/ui`, `feature/login`, `feature/home`. Constructor injection v malom composition
root bez DI frameworku. `TaxidoApplication` vytvára jediný produkčný `AuthRepository` na proces.

Compose → `AuthViewModel` → `AuthRepository` → `AuthApi` / `SessionStore`.
Immutable `StateFlow` sa odoberá cez `collectAsStateWithLifecycle`. UI neobsahuje auth business
logiku. Malá navigácia je projekcia session stavu bez nezávislého back stacku: bootstrap/loading,
login, overený Home, nepotvrdené odhlásenie. Home sa vykreslí iba v `AUTHENTICATED`, s nenulovou
identitou potvrdenou `/me`. `key(epoch)` zahodí feature subtree pri zmene účtu/rolí/emailu.
Na návrat do foreground sa znovu overuje `/me`; Home má aj explicitné overenie.

Login má e-mail/password keyboard, Next/Done, focus, password visibility, explicitné odoslanie,
loading a lokálne normalizované chyby. Heslo nie je v saved instance state; po odoslaní sa vymaže
z formulára. Scroll layout, platformové minimálne touch targets a systémová typografia podporujú
font scaling. Použitá je existujúca overená paleta Brand Kit v3 z `docs/branding/INTEGRATION.md`.
Launcher PNG je nezmenená kópia `web/public/icons/pwa-192.png`; žiadne nové logo/HUPTO assety.
`FLAG_SECURE` chráni screenshoty a recent-task preview autentifikovaného UI.

I21 pridá serverový DRIVER profil, vehicle, presence, foreground GPS súhlas a ponuky/accept/decline.
I22 pridá active booking, exact stops, oprávnený customer kontakt, ARRIVE/START/COMPLETE a command
reconciliation. Dispatch UI, GPS, polling ponúk, active ride, push, background location a foreground
service sa v I20 neimplementujú. Backend zostáva jedinou business autoritou.

DEMO-08-I rozširuje neskorší MD01 adaptér o tiché korekcie Driver ponuky a uvoľnenej rezervácie.
Príjem používa rovnaký Firebase service, binding a notifikačný kanál. Tap ide cez čerstvú
revalidáciu a owner GET ponuky v `DriverViewModel`. Tiché aktualizácie používajú owner čítanie
aktuálne zobrazenej ponuky alebo histórie dotknutej jazdy. Vlastníci GPS, foreground služby, navigácie
a Driver príkazov zostávajú v existujúcich životných cykloch. [Aktuálny push kontrakt](mobile-push-delivery.md).

## Uzamknutý toolchain

| Súčasť | Verzia / rozhodnutie |
|---|---|
| AGP | 9.4.1, built-in Kotlin |
| Gradle wrapper | 9.6.1, kompatibilné s AGP 9.4 (minimum 9.6.0), SHA-256 distribúcie aj JAR overené |
| Kotlin / Compose compiler plugin | 2.4.21 / 2.4.21 |
| Compose BOM | 2026.09.00 (stabilný; Material 3 a UI testy z BOM) |
| Activity / Lifecycle | 1.13.0 / 2.11.0 |
| Coroutines / kotlinx serialization JSON | 1.11.0 / 1.12.0 |
| OkHttp / MockWebServer | 5.5.1 / 5.5.1; JSON adapter používa explicitný runtime parser |
| SDK / build tools / minimum | compile/target 37; build tools 36.0.0; minimum API 26 |
| JVM | AGP minimum JDK 17; Java/Kotlin bytecode 17. Overený lokálny runtime Temurin 21.0.10 |
| Android test runner / JUnit extension / Espresso | 1.7.0 / 1.3.0 / 3.7.0 |

Projekt nevynucuje backendový JDK 21. Použitý dostupný JDK 21 úspešne zostavil bytecode 17;
minimum AGP je 17. Android Studio bundled JBR 25 nebol build runtime tohto dôkazu.
Gradle 9.6.1 je vedome pripnutá overená stabilná verzia; lint upozorňuje na novší Gradle 9.8.2.
Bez dynamických `+` verzií. Catalog: `gradle/libs.versions.toml`; transitívne aplikačné/testovacie
grafy: `app/gradle.lockfile`; settings catalog lock je tiež verzovaný. Aktualizácia musí znovu
prejsť unit/lint/assemble/device gates, nie iba prepísať čísla.

Oficiálne zdroje overené pri implementácii:
[AGP kompatibilita](https://developer.android.com/build/releases/agp-9-4-0-release-notes),
[Kotlin releases](https://kotlinlang.org/docs/releases.html),
[Compose BOM](https://developer.android.com/develop/ui/compose/bom/bom-mapping),
[Compose compiler](https://developer.android.com/jetpack/androidx/releases/compose-kotlin),
[Activity](https://developer.android.com/jetpack/androidx/releases/activity),
[Lifecycle](https://developer.android.com/jetpack/androidx/releases/lifecycle),
[OkHttp changelog](https://github.com/square/okhttp/blob/master/CHANGELOG.md).
Konkrétne stabilné verzie boli potvrdené aj Google/Maven Central metadata a reálnym resolution/buildom.

## Android Studio a lokálny build

Otvorte `mobile/driver-android` ako projekt v Android Studio. Nainštalujte SDK 37 a build tools 36.0.0.
Použite kompatibilný JDK (minimum 17), nie automaticky JDK backendu. V ignorovanom
`mobile/driver-android/local.properties` nastavte vlastné SDK podľa potreby a explicitný origin:

```properties
sdk.dir=C:/Android/Sdk
taxido.debug.baseUrl=http://127.0.0.1:18130
```

URL je origin s voliteľným koncovým `/`, bez credentials/query/path. Chýbajúca alebo nesprávna
konfigurácia zobrazí setup text; neexistuje produkčný host fallback. Release má samostatné
`taxido.release.baseUrl=https://<schvaleny-origin>` v tom istom lokálnom súbore; bez schváleného
originu sa unsigned release dá zostaviť, ale aplikácia ostane na setup obrazovke.
BuildConfig obsahuje iba origin a štandardné build metadata, nikdy secrets.

```powershell
cd mobile/driver-android
.\gradlew.bat :app:assembleDebug :app:assembleRelease
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug
.\gradlew.bat :app:connectedDebugAndroidTest
```

Posledný príkaz bez live-fixture argumentov preskočí opt-in live/process-death testy a nie je
dôkazom real backend gate. Úplný postup je v evidencii. Release nie je podpisovaný produkčným kľúčom.

Na tomto Windows profile je názov používateľa s diakritikou. AGP path check má explicitný override
v `gradle.properties`. JVM test classpath vyžadoval aj ASCII alias existujúceho checkoutu a cache:

```powershell
subst T: (Get-Location).Path  # z koreňa repo; len ak T: nie je obsadené
$env:GRADLE_USER_HOME='C:\Android\Gradle\user-home'
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\Android'
T:\mobile\driver-android\gradlew.bat -p T:\mobile\driver-android :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease
```

T: je alias rovnakých súborov, žiadny nový checkout/branch/worktree. NIO adresár musí existovať.
Existujúce `JAVA_TOOL_OPTIONS` zachovajte, ak obsahujú vlastné potrebné prepínače.

## Sieť a privacy

Release network policy aj adapter vyžadujú HTTPS so systémovým trust store. Bez trust-all,
vypínania hostname checks, custom CA alebo certificate pinningu bez spravovaného rotation kontraktu.
Debug XML povoľuje cleartext iba pre presné `127.0.0.1`, `localhost`, `10.0.2.2`, bez subdomén.
Adapter rovnaké pravidlo kontroluje podľa `BuildConfig.DEBUG`. Žiadne globálne cleartext povolenie.

Pre izolovanú fixture použite `adb reverse tcp:18130 tcp:18130` a uvedený presný localhost URL.
Pri priamom štandardnom emulátore je možný explicitný debug origin `http://10.0.2.2:<port>`.
Nevystavujte PostgreSQL/Mailpit ani testovací HTTP backend mimo loopbacku. Produkčné credentials
sa v tejto fixture nikdy nepoužívajú. Fyzické zariadenie a jeho TLS/Keystore zostávajú samostatný gate.

Pôvodný I20 app nemal location ani background permissions, cookies, CSRF, JDBC, analytics alebo crash-report SDK.
Auth response bodies a Authorization sa nelogujú. Backup je vypnutý; obe backup XML explicitne
vylučujú cloud/device transfer dáta a refresh súbor navyše býva v `noBackupFilesDir`.

Lokálne testovacie password/HMAC/DB secrets sú pri každej fixture náhodné. Po teste ukončite fixture,
odstráňte iba jej disposable kontajnery a ignorovaný manifest, vymažte dáta testovacej aplikácie a
zrušte `adb reverse`. Manifest, APK, logy, signing material ani `local.properties` necommitujte.
Pri podozrení na únik zahoďte celú disposable fixture a vytvorte nové účty/secrets. Produkčné secrets
nepatria do Android buildu; serverová výmena/revokácia prebieha existujúcim backendovým runbookom.

## Aktuálna architektúra po I21/I22

I21 pridalo iba foreground fine/coarse location permission a jediného platformového GPS ownera;
žiadne background location permission ani foreground service. I22 rozširuje existujúci driver
ViewModel/repository a Compose ACTIVE sekciu o presné stops, korelovaný in-memory kontakt a
ARRIVE/START/COMPLETE. Všetky requesty stále používajú I20 AuthRepository/MobileHttpApi.
Žiadny ďalší app modul, DI framework, auth manager ani command manager nepribudol.

Jediný foreground read cyklus ruší kontakt a starú fulfillment freshness pred novým overením;
session epoch aj generation guard bránia zverejneniu neskorých response. PAUSE/STOP/odchod z ACTIVE
a zrušenie ViewModelu odpoja citlivý obsah. Kontakt a presné stops sa nepersistujú.
Existujúci Keystore/AtomicFile v1 command store je spätne kompatibilne rozšírený o lifecycle intents
bez PII. Bootstrap a process-death obnova robia iba reads; neistý COMPLETE vyžaduje explicitný
pôvodný replay a validný CompletionView. [I22 kontrakty](android-driver-active-ride.md) a
[reprodukovateľný device/Spring gate](android-driver-active-ride-evidence/README.md).
