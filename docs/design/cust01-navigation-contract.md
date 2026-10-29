# CUST-01 — navigačný a session kontrakt

Navigácia je prezentácia. AuthRepository ostáva jedinou autoritou CUSTOMER prístupu.

| Stav/udalosť | Render/navigácia |
|---|---|
| BOOTSTRAPPING | Bez chránených dát, bezpečné načítanie |
| AUTHENTICATED + skutočná CUSTOMER rola | HOME/ROUTE/PROFILE v aktuálnej epoch |
| AUTHENTICATED bez CUSTOMER | Access-denied panel; žiadne Customer akcie |
| REFRESHING | Protected kompozícia odstránená; rovnaká epoch si drží iba pamäťovú destináciu |
| ROLE_DENIED | Reset prezentácie, vysvetlenie a logout |
| SESSION_EXPIRED | Reset, obnoviť reláciu alebo prejsť na login |
| LOGGING_OUT | Reset, busy panel, žiadne chránené dáta |
| LOGOUT_UNCONFIRMED | Reset, dáta skryté, retry alebo lokálne odstránenie |
| ANONYMOUS | Reset, pôvodný account formulár a presný LogoutResult |
| Nová epoch/identity | HOME + COLLAPSED; žiadny predchádzajúci obsah/kamera |
| Recreate/otočenie | Tie isté Activity ViewModely a pamäťová navigácia; žiadny nový quote POST |
| Skutočný process death | Nové HOME/COLLAPSED, žiadna obnova draft/quote/kamery; iba existujúci Keystore refresh obnoví serverovú session |

Render gate vyhodnocuje aktuálny SessionState vrátane roly ešte pred zobrazením protected slotu.
`matches` bráni použitiu starej navigácie v prvom frame novej identity. SideEffect synchronizuje
iba prezentačný model; nikdy neodosiela HTTP. Profile aj Route majú vlastné existujúce epoch kontroly.

## Back

1. IME dostane Android systémový Back ako prvé; obsahové formuláre ostávajú scrollovateľné.
2. V PROFILE/ROUTE systémový Back otvorí HOME; rovnakú úlohu má Späť na úvod.
3. V HOME s EXPANDED panelom Back zbalí panel.
4. V HOME/COLLAPSED sa Back odovzdá Activity/systému; nepôsobí ako logout či storno.
5. Account back z ne-login kroku ostáva podľa AccountViewModel, iba ak formulár nie je busy.

Odchod z Route používa existujúci onDispose cancelInput: zruší dočasné vyhľadávanie/location,
nie draft alebo platnú quote. Refresh rovnakej epoch má rovnaké bezpečné správanie. Draft/quote
sa menia iba existujúcou používateľskou úpravou, TTL alebo bezpečnostným resetom.
Sheet zmena nemá žiadny odkaz na RouteViewModel.price. Žiadny POST /bookings nebol implementovaný.

## Verifikácia

`CustomerNavigationTest`: typované destinácie/Back, všetky nepovolené session stavy,
refresh, rola, account/epoch switch, nový proces a nulové automatické quote mutácie.
`CustomerShellDeviceTest`: panel, klávesnica, drag/Back, IME, session render gate a screenshot matrix.
Pôvodné I23/I24 testy zachovávajú security assertions; menia sa iba Home selectors a navigačné
prechody, ktoré navyše kontrolujú zachovanie server quote a rovnaký počet POST.
Skutočné I23/I24 fixture overujú Activity recreate, refresh credential rotation, nový PID,
serverový profil/quote, logout a account switch; presný výsledok je v samostatnej CUST-01 evidencii.
