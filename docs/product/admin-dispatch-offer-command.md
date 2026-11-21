# I14 — Secure ADMIN Dispatch Offer Command

Historický kontrakt I14. Aktívny backend vytvára ponuky výlučne automaticky podľa [ADR-003](../architecture/adr-003-postgis-automatic-dispatch.md).

Základ `dev` / `6721fc9`. I14 používa existujúci Dispatch agregát a spoločné create jadro.
Nepridáva matching, autoaccept, nové rezervácie pri create ani frontend.

## HTTP kontrakt

`POST /api/v1/admin/dispatch/offers`, `Content-Type: application/json`.

```json
{"bookingId":"UUID","driverId":"UUID"}
```

Prípustné sú iba dve povinné UUID reťazcové polia v štandardnom 36-znakovom hex formáte.
Chýbajúce/null/neplatné UUID, pole namiesto objektu, chybný JSON a neznáme polia sú 400
`INVALID_REQUEST`. UUID sa validujú pred konverziou; skrátené UUID ani Base64 formát sa neprijímajú.
Existujúce globálne odmietnutie neznámych polí sa nemení. Nepodporované médium je 415
`UNSUPPORTED_MEDIA_TYPE`. Klient neposiela aktéra, vehicle/assignment, TTL, cenu, status,
routePreview, eligibleSnapshot ani force/skipEligibility.

201 znamená nový offer; 200 bezpečný replay. Obe odpovede vracajú `AdminOfferReceipt`:

| Pole | Typ / význam |
|---|---|
| offerId | UUID pôvodnej ponuky |
| bookingId | UUID objednávky |
| driverId | UUID adresáta |
| vehicleId | UUID serverom vybraného vozidla pri vytvorení |
| status | uložený OFFERED/ACCEPTED/DECLINED/EXPIRED/REVOKED |
| effectiveStatus | existujúci Dispatch read model vrátane neakčnej ponuky |
| actionable | aktuálna predbežná použiteľnosť ponuky podľa existujúcich pravidiel |
| createdAt | pôvodný UTC serverový čas |
| expiresAt | pôvodný serverový deadline ponuky |
| unavailabilityReason | string alebo null podľa existujúceho OfferView |
| created | true iba pri tomto novom vytvorení, false pri replayi |

**OFFERED nie je ASSIGNED.** Receipt nepotvrdzuje doručenie, prijatie jazdy ani rezerváciu.
Iba DRIVER accept vytvorí ACTIVE rezerváciu a prechod Booking → ASSIGNED.
Odpoveď nemá Location: ADMIN nemá oprávnenie na driver-scoped offer detail. Nevracia kontakty,
cenu, presný pickup, route preview, e-mail ani interné poznámky. Všetky odpovede majú
`Cache-Control: no-store` a chyby iba `{status,code,message}`.

## Authorization a transport

Existujúca security hranica `/api/v1/admin/**` vyžaduje ADMIN. Application use case
`DispatchService.createAdminOffer` navyše používa `IdentityAccountAccess.requireAdministrator`:
aktuálny principal, živá session, aktívny overený účet a aktuálna ADMIN rola v DB.
CUSTOMER, DRIVER, scoped Fleet MANAGER bez ADMIN a anonymný klient nemajú prístup.
Driver UUID neurčuje oprávnenie odosielateľa.

Cookie POST vyžaduje existujúci CSRF token. Overený Bearer používa pôvodné pravidlá;
mixed cookie + Bearer sa odmietne s existujúcim `AMBIGUOUS_CREDENTIALS`.
Žiadna nová security výnimka alebo klientsky actorAccountId. Anonymný POST bez CSRF môže byť
odmietnutý už CSRF filtrom ako 403 CSRF_INVALID; neplatný/expírovaný Bearer je 401 UNAUTHENTICATED.

## Audit a V23

V12/V13 CHECK povoľoval creation iba so SYSTEM aktérom; skutočný ADMIN účet nebolo kam uložiť.
Preto V23 `V23__admin_dispatch_creation_audit.sql` pridáva nullable `actor_account_id`
s FK na Identity Account a rozširuje iba existujúci auditný CHECK:

