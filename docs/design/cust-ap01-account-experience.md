# CUST-AP01 — autentifikácia zákazníka

29. 10. 2026, priamo na `dev`, baseline `b7a45fc62d9aed0cf23981804dae139cca85cca2`.
Nová kompozícia nahrádza celé pôvodné Account/Verification UI. [Aktuálna evidencia](cust-ap01-evidence/README.md)
oddeľuje technické gates od **VISUAL_APPROVAL_PENDING**. I25 TODO, D2B/D2-LIVE BLOCKED, KMP/iOS ON HOLD.

## Staré → nové

| Pôvodný obsah v LegacyPresentation | Nový obsah / cesta |
|---|---|
| Generický login a spoločná Column | Login: TAXIDO → nadpis → supporting text → formulárový surface → hlavné CTA → sekundárne cesty |
| Register | Samostatná kompozícia s pravidlom 12–128 UTF-16 jednotiek a generickým ďalším krokom |
| VerificationScreen | Jedno natívne pole pre celý šesťmiestny ASCII kód; explicitný resend |
| Reset request | E-mail, explicitná žiadosť, cesta pre už doručený token a návrat na login |
| Reset confirm | Maskovaný token z e-mailu, nové heslo, viditeľnosť hesla, potvrdenie a návrat |

`AccountScreen` skladá päť obsahov podľa existujúceho `AccountPage`; nevzniká päť duplicitných
vlastníkov formulára. `AccountPresentation.kt` poskytuje čisté nadpisy, CTA, Back a field-error mapovanie.
`VerificationScreen` používa ten istý DS-01 TextField. `TaxidoFormLayout` je iba scroll/layout,
`TaxidoFormFeedback` iba sémantický povrch. Žiadny ďalší formulárový framework alebo HTTP klient.

## Kontrakty a pravdivé stavy

Activity-owned `AccountViewModel`, `AccountRepository` a jediný `AuthRepository` zostávajú cestou
k existujúcim endpointom. Login stále vyžaduje serverové `/me` a CUSTOMER guard pred Home.
Registrácia nevyhlasuje vytvorenie účtu a neprihlasuje: „Ak je registrácia dostupná, odošleme overovací e-mail.“
Verify sa po 204 vráti na Login. Reset request po generickej 202 otvorí manuálne potvrdenie;
reset confirm po 204 otvorí Login. Neexistuje App Link, OAuth, QR ani nový endpoint.

Password policy sa nemení: login NotBlank/max128, register/reset 12–128 UTF-16 jednotiek, bez complexity pravidiel.
Vstup sa neskracuje. Šesť ASCII číslic sa validuje ako celý vložený reťazec, nie tichým odrezaním siedmeho znaku
alebo prepisom Unicode číslic. Resend sa spúšťa len tlačidlom, nikdy rekompozíciou; nemá vymyslený countdown.
429 je autoritatívna serverová chyba s explicitným ďalším pokusom. Busy blokuje vstupy, navigáciu aj duplicitné submit/resend.

Field errors sú súčasťou AccountForm a natívnej error semantics. Oprava konkrétneho vstupu odstráni jeho chybu.
Normalizované chyby sú lokálne, bez surového server body a bez informácie, či e-mail existuje.
Network/credential/storage/rate-limit majú pôvodné rozdielne hlásenia. Generická 202 nie je potvrdenie mutácie účtu.

## Layout, klávesnica a citlivé vstupy

C2/Lato, DS-01 spacing/radius, neutrálne page/surface, jedno primárne CTA. Všetky akcie sú v spoločnom
vertikálnom scrolle; max šírka obsahu 560 dp je technický limit pre široké okno. Shell vlastní safeDrawing/IME insets.
Žiadny pevný button height/maxLines alebo horizontálny scroll. Show/hide je pod poľom, aby text pri 200 % nezmenšil vstup.
Viditeľnosť je `remember`, bez SavedState; opustenie kroku ju zahodí. E-mail/password majú natívne autofill ContentType,
nové heslo NewPassword; reset token nežiada autofill. Next ide do ďalšieho vstupu, Done vykoná tú istú validovanú akciu.

Heslo/token sa pri submit vyprázdnia v memory-only formulári a pri Back sa zahodia. Potvrdený login vyčistí aj e-mail;
logout/forget vyčistia AccountForm. Žiadny credential nie je v Bundle, analytics, logoch alebo screenshot evidencii.
Produkčné `FLAG_SECURE` zostáva. Screenshoty vznikajú výlučne v izolovanom syntetickom test hoste.

## Overenie a otvorené gates

[JVM/device/E2E výsledky a reprodukcia](cust-ap01-evidence/README.md),
[navigácia/bezpečnosť](cust-ap01-security-navigation.md), [porovnanie referencií](cust-ap01-reference-comparison.md).
Automatizované semantics/focus/IME checks nenahrádzajú fyzický TalkBack, OEM autofill alebo vizuálny sign-off.
Rollback je `git revert` implementačného commitu po koordinácii na dev; žiadny reset credentials, DB migrácia ani force push.
I25 pridá až samostatne booking/idempotency/history; nevzniká v tejto implementácii.
