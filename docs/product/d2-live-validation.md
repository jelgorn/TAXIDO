# D2 — živé overenie a blokované brány

## DEMO-02-LIVE — navrhovaný rozsah, čaká na samostatné zadanie

Aktuálny cieľ je jeden izolovaný Spring/PostgreSQL 17 + PostGIS runtime so schémou V47,
dvoma debug APK a existujúcimi HTTPS hranicami. V46 rozpočet má CONTROLLED PASS. Cieľové
nasadenie, živá provider konfigurácia a fyzické overenie zostávajú neoverené. Nižšie uvedené
brány čakajú na samostatnú autorizáciu. Schválená produktová policy a otvorené konkrétne vstupy
sú v registri DEC.
[Produktový register](mobile-product-architecture.md#register-rozhodnutí-dec-01-až-dec-09) · [V46 evidencia](../STATUS.md#demo-pay-guard-01) · [Deployment runbook](d2-staging-architecture.md).

### Kontrolný zoznam pred interným staging demom

| Zodpovednosť | Čo musí byť pripravené pred príslušnou bránou | Akceptačný dôkaz a podmienka zastavenia |
| --- | --- | --- |
| **Vlastník projektu** | Potvrdí konkrétne identity 2 Customer + 2 Driver, vozidlá, coverage, testovaciu DPH, účinnosť tarify, konkrétnu finančnú a provider autorizáciu, operátora a zástup, PII pravidlá okrem už schválenej 5-minútovej retencie surového ride trackingu, stop protokol a zariadenia. Potvrdí host/DNS a custody credentials. Samostatne schváli provider-OFF deployment, jednotlivé quote/operácie, live okná a záverečný vizuálny a produktový GO. | Privátny schvaľovací záznam s verziou, zodpovednosťou a platnosťou. Bez potvrdeného okna a podmienok príslušná fáza zostáva uzavretá. |
| **Vývojár a DBA** | Pripnú checkout vrátane V47 diffu, JAR a oba APK vrátane signerov. Na schválenej izolovanej DB použijú `taxido_migration` pre validate → migrate → validate na V47 a `taxido_app` pre runtime cez TLS `verify-full`. Záloha a rehearsal restore, privátny auditovaný ADMIN a syntetické identity cez existujúci onboarding. Nastavia rovnaký `taxido.debug.baseUrl` oboch APK, existujúci web/reset origin a privátny SMTP, ak ho vyžaduje schválená verifikácia/reset. Overia profily, active Driver/vehicle, quote/ownership a OFF startup. Pri separátnej finančnej autorizácii DBA založí schválený V46 rozpočet a operátor použije jeho privátny selektor a pre každý quote pripraví V47 súhlas. | Offline preflight vrátane oboch Android konfigurácií a JAR-u, autorizovaný read-only `--check-db`, granty V47 a negatívne ingress cesty. Na finálnych artefaktoch login, refresh, logout a owner/foreign reads, Driver eligibility a povinné acceptance brány. Pri nesúlade uzavrieť ingress a zachovať dáta. [Runtime a onboarding](d2-staging-architecture.md). |
| **Google Cloud · DEMO-02-LIVE** | V existujúcom schválenom neprodukčnom projekte potvrdiť IAM, billing a iba potrebné Maps/Places pre Customer, Routes/Matrix pre Spring a Navigation SDK pre Driver. Oddeliť serverové kľúče od Android kľúčov. Mobilné obmedziť na konkrétny balík a signer SHA-1 aj potrebné API, serverové na Routes API a statickú egress IP. Schváliť coverage a stropy pre map loads, Places sessions/details, Routes requests, Matrix calls/elements a Navigation destinations. | Nezávislá Console kontrola API, kľúčov, kvót a rozpočtu pred opt-in. Overiť výber adresy, road route, Matrix a fyzickú guidance. Použiť existujúce adaptéry a legitímnu schválenú owned CARD jazdu pre live dispatch/navigation. Pri chybe, strope alebo konci okna zastaviť nové volania. [Provider konfigurácia](d2-provider-configuration.md) · [Google obmedzenia kľúčov](https://developers.google.com/maps/api-security-best-practices). |
| **Firebase · DEMO-08-V** | Potvrdiť schválené oddelené neprodukčné Firebase projekty/registrácie pre `eu.taxido.customer.debug` a `eu.taxido.mobile.debug`, presné package/project/appId/senderId a podpisy. Overiť HTTP v1, serverový ADC s minimálnym send IAM pre oba cieľové projekty, serverový FID encryption key a samostatné client configy. | Overiť reálne doručenie obom APK v popredí, pozadí a po tape, stale/foreign, denial, revokáciu, rotáciu FID, blokovaný kanál a Doze/OEM. Po okne zavrieť testovacie registrácie podľa plánu, zastaviť nové sendy a skontrolovať dobeh. [FCM checklist](mobile-push-delivery.md#demo-08-v--predpoklady-a-dôkazy) · [FCM HTTP v1 a ADC](https://firebase.google.com/docs/cloud-messaging/send/v1-api). |
| **GoPay · DEMO-13-V** | Potvrdiť Sandbox GoID a v3 preauthorization/CAPTURE/VOID schopnosti, oddelené credentials, presné HTTPS return/notification adresy a callback provenance. Podľa DEC-02/08 schváliť UUID a referenciu rozpočtu, cohort, okno, jednotlivé quote a operácie. Do záznamu uviesť už schválené stropy. Native selector a A/B journal majú oddelené režimy. | S2S AUTHORIZED → jeden Booking → COMPLETE → jeden CAPTURE → S2S PAID/CAPTURED na schválené centy. Dve samostatne schválené dokončenia a povolený predcapture VOID. Oddeliť callback dôkaz od S2S potvrdenia. Zatvoriť nový CREATE aj trvalo DB budget. Worker a owner/status/callback cesty ponechať na dobeh do nuly otvorených holdov, neviazaných autorizácií a nevyriešenej práce. [GoPay runbook](../operations/gopay-sandbox.md#demo-13-i-native-admission) · [GoPay v3](https://doc.gopay.com/). |
| **VPS, DNS a HTTPS · Ops** | Znovu použiť schválený VPS, nginx, existujúci Spring a podľa potreby existujúci Next web/reset. Potvrdiť mobilný API origin oboch APK, oddelené web/reset a GoPay ingress hranice, DNS, SAN, chain/expiráciu, obnovu certifikátov, privátne kľúče a firewall. Spring, DB, ADMIN a management nech sú privátne. Nastaviť logy bez secrets, contact/PII a raw provider payloadov. | `nginx -t`, DNS/SAN/chain a Android system trust na oboch APK vrátane negatívnej TLS kontroly. Presné allowlisty a negatívne cesty, privátny health, monitoring, obnova a rollback. Vypnúť nové vstupy pri chybe. Finančný dobeh má samostatný GoPay postup. [Ingress a deployment](d2-staging-architecture.md). |

**Poradie po príslušnom schválení:** najprv nefinančný preflight a izolovaný V47 runtime s providermi OFF. Potom DEMO-02-LIVE v schválenom Google okne a DEMO-08-V v samostatnej Firebase bráne. Časti mapovania a routingu bez platby možno overiť samostatne. Plný dispatch a guidance s legitímnou CARD jazdou sa koordinujú s DEMO-13-V až po osobitnej finančnej autorizácii. DEMO-12 integruje povinné dôkazy na rovnakých artefaktoch. AC-11 ostáva PARTIAL a vizuálny sign-off PENDING. [DEMO-RC-02](../STATUS.md#demo-rc-02) · [Finálny GO/NO-GO checklist](DEMO-PLAN-01.md#11-finálny-demo-gono-go-checklist).

Pred prvým deploymentom pripraviť konkrétny CI run/commit/JAR digest, staging Environment,
SSH host key, privátny host approval, oddelený migration secret a DB restore rehearsal.
**V43 a natívna finančná autorizácia.** STAGING-COMPAT-01 sprístupňuje V43 v čistom `staging`
po schválení Sandbox merchantu, V46 rozpočtu, V47 exact quote approval a earnings účinnosti.
Samostatne potvrdiť host a konkrétne prevádzkové podmienky podľa GoPay runbooku.
[Manuálny provider-OFF CD](d2-staging-architecture.md#manuálny-staging-cd-po-samostatnej-autorizácii).

## Historický D2B / D2-LIVE checkpoint

Nasledujúce sekcie zachovávajú pôvodné D2 postupy pre V26 vrátane vtedajšieho CASH scenára. Pre aktuálny CARD-only staging platí V47 checklist vyššie.

28. 10. 2026. **D2B / D2-LIVE: BLOCKED, nie GO.** V tomto behu nie je schválený staging projekt,
billing, credentials, doména/host, SMTP ani live opt-in. Žiadny cloud zdroj, fakturované volanie alebo
e-mail tretej osobe nebol vytvorený. Lokálne regresie sú výhradne D2A dôkazy.
[Config/IAM](d2-provider-configuration.md), [deployment](d2-staging-architecture.md),
[maximálne objemy](d2-cost-controls.md), [aktuálne výsledky](d2-evidence/README.md).

## Pred každým live oknom

Owner musí zapísať explicitné schválenie: projekt/pseudonym, fázu, čas od–do, tester, syntetický cohort,
schválenú slovenskú trasu/coverage/tarifu, presný request/element/destination strop, quota a peňažnú
rezervu. Príprava configu, `--allow-live-config` ani úspešný offline test nie sú takým schválením.
Schválenie jednej fázy nepovoľuje ďalšiu. Privátne manifesty obsahujú secrets/PII, verejná evidencia iba
čas, build SHA, počty, bounded outcomes a bezpečný project pseudonym. Žiadny raw HTTP/provider/logcat export.

Po naplnení configu preflight → DB runtime check → nezávislé Console IAM/API/restrictions/quota overenie.
Pri chýbajúcom alebo expirovanom schválení nepokračovať. Pred aktiváciou byť pripravený service zastaviť.
Všetky zmeny flags vyžadujú restart; nikdy automatické produkčné zapnutie po lokálnom PASS.

## Poradie a rollback

| Fáza | Aktivácia iba po schválení | Overenie | Rollback |
|---|---|---|---|
| 1. Schema/identity | DBA bootstrap + migrate/validate V1–V26, restore a ADMIN provisioning | Oddelený migration/runtime, runtime SQL, auditovaná syntetická ADMIN identita | Zastaviť rollout; ponechať schema, žiadne repair/down |
| 2. Baseline backend | Všetky príkladové flags false | Health/DB, HTTPS/cookie/CSRF, verejný ADMIN404 | Stop service/proxy; posledný V26-kompatibilný artifact |
| 3. Routes/Matrix samostatne | Routes GOOGLE; Matrix standalone nižšie; AD03/MD01 off | Skutočná trasa, dve platné odlišné ETA, kontrolované jednotky | Routing DISABLED, automatic.enabled=false, restart; revoke key ak incident |
| 4. Android Navigation | Iba debug staging Android key | Osem samostatných dôkazov nižšie | UI STOP, cleanup; prázdny key + rebuild/revoke, I22 zachovať |
| 5. Firebase registration | Registration true, send false | Skutočný callback/FID a bearer device receipt, vlastný účet | Registration false, logout/revoke podľa incidentu |
| 6. MD01 send | Push enabled true; batch1/maxAttempts1/sendInterval1s | Bounded outbox a acceptance; DEVICE_OBSERVED zvlášť | Send false + restart, bounded in-flight dobeh; cleanup zachovať |
| 7. AD03 | Offers/search/reconciliation/expiry true; automatic.enabled a workerEnabled true | Jeden cohort, jeden booking, limity env príkladu | Worker a automatic.enabled false + restart, reconciliation/expiry pre existujúce offers ponechať |
| 8. Spoločný tok | Len s predošlými gates a rozpočtom | React quote/booking → A decline → B offer → vedomý accept → I22 | Nevytvárať ďalšie bookingy; zastaviť nové workers, existujúcu jazdu riešiť I22/authorized recovery |
| 9. Ukončenie | Vypnúť AD03 a MD01, podľa incidentu registration/delivery/routing | Nové provider counts nerastú, leases skončili, DB invarianty, billing reconciliation | Secrets odvolať podľa potreby; žiadne mazanie auditov/budgetov |

Nie je per-driver allowlist pre MD01/AD03. Použiť samostatnú staging DB/projekt s presne dvoma schválenými
syntetickými vodičmi, žiadne reálne customer účty. Max-bookings-per-batch1 nie je cohort firewall.

## Routes/Matrix a dvojvodičský scenár

Plánovaná verejná slovenská trasa: **Bratislava hlavná stanica → Nivy**, pre Navigation voliteľne
VIA Hodžovo námestie. Pred live owner schváli presné bezpečné test body a coverage cells; túto vetu
nepovažovať za geokódovaný manifest alebo potvrdenie cestnej dostupnosti. Zariadenia na stojacej lokalite
alebo so spolujazdcom/testerom; žiadna obsluha telefónu vodičom počas jazdy.

1. Vypnuté AD03/push workers. Overiť Routes API enabled, egress IP key restriction, quota a coverage.
   Jediný CUSTOMER `POST /api/v1/quotes` z React UI použije **existujúci** GoogleRoutesRoutingProvider:
   DRIVE, TRAFFIC_UNAWARE, presný field mask vrátane legs. Zaznamenať HTTP outcome, platné road metrics
   a serverový quote/cenu zo staging tarify, bez súradníc/kontaktov. Retry0, max1 request; pri chybe STOP.
2. Nezávislá konfigurácia Matrix pred workerom: jeden schválený HTTP POST na
   `https://routes.googleapis.com/distanceMatrix/v2:computeRouteMatrix`, presne **2 origins × 1 destination**,
   DRIVE/TRAFFIC_AWARE, mask `originIndex,destinationIndex,status,condition,distanceMeters,duration,fallbackInfo`.
   Použiť privátny schválený request súbor a secret header file (0600), žiadny key v CLI/URL/history.
   Napr. curl `--retry 0 --connect-timeout 1 --max-time 4 --header @/run/taxido/matrix-headers`
   `--data-binary @/run/taxido/matrix-request.json --output /run/taxido/matrix-response.json` s uvedenou
   oficiálnou URL. Tieto privátne súbory owner pripraví podľa aktuálnej Matrix referencie;
   TLS sa neobchádza. Neprintovať response. Toto overuje provider config, backend adaptér preukáže krok4.
3. Obe ETA musia byť platné a odlišné, status/condition korelované indexom a bez fallbackInfo degradácie.
   Ak sú rovnaké alebo no-route, zapísať pozorovanie; žiadne vymyslené ETA ani neodsúhlasený ďalší request.
   Len nový schválený manifest/rozpočet smie meniť lokality. Samostatný smoke max1 call/2 elements.
4. Po ďalšom schválení: cez existujúce ADMIN HTTP pripraviť driver/vehicle/Fleet approvals/assignment
   a tariff, nie SQL business seed. Obaja DRIVER ONLINE a vedomý MD02 START s fresh GPS.
   CUSTOMER potvrdí jeden CASH booking z toho istého platného quote; po expiry nový quote znamená nový
   budget, nie tichý retry. AD03 scheduler cez **existujúci** GoogleRouteMatrixEtaProvider vytvorí
   jediný SYSTEM offer A; A vedome DECLINE → nový SYSTEM offer B → B vedome ACCEPT. Read-only audit:
   dva odlišné driver pairs, jediný aktívny offer, jedna ACTIVE rezervácia, žiadny ADMIN creation actor.
   Skutočná latencia/GPS môže zmeniť poradie; neposúvať čas v DB ani neinjektovať mock ETA.
5. Maximálne dve evaluation attempts, 1 radius round, 2 kandidáti, retries0 a persistent bookingElements4.
   Prvý round najviac2 elements, po decline typicky1; ledger konzervatívne rezervuje4. Restart budget
   neobnovuje. Samostatný Matrix smoke a AD03 majú spoločný project quota priestor, intervaly oddeliť.
6. 429/503/timeout: samostatné skutočné zlyhanie zaznamenať, bez nového offer/capacity a bez geometrického
   fallbacku. Úmyselne nevyčerpávať platenú quota; fault kontrakt sa v D2A overuje izolovanými testami.
   Po live výpadku provider PASS nerozširovať na fault PASS bez pozorovania. Neobmedzený retry zakázaný.

## Google Navigation8.0.0 — osem nezávislých dôkazov

Pri prázdnom staging key zostáva **NOT_CONFIGURED / BLOCKED**. Existujúci adaptér sa nemení.
Schválený key/package/SHA-1/API restrictions/billing, Terms a syntetická serverová jazda sú predpoklad.
Google SDK štartovať vedome v UI. Zvlášť zaznamenať:

1. Natívny `NavigationApi.getNavigator` init; Terms prijaté/odmietnuté bez automatického súhlasu.
2. Skutočný route callback OK, nie iba init/mapa/fake viewport.
3. Natívna Google mapa viditeľná s attribution.
4. Guidance spustené, inštrukcie/audio a bezpečné mute/STOP.
5. PICKUP/VIA/DROPOFF progression. Arrival callback nesmie poslať ARRIVE/START/COMPLETE.
6. Guidance bezpečne ukončené, aj pri hidden/permission/network/account strate podľa existujúceho ownera.
7. Listeners/viewport/resources cleanup, bez ďalšieho routingu pri recomposition/refresh.
8. Navigation Request SKU usage v Console/billing exporte pre rovnaký projekt/interval; čakať na export,
   dovtedy usage UNVERIFIED. Counter nie je faktúra.

Max2 route requests/3 destinations pri jednej VIA, bez reštartu. Nový explicitný štart/restart je nový
budget. Súčasný MN01 owner je foreground-only: screen lock guidance/audio nie je garantované a môže
odkryť reálny live blocker; nepovažovať MD02 locked GPS PASS za Navigation locked-audio PASS.
I22 ARRIVE/START/COMPLETE vždy samostatne a vedome. Žiadna automatická jazda podľa GPS.

## FCM — acceptance nie je doručenie

Aktuálny Firebase SDK používa skutočný FCM registrovaný FID (`onRegistered`), nie fake routing token.
Skontrolovať schválený Play-services emulator alebo fyzický telefón; emulator nenahrádza OEM gate.
Prázdne client config/ADC znamená BLOCKED, nie provider FAIL.

1. Android skutočne registruje inštanciu vo Firebase; bearer DRIVER PUT existujúceho device API vráti
   vlastný registration/context receipt. FID/proof/secret sa nikdy neexportuje.
2. AD03 SYSTEM offer atomicky zapíše MD01 event/outbox. Worker revaliduje platnosť a vykoná skutočný
   FCM HTTP v1 send cez ADC; zaznamenať bounded outcome a provider acceptance count/čas.
3. Tester nezávisle vidí oznámenie na zariadení a zaznamená čas/stav app. Iba to je **DEVICE_OBSERVED**.
   DB `ACCEPTED` mapovať v evidencii na **PROVIDER_ACCEPTED**, nie na delivery.
4. Notification tap → nový `/api/v1/auth/me` a autorizovaný `/api/v1/drivers/me/offers/{id}` GET;
   iba čerstvý actionable offer umožní vedomý ACCEPT. Žiadny autoaccept/polling/GPS start z FCM.
5. Samostatne zopakovať foreground, background, lock, expired offer, notification denial/channel block,
   logout, account switch A→B s oneskoreným signálom a nedoručenie/network loss. Pri expiry/denial/logout
   môže byť správny výsledok bez zobrazenej notifikácie; neoznačiť to za úspešné doručenie.
6. Každý variant má vlastné schválené objemy, maxAttempts1 a najviac jeden registration na driver v cohort.
   Nedoručenie nie je pokyn na ručný send storm. Pre ďalší pokus nový explicitný interval/approval.

## HTTPS/SMTP a fyzický/OEM

TLS smoke podľa deployment bodu12; kontrolovať cookie Secure/HttpOnly/SameSite, CSRF, same-origin,
session expiry/revocation, CORS denial, forwarding spoof, request size a timeouty na skutočnej doméne.
Bez domény/hostingu je transport BLOCKED. Nepridávať Android cleartext bypass.

SMTP owner dodá schválený provider/sender, DNS/SPF/DKIM/DMARC podľa providera, TLS chain, send-only
credentials a denný rate limit. Dočasne povoliť `TAXIDO_IDENTITY_DELIVERY_ENABLED`, syntetický účet na
**vlastnej kontrolovanej schránke** dostane skutočný verification email; overiť kód a login bez logovania
kódu/recipient. Existujúci queue claim robí max3 pokusy s 60 s medzi neúspešnými pokusmi, aplikačný
Identity rate limiter ostáva. Pri outage sa queued stav zachová; bez slepého resend alebo predĺženia TTL.
Zaznamenať recovery a absence tokenov v logoch. Mailpit je iba lokálny D2A sink bez relay.

Fyzický gate vykonať **presne podľa [D1 protokolu, kroky1–10](d1-pilot-gates.md#fyzický-androidoem-test-protokol)**:
čistá staging inštalácia/signing/Keystore/login-refresh; permissions; ONLINE+MD02; GPS foreground/lock;
15 min foreground +15 lock +15 background +15 Doze/battery saver; FCM; Navigation guidance/audio;
sieťové výpadky/process death/restart; force-stop/reboot/revoke; logout/account switch a cleanup.
Bez schváleného fyzického telefónu/podmienok test nespustiť. Emulator synthetic GPS/battery nie je OEM PASS.

### DEMO-INGRESS · hostový smoke a 30-minútový SSE beh

Po príprave schválenej release sady a hostu zaznamenať release SHA, identitu APK, jeho HTTPS origin,
verziu nginx a SHA-256 účinnej konfigurácie vrátane include súborov. Na hoste spustiť `nginx -t`
a z telefónu overiť DNS, TLS reťaz a dôveru APK v certifikát servera. [#94](https://github.com/jelgorn/TAXIDO/issues/94) · [#66](https://github.com/jelgorn/TAXIDO/issues/66)

1. Cez HTTPS origin dodanej Driver APK overiť `GET /api/v1/drivers/me/readiness`. Pripravený vlastný
   Driver účet má dostať 200, chýbajúci alebo neplatný bearer 401 a Customer/Admin 403.
   HEAD, POST, prípona, zakódovaná cesta a query variant majú dostať 404 z mobilného ingressu.
   Samostatne na webovom origine overiť Customer session, cookie/CSRF a čítanie cez Next → Spring.
2. V spoločnom 30-minútovom behu pre #54/#55/#108 použiť syntetické udalosti a session platné
   počas merania. Obnovu bežnej session overiť samostatne. Overiť Driver a Customer SSE cez
   Android bearer ingress a Customer SSE cez webový cookie ingress.
   Zachytiť čas vzniku udalostí a prijatia rámcov klientom počas otvoreného streamu.
   Porovnať odstupy heartbeatov s účinným timeoutom nginx. Predvolené hodnoty sú 15 s a 45 s.
3. Po prerušení pripojenia a potom po schválenom reštarte jedinej backend JVM so zachovanou DB
   overiť reconnect s posledným aplikovaným kurzorom. Pri resync alebo obnove session overiť
   nový snapshot, doručenie udalostí po obnove a stav jazdy z autoritatívneho čítania.
4. Z privátneho monitoringu zaznamenať čas od FIN, RST a timeoutu po návrat `taxido.realtime.connections`
   na východiskovú hodnotu, uvoľnenie zdrojov po reštarte a prijatie nového streamu. Uviesť počty
   vzoriek, skutočné latencie doručenia a reconnectu, maximálny odstup heartbeatov, počet spojení
   a účinné limity. Evidencia má obsahovať iba identitu zostavy, stavy a časy bez tokenov,
   surových kurzorov a polohy. Meranie 200 vodičov patrí do [#36](https://github.com/jelgorn/TAXIDO/issues/36).

[Transport a rollback](../architecture/adr-005-transactional-realtime.md#staging-ingress-pre-rt-ingress) ·
[Stav overenia](../STATUS.md#demo-ingress)

## Otvorené gates a ďalší krok

| ID | Aktuálny stav / presná prekážka | Nasledujúci krok / zodpovednosť |
|---|---|---|
| D1-L01 / D2-ROUTES | BLOCKED: bez schváleného Google projektu, billing, server key, coverage a opt-in | Google + ops owner: restrictions/quotas/manifest a kroky Routes/Matrix |
| D1-L02 / D2-NAV | NOT_CONFIGURED/BLOCKED: bez staging Android key/package-SHA1/billing opt-in | Google + Android owner: osem dôkazov, vrátane SKU a locked-screen limitu |
| D1-L03 / D2-FCM | BLOCKED: bez schválenej Firebase app/ADC a live approval; delivery nepozorované | Firebase/IAM + tester: registration→send→nezávislé pozorovanie→tap→fresh GET |
| D1-L04 / D2-OEM | NEOVERENÉ: fyzický telefón ani bezpečné podmienky neboli dodané | Android/test owner: celý 60-min D1 protokol |
| D1-L05 / D2-TLS | BLOCKED: chýba schválená staging doména, host a cert | Hosting/security owner: deployment + externý TLS/cookie smoke |
| D1-L05 / D2-SMTP | BLOCKED: chýba schválený SMTP provider/sender/schránka | SMTP owner: TLS/delivery/outage/recovery |
| D2-DB-ADMIN | BLOCKED pre nový staging: lokálny first-ADMIN bootstrap nie je staging provisioning | DBA/security owner: schválený restore/provisioning, bez obídenia V20 |
| D2-IAM-USAGE | UNVERIFIED: offline shape nemôže overiť cloud policy/usage/backup restore | Account/DBA owner: Console kontrola, autentifikovaný smoke, billing export a restore dôkaz |

Owners sú roly na pridelenie, nie vymyslené konkrétne osoby. COMMERCIAL PILOT zostáva NO-GO aj po D2B:
vyžaduje právne, security/privacy, CASH/doklady, signing/Play a prevádzkové schválenia D1 checklistu.
