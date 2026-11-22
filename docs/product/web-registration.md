# I03 – Registrácia a overovací e-mailový kód

Implementácia na `dev` nad `1e6e01c`, bez novej vetvy/worktree. `/registracia` a `/overenie-emailu` používajú skutočné Identity API, existujúci TAXIDO Brand Kit v3 a I02 login. Google OIDC login/link/unlink, Android a business pravidlá sa nemenia. [Výsledky a screenshoty](web-registration-evidence/README.md).

## Audit a zámerná zmena kontraktu

Pôvodná registrácia vytvorila PENDING účet, credentials a CUSTOMER cez `grant_customer_role`. Výzva obsahovala SHA-256 verifier 43-znakového tokenu; nový token vznikal až v `claimDelivery`, pred SMTP. Claim commitoval počet pokusov a retry o 60 s, `confirmDelivery` zastavoval retry podľa id/hash. Opakovaná registrácia plnila aj resend, po expirácii resetovala výzvu a počítadlá. SMTP nebežalo pod DB zámkom.

I03 nahrádza iba e-mailový verification proof šesťmiestnym kódom. Access/refresh, password-reset a Google state/nonce/PKCE ostávajú nezmenené opaque mechanizmy. Starý `{email,token}` request je **breaking zmena** a dostane 400; neexistuje paralelný legacy verifier. Upravené sú API DTO, integračné fixtures a demo postup. `mobile/` nemá volanie nového verify endpointu; Android sa nemení. Budúci klient musí poslať nový DTO. Historické I02/I02.1 reporty ostávajú časovým záznamom.

## Aktuálne API

Verejné POST operácie používajú JSON, `credentials: omit`, bez bearer/Cookie/CSRF hlavičiek. Existujúce session/refresh cookies v prehliadači sa neposielajú ani nemenia. Backend nesprávne priložené auth cookies ďalej odmieta pôvodným filtrom; nová verejná cesta má iba potrebnú permitAll/CSRF výnimku.

| Endpoint | Request | Výsledok |
|---|---|---|
| `/api/v1/auth/register` | `{email,password}`; ASCII e-mail do 254 znakov, heslo 12–128 | 202 + neutrálna správa; žiadny accountId, kód, rola alebo session |
| `/api/v1/auth/verify-email` | `{email,code}`; code presne šesť ASCII číslic ako **string**, napr. `004281` | 204 po atomickej aktivácii; všeobecné 400 pre invalid/expired/consumed/disabled/neznámy účet |
| `/api/v1/auth/verification/resend` | `{email}` | Rovnaká neutrálna 202 správa pre pending/active/disabled/neznámy účet aj cooldown/bounded queue noop |

Validácia DTO používa 400 `INVALID_REQUEST`, neplatný dôkaz 400 `INVALID_VERIFICATION`, spoločné limity 429 `RATE_LIMITED` (Retry-After), chýbajúci HMAC 503 `VERIFICATION_UNAVAILABLE`, DB výpadok bezpečné 503. Výsledok 202 nepotvrdzuje existenciu účtu ani úspešné SMTP doručenie.

Registrácia normalizuje e-mail a vykoná PBKDF2 prácu aj pre duplicitu. Existujúce heslo pending ani aktívneho účtu neprepíše. ACTIVE Google-only účet nedostane credentials, nevzniká druhé konto ani automatické prepojenie podľa e-mailu. DISABLED účet sa neaktivuje. Nový účet dostane iba CUSTOMER, nie DRIVER/ADMIN. Správny kód iba zmení PENDING_VERIFICATION → ACTIVE a spotrebuje výzvu; **nevydá session**. Používateľ sa následne prihlási cez I02.

## Bezpečnostná politika kódu a resend

