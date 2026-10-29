# CUST-AP01 — zákaznícky profil

Pôvodný ProfileScreen/LegacyPresentation nahrádza nový onboarding, detail a editácia v C2/Lato.
[Technické výsledky](cust-ap01-evidence/README.md); **VISUAL_APPROVAL_PENDING** bez dizajnérskeho sign-off.

## Staré → nové a vlastníctvo

| Pôvodné UI | CUST-AP01 |
|---|---|
| Formulár a údaje v jednej generickej Column | Tri obsahy podľa skutočného ProfileState, spoločný dostupný layout |
| Voľný text „Jazyk (sk alebo en)“ | Dve celé radio rows: Slovenčina=`sk`, English=`en` |
| Technické dátumy v hlavnom obsahu | Nadpis, meno/priezvisko, telefón, jazyk, úprava; bez UUID a nevýznamných dátumov |
| Jeden všeobecný notice | Field errors, loading, confirmed save, unconfirmed save a normalizovaná chyba |
| Back vždy Home | Edit → discard/cancel na serverový detail; ďalší Back → Home; busy Back bez navigácie |

`ProfileScreen` a malé private `ProfileEditor`/`ProfileValue` sú prezentácia. Activity naďalej vlastní jediný
`ProfileViewModel`. `ProfilePresentation.kt` odvodzuje LOADING/PROFILE_MISSING/PROFILE_READY/EDITING/SAVING/
SAVED_CONFIRMED/SAVE_UNCONFIRMED/ERROR z existujúceho stavu a výsledku repository. Nezakladá paralelný state machine.
Nové `errors`, `failure`, `saveConfirmed` sú iba typované prezentačné metadáta; neparsujú sa lokalizované hlásenia.

## Server a formulár

`GET /api/v1/customers/me` je jediný zdroj profilu. Iba presná 404 `CUSTOMER_NOT_FOUND` otvára onboarding;
iná 404/403/network/protocol zostáva chyba s reload recovery. Reload zobrazí načítavanie a nevydáva starý formulár za načítané dáta.
Onboarding vyžaduje meno, priezvisko, medzinárodný telefón a jazyk. Meno/priezvisko 1–100 UTF-16 jednotiek
bez control znakov, telefón `+[1-9][0-9]{6,14}`, jazyk presne sk/en. Server má posledné slovo.
Telefón sa neprečísluje ani nedostane tichú predvoľbu. Native Phone keyboard a viditeľný príklad pomáhajú vstupu.

Detail používa výlučne parsovaný a owner/epoch-overený serverový profil. Edit začne jeho presnými hodnotami.
Cancel ich obnoví bez PATCH; nezmenený formulár sa zavrie bez mutácie a zobrazí informačnú správu.
Busy blokuje cancel, Back, logout aj druhé uloženie. Polia majú Next progression, native error semantics,
language rows selectableGroup/radio/selected, 48 dp minimum a viditeľnú zmenu hrúbky focus borderu.

## Potvrdenie a strata odpovede

Existujúce `ProfileJson.body` a `ProfileRepository` sú nezmenené. Create používa POST, edit PATCH iba skutočne zmenených
polí. Vynechané ≠ null; explicitné null nevzniká. Žiadny optimistic lokálny customerId/accountId alebo saved receipt.
Po neistom výsledku sa opakuje iba GET reconciliation. Aj keď sa committed profil načíta, UI hovorí
„Uloženie nebolo potvrdené“ a zobrazí aktuálne údaje; zelené potvrdenie pôvodného POST/PATCH nevymyslí.
Pri zlyhaní reconciliation zostáva pôvodná chyba a explicitný reload, nie automatický business retry.

Auth zmena naďalej resetuje ProfileState/revision; render súčasne vyžaduje aktuálnu epoch.
Account switch, role denied, expired a logout uncertain nemôžu zobraziť starý profil. Nič sa neukladá na disk.
RESUME znovu overuje server a načíta profil; edit nie je offline persistent draft.

## QA a rollback

360/384 dp, landscape, light/dark, font100/200, dlhé mená, Phone/IME, cancel, saving a reconciliation
majú automatizovanú evidenciu v [samostatnej matici](cust-ap01-evidence/README.md).
Skutočné Spring/PostgreSQL testy vytvárajú a menia profil iba cez Android HTTP/UI, SQL kontroluje iba výsledok.
Fyzické TalkBack/OEM/Switch Access zostávajú otvorené; automatický selected/error uzol nie je fyzická certifikácia.
Rollback cez koordinovaný revert implementačného commitu nemení schému, session store alebo serverové profily.
CUST-03/I25 booking/recovery/ACTIVE/HISTORY/CANCEL ostávajú TODO, D2B/D2-LIVE BLOCKED, KMP/iOS ON HOLD.
