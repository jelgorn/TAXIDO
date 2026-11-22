# D2 — sanitizovaná evidencia staging prípravy

28. 10. 2026, `dev`, základ `0133c3b9f3bb9c84273c1fb446f454effc8dafdf`.
Pred prácou čistý strom; lokálny HEAD bol `f2b1cc1`, fetch potvrdil vzdialený požadovaný základ a čistý
checkout sa posunul cez `git merge --ff-only origin/dev`. Bez branch/worktree/PR, Actions, reset alebo force.
Finálne SHA/synchronizácia patria do záverečného Git reportu; súbor sa neodkazuje na vlastný commit hash.

**D2A: pripravené na owner konfiguráciu, offline dôkazy nižšie. D2B / D2-LIVE: BLOCKED.**
Nejde o nasadený staging ani provider PASS. D1-TECH/D1-LIVE/COMMERCIAL PILOT zostávajú oddelené.
[Architektúra/deployment](../d2-staging-architecture.md), [config/IAM](../d2-provider-configuration.md),
[live postup a blockery](../d2-live-validation.md), [cost controls](../d2-cost-controls.md),
[ledger](cost-ledger.csv). Presné konečné počty a integrity sú v `gate-results.json`.

## Čo je nový dôkaz

| Gate | Výsledok / hranica |
|---|---|
| Python preflight tests, Windows3.12 | PASS, 21; malformed/missing config, secret redaction, default-off, variant separation, DB read-only subprocess, odmietnutie rovnakých key bytes |
| Tie isté Python tests v Linux3.12 | PASS, 21, Docker bez siete; nie reálne serverové secrets/ACL |
| Kompletný syntetický offline config + reálny zabalený JAR | VALID_OFFLINE, 30 kontrol; provider calls0; D2B zámerne BLOCKED |
| Prázdne staging príklady | Očakávaný BLOCKED/exit2; bez secrets/CA/config/HTTPS endpointu sa deployment neschváli |
| Spring canonical env binding/@Value | PASS, 2 nové testy proti skutočnému Spring binderu |
| Lokálny PostgreSQL17.11 TLS `verify-full` | PASS, čistá disposable DB, V1–V26 migrate/validate, reálny runtime grant SQL a odmietnutie neočakávaného CREATE práva |
| nginx template `nginx -t` | PASS, nginx1.28-alpine so syntetickým certifikátom, bez siete/publikovaných portov; nie staging TLS PASS |
| Backend verify | Prvý plný1911 PASS; opakovaný plný1903/0 failures/1 infra error/0 skips; focused recovery13 PASS. Finálne kombinované XML1913/0/0/0 v63 sadách; nie jediný úspešný full1913 beh |
| Web typecheck/lint/560 tests/build | PASS, žiadna zmena web produktu |
| Android debug/release/test APK/lint/JVM | PASS; 139 JVM, lint0 errors/2 pôvodné warnings, release unsigned |
| API37 MN01UiDeviceSuite | PASS, 20; krátky izolovaný emulator UI/security gate |
| D1 cross-client od čistej DB | PASS, 1; React + Android + Spring + PostgreSQL, skutočný scheduler/outbox/GPS/I22; lokálny FCM a fake Navigation |
| Google Routes/Matrix/Navigation/Firebase | BLOCKED, live calls0; žiadna acceptance ani device observation |
| Externé HTTPS/SMTP/DB/IAM/restore/billing export | BLOCKED/UNVERIFIED, chýba schválený hosting/účty/konfigurácia |
| Fyzický/OEM60 min a Navigation locked-screen audio | NEOVERENÉ; emulator nie je fyzický gate |

## Reprodukcia bez živých credentials

Z koreňa checkoutu:

```text
python -B -m unittest discover -s ops/staging -p "test_*.py" -v
python -B ops/staging/preflight.py --env-file ops/staging/backend.env.example --android-properties ops/staging/android.properties.example
```

Druhý príkaz musí skončiť2/BLOCKED. Ukážkové prázdne credentials sa nikdy nezamieňajú za konfiguráciu.
Pre pozitívny parser test používajú unit fixtures iba syntetické hodnoty, nie Firebase/Google projekty.

Lokálna SQL integrácia, Windows/PowerShell7, Java21/Docker Linux/Maven dependencies a OpenSSL:

```powershell
& .\ops\staging\Run-LocalDbGate.ps1 -OpenSsl 'C:\Program Files\Git\usr\bin\openssl.exe'
```

