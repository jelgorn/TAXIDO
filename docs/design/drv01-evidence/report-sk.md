> **Finálny Git checkpoint:** I22 zostáva OPEN / INCONCLUSIVE. Pôvodný výsledok 6 PASS / 1 FAIL je zachovaný; následná diagnostika 35/35 PASS a 10/10 gest nie je dôkaz opravy. Bez potvrdenej produkčnej chyby a bez implementovanej opravy. [Release gate a issue #16](i22-touch-checkpoint.md).

# DRV-01 — záverečný technický prehľad

## A. Git baseline

Čistý `dev`, HEAD aj `origin/dev` po fetch: `893f74c3f188f442d30d28663bb3563eb125fb0b`.
Bez novej vetvy, worktree, PR, Actions alebo resetu. Pôvodných 140 Driver JVM testov prešlo pred implementáciou.
Windows build používa ASCII alias toho istého checkoutu, nie druhý pracovný strom.

## B. Skutočné 03N/04C referencie

Prečítané 03N/04B2/04C/04C3 špecifikácie. Otvorené reálne 03N offer, štyri 04B.2 C2 Driver dark a 04C Driver PNG.
[Pôvod a hashe](reference-provenance.json), [porovnanie](../drv01-reference-comparison.md).
Presné schválené Login/OFFLINE Home PNG chýbajú; kompozícia nemá vizuálny sign-off.

## C. Nový Driver shell

Pôvodná hlavná scrollovacia Activity nahradená samostatným `DriverAppShell` a typovanými destináciami.
Home, ponuky, aktívna jazda, profil, vozidlo, prevádzkové detaily a recovery sú dostupné z Menu.
Scroll pozícia patrí destinácii; Back nemení business stav. Pôvodný epoch-keyed ViewModelStore a owner zostali zachované.

## D. Nový Login

DS-01/C2/Lato, TAXIDO text, vodičský nadpis, označené polia, show/hide, IME, validácia, loading a chyby.
Heslo je iba v pamäti a pred submitom sa zmaže. Overenie ide pôvodným Identity API; CUSTOMER-only účet nemá workspace.

## E. Driver Home

Priorita: bezpečnostný blocker → pending → aktívna jazda → čerstvá akčná ponuka → ONLINE/OFFLINE → nepripravený profil.
Aktívna jazda má CTA aj pri pending commande. Home neukazuje account UUID ani e-mail ako hlavný obsah.
Pripravenosť a vozidlo sú serverové údaje, bez falošných mien, príjmov alebo ETA.

## F. ONLINE/OFFLINE

Existujúci ViewModel/DriverCommands a presence PATCH. Bez optimistického úspechu; fresh/busy/approval/pending guard,
GET reconciliation a jediný command mutex. Nový JVM gate overuje jeden PATCH pri opakovaných vstupoch.

## G. GPS/FGS

Presence, lokálny súhlas, Android permission, skutočný DriverShift a serverová freshness sú samostatné riadky.
FGS má explicitný vysvetľujúci súhlas; permission prompt ju sám nespustí. Pôvodný jeden PUT owner, throttle,
session/permission fencing, START_NOT_STICKY a stop po ACCEPT sa nemenia. Aktívna jazda nepovoľuje dispatch GPS.

## H. Navigation SDK map feasibility

Home používa pravdivý `MAP_NOT_CONFIGURED`/`MAP_UNAVAILABLE` fallback. Samostatná Maps SDK dependency nevznikla.
Navigation SDK 8.0.0 zostáva jediným mapovým SDK v Driver APK. Dokumentačná feasibility map-only režimu je overená;
render/lifecycle/Terms/attribution/billing PoC zostáva otvorený. Žiadne nové live Google volania.

## I. FCM/tap

Pôvodná registrácia, PendingIntent, identity/epoch revalidácia a offerId korelácia zostávajú.
Nový shell otvorí OFFERS; pending/busy tap odloží a znovu skontroluje aj po asynchrónnom auth overení.
Serverový `actionable` a pôvodné explicitné potvrdenie zostávajú podmienkou ACCEPT.

## J. Pending recovery a aktívna jazda

Pôvodný I22 algoritmus nezmenený. [Focused prepare/recovery](i22-focused-recovery-results.json) a
[skutočný process/permission death](i22-focused-process-death-results.json) prešli: COMPLETE UNKNOWN ostáva neistý,
ciphertext sa nemení, bootstrap neposiela mutáciu, explicitný replay A zachová B a B má explicitný lifecycle.

## K. Security

AuthRepository, refresh rotation, Keystore, encrypted command formát, FLAG_SECURE a backup pravidlá nezmenené.
DRIVER role gate, epoch izolácia, logout unknown a storage blocker sú zachované. Log/PII gate prešiel.

## L. DS-01/accessibility

Nové screeny používajú TaxidoDesignTheme/Button/Surface/Type a existujúce C2/Lato tokeny.
**AUTOMATED_ACCESSIBILITY_PASS** platí pre zaznamenané semantics/48dp/focus/scroll/Back/font/viewport gates.
Fyzický TalkBack, Switch Access a OEM: **PHYSICAL_OEM_NOT_RUN**. **VISUAL_APPROVAL_PENDING**.

## M. JVM/device testy

[153 JVM](jvm-results.json), pôvodných 140 + 13 nových, bez failures/errors/skips.
[36 API37 UI/native/security vykonaní](device-results.json), 360/384dp/landscape, light/dark a zaznamenaný font200 scope.
Debug/release/test APK a lint PASS, 0 chýb/3 pôvodné warnings. Ďalších 7 I22 prepare + 1 focused recovery PASS.
**Pôvodný rozšírený I22 contact scenár NIE JE PASS:** [dôkaz precondition](i22-extended-results.json).
Žiada GPS pri aktívnej jazde, čo správne blokuje už baseline MD02 guard. Používateľ opravu test-only HTTP poradia povolil a tá bola vykonaná so zachovaním assertions a autorizovaného lifecycle.
Nový rerun zlyhal už v prepare kroku: diagnostická kópia DriverShift.ui hlásila OFFERS; nejde o autoritatívny odpočet Compose destinácie. Produkčná oprava sa podľa pokynu nevykonala.

## N. Cross-app regresia

Nový I25-C ACCEPT-winner beh prešiel: dva skutočné APK, Spring/PostgreSQL, MD02 GPS, AD03 SYSTEM offer,
lokálny FCM kontrakt a skutočný notifikačný tap, ACCEPT/ARRIVE/START/COMPLETE, všetky Customer statusy,
história po process death a SQL dôkaz uvoľnených rezervácií. Druhý [CANCEL-winner beh](i25-c-cancel-winner-server-results.json)
tiež prešiel na finálnom APK a overuje opakované Home↔aktívna jazda prechody po ACCEPT. Prvý neúspešný CANCEL pokus
odhalil prezentačnú callback kontrolu starého busy stavu; oprava číta aktuálny ViewModel a následný celý beh prešiel.
Živé Google/Firebase doručovanie, full Maven/web a plný D2A infra rerun sa týmto nevyhlasujú za PASS.

## O. Screenshoty a vizuálne porovnanie

[132 PNG a SHA-256](screenshots.json): login, OFFLINE/ONLINE, GPS, neschválený profil, chýbajúce vozidlo,
ponuka, aktívna jazda, pending, logout unknown a mapový fallback; obe témy a zaznamenané font/viewport kombinácie.
Skutočné referencie aj reprezentatívne rendery boli otvorené. **VISUAL_REFERENCE_REVIEWED**, finálne schválenie PENDING.

## P. DRV-02

Kompletná prestavba Offer List/Detail, accept/decline, Active Ride, lifecycle potvrdení, Navigation a pending recovery
prezentácie zostáva na DRV-02. Terajší wrapper ich označuje a zachováva funkčný prístup. KMP/iOS nevzniklo.
D2B/D2-LIVE a live provider gates zostávajú BLOCKED.

## Q. Git a dodanie

Používateľ 2026-10-30 schválil Git checkpoint s otvoreným rizikom. Implementácia je dodaná na dev; presné SHA a vzdialený stav určuje Git história. I22 sa nepovažuje za vyriešené. Podmienky opätovného otvorenia a predprodukčné kontroly sú v [I22 zázname](i22-touch-checkpoint.md). Úplný TECHNICAL_PASS ani VISUAL_PASS sa nevyhlasuje.

## Explicitné odpovede

1. Áno, pôvodný shell/Login/Home boli nahradené.
2. Áno, nové UI používa DS-01/C2/Lato.
3. Áno, ONLINE/FGS/GPS zostali oddelené; ich business a bezpečnostní owneri sa nemenili.
4. Áno, nový shell otvára ponuku aj aktívnu jazdu; nový skutočný I25-C tok to overil.
5. Home je pravdivý fallback; map-only Navigation SDK viewport ešte nie je zapnutý.
6. Druhá Maps SDK dependency nevznikla.
7. JVM/36 device/focused I22 a nový I25-C prešli v uvedenom rozsahu; rozšírený contact gate ostáva otvorený.
8. Áno, DRV-02 ešte čaká na kompletnú prestavbu.
9. Áno, vizuálny sign-off aj live provider gates zostávajú pravdivo otvorené.
