# D1 — integrovaná pripravenosť

Audit a nové behy 28. 10. 2026, východiskový `dev`/`origin/dev`
`470a087a757629ba083c73c2cbdffadfe0785a01`. Autoritatívne aktuálne výsledky sú v
[gate-results.json](d1-evidence/gate-results.json); [runbook](d1-integrated-demo.md),
[fault matica a vývojové chyby](d1-evidence/README.md), [pilotný checklist](d1-pilot-gates.md).

## Tri oddelené rozhodnutia

| Gate | Rozhodnutie | Dôvod |
|---|---|---|
| D1-TECH | **GO / PASS** | Finálny launcher od čistej DB: dve UI, AD03/outbox/I22/MN01 a SQL invarianty PASS; všetky požadované lokálne regresie prešli |
| D1-LIVE | NO-GO / BLOCKED, nie FAIL za chýbajúci opt-in | Žiadne schválené staging Google/Firebase credentials ani fyzický/OEM dôkaz |
| COMMERCIAL PILOT | NO-GO | Chýba samostatné bezpečnostné, právne, prevádzkové a distribučné schválenie |

## A–F: architektúra, klienti a integrácia

**A. Architektúra.** Existujúci modulárny Spring monolit je autoritou ceny, oprávnení, ponuky,
rezervácie, časov a completion. React používa cookie/CSRF, Android mobile bearer. PostgreSQL17.11,
Flyway V1–V26 a taxido_app sú skutočné. Samostatný migration principal a existujúci first-ADMIN bootstrap;
HTTP onboarding/Fleet/assignment/tarifa. Bez produkčnej migrácie, endpointu, nového modulu či Customer APK.

**B. CUSTOMER web.** Nový Playwright test vykonáva register, Mailpit verification, login, profil,
pickup/VIA/dropoff, EUR quote, vedomé CASH potvrdenie, Moje jazdy SEARCHING/refresh,
COMPLETED detail pôvodného bookingId, logout/relogin a históriu. Bez fixture-only customer business krokov.
Šírka 390 px prechádza bez horizontálneho overflow; široká regresia pokrýva existujúce responsive/a11y prípady.

UX: cena aj hotovosť sú pred objednaním, SEARCHING opisuje čakanie na vodiča a negarantuje dostupnosť.
Chyby majú retry/overenie existujúcich formulárov. D1-TECH používa vedomý manuálny editor súradníc;
nepreukazuje slovenské live Places coverage ani navigáciu podľa reálnej adresy. Customer assignment je
existujúca obmedzená API projekcia; zákaznícky live tracking sa nepridáva. Pri okamžitom odchode z detailu
sa môže ukázať konzervatívny „neoverený zámer“ aj pri už vytvorenej objednávke; detail ho overí, P2 backlog.
História sa po refreshi znova vyberá kartou História; data sa nestrácajú.

**C. DRIVER Android.** Skutočný UI login, APPROVED driver/vehicle/Fleet, ONLINE, vedomý MD02 START,
platformový GPS receipt, notification tap/fresh GET, explicitný ACCEPT a I22 lifecycle. NOT_CONFIGURED
Navigation neblokuje jazdu. Fake provider je injektovaný iba v test APK. Aktívna jazda zastaví dispatch GPS;
COMPLETE ho sám nespúšťa. UI odlišuje ONLINE, službu a potvrdenú polohu; STOP je dostupný, push nie je garancia.
ARRIVE/START/COMPLETE vyžadujú vlastné potvrdenia a nejasný command result má pôvodný pending intent.
Bez preukázaného produkčného P0/P1 UX blockeru sa nevykonal redizajn.

**D. AD03/MD01/MD02/MN01.** Reálny scheduler, sekvenčné SYSTEM ponuky a ETA budget; atomický durable
outbox a skutočný lokálny FCM HTTP kontrakt; platformový emulator GPS/FGS; bezpečný plán PICKUP→VIA→DROPOFF.
Navigation arrival neposiela ARRIVE/COMPLETE. Lokálny push/fake guidance nie sú live provider PASS.

**E. Hlavné D1 E2E.** Dve súčasné UI nad jednou DB. Read-only SQL: jediný booking/accepted offer,
SYSTEM bez ADMIN, jedna ACTIVE pri prijatí, jediná RELEASED a audit po COMPLETE, nemenný quote,
lifecycle integrity/timestamps a naviazané outbox delivery. Žiadne priame evaluate() ani ručný offer.
Samostatný scheduler test A decline→B accept overuje rozdielne ETA, neobnovený pár A a customer assignment.

**F. Recovery/fault.** Aktuálne vykonané výsledky aj ich hranice uvádza [matica](d1-evidence/README.md).
Pôvodné I21/I22/MD01/MD02 Full harnessy sa používajú bez oslabenia assertions. Neoverené fyzické/OEM,
15–60 min a provider scénare sa nevydávajú za emulátorové PASS.