- Nový ADMIN OFFER_CREATED: actor_type ADMIN, neprázdny actor_account_id, actor_driver_id null.
- Historický/interný SYSTEM OFFER_CREATED: oba actor identifikátory null.
- DRIVER ACCEPT/DECLINE: pôvodný actor_driver_id; actor_account_id null.
- SYSTEM EXPIRE/REVOKE: oba actor identifikátory null a pôvodné reason pravidlá.

Offer/driver vzťah zostáva composite FK; booking je naviazaný cez Offer.
Timestamp je ten istý serverový čas ako create. Existujúce unikátne create/exit indexy a V19
history trigger sa nemenia. Pri replayi sa audit nevytvára. V1–V22 sa nemenia a historické
SYSTEM riadky sa neprepisujú. Audit zostáva append-only pre runtime.
Existujúci SELECT/INSERT table grant zahŕňa nový stĺpec; nepridáva sa žiadny grant,
UPDATE/DELETE/DDL oprávnenie ani index.

## Idempotencia, response loss a disabled režim

Primárny kľúč retry je trvalá business dvojica `(booking_id,driver_id)` s existujúcim UNIQUE.
Jedna dvojica má jednu definitívnu ponuku vrátane terminálnych stavov. Nevzniká nová
idempotency tabuľka ani nepersistovaný Idempotency-Key.

ADMIN vetva po získaní Fleet/Accounts/Booking zámkov a opätovnej authorization najprv
vyhľadá existujúcu dvojicu. Replay vracia 200 s pôvodným UUID, vozidlom, časmi a aktuálnym
read stavom aj po OFFLINE, zrušení objednávky, prijatí/odmietnutí/expirácii/revokácii ponuky.
Nemení TTL, stav, audity ani kapacitu. Aktívny druhý ADMIN môže pôvodnú dvojicu overiť;
pôvodný creation actor zostáva zachovaný. Neautorizovaný aktér nemôže vykonať ani replay.

Po HTTP timeoute klient vykoná explicitný retry rovnakej dvojice. Ak prvý pokus commitol,
dostane 200; ak sa rollbackol, nový pokus môže vytvoriť ponuku s 201. Žiadny automatický POST loop.

`taxido.dispatch.offers.enabled=false` zostáva bezpečný default. Nový offer sa nevytvorí
(409 `DISPATCH_DISABLED`). Autorizovaný replay existujúcej dvojice funguje aj pri disabled.
Vypnutie tvorby ponúk nemení pôvodnú politiku už existujúcich offer/accept operácií ani
ich spätne nerevokuje. Receipt preto používa existujúci OfferView actionable/effectiveStatus;
`created=false` vždy znamená reconciliation, nie nové doručenie.

## Spoločné jadro, eligibility a zámky

`offer(...)` a `createAdminOffer(...)` používajú jedno private create jadro. Trusted cesta
zachováva SYSTEM audit a pôvodné eligibility-first retry správanie. Existujúce trusted testy
používajú aj vytvorenie neakčnej ponuky pre busy kapacitu; táto historická interná semantika
zostáva. Nový HTTP ADMIN command pri obsadenej kapacite nevytvorí žiadny offer.
Accept naďalej vždy kontroluje a rezervuje kapacitu atomicky.

Nový create znovu vyžaduje Booking SEARCHING/CASH, aktívneho CUSTOMER, neuplynutý deadline,
Dispatch enabled, aktuálny DRIVER účet/rolu, APPROVED a online profil, aktuálny assignment,
APPROVED active vozidlo správnej kategórie a Fleet kontext: obe strany nezávislé alebo rovnaká
aktívna flotila. Nullable Booking deadline zostáva prípustný podľa existujúcej politiky.
I13 eligibleSnapshot sa nikdy neprijíma ako vstup alebo oprávnenie.

Poradie zámkov:

1. Shared Fleet advisory context.
2. Zoradené distinct Accounts: CUSTOMER owner, DRIVER account a skutočný ADMIN.
3. Booking row a prvé vyhľadanie pôvodnej dvojice.
4. Driver row a refresh; Vehicle row. Replay refreshne súčasné zdroje bez vyžadovania ich eligibility.
5. Opakované pair read / ACTIVE capacity kontrola pri novom create / Offer INSERT a creation audit.

