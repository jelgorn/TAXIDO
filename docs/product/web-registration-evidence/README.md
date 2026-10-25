# I03 – testovacia evidencia

25. 10. 2026, `dev`, základ `1e6e01c`. [Kontrakt, architektúra a lokálny postup](../web-registration.md).

| Kontrola | Výsledok |
|---|---|
| Web typecheck / lint / build | PASS |
| Web unit | PASS, 103 testov v 5 súboroch |
| Browser regresia s explicitnými API mockmi | PASS, 71 testov, 1.6 min |
| Backend focused | PASS, 132 testov: Identity 44, runtime least privilege 86, nové HMAC unit 2 |
| Celý lokálny Maven verify | PASS, 1 387 testov, 0 failures/errors/skipped, BUILD SUCCESS, 15:32 min |
| Skutočný browser HTTP/SMTP E2E | PASS, 1 test, 2.3 s (celý beh 3.2 s) |

Node 24.19.0/npm 10.9.0, Edge headless/Playwright. Backend Boot 4.1.2, Java 21.0.7 v Maven/Temurin Linux kontajneri, wrapper Maven 3.9.12, PostgreSQL 17.11 a Mailpit 1.32.0. Nové závislosti neboli potrebné.

Finálny nefiltrovaný `mvnw -B -ntp verify` skončil 25. 10. 2026 o 22:05 UTC s exit code 0. Zahŕňa pôvodných 1 380 testov aj 7 nových I03 prípadov, pôvodných 30 web-auth a 26 Google testov. Nepoužíval skip/retry/vylúčenie sád. V1–V21 boli obsahovo porovnané s HEAD a zostali nezmenené. GitHub Actions ani PR nevznikli.

## Reálny tok a jeho hranice

Samostatný `web/e2e-real/registration.spec.ts` bežal bez API mockov cez HTTPS frontend a izolovaný Spring/PostgreSQL/Mailpit. Vygeneroval vlastný testovací e-mail/heslo, pridal staré Secure/HttpOnly session aj refresh cookies, registroval účet a overil, že verejné register/verify požiadavky neposlali Cookie/Authorization. Skutočný scheduled worker automaticky doručil HTML aj text cez SMTP do Mailpitu. Test vyzdvihol adresný šesťmiestny kód, aktivoval účet, potvrdil neprítomnosť Set-Cookie/automatickej session, odmietol replay, overil prázdne JS storage a dokončil password login `/me` s iba CUSTOMER a logout.

Žiadne reálne credentials/kódy sa neukladali do evidence, trace, screenshotu alebo videa. Mailpit API malo oddelený context bez browser cookies. Skutočný externý e-mailový provider ani Google OAuth sa netestoval. Dočasný stack a HTTPS Vite boli po teste zastavené; náhodné DB/HMAC secrets sú iba v ignorovanej `.cache/i03`.

Backend HTTP/SMTP testy navyše overujú nesprávny/expirujúci/opakovaný/leading-zero kód, súbežné overenie, duplicitu, zachovanie hesla, spoločný register/resend budget a cooldown, neobnoviteľné failed attempts cez resend, starý SMTP ACK po novej queue, tri neúspešné SMTP pokusy, DB grants a upgrade V21→V22 s invalidáciou legacy proofs. Google regresia ostáva lokálnym podpísaným OIDC simulátorom, nie reálnym Google.

Diagnostický focused beh našiel chýbajúci PostgreSQL cast v CASE retry timestampu a staré fixtures bez nových NOT NULL stĺpcov. Opravený focused beh prešiel všetkými 132 testami. Diagnostický neúspech sa neoznačuje za finálny PASS.

## Screenshoty bez hesiel a kódov

| Rozhranie | Light | Dark |
|---|---|---|
| Registrácia desktop 1440 | [PNG](registration-1440-light.png) | [PNG](registration-1440-dark.png) |
| Registrácia mobile 375 | [PNG](registration-375-light.png) | [PNG](registration-375-dark.png) |
| Overenie desktop 1440 | [PNG](verification-1440-light.png) | [PNG](verification-1440-dark.png) |
| Overenie mobile 375 | [PNG](verification-375-light.png) | [PNG](verification-375-dark.png) |

Všetkých osem registračných/overovacích screenshotov bolo vizuálne prezretých. Prázdne kódové pozície nie sú uložený ani ukážkový OTP. Screenshoty používajú explicitné testovacie API fixtures a nie sú dôkazom reálneho SMTP. Kontroluje sa axe/kontrast, jeden input/paste/keyboard, 44 px ciele, nulový overflow, 200 % text a pôvodná brand/role/session regresia. [Aktuálna matica](responsive-checks.json) má aj novú overovaciu routu. Historická I02/I02.1 evidencia sa neprepisuje.
