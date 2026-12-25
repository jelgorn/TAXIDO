# GoPay v3 Sandbox: gate a recovery

| Pole | Hodnota |
| --- | --- |
| type | RUNBOOK |
| status | CURRENT |
| owner | Správca backendu/platieb; autorizovaný Sandbox operátor |
| scope | Izolovaný Sandbox, callback ingress, neisté operácie a rollback |
| sources | [Lifecycle](../architecture/web-payment-intent-lifecycle.md), [konfigurácia](../../backend/src/main/resources/application.yaml), [preflight](../../ops/staging/preflight.py), [overenie](../STATUS.md) |

## Aktuálny stav a stop podmienky

- GoPay transport, worker aj checkout sú predvolene **OFF**. Lokálna príprava nepovoľuje živé GoPay,
  Google, FCM, produkčné PKI, CAPTURE ani release. Produkčný checkout tento runbook nepodporuje.
- **Živé OWNED quote sú blokované (#69).** Pre syntetické overenie použi offline CARD.
- Scenáre A/B (V40) sú vyradené (#127): nové finančné session sa nimi nezakladajú. Ostáva recovery a
  zatvorenie ingressu pre existujúce journaly ([detail](#gopay-04a-isolated-local-osrm-proposal-and-scenario-a-approval-gates)).
- Nové platby idú iba cez DB rozpočet ([native admission](#demo-13-i-native-admission)), na stagingu
  navyše so [súhlasom pre každý quote](#isolated-staging-activation-and-quote-approval-v47).
- Staré súhlasy, quote, okná ani identity neoprávňujú ďalšiu operáciu. Každý beh potrebuje nový
  presný quote a sumu v centoch, časové okno, identity a výslovné schválenie (pred CREATE, capture,
  void a refund). Historické UUID ani minimálne cestovné nie sú súhlas.
- Finančný POST (CREATE/capture/void/refund) sa nikdy slepo neopakuje a náhradný intent sa nevytvára.
- Nevypisuj ani neexportuj credentials, hosted URL (`gwUrl`), tokeny, cookies, Authorization hlavičky,
  kontakty, údaje kariet ani surové odpovede providera.
- Pôvod callbacku (kto ho poslal) je **NOT_VERIFIED**; stav platby potvrdzuje len autentifikovaný
  GoPay GET status.

## Credentials a nefinančný preflight

Použi iba Sandbox GoID, Client ID a Client Secret schváleného TEST obchodníka, ktorému GoPay potvrdil
v3 preautorizáciu, capture, void a refund. Produkčné credentials ostávajú oddelené a nepoužité.
Lokálne (Windows DPAPI), z koreňa repozitára v interaktívnom PowerShell 7:

```powershell
pwsh -NoProfile -File .\ops\staging\Configure-GoPaySandboxSecrets.ps1
pwsh -NoProfile -File .\ops\staging\Test-GoPaySandboxPreflight.ps1 `
  -SecretFile "$env:LOCALAPPDATA\TAXIDO\GoPaySandbox\credentials.clixml"
```

Prvý skript uloží tri skryto zadané hodnoty do
`%LOCALAPPDATA%\TAXIDO\GoPaySandbox\credentials.clixml` (iba aktuálny účet a SYSTEM) a existujúci
súbor neprepíše. Nepúšťaj transcript. Súbor je viazaný na účet a stroj; nekopíruj ho na Linux server.

Preflight žiada OAuth scope `payment-all` a číta platobné nástroje pre GoID. Nevytvára platbu.
`PASS_NON_FINANCIAL_SANDBOX_PREFLIGHT` (exit 0) dokazuje prístup k GoID, nie schopnosť preautorizácie,
capture, void ani refundu. Exit 2 znamená chýbajúce credentials, 1 iné zlyhanie. OAuth 400/401
nerozlíši zlý secret od nesprávneho prostredia. Pred každým testom navyše znovu over kontrakt
notifikácií a preautorizácie v [dokumentácii GoPay](https://doc.gopay.com/).

## Nastavenia GoPay účtu (checklist)

Sandbox a produkcia majú samostatné GoID, Client ID a Client Secret. Pre každé prostredie over:

1. E-shop (GoID) prijíma **EUR** a platobný nástroj **PAYMENT_CARD** s 3D Secure.
2. API prístup má scope `payment-all` (create, status, capture, void, refund).
3. **Predautorizácia** je povolená. V Sandboxe je predvolene zapnutá, v produkcii ju zapína technická podpora GoPay
   ([podmienky](https://help.gopay.com/en/knowledge-base/integration-of-payment-gateway/integration-of-payment-gateway-1/pre-authorized-payments)).
   Rezervácia platí 4 dni.
4. Plný capture, void-authorization a plný refund sú povolené pre daný GoID. Čiastočný capture TAXIDO nepoužíva.
5. Return URL `https://<origin>/platba/navrat` a notification URL
   `https://<origin>/api/v1/payments/gopay/notifications` sú verejné HTTPS na rovnakom origine; notifikácia je GET bez prihlásenia.
6. Do prostredia patria iba jeho credentials cez existujúci secret store; `TAXIDO_GOPAY_PRODUCTION_APPROVED=false`, kým
   produkciu neschváli vlastník.
7. Testovacie karty a výsledok podľa sumy (centy `00` úspech, `04` zamietnutie) uvádza
   [GoPay](https://help.gopay.com/en/knowledge-base/integration-of-payment-gateway/integration-of-payment-gateway-1/testing-payments-in-the-sandbox).
   Cenu určuje server, preto na schválený beh vyber trasu s vhodnou sumou.

## Konfigurácia

```text
TAXIDO_GOPAY_ENVIRONMENT=SANDBOX
TAXIDO_GOPAY_ENABLED
TAXIDO_GOPAY_WORKER_ENABLED
TAXIDO_GOPAY_CHECKOUT_ENABLED
TAXIDO_GOPAY_SANDBOX_GOID
TAXIDO_GOPAY_SANDBOX_CLIENT_ID
TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET
TAXIDO_GOPAY_RETURN_URL
TAXIDO_GOPAY_NOTIFICATION_URL
TAXIDO_GOPAY_V3_PREAUTHORIZATION_CONFIRMED
TAXIDO_GOPAY_VERIFICATION_REFERENCE
TAXIDO_GOPAY_PRODUCTION_APPROVED=false
TAXIDO_GOPAY_NATIVE_ADMISSION_FILE
TAXIDO_GOPAY_STAGING_APPROVAL_REFERENCE
TAXIDO_GOPAY_STAGING_APPROVED_GOID
```

- `V3_PREAUTHORIZATION_CONFIRMED=true` a `VERIFICATION_REFERENCE` (8–150 znakov `A–Z a–z 0–9 _ . / : -`)
  zaznamenávajú potvrdenú schopnosť; samotný reťazec nie je dôkaz. Checkout vyžaduje transport aj worker.
- Return aj notification URL: HTTPS, rovnaký origin, bez query. Notification cesta je presne
  `/api/v1/payments/gopay/notifications`, return `/platba/navrat`. Nastav ich pred prvým CREATE a
  nemeň, kým platba nie je vyriešená.
- Worker môže bežať so zatvoreným checkoutom, aby dokončil a kompenzoval už prijaté operácie.
- Nikdy nespúšťaj druhý provider backend nad tou istou prácou ani neprepínaj na produkciu.
- Lokálna výnimka: čistý profil `local`, `server.address=127.0.0.1`, Sandbox checkout bez
  approved-quote, journalu a selector súboru vyberá otvorený DB rozpočet obchodníka sám
  ([lokálne demo](../demo/README.md#lokálne-taxido-demo-s-google-api-a-gopay-sandbox)). DB rozpočet
  je potrebný aj tu.

## Callback ingress a prostredie

- Izolovaný Spring a PostgreSQL 17 + PostGIS s oddelenými bootstrap, `taxido_migration` a `taxido_app`
  rolami a TLS `verify-full`; nikdy nad trvalými demo alebo zákazníckymi dátami. Žiadne testovacie
  triedy, test profily, syntetické adaptéry ani priame SQL zmeny obchodných stavov.
- Verejne smeruj len schválené Customer cesty a `GET /api/v1/payments/gopay/notifications`. ADMIN,
  Driver, registrácia, actuator, DB, Mailpit a riadiace plochy ostávajú privátne (operátor cez
  loopback/SSH forward).
- TLS, limity requestu/query/hlavičiek/tela, rate limit, prepísané forwarded hlavičky, pevný Host;
  callback bez prihlasovacej steny. POST/HEAD/telo/neplatná query sa odmietajú. Controller limituje
  query na 64 znakov a 600 requestov za minútu na proces.
- `/platba/navrat` zahodí parametre a presmeruje na `/jazda/potvrdenie`. Parametre URL nikdy
  nedokazujú úspech platby.
- Prípadné filtrovanie zdrojovej IP podľa aktuálnej dokumentácie GoPay nenahrádza overenie statusu.
- Neposielaj vymyslené callbacky k existujúcim platbám. Neznáme ID dokazuje iba routing.
- Predloha edge: [`nginx-gopay-sandbox.conf.example`](../../ops/staging/nginx-gopay-sandbox.conf.example).
  Navrhovaný origin `https://sandbox.taxido.eu` potrebuje samostatné overenie DNS, certifikátu a
  schválenie; produkčný `taxido.eu` je mimo rozsahu. [Staging nasadenie](staging-deployment.md),
  [web za HTTPS](web-https.md).
- Cloudflare Quick Tunnel mení hostname po reštarte a nemá záruku dostupnosti; nikdy ho nereštartuj
  počas nevyriešenej platby. [Launcher](../../ops/staging/Run-GoPaySandboxTunnel.ps1) `-Action Start`
  odmieta checkout s V47; fungujú len `-Action Inspect` a `-Action Stop` s `-RunDirectory`.

<a id="demo-13-i-native-admission"></a>
## Native Sandbox admission: trvalý finančný rozpočet (V46, V66)

Použi iba pri behu schválenom pre DEC-02. Autorizovaný vlastník DB vloží riadok do
`taxido.sandbox_financial_budget` s novým UUID a unikátnym `approval_reference`. Predtým preveruje
staršie schválenia a otvorené holdy obchodníka. PostgreSQL povoľuje jeden neuzavretý rozpočet na
obchodníka. Nové okno alebo kohorta znamená nové schválenie a trvalé uzavretie predošlého.

| Pole | Význam |
| --- | --- |
| `id`, `approval_reference` | Nemenné UUID a unikátny odkaz na schválenie (8–80 znakov) |
| `merchant_goid`, `accounts` | Sandbox GoID a pevná kohorta UUID zákazníckych účtov |
| `opens_at`, `closes_at` | Otvorenie (vrátane) a deadline (bez) podľa času PostgreSQL |
| `max_intent_cents` | Strop na jeden intent zo serverového EUR quote |
| `max_intents_per_account` | Kumulatívny počet prijatých CREATE na účet |
| `max_intents`, `max_total_cents` | Kumulatívny počet a EUR centy celej kohorty |
| `max_intents_per_utc_day` | Voliteľný denný strop (1 až `max_intents`), nemenný |
| `closed_at` | Trvalé uzavretie; nastavuje vlastník DB |

Schválenie menuje aj operátora a jeho zastúpenie, postup quote a súhlasu, oddelené credentials, HTTPS
return/notification a zaobchádzanie s existujúcimi holdmi a neznámou prácou. Schválené stropy internej
demo ukážky (DEMO-RC-FINAL): 1 500 centov na intent, 5 intentov na účet, 10 spolu, 10 000 centov
kumulatívne pre dva účty. **DEC-02 stále vyžaduje** konkrétne účty, obchodníka, credentials, UUID a
referenciu rozpočtu, okno a povolenie aktivácie. **DEC-08** vyžaduje individuálne schválenie každého
quote a finančnej operácie, samostatný dôkaz pôvodu callbacku a autentifikovaný S2S dôkaz.

Refund, void, reject, expirácia ani reconcile rozpočet nedopĺňajú. Rezervácia zapíše celú sumu quote
pred externým CREATE v jednej transakcii s intentom. UNKNOWN a REVIEW ostávajú otvorenou expozíciou.

**Selector:** `TAXIDO_GOPAY_NATIVE_ADMISSION_FILE` je absolútna normalizovaná cesta mimo checkoutu,
súbor sa volá `native-admission.json` a obsahuje presne `budgetId` (kanonické UUID) a
`approvalReference` zhodnú s riadkom, najviac 1024 bajtov. Iba vyberá existujúce oprávnenie; limity sú
v DB. Chýbajúci alebo chybný súbor, nezhodný, vyčerpaný či uzavretý rozpočet odmietne nový CREATE.
Selector sa nekombinuje s approved-quote ani A/B journalom. Operátor ho publikuje atomicky v rámci
jedného filesystému; runtime ho smie čítať, ale nie nahradiť ani meniť rozpočet, počítadlá a
rezervácie. Efektívne ACL over na cieľovom hoste.

### Zatvorenie admission a dobeh prijatej práce

1. Zatvor nový CREATE na ingresse, odstráň selector a vlastníkom DB nastav
   `closed_at=clock_timestamp()` presne na schválenom riadku. Over, že nová CARD admission je
   nedostupná, a zaznamenaj uzavretie. Samotné odstránenie súboru nestačí.
2. Ponechaj privátne owner/admin čítanie, binding, worker, status, notifikácie a checkout konfiguráciu
   potrebnú na naviazanie platných autorizácií. Prijatý CREATE sa smie dokončiť. Pre UNKNOWN/REVIEW
   použi reconciliation; neistý CAPTURE nikdy nedostane konkurenčný VOID ani slepé opakovanie.
3. Worker zastav až pri nule READY, IN_FLIGHT, UNKNOWN a REVIEW finančnej práce, nenaviazaných
   autorizácií a otvorených holdov. Nevyriešené odovzdaj menovanému operátorovi. Schválenie, súčty,
   rezervácie a dôkazy ostávajú.

<a id="isolated-staging-activation-and-quote-approval-v47"></a>
## Izolovaná staging aktivácia a súhlas s quote (V47, V52)

Bežný staging preflight a CD sú provider-OFF. Operátor so samostatným oprávnením použije čistý profil
`staging`, DB s aktuálnou schémou (`SCHEMA_VERSION` v `preflight.py`), izolované Sandbox credentials a
HTTPS callbacky. `TAXIDO_GOPAY_STAGING_APPROVAL_REFERENCE` (8–80 znakov) je prevádzkové schválenie a
`TAXIDO_GOPAY_STAGING_APPROVED_GOID` sa rovná Sandbox GoID. Transport a worker sa zapínajú spolu;
checkout sa otvára len so selectorom `native-admission.json` vlastneným rootom, mimo Gitu, v reťazci
adresárov vlastnených rootom bez group/public zápisu (runtime skupina smie čítať). Approved-quote a
A/B journaly staging odmieta.

Po schválení hosta nastav pred štartom tento override:

```ini
[Service]
ExecStartPre=
ExecStartPre=+/usr/bin/python3 -B /srv/taxido-staging/ops/preflight.py --env-file /etc/taxido-staging/backend.env --jar /srv/taxido-staging/backend.jar --allow-staging-sandbox --check-db
```

Kontroluje aj otvorený vybraný rozpočet, TLS a runtime granty; nevyriešená práca musí mať trvalý
súhlas s quote a patriť vybranému Sandbox obchodníkovi. `--allow-live-config` sám tento režim
nepovoľuje (potrebný je navyše pre ostatné zapnuté funkcie). Preflight nevolá providerov. Staršie
záväzky dokonči v pôvodnom autorizovanom runtime skôr, než sem presunieš obchodníka.

1. Over V46 rozpočet obchodníka/kohorty.
2. Pre každý nový EUR quote operátor s rolou vlastníka migrácií vloží riadok do
   `taxido.sandbox_quote_approval`: `quote_id`, `budget_id`, `owner_account_id`, presné
   `amount_cents`, samostatnú `approval_reference` a `expires_at` nie neskôr než quote aj rozpočet.
   Runtime rola nemá priamy zápis; riadok je nemenný.
3. `allow_capture=true` len s výslovným súhlasom strhnúť toto cestovné po COMPLETED. Každé prijatie
   zahŕňa povolenie VOID rovnakej sumy. `allow_capture=false` je void-only beh: overená autorizácia
   ide do expirácie a VOID bez vytvorenia bookingu. **Staging REFUND je vypnutý**; potrebuje samostatný
   schválený kontrakt.
4. Spotrebovanie súhlasu, rezervácia a CREATE sú jedna transakcia; ak medzitým vyprší quote,
   schválenie alebo rozpočet, všetko sa vráti. Identický replay vráti pôvodný intent. Worker pred
   každým finančným POST overí spotrebovaný súhlas a presné centy. STATUS a reconciliation fungujú
   ďalej.
5. Pred zapnutím `TAXIDO_EARNINGS_SANDBOX_ENABLED` samostatne over V43 aktivačný čas a referenciu
   (`TAXIDO_EARNINGS_SANDBOX_ACTIVATION_AT`, `_ACTIVATION_REFERENCE`, `_POLICY_VERSION`).
6. **Drain:** najprv trvalo uzavri rozpočet, potom stiahni selector. Pri reštarte v drain režime
   vyprázdni selector a vypni checkout, ale ponechaj staging oprávnenie, obchodníka, provider a worker.
   Replay, binding, capture, void a reconciliation ostávajú dostupné, kým sa práca nevyrieši.

## Gate runner

[`Run-GoPaySandboxGate.ps1`](../../ops/staging/Run-GoPaySandboxGate.ps1) je interaktívny runner nad už
pripraveným izolovaným backendom; tunel neotvára a nenahrádza schválenia vyššie. Vyžaduje
`-EnableSandbox`, verejný HTTPS `-BaseUrl`, odlišný privátny `-AdminBaseUrl`, premenné
`TAXIDO_GOPAY_GATE_BASE_URL`/`_ADMIN_BASE_URL` (alternatíva parametrov),
`TAXIDO_GOPAY_GATE_CUSTOMER_ACCESS`, `_ADMIN_ACCESS` (krátkodobé bearer tokeny) a pre A-E aj
`TAXIDO_GOPAY_SANDBOX_REFUND_APPROVAL`.

```powershell
pwsh -NoProfile -File .\ops\staging\Run-GoPaySandboxGate.ps1 `
  -EnableSandbox -Scenario A-E -RouteFile C:\Temp\taxido-sandbox-route.json `
  -AdminBaseUrl http://127.0.0.1:8081 `
  -SecretFile "$env:LOCALAPPDATA\TAXIDO\GoPaySandbox\credentials.clixml"
```

`A-E` vytvára päť samostatných platieb a vyžaduje osobitné schválenie pre všetky: A autorizácia a
void, B capture po dokončení jazdy cez existujúci Driver lifecycle, C void pred capture, D zrušený
alebo odmietnutý checkout, E capture, plný refund, replay rovnakým kľúčom a odmietnutie druhého
refundu. Route súbor obsahuje len testovacie miesta v kontrakte `POST /api/v1/quotes`; cenu určuje
server. Na stagingu je refund vypnutý, takže E tam neprejde.

- Quote TTL sa nepredlžuje; neskorú autorizáciu rieši server trvalým void.
- Exit 0 znamená splnené aserty skriptu (predvolené `A` hlási iba `PARTIAL…REQUIRES_FINAL_AUDIT`),
  1 zlyhanie, 2 chýbajúce credentials, 3 chýbajúce oprávnenie/konfigurácia alebo existujúci journal.
- PASS vyžaduje ešte nezávislý audit DB a doručenia notifikácií. Zlyhaný beh môže nechať reálny
  Sandbox hold: nasleduj recovery, DB neresetuj.

Zaznamenaj len sanitizované hashe zdrojov/JAR/konfigurácie, ID intentov a operácií, overené stavy,
centy, časy a počty doručených notifikácií.

Offline kontroly bez providera (z koreňa repozitára):

```powershell
python -B -m unittest discover -s ops/staging -p 'test_preflight*.py' -v
python -B -m unittest discover -s ops/staging -p 'test_gopay05b_closed_ingress.py' -v
# Vyžaduje natívny nginx a voľné testovacie loopback porty.
python -B -m unittest discover -s ops/staging -p 'test_gopay_scenario_a_ingress.py' -v
```

Kontrolované lokálne regresie (`pwsh -NoProfile -NonInteractive -File`) v `ops/staging/`:
`Test-GoPay04CScenarioA.ps1`, `Test-GoPay05BScenarioB.ps1`, `Test-GoPay05BDriverLocation.ps1`,
`Test-GoPaySandboxTools.ps1`, `Test-GoPaySandboxGate.ps1`, `Test-GoPaySandboxTunnel.ps1`.
`Test-GoPaySandboxIngress.ps1` robí externé HTTP kontroly a medzi offline testy nepatrí.
`preflight.py --check-db`, runnery a launchery vrátane `-PrepareOnly` sa považujú za stavové operácie
a potrebujú samostatné povolenie.

<a id="txd-005006-operator-recovery"></a>
## TXD-005/006: operátorské recovery

Nenaviazaný CREATE, ktorý dokázal NOT_SENT a skončil `NOT_SENT_EXHAUSTED` alebo
`PREFLIGHT_VALIDATION`, sa lokálne uzavrie ako FAILED s REJECTED intentom. Uvoľní checkout recovery a
drain gate; operácia, audit a spotrebovaná rezervácia ostávajú.

1. Cez privátne operátorské spojenie sa prihlás ako ADMIN a pozri
   `GET /api/v1/admin/payments/gopay/backlog` a
   `GET /api/v1/admin/payments/gopay/intents/{intentId}`. Zaznamenaj UUID pôvodnej operácie a dôvod
   REVIEW. UUID intentu je merchant order reference.
2. Číselné payment ID získaj z autorizovaných záznamov obchodníka alebo cez GoPay podporu. Ak je
   neznáme alebo je kandidátov viac, nechaj REVIEW a eskaluj; pôvodný checkout a operáciu zachovaj.
3. `POST /api/v1/admin/payments/gopay/operations/{operationId}/review` s `Idempotency-Key`
   (16–128 znakov: písmená, číslice, `_`, `-`). JSON: `reason` (`LOST_CREATE_RESPONSE`,
   `STATUS_RECOVERY_EXHAUSTED` alebo `PROVIDER_SUPPORT_UPDATE`), `evidenceReference` (nepriehľadná
   referencia prípadu, 8–150 znakov `A–Z a–z 0–9 _ . / : -`, bez údajov zákazníka a credentials) a
   `providerPaymentId`. Pri už naviazanej platbe sa ID musí zhodovať; ID naviazané na iný intent sa
   odmietne. Cookie auth vyžaduje CSRF.
4. Odpoveď: `requestId`, `operationId`, `outcome`, voliteľné `observationId`. QUEUED je 202,
   VERIFIED/UNVERIFIED 200. Rovnaký request a kľúč výsledok iba prečíta; zmenené podanie potrebuje
   nový kľúč. Kým beží alebo čaká iný STATUS, je konflikt. Limit: 2 nové podania na intent a 12 na
   ADMIN za minútu.
5. Po overení skontroluj pôvodnú operáciu a receipt. VERIFIED znamená zhodnú autentifikovanú
   observáciu; pending stav môže REVIEW ponechať. Podanie nevie tvrdiť capture, void ani refund a
   neposiela finančnú mutáciu. Neskorá platná autorizácia ide existujúcimi pravidlami bookingu a
   expirácie.

Rýchly automatický STATUS končí po šiestich claimoch alebo keď sa do trojminútového rozpočtu nezmestí ďalšie
čítanie. Potom worker 14 dní od vytvorenia intentu pokračuje pomalými čítaniami (15 s až 1 h podľa veku). Známe ID v callbacku môže vyvolať jedno overené čítanie za minútu.
[Architektúra](../architecture/web-payment-intent-lifecycle.md#txd-005006-durable-recovery).

## Neisté operácie a monitoring

Metriky (na ingresse ich obmedz): `taxido.gopay.unknown.creates`, `pending.mutations`,
`expiring.holds`, `stuck.authorizations`, `oldest.pending.seconds`, `worker.errors`. Alarmuj dlho pred
konzervatívnym deadline capture (vytvorenie intentu + 4 dni); `expiring.holds` počíta posledných 6 h.

- **CREATE neznámy, bez provider ID:** operácia ostáva v REVIEW; zákazníka uvoľní expirácia quote, lebo hosted URL nedostal. V GoPay portáli alebo cez podporu hľadaj
  podľa UUID intentu; over obchodníka, prostredie, sumu, menu a existenciu holdu. Nový CREATE nie.
  Hold rieš schváleným postupom GoPay a zaznamenaj referenciu podpory. Neupravuj provider fakty,
  nevymýšľaj observácie a neresetuj UNKNOWN na READY.
- **Capture/void/refund neistý, ID známe:** nechaj bežať status reconciliation (po reštarte sa expirované
  lease vrátia ako UNKNOWN). Žiadny slepý POST. Po neistom capture stav AUTHORIZED neoprávňuje ďalší
  capture ani void/cancel/refund; ak sa nevyjasní, je to incident operátora.
- **Stratená odpoveď COMPLETE:** prečítaj pôvodný booking a platbu; capture už môže byť zaradený.
- **Zlyhaný binding:** autorizáciu zachovaj, worker znova overí stav a spôsobilosť; expirovaný alebo
  neplatný quote sa kompenzuje, neoživuje.
- **Úplný refund v GoPay portáli:** po overenom REFUNDED sa účtenka a zárobok zmenia na REFUNDED bez nového POST.
  Overenie spustí notifikácia; bez nej ho worker nájde pri dennej kontrole zaúčtovaných platieb (14 dní od vytvorenia).
- **Neočakávaný PAID alebo čiastočný refund:** REVIEW a schválený obchodný postup; nevytváraj booking,
  zárobok ani payout na zakrytie rozdielu.
- **Uviaznutý hold pred dokončením jazdy** potrebuje schválený cancel/void; refund po capture je
  samostatné oprávnenie (`POST /api/v1/admin/bookings/{id}/refund` s `approvalReference` a
  `Idempotency-Key`).

## Rollback a hranice dôkazov

Najprv vypni nový checkout. Reconciliation a kompenzáciu ponechaj, kým nie sú vyriešené všetky možné
holdy a pending operácie; časovač nesmie opustiť možný hold. Ak musíš vypnúť worker alebo credentials,
použi okamžite incident postup GoPay, lebo vypnutie softvéru hold nezruší. Nezahadzuj tabuľky,
neprepisuj migrácie, neresetuj volumes, nemaž finančnú históriu ani klientské recovery/Keystore dáta.

Testy s provider doubles a reálnou PostgreSQL nie sú reálny Sandbox gate; ani jeden nedokazuje
produkčné schválenie, prijatie peňazí, payout, správanie zariadenia ani vizuálne schválenie.

**Pôvod callbacku (otvorené, nenasadený návrh):** ingress vygeneruje vlastné request ID (prepíše
prichádzajúce), zaloguje UTC čas, pevný label, metódu, status, trvanie, bajty a alias session;
aplikácia zaznamená príjem s rovnakým ID a keyed HMAC referencie platby, bez query, tiel, tokenov a
IP hlavičiek od klienta. Loopback peer, `User-Agent`, `X-Forwarded-For`, `CF-Ray` ani
`CF-Connecting-IP` neautentifikujú GoPay. Verdikt môže zmeniť len dôveryhodná edge telemetria alebo
delivery záznam providera.

<a id="gopay-04a-isolated-local-osrm-proposal-and-scenario-a-approval-gates"></a>
## Vyradené V40 presety (Scenár A/B)

`Run-GoPay04CScenarioA.ps1` a `Run-GoPay05BScenarioB.ps1` odmietajú nové quote (#69). V40 nástroje
(`Start-GoPay04ALocal.ps1`, `preflight_gopay04a.py`, `preflight_gopay05b.py`,
`Prepare-GoPay05BManifest.ps1`, `Run-GoPay05BDriverLocation.ps1`, `Test-GoPay05BClosedIngress.ps1`
s `gopay05b_closed_ingress.py` a `verify_gopay04a_local.py`) sú viazané na pôvodné artefakty a nepatria
k aktuálnej schéme.

- Zachovaj pôvodnú V40 DB (container a volume `taxido-gopay-sandbox-f6b9cea152014bf6b0eb63ec8a131b11`),
  jej chránený adresár v `C:/Temp` a intent journaly. Neresetuj ich a nemigruj bez samostatného
  rozhodnutia. Posledný zaznamenaný stav: platby 3311227842 a 3311229350 CANCELED, bez capture a
  refundu ([STATUS](../STATUS.md)); nie je to aktuálny živý dôkaz.
- Recovery existujúceho journalu: operátorské API vyššie. Zatvorenie ingressu:
  `Run-GoPay05BScenarioB.ps1 -RunDirectory <dir> -StopIngress` alebo
  `Run-GoPaySandboxTunnel.ps1 -Action Stop -RunDirectory <dir>`. Guard odmietne zastavenie pri
  otvorenej platbe, holde, nedokončenej operácii, REVIEW alebo nedostupnom dôkaze; vtedy ponechaj
  connector, worker, operátorský prístup a DB. Po journale beh nikdy neopakuj.
- Merané návrhy pre OSRM cestu (nie schválenie): [route](../../backend/config/gopay-04a-route.draft.json) (1 376,2 m / 217,7 s),
  [tarifa](../../backend/config/gopay-04a-tariff.draft.json). Compose pre lokálny OSRM už v checkoute
  nie je ([historická verzia](https://github.com/jelgorn/TAXIDO/blob/60762a0241516de28c579eb96ce648c832ee3963/ops/staging/compose.gopay-osrm.yaml)).
  Staging preflight pripúšťa len routing `DISABLED` alebo `GOOGLE`; platené Google volania potrebujú
  vlastné schválenie a syntetické ceny sa s reálnym PSP nepoužívajú.