Runner vytvorí vlastný náhodný PostgreSQL kontajner, loopback port a krátkodobý self-signed test cert.
Použije pôvodný bootstrap/Flyway V1–V26, runtime SQL sa vykoná cez skutočný JDBC s TLS/hostname/CA
overením. Dočasný grant CREATE v prázdnej DB musí SQL odmietnuť, po REVOKE musí opäť prejsť.
Nepridáva business data ani provider stub. Nakoniec odstráni iba presne vlastnený kontajner/anonymous
volume; žiadny globálny prune alebo zmena iných DB. Privátne syntetické credentials zostávajú v ignorovanej
`.cache/d2/local-db-*`; vyčistiť po lokálnej retencii, nikdy ich nepublikovať.

Backend: `sh mvnw -B -ntp verify` a focused `-Dtest=StagingConfigurationContractTest test` z backend.
Na Windows krátky `-Djdk.net.unixdomain.tmpdir=C:\Android`, `TAXIDO_D1_TECH=yes` iba pre test-only
loopback Testcontainers SPI. Žiadne cloud/provider credentials v testovacom procese.
Web: Node24.22.1, `npm run typecheck`, `lint`, `test`, `build`.
Android: pôvodný wrapper, Gradle user home `C:\Android\Gradle\user-home`, SDK37/build-tools36,
assembleDebug/assembleRelease/assembleDebugAndroidTest/lintDebug/testDebugUnitTest `--rerun-tasks`;
connectedDebugAndroidTest s `eu.taxido.mobile.MN01UiDeviceSuite` na vlastnom API37 emulátore.
D1: pôvodný `backend/demo/Run-D1.ps1 -Serial emulator-5554`, čistý shell, prázdne provider keys a presný
loopback debug URL. Pôvodné lokálne properties boli zálohované a po teste obnovené byte-for-byte.

Raw logy/config/manifests/classpath/logcat sú iba v ignorovaných `.cache/d2` a `.cache/d1`, nie v evidencii.
Publikujeme iba počty/statusy/hash bez GPS, kontaktov, account/booking UUID, FID, cookies alebo secrets.
Historické D1/MD01/MD02/MN01 evidence ani migrácie sa neprepisujú.

## Vývojové neúspechy a hranice

Prvý Android pokus skončil na dokumentovanej JDK loopback temp chybe. Po nastavení krátkeho temp
adresára JVM test runner nevedel načítať triedy z Unicode cesty checkoutu. Nový voľný ASCII `T:` alias
ukazujúci na tento checkout problém odstránil; cudzí `U:` zostal nedotknutý. Nasledoval úplný vynútený
PASS build/JVM, nie skip alebo potlačenie security assertions.

Prvý nový Spring contract test nesprávne vytvoril iba StandardEnvironment bez Boot property-source
adaptácie; binder nevidel canonical env názvy. Test bol opravený použitím skutočného systemEnvironment
source a `ConfigurationPropertySources.attach`, následne oba testy prešli. Produkčný binding sa nemenil.

Prvé dva nové lokálne DB gate pokusy správne odmietli príliš prísnu novú SQL kontrolu: pôvodné V2–V4,
V21 a V24 povoľujú Identity/GPS cleanup DELETE. SQL sa zosúladilo s **presnou existujúcou allowlist**;
neudeľovali ani neodoberali sa runtime práva v migráciách. Finálny TLS/grants gate potom prešiel aj
negatívnym CREATE privilege scenárom. Toto sú opravy nových ops kontrol, nie provider/runtime regresie.

Opakovaná UI sada po D1 našla už povolené location permissions, hoci jej prvý test výslovne vyžaduje
čistú inštaláciu. Po inštalácii/pm clear na vlastnom emulátore prešla celá sada20/20; žiadny assertion
nebol preskočený. Lokálne properties sa nakoniec obnovili a vlastný emulator sa ukončil.

Druhý plný backend verify mal1903 spustených položiek, 0 failures/1 error/0 skips: pri štarte
`GeographicDriverDiscoveryIntegrationTest` Docker nevrátil publikovaný port v pôvodnom časovom limite
Testcontainers. Telo tejto sady sa nespustilo. Prvý plný1911 verify bol PASS a produkčný backend sa
nemenil; nová Spring config sada má dva ďalšie testy. Chybu druhého full runu evidujeme samostatne
a dotknutá sada sa overila znova spolu s novým Spring contract testom: **13 PASS/0 failures/errors/skips**,
`verify` BUILD SUCCESS. Finálny súčet63 XML je1913/0/0/0 naprieč opakovaným full a focused recovery;
neoznačujeme ho za jeden úspešný plný1913 beh. Timeouty ani security assertions sa nemenili.

Žiadny test neoveril Google billing/reálny Navigator, FCM device delivery, SMTP deliverability,
schválený staging hostname/CA, cloud IAM, fyzický60-min/OEM alebo restore SLA. Každý zostáva BLOCKED
alebo NEOVERENÉ s konkrétnym owner krokom v live runbooku. Issue#14 ostáva otvorené.
