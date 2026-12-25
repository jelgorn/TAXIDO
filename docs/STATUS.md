# Stav a overenie TAXIDO

Aktuálne overenie, otvorené problémy a release gates. Historické behy sú v Git histórii.
Pri zmene stavu uprav príslušný riadok; neprilepuj denník behov.

## Posledné overenie

| Rozsah | Výsledok |
|---|---|
| `main` po PR #145 (`b848d458`), GitHub CI: infra/policy, backend `verify` (Java 21), web (Node 24), Customer a Driver Android verify | PASS |
| Emulátorové brány Driver `i21`, `i22` (kód `e55ed923`) | PASS; `i22` raz zlyhal (`restored_identity`, Compose timeout), príčina neznáma |
| Customer device sada na emulátore (rovnaká kampaň) | 171 testov, 28 FAIL: 17 bez pripravenej fixture, 11 rovnako aj bez zmien výkonu |
| Párové syntetické E2E Customer + Driver (`--detail`, dve jazdy po sebe) | PASS so syntetickým Google/GoPay; nie živé |

Živé Google, GoPay Sandbox platba, fyzické zariadenia, staging a produkcia nie sú týmito výsledkami overené.

## Release gates

| Gate | Stav | Podmienka uzavretia |
|---|---|---|
| Vizuálne schválenie oboch aplikácií a webu | PENDING | Výslovný súhlas vlastníka pre konkrétny stav |
| Živé Google Routes/Matrix/Maps/Places/Navigation | NEOVERENÉ pre aktuálny kód | Vlastné kľúče, billing, schválený účel; [EEA analýza](architecture/google-places-eea-compliance.md) |
| GoPay Sandbox (autorizácia, capture) a produkčné platby | NEOVERENÉ / OFF | Schválený merchant, limity a individuálny súhlas; [runbook](operations/gopay-sandbox.md) |
| Finančné vysporiadanie incidentov (ukončená rozbehnutá jazda, platba `REVIEW`) | OTVORENÉ; incident na produkčnej platbe blokovaný | Schválená politika capture/uvoľnenia/refundácie a jej vykonanie |
| Fyzické zariadenia (GPS, FGS, navigácia, FCM, Doze/OEM), TalkBack | OTVORENÉ | Skúška na reálnych telefónoch |
| Staging / hosted demo | NEOVERENÉ | [Staging deployment](operations/staging-deployment.md), [provider-off kandidát](operations/sandbox-candidate.md) |
| Release readiness, signing, distribúcia, právne a platobné schválenia | NO-GO | Všetky gates vyššie a [pilotné brány](product/pilot-gates.md) |
| KMP / iOS | ON HOLD | Nové produktové rozhodnutie po Android gates |

## Otvorené problémy

**Súkromie a história jázd (rozhodnutie vlastníka, odložené).** História vodiča pri skutočných objednávkach
často neukazuje miesto nástupu a cieľa. Server ukladá ulicu len z textu napísaného človekom
(`source=MANUAL`, `booking_stop.approximate_place`, V70). Platí: pred prijatím ponuky iba oblasti; počas
jazdy presné adresy; po skončení najviac ulica bez čísla, mestská časť alebo obec z povoleného zdroja,
inak sa riadok skryje; žiadne ďalšie platené volania Google len kvôli histórii. Treba určiť povolený zdroj
názvov, či smie byť vstupom bod vybraný na mape Google, a GDPR základ a lehoty vrátane už uložených dát.
Neoverená je aj licencia textu zo systémového geokodéra pri mape Google počas aktívnej jazdy.

**Android (P1):** plynulosť prepínania sekcií nad 17 ms na snímku; živé overenie navigácie, straty GPS a
internetu vodiča a tém; proces prebudený na pozadí rotuje refresh token a pri zabití počas rotácie sa
používateľ musí prihlásiť znova (rozhodnutie vlastníka).

**Android (P2):** pri STORAGE chybe projekcia prepíše chybu; sledovanie polohy sa po reštarte Driver
aplikácie počas jazdy samo neobnoví; TalkBack, haptika, veľké písmo a GPS vonku iba manuálne.
Google Play môže pre trvalú polohu vyžadovať prominentné zverejnenie (po odstránení úvodného dialógu).

**Backend (P2):** N+1 v histórii vodiča, denné súčty zárobkov po jednom dopyte, čítanie polohy bez spomaľovania.

**Testy a nástroje:** legacy párový scenár `--tracking` (DEMO03) padá pri prijatí jazdy; občasné
`Activity never becomes DESTROYED` v UI testoch a teardown testu obnovy hesla nie sú izolované;
párové `--recovery` a `--series` s Customer neboli po zmene toku zopakované; `backend/demo/Run-D1.ps1`
odkazuje na neexistujúcu web Playwright D1 konfiguráciu.

**Web a závislosti:** web vyžaduje Node ≥ 24.15; npm audit treba znova triážovať; repozitár nemá OpenAPI
producenta ani CI kontrolu dokumentácie.

**Data governance:** okrem sedemdňovej retencie neúspešných legacy DEMO intentov (schválené, predvolene OFF)
čakajú na rozhodnutie vlastníka: rozsah reálnych dát pre demo, lehoty technických dát, história jázd
(kontakt/trasa), ukladanie Google výsledkov, zrušenie účtu, dĺžka idempotentného replayu, staré fotografie
vodiča, účtovné jadro, opakované GoPay overenia, obsah auditov, čistenie na zariadení a u FCM a lehota
záloh. Do rozhodnutia sa nič nemaže nad rámec implementovaných čistení.
