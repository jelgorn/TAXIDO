# TAXIDO – pravidlá pre agentov

## Orientácia

- `backend/`: Java 21 / Spring Boot modulárny monolit; migrácie v `src/main/resources/db/migration/`.
- `web/`: Next.js zákaznícky web ([web/AGENTS.md](web/AGENTS.md) čítaj pred zmenou).
- `mobile/customer-android/`, `mobile/driver-android/`: nezávislé Kotlin/Compose projekty a APK.
- `ops/staging/`, `.github/`: nasadzovacie nástroje a CI. `contracts/`: zdieľané testovacie fixtures.
- Dokumentácia: [docs/README.md](docs/README.md); stav a gates [docs/STATUS.md](docs/STATUS.md).

## Hranice a kód

- Domény backendu nepoužívajú cudzie repozitáre; dodrž existujúce application hranice (`ModuleBoundaryTest`).
- Spring vlastní autentifikáciu, autorizáciu, ceny a lifecycle. Web ani APK nezavádzajú náhradný backend.
- Obe APK majú vlastné identity, session a Keystore úložiská. KMP/iOS sú ON HOLD.
- Existujúcu Flyway migráciu nikdy neprepisuj.
- Jeden vlastník GPS, foreground service a navigácie. SDK callback nesmie vymyslieť serverový prechod jazdy.
- Kód, validácia, security a migrácie určujú implementáciu; schválené rozhodnutia určujú zámer. Rozpor nahlás.

## Bezpečnostné invarianty

- Zachovaj rotáciu session, cookie/CSRF, bearer autorizáciu, ownership kontroly, Keystore hranice a PII ochranu.
- Zachovaj idempotenciu booking/payment, durable recovery, transakčné a auditné invarianty a oddelené
  migračné/runtime credentials.
- Tajomstvá, súkromné env hodnoty a surové citlivé diagnostiky nepatria do repozitára, logov ani artefaktov.
- Živé a platené služby (Google, GoPay, FCM, SMTP, deployment) len s výslovným povolením. Výsledky živých
  providerov a fyzických zariadení nevymýšľaj.

## Testy

```powershell
./test.ps1 -Suite All      # Backend | Web | Android | Load
```

- Backend: `mvnw.cmd -B -ntp verify` (Docker). Web: `npm run lint`, `typecheck`, `test`, `build`, `test:browser`.
- Android (v každom projekte): `gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`.
- Testy neodstraňuj, nepreskakuj, neoslabuj asercie a nepridávaj retry kvôli zelenému CI.
- Screenshoty sú predvolene vypnuté; vizuálne schválenie dáva iba používateľ.

## Git

- Pred prácou skontroluj vetvu, HEAD a dirty súbory; cudziu prácu zachovaj. Bez stash/reset/clean/force push
  bez výslovného súhlasu.
- Sekvenčné úlohy v hlavnom checkoute na krátkej vetve z `origin/main`; worktree len pri preukázateľnej potrebe.
- Commit a push iba s poverením; staguj iba súbory úlohy. [Postup](docs/development/workflow.md).

## Dokumentácia

- **Po tasku nevytváraj nový report ani evidence Markdown.** Uprav existujúci vlastnícky dokument, len keď sa
  zmenila funkcionalita, architektúra alebo prevádzkový postup ([pravidlá](docs/GOVERNANCE.md)).
- Na konci uveď stručne výsledok, dopad na dokumentáciu (alebo `NONE` s dôvodom), vykonané kontroly s
  revíziou, neoverené gates a riziká.