## G. Android distribúcia a veľkosť

| Artifact | Aktuálne bajty | Stav |
|---|---:|---|
| Universal debug APK | 70 969 971 | Skutočná app, lokálne provider keys prázdne |
| Universal release APK | 64 982 402 | Unsigned; nie store-ready |
| Release AAB | 38 905 291 | Unsigned bundle; nie Play download-size meranie |

Rovnaký release APK aj AAB sa znovu zostavili cez `--rerun-tasks` s identickými SHA256:
APK `737c527cf72f2522dbceae61747c62189b9460a14a748660c7bf34f541f6df80`,
AAB `644ff492fb3b9b811d31e55da56d4f6eaac9f2f44711ed351793fa0c3dce39f5`.
Ide o lokálnu byte reprodukciu v tomto pripnutom toolchaine, nie nezávislú CI/store reprodukciu.
Veľkosť APK pred/po D1 je rovnaká; optimalizácia produkčného buildu sa nemenila. Historický prírastok MN01
56 550 013 B sa len cituje z [MN01](android-navigation-evidence/README.md), nie ako nový D1 pre-SDK build.

Dependency tree potvrdil Navigation8.0.0, bez nového provider SDK. Native `libgmm-jni.so` je v arm64-v8a,
armeabi-v7a, x86 a x86_64; spolu s dvoma menšími AndroidX/datastore knižnicami majú ABI adresáre
10 232 528 / 6 617 748 / 12 750 496 / 10 813 072 B. Universal APK obsahuje všetky štyri ABI.
Zostavený AAB umožňuje následné device-specific doručenie; nebolo však vykonané Play/internal-track meranie.
[ABI splits](https://developer.android.com/build/configure-apk-splits) sú možnosť pre kontrolovanú
distribúciu APK, nie dôvod zahodiť podporovanú ABI.

`isMinifyEnabled=false`, resource shrinking nie je nakonfigurovaný. AAR obsahuje vlastný `proguard.txt`
s JNI/callback/reflection pravidlami; neodstraňovať ho ani licencie. R8 je samostatný release gate s natívnym
SDK smoke; [aktuálne Android odporúčanie](https://developer.android.com/topic/performance/app-optimization/enable-app-optimization)
nenahrádza overenie konkrétneho Google adaptéra. Bez schváleného live smoke sa riskantné keep/shrink zmeny nerobili.
LICENSE/NOTICE v debug/release/AAB sú byte-identické so zdrojovými AAR prílohami, Google Navigator prítomný,
test fake/D1 triedy neprítomné. minSdk26/target+compile37, desugaring2.1.5 a pôvodný wrapper/lockfiles ostávajú.
Verzia zostáva 0.1.0/code1. Release signing, version bump, Play App Signing a distribučný certifikát chýbajú.

## H–I. Security/privacy a regresie

Izolované syntetické účty; žiadny Booking/Offer/Reservation/GPS SQL seed, žiadny produkčný Google/Firebase
request. Testové fixtures sú mimo produkčného JAR/APK, API/SMTP/DB/provider aj Ryuk porty D1 sú loopback.
Kontrolný server má náhodný bearer key a je iba v test classpath. Fixture JVM má infra credentials v pamäti;
toto nie je procesná izolácia pred kompromitáciou test JVM. Production credential deployment je samostatný gate.

Raw manifests/logy sú ignorované a nesmú sa publikovať. Publikovaná evidencia obsahuje iba agregáty,
statusy a artifact hashes. Web trace/video/screenshot sú vypnuté; Android log scan a secret-signature kontrola
menených súborov dopĺňajú role/ownership/CSRF/session regresie. Limitovaný scan nie je plný bezpečnostný audit.
Historické obrázky regenerované browser testami sa obnovia byte-for-byte; historické evidencia sa nemení.

Aktuálne počty PASS/FAIL/ERROR/SKIP, timestamps a vývojové neúspechy sú výlučne v
[gate-results.json](d1-evidence/gate-results.json). Výsledok z predošlého commitu sa nepovažuje za tento beh.
Finálny backend verify: **1 911/1 911**, 62 čerstvých XML, bez failures/errors/skips; JAR obsahuje V1–V26
a žiadnu testovú fixture. Web unit/browser **560/314**, Android JVM/UI **139/20**, hlavný cross-client **1**;
I21/I22/MD01/MD02 Full **14/8/3/6**, všetko PASS bez failures/errors/skips. Celý [prehľad](d1-evidence/README.md).

## J–M. Gate blocker backlog

Závažnosť je vo vzťahu k uvedenému gate; chýbajúca live konfigurácia nie je produkčná implementačná chyba.
Žiadny P2 bod neoprávňuje rozšíriť D1 o nový business modul.
Pre izolovaný D1-TECH nezostal otvorený P0/P1 blocker; nasledujúce blokery patria k uvedeným ďalším gates.

| ID | Závažnosť / oblasť | Dôkaz | Konkrétny ďalší krok | Owner | Gate |
|---|---|---|---|---|---|
| D1-L01 | P1 Routes/Matrix | D1 používa iba lokálne endpointy a syntetickú coverage | Schváliť staging projekt, billing/kvóty, restricted server credentials; vykonať slovenské route/ETA smoke | unassigned | D1-LIVE |
| D1-L02 | P1 Navigation | Prázdne keys; NOT_CONFIGURED + fake, Google calls=0 | Staging Android key/package/SHA-1, Terms/init/route/guidance a billing usage | unassigned | D1-LIVE |
| D1-L03 | P1 FCM | Lokálny HTTP stub a handler injection; bez ADC/device delivery | Firebase projekt/app/ADC; pozorovať fyzické doručenie, tap, expired/no-delivery | unassigned | D1-LIVE |
| D1-L04 | P1 Android/OEM | Pripojený iba API37 emulator | Schválený fyzický telefón; vykonať 60-min protokol vrátane GPS/lock/audio/Doze/battery/thermal | unassigned | D1-LIVE, PILOT |
| D1-L05 | P1 staging transport | Lokálne HTTP a Mailpit, bez staging delivery | TLS/cookie/proxy a SMTP smoke; provider outage postup | unassigned | D1-LIVE |
| D1-P01 | P0 distribúcia | Unsigned APK/AAB, version0.1.0/code1 | Signing/key custody/versioning, Play App Signing, internal track a release smoke | unassigned | PILOT |
| D1-P02 | P0 privacy/security | Chýbajú samostatné schválenia a Play deklarácie | Security review, privacy/Data Safety/location-purpose/FGS/retention a store policy sign-off | unassigned | PILOT |
| D1-P03 | P0 business/legal/CASH | Iba syntetická tarifa/CASH bez PAID/dokladov | Overiť spôsobilosť prevádzky/vodičov/vozidiel, reálne tarify, cash/doklady/rekonciliácia | unassigned | PILOT |
| D1-P04 | P1 prevádzka | Krátke disposable demo, bez produkčného SLO/restore | Backup/restore/RPO/RTO, monitoring, on-call/support/incident plán a schválený soak | unassigned | PILOT |
| D1-B01 | P2 build | Universal APK 70,97 MB; minify/shrink vypnuté | Osobitný R8/ABI release experiment s Google JNI/callback smoke a porovnateľným meraním | unassigned | PILOT distribúcia |
| D1-B02 | P2 customer UX | Technické demo používa manuálne súradnice | Live Maps/Places/adresy/coverage a reálne používateľské overenie | unassigned | D1-LIVE UX |
| D1-B03 | P2 customer recovery UX | Pri okamžitom odchode môže zoznam ukázať „neoverený zámer“ | Zmerať/reprodukovať prechod a spresniť text v existujúcom dizajne | unassigned | UX backlog |
| D1-B04 | P2 navigačné TCO | Fake 2 route requests/3 destinations; žiadny produkčný objem | Doplniť billing/quality vstupy do Issue #14 po live pilote | unassigned | Pred škálovaním |

## N. Git a odpovede

Dodatok D2 28. 10. 2026: [staging príprava](d2-staging-architecture.md),
[konkrétne live blockery](d2-live-validation.md) a [samostatná nová evidencia](d2-evidence/README.md).
Historické D1 výsledky vyššie zostávajú nezmenené. D2A dopĺňa offline config/preflight a rollout;
D1-L01 až L05 sa tým neuzatvárajú. Audit navyše identifikoval obmedzenie first-ADMIN provisioningu
na lokálne DB. Nová staging DB potrebuje schválený postup. D1-LIVE aj COMMERCIAL PILOT zostávajú NO-GO.

Bez novej vetvy/worktree/PR/Actions. Finálny commit a synchronizáciu `origin/dev` overí záverečný Git report;
evidencia sa viaže na tento obsah stromu, nie na samoodkazujúci commit hash vo vlastnom súbore.

**Dokážeme celý Customer web → automatické pridelenie → Driver Android → dokončenie → Customer história tok
predviesť ako jeden produkt?** **Áno pre D1-TECH.** Celý tok prešiel v jednom spustenom stacku cez reálny
React browser a Android emulátor, s automatickým SYSTEM dispatchom a databázovým dôkazom. Reprodukcia
je v Run-D1.ps1; lokálne testovacie providery a fake navigácia sú výslovne priznané.

**Čo chýba pre reálnych providerov a fyzický telefón?** Presne D1-L01 až L05: schválené staging Google
Routes/Matrix/Navigation a Firebase/app/ADC, restricted credentials/billing/kvóty, TLS/delivery a fyzický/OEM
protokol. Potom je stále potrebné osobitné komerčné schválenie D1-P01 až P04.