- `SecureRandom.nextInt(1_000_000)` a formát `%06d` s ROOT locale zachovávajú nuly. API aj React pracujú so stringom.
- Samostatný `VerificationCodes` používa HMAC-SHA256 s externým base64url kľúčom z aspoň 32 náhodných bajtov. MAC obsahuje namespace/verziu, accountId, challengeId a code. SHA-256 bez tajomstva sa pre nízkoentropický kód nepoužíva. Porovnáva sa `MessageDigest.isEqual` nad 32 bajtmi.
- V aplikačnej DB ani logoch nie je plaintext kód. DTO/delivery/challenge toString sú redigované; chyby neodrážajú vstup ani SMTP výnimku. Plaintext existuje krátko v pamäti a v samotnom doručovanom e-maile. Mailpit je preto výhradne izolovaný testovací sink.
- Aktuálna výzva má hodinové okno od vytvorenia/obnovy. Najviac **5 chybných kódov** v tomto okne, zachovaných cez resend aj opakovanú registráciu. Po vyčerpaní nemožno pokusy obnoviť pred koncom okna. Až nová povolená požiadavka po hodine môže vytvoriť nové okno; heslo nemení.
- VERIFY_EMAIL povoľuje **5 overovacích požiadaviek/hodinu**, VERIFY_IP **60/15 min**. Počítajú sa aj úspešné a neznáme adresy. Tento samostatný email limit platí aj cez nové výzvy; odmietnuté počítadlá sa commitujú.
- REGISTER_EMAIL je spoločný pre register aj resend: **3 požiadavky/hodinu**; REGISTER_IP **20/15 min**. Aj neutrálne noops/cooldown požiadavky spotrebujú request budget. Zmena endpointu, IP forwarded hlavičiek, hesla alebo refresh stránky budget nevynuluje.
- Cooldown je minimálne **60 s od poslednej prijatej queue požiadavky aj vydania kódu**. V okne sú maximálne **3 SMTP pokusy vrátane retry**. Neúspešný SMTP pokus tiež spotrebuje budget. Nie je to nový trojpokusový budget na každý resend.
- Prijatý resend ihneď zneplatní predchádzajúci proof (`issued_at=NULL`), aj keď sa nový e-mail ešte neodoslal. Zachová failed/send počítadlá. Aktuálny a obmedzený zoznam HMACov vydaných kódov zabraňujú náhodnému opätovnému vydaniu starého kódu v aktuálnom okne; prenáša sa aj posledný MAC z predchádzajúceho okna. Neuchováva sa plaintext história.

Úmyselne sa nevracia, či cooldown/účet zabránil odoslaniu. Lokálny countdown iba riadi tlačidlo; autoritou zostávajú serverové počítadlá a TTL. Po 5 chybách môže byť potrebné počkať do ďalšieho hodinového okna.

## Claim, SMTP a oneskorené odpovede

1. Register/resend v transakcii zamkne účet a výzvu; queue ešte neobsahuje použiteľný kód.
2. Worker vyberie jednu splatnú pending výzvu pomocou `FOR UPDATE SKIP LOCKED`. Pod zámkom vygeneruje kód/MAC, zvýši send_attempts a nastaví **issued_at=teraz, expires_at=issued_at+10 minút**. Prípadný ďalší retry nastaví na +60 s. Potom commitne.
3. SMTP sa vykoná mimo transakcie. E-mail má predmet `TAXIDO – Overenie e-mailovej adresy`, čitateľný kód, 10-minútové pravidlo a ignore text. Multipart HTML používa Petrol/Coral/Ivory a systémový Arial, s plným textovým fallbackom, bez externých obrázkov/fontov.
4. Úspešný ACK zastaví retry iba ak stále sedí challengeId a MAC, dôkaz bol vydaný, nespotrebovaný a neexpirovaný. **ACK nikdy neposúva expires_at.** Starý ACK po resend alebo novom claime nemôže zrušiť novú queue.
5. Pri MailException/MessagingException zostane iba už rezervovaný bounded retry. Každý ďalší claim rotuje kód aj MAC a nastaví svoje vlastné 10-minútové TTL. Starší alebo oneskorene doručený e-mail tým účet neaktivuje. Po treťom pokuse ďalší automatický retry nevznikne.
6. Verify zamkne account → challenge, vyžaduje PENDING, aktuálny vydaný/neexpirovaný proof a budget. Kontrola, zvýšenie failure alebo aktivácia+consumption sú transakčné. Súbežné správne overenia uspejú presne raz.

SMTP delivery môže zlyhať alebo byť oneskorená; 202 nie je potvrdenie prijatia správy mailboxom. Staré maily sa môžu doručiť v inom poradí. Nejasný SMTP výsledok nevytvára výnimku zo serverového TTL ani pokusových limitov.

## V22 a DB oprávnenia

V1–V21 sa nemenia. V22 zahodí iba existujúce legacy email challenges, pretože ich tokeny nemožno bezpečne konvertovať na nový keyed proof. Pending accounts, credentials a role zostanú; používateľ si vyžiada nový kód.

