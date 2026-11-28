# D2 — živé overenie a blokované brány

## DEMO-02-LIVE — navrhovaný rozsah, čaká na samostatné zadanie

1. Owner a DBA schvália host/DNS/CA, nový V45 PostGIS, oddelené roly, auditovaného ADMIN,
   syntetický Customer a Driver účet, vozidlo, privátne schránky a testovacie zariadenia.
   Potvrdiť build/podpis oboch APK, presný spoločný HTTPS API origin a oddelený reset web.
2. Zapísať pilot Bratislava/Economy, dostupné kategórie, schválené coverage cells a konkrétnu
   trasu pickup → VIA → dropoff, verziu tarify s účinnosťou, čerstvosť polohy, eligible
   vozidlo a maximálne počty pokusov, provider volaní, elementov, destinácií a náklady.
   Použiť 15 s serverovú platnosť ponuky, search/offer expiry a určiť stop podmienky.
3. Spustiť V45 baseline s vypnutými providermi a privátnym health/ADMIN. Oba podpísané
   APK otestovať cez zhodný HTTPS origin bez TLS výnimiek. Overiť login, refresh, logout,
   správny scope own/foreign a driver eligibility. Overiť negatívne trasy na mobilnom ingress.
4. Iba v explicitne povolenom Google okne overiť Customer Maps/Places výber a details,
   skutočnú cestnú Routes odpoveď, Matrix elementy/poradie a Driver guidance na zariadení.
   Overiť ETA/distance, permission denial, OFF/outage, explicitné ARRIVE/START/COMPLETE a cleanup.
   Skutočný quote a Matrix sa dajú overiť samostatne. Pre dispatch a guidance v aplikácii musí
   existovať legitímna owned CARD jazda v schválenom runtime. Plán musí pomenovať povolený zdroj
   takej jazdy. Ak chýba, celý live lifecycle ostáva BLOCKED. Finančný Sandbox E2E patrí do
   DEMO-13-V a potrebuje vlastnú autorizáciu.
5. Provider limity, členstvo, originy, callback a rollback preveriť pred štartom. Po dosiahnutí
   stropu/konca okna pozastaviť nové volania, vypnúť workers/providers podľa runbooku
   a zapísať iba sanitizované výsledky. FCM ostáva samostatnou bránou DEMO-08.

DEMO-02 zostáva BLOCKED / NOT_FULLY_VERIFIED. Offline konfigurácia a controlled výsledky sú
v [STATUS](../STATUS.md#demo-rc-01). DEC-02 zostáva PENDING. Pravidlá a V26 merania nižšie opisujú
historický D2 checkpoint. Pre spoločný Android runtime platí [V45 runbook](d2-staging-architecture.md).

### Kontrolný zoznam pred interným staging demom

| Brána | Schválenie a vstupy | Dôkaz a vypnutie |
| --- | --- | --- |
| Spoločný V45 runtime | Menovaní owner, Ops a DBA. Nová izolovaná DB a syntetický cohort. Oddelené `taxido_migration` a `taxido_app`, CA pre `sslmode=verify-full`, `validate → migrate → validate`, JAR a záloha pripnuté k revízii. Samostatný mobilný host, web/reset origin a GoPay return/callback host s presným DNS, SAN, CA chain, expiráciou a privátnym kľúčom mimo repozitára. | `nginx -t`, negatívne cesty, health iba na internej sieti, anonymná ochrana managementu, overenie certifikátu oboma APK, startup/shutdown a restore rehearsal. Na hoste overiť provider OFF a lokálny preflight zopakovať s autorizovaným read-only `--check-db`. |
| DEMO-02-LIVE | V oboch buildoch rovnaký `taxido.debug.baseUrl`. Potvrdiť podpisy, Economy cohort, Bratislavské coverage cells, tarifu/verziu/účinnosť a presné pickup → VIA → dropoff. Schváliť Customer Maps/Places, Driver Navigation a server Routes/Matrix v schválenom neprodukčnom projekte. Obmedziť Android kľúče na balík a certifikát, server kľúče na API a egress IP. Zapísať časové okno, quota, rozpočet a stop hranice. | Syntetický Customer, verifikovaný Driver, schválené/aktívne vozidlo a nástup v oprávnenej polohe. Doložiť reálny výber adresy, road route, ETA/Matrix a vedomú navigáciu na schválených zariadeniach. Pri chybe uzavrieť nové požiadavky a nechať dokončiť bezpečné existujúce lifecycle. [Provider konfigurácia](d2-provider-configuration.md). |
| DEMO-08-V | Oddelené Firebase projekty pre `eu.taxido.customer.debug` a `eu.taxido.mobile.debug`, presné project/package/podpisy, oddelená Android konfigurácia, serverový ADC a FID encryption key. Povoliť len schválený send interval a platformové testovacie účty. | Reálne doručenie obom APK v popredí, pozadí a po tape na fyzických zariadeniach. Overiť revokáciu, rotáciu FID, denial, blokovaný kanál, Doze/OEM a izoláciu. Pri ukončení zavrieť nové registrácie podľa potreby, vypnúť send a overiť dobeh. [FCM checklist](mobile-push-delivery.md#demo-08-v--predpoklady-a-dôkazy). |
| DEMO-13-V | DEC-02 schváli Sandbox merchant v3, operátora a časy, autorizované účty, quote UUID a centy/EUR, počet CREATE/CAPTURE/VOID a súhrnný finančný strop. Zdokumentovať vynútiteľný pevný finančný rámec alebo auditovaný trvalý limit pred otvorením. Sprístupniť presný return/callback len na schválenom HTTPS hoste. | Doložiť aktuálne S2S AUTHORIZED, jednorazový Booking, COMPLETE → jeden CAPTURE a S2S PAID/CAPTURED. Predcapture cancel → overený VOID. Väzbu intentu na Booking, callback provenance a finančné stavy zaznamenať v sanitizovanej evidencii. Uzavrieť nový CREATE a admission, zachovať worker a chránené read/status/callback cesty pre dobeh. Overiť nulu nevyriešenej práce, neviazaných autorizácií a otvorených holdov. [GoPay runbook](../operations/gopay-sandbox.md#demo-13-i-native-admission). |
| Monitoring a prevzatie | Menovaný dohľad nad health, DB/TLS, lease/queue, rate limits, provider budget a finančným backlogom. Schváliť dva fyzické telefóny, OS/OEM a bezpečný protokol so spolujazdcom alebo stojacim zariadením. | Uchovať UTC, testovaný checkout, hash a signer APK/JAR, verziu schémy, negatívne statusy a anonymizované počty. Zastaviť nový ingress, skontrolovať dobeh a vyhodnotiť obnovu alebo odvolanie kľúčov. Vizuálny a produktový GO evidovať samostatne v DEMO-12. |

## Historický D2B / D2-LIVE checkpoint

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
