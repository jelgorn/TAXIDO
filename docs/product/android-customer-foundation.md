# I23 — Customer Android foundation

Samostatný Android Gradle projekt: `mobile/customer-android/`. Driver je v
`mobile/driver-android/`; [mapa presunu](android-app-directory-migration.md).
Každý adresár sa otvára nezávisle v Android Studio. Backend a React web ostávajú spoločné.

| Produkt | Release applicationId / namespace | Debug applicationId |
|---|---|---|
| Driver | `eu.taxido.mobile` | `eu.taxido.mobile.debug` |
| Customer | `eu.taxido.customer` | `eu.taxido.customer.debug` |

Driver namespace, komponenty, Firebase/Keystore a lockfiles sa nemenia. Customer nemá build
závislosť na Driver projekte/APK. Nemá FCM, Google Navigation SDK, GPS, FGS ani driver commands.
KMP, shared modul, iOS a Compose Multiplatform nevznikajú.

## Build a konfigurácia

Toolchain z pôvodného Driver projektu: Gradle 9.6.1, AGP 9.4.1 built-in Kotlin,
Kotlin/Compose compiler 2.4.21, Compose BOM 2026.09.00, compile/target SDK37,
build tools36.0.0, minSdk26, JVM bytecode17. Lokálny build runtime JDK21.
Samostatné wrapper JAR, distribution SHA256 pin, version catalog a dependency lockfiles.
Zmeny toolchainu nie sú súčasťou I23. Release zostáva unsigned, vyžaduje vlastné Customer signing/Play.

Skopírujte `mobile/customer-android/local.properties.example` do ignorovaného `local.properties`.
Nekopírujte Driver credentials. Nastavte vlastný `sdk.dir`, `taxido.debug.baseUrl`
a samostatný `taxido.release.baseUrl`. Debug HTTP povoľuje iba explicitné
`127.0.0.1`, `localhost`, `10.0.2.2`; release vyžaduje HTTPS. Prázdny/nesprávny origin
zobrazí setup obrazovku, bez produkčného fallbacku. I23 test používa port18140,
Driver test port18130. Staging/provider properties príklad v ops zostáva Driver-only.

Z `mobile/customer-android`:

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lint :app:assembleDebugAndroidTest
.\gradlew.bat :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=eu.taxido.customer.CustomerUiSuite'
```

Bežné gates nemenia locks. `--write-locks` patrí iba vedomej dependency aktualizácii.
Windows Unicode checkout používa overený voľný ASCII `subst` alias rovnakého checkoutu,
`GRADLE_USER_HOME=C:\Android\Gradle\user-home` a dokumentovaný JDK workaround
`JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=C:\Android`. Zachovajte existujúce potrebné JVM options.

## Architektúra a UI

Compose → Account/Profile ViewModel → Repository → jediný OkHttp adapter → Spring REST.
`CustomerApplication` má jediný `AuthRepository` na proces. Auth je `StateFlow`, UI používa
`collectAsStateWithLifecycle`. ProfileRepository nevytvára ďalšiu identitu ani auth cache.
Account form a profil sú iba v pamäti ViewModelu, bez SavedState/PII persistence.
Session epoch zneplatňuje oneskorené response; neexistujú lokálne autoritatívne business údaje.

Packages: `app`, `core/auth`, `core/network`, `core/security`, `core/ui`,
`feature/authentication`, `feature/registration`, `feature/profile`, `feature/home`.
Ručná constructor injection bez ďalšieho frameworku alebo multi-module abstrakcie.

Customer používa vlastnú Material3 svetlú/tmavú paletu, systémovú typografiu,
jednostĺpcové scrollujúce formuláre, safe insets a IME padding. Nadpisy a statusy majú
heading/live-region semantics, správne email/password/phone klávesnice, explicitné loading/error
stavy a password visibility. Chránené okno používa FLAG_SECURE; auth/profile PII nie sú v screenshot/recent preview.
Obrazovky: welcome/login, registrácia, overenie, manuálny reset token, Home, profil/onboarding/edit,
session recovery a nepotvrdené odhlásenie. Home vysvetľuje I24/I25; nemá falošné objednávkové CTA.

## Reálne E2E

Použite isolated Docker Linux engine, JDK21, Node24 pre existujúce D1 fixture infra,
API37 emulátor a presný Customer loopback origin. Device gates jednej inštalácie spúšťajte **sériovo**.
Nespúšťajte Maven kompiláciu rovnakého targetu počas iného backend fixture gate.

1. Z `backend/` pripravte fixture classpath:

```powershell
& 'C:\Program Files\Git\bin\sh.exe' mvnw -B -ntp test-compile dependency:build-classpath '-Dmdep.includeScope=test' '-Dmdep.outputFile=target/i23-device-classpath.txt'
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\Android'
$env:TAXIDO_D1_TECH='yes'
$env:TAXIDO_I23_CUSTOMER_FIXTURE='yes'
$fixtureClasspath='target/test-classes;target/classes;'+(Get-Content target/i23-device-classpath.txt -Raw).Trim()
java -Xmx512m -cp $fixtureClasspath eu.taxido.backend.AndroidCustomerDeviceFixture
```

2. Po `ISOLATED_I23_CUSTOMER_FIXTURE_READY`, z koreňa checkoutu s tým istým toolchainom:

```powershell
.\mobile\customer-android\scripts\Run-CustomerDeviceGate.ps1 -FixtureFile .\.cache\i23\customer\device-fixture.json
```

Fixture používa disposable PostgreSQL17.11, Flyway V1–V26, runtime taxido_app, Mailpit1.32.0
a skutočný Spring. Zdieľa iba existujúcu test infra D1; jej provider endpointy sú lokálne stubs.
Primárny customer účet registruje výhradne Android UI. Druhý účet vzniká cez skutočné register/verify HTTP.
Customer profil vzniká/mení sa výhradne cez Android HTTP. SQL kontroluje iba invarianty.
Test-only autorizovaný control endpoint na18141 číta skutočný doručený Mailpit kód a SQL výsledky;
neexistuje v produkčnom backend/APK. Synthetic secrets sa prenášajú do test APK privátnym stdin.

3. Ukončite iba vlastnú fixture autorizovaným test `/shutdown` na loopback18141 alebo Ctrl+C
v jej termináli, nechajte prebehnúť cleanup jej kontajnerov. Nikdy Docker prune.
Odstráňte iba jej ignorovaný manifest/logy podľa lokálnej retencie. Vymažte dáta test Customer APK,
ukončite iba emulátor spustený pre test a zrušte iba vlastný `subst` alias.

Výsledky/skutočné limity: [I23 evidencia](android-customer-evidence/README.md).
Unit HTTP fake nenahrádza Spring gate; Mailpit nie je živé SMTP. Emulator nie je fyzický/OEM dôkaz.
I24 pridá mapy, adresy, trasu a server quote; I25 booking/históriu. D2B zostáva BLOCKED.