Existujúca tabuľka `identity_email_verification` dostane `issued_at`, `last_requested_at`, `window_expires_at` a obmedzené `issued_hashes bytea[]`. Pôvodný stĺpec `token_hash` teraz nesie HMAC aktuálneho kódu. Constraints držia presnú 10-minútovú vydanú TTL a bounded MAC históriu. Runtime dostane iba potrebné column INSERT/UPDATE; id/account_id ostávajú nemenné. Žiadne nové role grants ani SECURITY DEFINER funkcie. `grant_customer_role` zostáva jediným registračným role writerom.

Upgrade test overuje V21 → V22, zneplatnenie starých proofs, zachovanie hesla/CUSTOMER, opakované migrate/validate a zakázané runtime zápisy. Pôvodný F04 preservation test výslovne kontroluje dáta po V19→V20 pred zámerným V22 invalidovaním proofs; potom overuje aktuálne grants aj nový lifecycle.

## Web UX a ochrana údajov

Registrácia má email/password/confirmation, serverové 12–128 minimum/maximum, show/hide, lokálne chyby, loading a neutrálne 202. Confirmation sa neposiela. Heslové polia sa po odoslaní vyprázdnia, bez local/sessionStorage.

Overenie má jediný skutočný textový input s numeric inputMode, one-time-code autocomplete a maxLength=6. Šesť pozícií je iba vizuálne zobrazenie, bez šiestich tab stops. Funguje natívny paste celého kódu a keyboard submit. Chyba kód vyčistí; správny 204 ukáže úspech a odkaz na login. E-mail sa dá opraviť alebo zadať po strate kontextu. Navigation state nesie nanajvýš e-mail/čas požiadavky; heslo ani kód do URL/history/storage nejdú. Jednotlivé requesty sa automaticky neopakujú.

Po registrácii/overení iného e-mailu sa existujúci prihlásený účet neprepne. Cookies zostávajú pod I02 koordinátorom a `/me`; žiadne nové session, bearer fallback, role simulation alebo Google linking v tomto toku. Prístupnosť/kontrast/overflow boli overované v desktop/mobile light/dark a pri 200 % texte. Fyzické mobilné OTP suggestions a manuálny screen reader audit sú ďalšie zariadenové overenie.

## Lokálna konfigurácia a Mailpit

Backend používa externé `TAXIDO_VERIFICATION_HMAC_SECRET`, `TAXIDO_IDENTITY_DELIVERY_ENABLED`, `TAXIDO_IDENTITY_MAIL_FROM` a existujúce SMTP host/port. Secret nikdy nepatrí do `VITE_*`, Gitu, mailu alebo príkazových argumentov. Bez kľúča registration/verify/resend bezpečne vracajú 503; pôvodný login/Google/refresh fungujú a verification worker nevydáva kódy. Neplatný/neprimerane krátky nakonfigurovaný kľúč zlyhá pri štarte bez jeho zobrazenia.

Príklad vytvorenia **nového** ignorovaného lokálneho súboru v PowerShell 7 z koreňa repozitára (existujúci súbor neprepíše):

