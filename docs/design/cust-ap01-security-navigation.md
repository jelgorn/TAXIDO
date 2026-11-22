# CUST-AP01 — bezpečnosť, session a Back

Vlastníctvo sa nemení: Activity Account/Profile/Route ViewModely, CustomerShellViewModel pre destináciu,
jeden Application AuthRepository. Žiadny nový globálny navigation owner, repository alebo auth flow.
`CustomerAppShell` priamo renderuje Account aj Profile. `LegacyPresentation` a jeho posledný CustomerTheme
konzument boli odstránené. Funkčné recovery panely ostávajú.

| Udalosť | Prezentácia / invariants |
|---|---|
| Login POST → `/me` → CUSTOMER | Až serverom potvrdený prístup otvorí existujúci Home |
| Register / Verify / Reset Back | Login, zahodené heslo/token; žiadny nový POST |
| Profile Edit Back / Cancel | Zahodený edit, obnovené serverové hodnoty, žiadny PATCH |
| Profile Detail / Onboarding Back | Home; onboarding nevytvorí prázdny profil |
| Systémový Back pri IME | Natívna IME spotrebuje prvý Back; ďalší rieši obrazovka |
| Busy Account / Profile | Žiadny druhý submit/resend/save; Back nezmení krok počas mutácie |
| REFRESHING / BOOTSTRAPPING | Protected obsah odstránený; overenie nie je lokálny úspech |
| ROLE_DENIED / SESSION_EXPIRED | Pôvodné role/expiry recovery panely bez PII |
| LOGOUT_UNCONFIRMED | Dáta skryté; explicitný logout retry alebo pravdivé local-only vymazanie |
| Logout CONFIRMED / CREDENTIAL_REJECTED / LOCAL_ONLY | Tri rôzne lokálne správy; local-only nie je serverové potvrdenie |
| Account/epoch change | Pôvodný shell reset, profile/route epoch fencing; AccountForm vyčistený pri login/logout/forget |
| Activity recreate | Pôvodní Activity owners; viditeľnosť hesla sa neukladá |
| Process death | Žiadne form/PII/SavedState obnovenie; existujúci Keystore bootstrap |
| Process death po committed refresh pred prijatím odpovede | ROTATING marker nesmie znova odoslať one-use credential; session expired, protected dáta skryté |

`AuthRepository.kt`, `AndroidSessionStore.kt`, transport, role guard a epoch algoritmus sú nezmenené.
Bearer auth, opaque refresh rotation, Android Keystore AES-GCM, encrypted no-backup storage a memory-only access token
ostávajú. `FLAG_SECURE` produkčnej Activity sa neruší ani pre screenshots. Žiadne cookies/CSRF/OAuth alebo background retry.
UI test host je samostatná ComponentActivity v androidTest; nevyžaduje produkčný capture bypass.

Mutácie sú explicitné. Account operácie ani Profile POST/PATCH sa automaticky nereplayujú. Read-only profile
reconciliation a bounded bezpečné GET pravidlá patria stále existujúcim repository/session vlastníkom.
Field errors aj network/credential/rate-limit hlásenia sú lokálne a neobsahujú raw error body či account existence.
Password/token nemajú SavedState, analytiku ani logovanie. Testové receipt JSON obsahuje len booleany/počty/PID.

I23 fixture dostala výlučne test-only relay: prepošle request do skutočného Springu a zahodí až odpoveď po dokončení.
Autorizovaný loopback controller vie držať odpoveď skutočne committed refreshu počas host force-stop.
Token/kód sa číta iba z doručenej Mailpit správy v tejto izolovanej fixture, nie SQL alebo produkčným logom.
Žiadny nový produkčný controller, migrácia, endpoint ani APK hook. Driver/web produkčný kód sa nemení.

[Skutočné gates](cust-ap01-evidence/README.md) rozlišujú emulator semantics od fyzického TalkBack/OEM,
a lokálny Spring/Mailpit od live SMTP/Google. I25 TODO, D2B/D2-LIVE BLOCKED, KMP/iOS ON HOLD.