Account lock sa nikdy nezískava pred Fleet context. Existujúci dvojargumentový lockContext
ostáva pre accept/decline; ADMIN rozširuje rovnaký sorted-account postup. ADMIN authorization
sa overí pred commandom, po čakaní na Accounts/Booking, po Driver/Vehicle a pred INSERT.
Booking readiness/deadline sa znovu overia po resource lockoch. Capacity read sa vykoná pod
Driver/Vehicle lockmi, ktoré používa aj accept. Booking lock serializuje dve tvorby tej istej
dvojice a create-vs-cancel/expire/accept. Rôznym vodičom možno ponúknuť rovnakú objednávku;
iba úspešný accept získa rezerváciu a konkurenčné ponuky sa stanú neakčné.

ADMIN transakcia je READ_COMMITTED, read-write; nastaví iba transaction-local PostgreSQL
`lock_timeout=5s`. Lock timeout/DB nedostupnosť vracia bezpečné 503 `DISPATCH_UNAVAILABLE`;
unikátne alebo integritné konflikty bezpečné 409 `OFFER_STATE_CONFLICT`.
Eligibility vracia pôvodné 409 kódy, nie 500. Audit aj Offer sú v jednej transakcii a chyba
auditu rollbackne oba. Počas commandu sa nevolá externý HTTP provider. Nezavádza sa lock framework,
Redis, broker alebo scheduler. Neskoršia zmena eligibility môže ponuku zneakčniť; driver read/accept
ju znovu overujú a reconciliation worker zostáva vlastníkom uzatvárania stale ponúk.

## Testy a evidencia

Nová `AdminDispatchOfferIntegrationTest` používa vlastnú disposable PostgreSQL Testcontainers DB,
runtime `taxido_app`, syntetické identity/sessions a lokálny OSRM stub. Produktové profile,
quote/booking, onboarding/approval/assignment, I12 presence, I13 discovery, ADMIN create aj
DRIVER accept idú cez HTTP. Medzi discovery a create nie je interný offer bridge.
Samostatný E2E potvrdzuje 201 → 200 retry → driver read/accept → ASSIGNED, jedinú ACTIVE
rezerváciu a jeden správny ADMIN creation audit. Offline Identity/ADMIN setup je výslovný infra krok.

Testy pokrývajú strict request/PII/no-store, cookie CSRF/Bearer/mixed credentials, živú rolu/session,
eligibility/kapacitu/Fleet, disabled a historické replays, rollback, FK/CHECK/unique/append-only,
clean migráciu aj V22 upgrade so SYSTEM/DRIVER/SYSTEM-exit históriou bez prepisu dát.
Response-loss test zadrží servlet odpoveď až po commite, potvrdí riadky z druhého spojenia,
vyvolá skutočný HttpClient timeout a overí jediný receipt pri retry.

Concurrency: duplicitné POST, dvaja vodiči a konkurenčný accept, create proti cancel/expire,
OFFLINE, driver/vehicle suspension, assignment end a Fleet deactivation. Deterministické testy
pozorujú reálny PostgreSQL lock wait cez pg_blocking_pids a počas neho revokujú ADMIN rolu/session,
menia deadline/availability; osobitne kontrolujú authorization a deadline po Vehicle lock wait.
Lock-timeout test drží skutočný Booking lock až po bezpečné 503 a overí nulové zápisy.

Výsledky behov, konkrétne concurrency scenáre a zmenené súbory: [evidencia](admin-dispatch-offer-evidence/README.md).
Reprodukcia: existujúci Linux Maven runner s Docker socket, `TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal`
a anonymným Linux target volume podľa [runbooku](google-routes-pricing.md).
Po cielených testoch `sh mvnw -B -ntp verify` bez skip flagov vrátane JAR repackage.
Pôvodné testy sa neodstraňujú; latest-schema assertions sa posunú na V23, pevné historické targety zostanú.

## Obmedzenia a nadväznosť

Žiadne GPS, matching, autoaccept, forceAssign, platby alebo customer PII. HTTP command nepotvrdzuje
push doručenie vodičovi; existuje driver polling. Snapshot receipt môže po odpovedi zastarať.
I16 web operátor a I17 driver UI zostávajú mimo scope. I19 má teraz HTTP-only create/accept rez,
kompletný klientsky/register-to-completion gate zostáva jeho vlastnou etapou.
Historické I12/I13 dôkazy sa neprepisujú. Bez nového worktree, PR, Actions alebo produkčného deploy.