```powershell
$taxidoOtpDirectory = Join-Path (Get-Location) '.cache/identity-local'
New-Item -ItemType Directory -Force -Path $taxidoOtpDirectory | Out-Null
$taxidoOtpFile = Join-Path $taxidoOtpDirectory 'identity.env'
if (Test-Path -LiteralPath $taxidoOtpFile) { throw 'Súbor už existuje; zachovajte jeho tajomstvo.' }
$taxidoOtpBytes = [Security.Cryptography.RandomNumberGenerator]::GetBytes(32)
$taxidoOtpKey = [Convert]::ToBase64String($taxidoOtpBytes).TrimEnd('=').Replace('+','-').Replace('/','_')
[IO.File]::WriteAllText($taxidoOtpFile, "TAXIDO_VERIFICATION_HMAC_SECRET=$taxidoOtpKey`nTAXIDO_IDENTITY_DELIVERY_ENABLED=true`nTAXIDO_IDENTITY_MAIL_FROM=no-reply@taxido.local`n", [Text.UTF8Encoding]::new($false))
Remove-Variable taxidoOtpKey,taxidoOtpBytes
$taxidoOtpConfig = ConvertFrom-StringData (Get-Content -LiteralPath $taxidoOtpFile -Raw)
$env:TAXIDO_VERIFICATION_HMAC_SECRET = $taxidoOtpConfig.TAXIDO_VERIFICATION_HMAC_SECRET
$env:TAXIDO_IDENTITY_DELIVERY_ENABLED = $taxidoOtpConfig.TAXIDO_IDENTITY_DELIVERY_ENABLED
$env:TAXIDO_IDENTITY_MAIL_FROM = $taxidoOtpConfig.TAXIDO_IDENTITY_MAIL_FROM
```

DB/SMTP načítajte podľa backend README, vykonajte migration-role migrate/validate **V1–V22** a spustite backend s príslušným lokálnym profilom. `.env` Java sama nečíta. Použite iba vlastný Mailpit, nikdy externé reálne adresy pri tomto teste. Lokálny Compose Mailpit UI je 127.0.0.1:18025; UI registrácie je cez Vite same-origin API proxy. HTTPS cert/key konfigurácia z I02.1 ostáva použiteľná. Nespúšťajte dve Maven kompilácie nad rovnakým target súbežne.

Reálny I03 test používal oddelený `taxido_i03_test` PostgreSQL, vlastnú sieť, Mailpit 18049/11049, port DB 55449, Spring JAR 8081 a HTTPS frontend 5174 so Secure cookies. Všetky host porty bindovali iba 127.0.0.1. HMAC aj DB heslá vznikli náhodne v ignorovanej `.cache/i03`; nebola použitá existujúca lokálna DB ani Google credentials. Worker bol zapnutý a skutočne automaticky poslal SMTP; browser nevolá `deliverNext`.

Opt-in browser test pre takto pripravený izolovaný stack:

```powershell
$env:TAXIDO_REAL_REGISTRATION_E2E = 'yes'
$env:TAXIDO_REAL_E2E_ORIGIN = 'https://127.0.0.1:5174'
Set-Location web
npx playwright test --config playwright.real.config.ts registration.spec.ts
```

Real config vypína trace/screenshot/video pri credentials. Mailpit číta oddelený API context bez browser cookies. Test vytvára iba nové `@example.test` účty, číta príslušný mailbox, overí kód raz, odmietne replay a následne vykoná skutočný password login/logout. Po teste boli vlastné Spring/Postgres/Mailpit kontajnery aj HTTPS server zastavené; lokálne ignorované súbory a stopped kontajnery zostali pre reprodukciu. Native Windows JVM NIO problém sa rieši rovnakým Linux Maven/Temurin 21 test runnerom ako v I02.1; produkčný localhost bootstrap sa neuvoľňuje.

## Výsledky validácie

Finálny kompletný backend `mvnw -B -ntp verify`: **BUILD SUCCESS, 1 387 testov, 0 failures/errors/skipped**. Web typecheck/lint/build: PASS, 103 unit testov a 71 browser testov s explicitnými mockmi: PASS. Samostatný skutočný browser → Spring → PostgreSQL → SMTP/Mailpit → verification → login/logout E2E: 1 PASS. Podrobnosti, diagnostické opravy a screenshoty sú v [evidencii](web-registration-evidence/README.md). Google regresia používa lokálny OIDC simulátor; nový reálny Google smoke sa nevykonal.

## Produkčné doručovanie a otvorené kroky

Produkcia má delivery default **false**. Nezapínajte testový local profil ani Mailpit ako produkčný provider. Treba skutočný schválený sender/doménu, SMTP službu a spravované secrets, nastaviť DNS SPF/DKIM/DMARC, delivery/bounce monitoring, retention a prevádzkové limity. Táto etapa nevymýšľa produkčnú doménu a nepotvrdzuje doručiteľnosť do Gmail/Outlook.

SMTP podporuje externé `TAXIDO_SMTP_HOST`, `TAXIDO_SMTP_PORT`, `TAXIDO_SMTP_USERNAME`, `TAXIDO_SMTP_PASSWORD`, `TAXIDO_SMTP_AUTH`, `TAXIDO_SMTP_STARTTLS_ENABLED`, `TAXIDO_SMTP_STARTTLS_REQUIRED` a `TAXIDO_SMTP_SSL_ENABLED`. Vyberte požadovaný TLS režim podľa poskytovateľa; nevypínajte overovanie certifikátov. HMAC kľúč zálohujte mimo DB a zdrojov; jeho zmena zneplatní staré MACy, preto rotáciu riešte kontrolovane s vyžiadaním nových kódov. SMTP/payload debug nepatrí do produkčných logov s kódmi.

Zostávajú samostatné témy: skutočný Google smoke, prvé heslo Google-only účtu, produkčná SMTP konfigurácia/doručiteľnosť a fyzické mobilné/screen reader overenie. Nie sú predstierané simulátorom ani Mailpitom.
