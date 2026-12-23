# D1 — live a komerčné pilotné brány

## FINOPS-PROD-REVIEW

**OPEN — BLOCKING BEFORE COMMERCIAL LAUNCH.** Platí pre komerčný release bez ohľadu na
pripravenosť súčasného lokálneho rozpočtu. Dovtedy platí
[FINOPS-DEC-01](google-routes-pricing.md#finops-dec-01--free-tier-only).

- [ ] Vlastník schválil nový mesačný finančný rozpočet a aktuálny Google cenník.
- [ ] Reálne merania tvoria model spotreby pre serverové aj klientské SKU, vrátane retry, špičiek a prelomu mesiaca.
- [ ] Alokácie sú rozdelené medzi DEV, STAGING, PROD a ostatné projekty účtu. Produkčné limity zodpovedajú schválenému rozdeleniu.
- [ ] Sú overené API kľúče, obmedzenia, kvóty, monitoring a postup nápravy, vrátane CLOUD-01.
- [ ] Prešiel load test a kontrolovaný E2E s doloženými meraniami.
- [ ] Vlastník projektu samostatne schválil komerčnú aktiváciu.

Dátum auditu 28. 10. 2026. D1-TECH PASS nikdy nemení tieto brány na GO.
Bez explicitného schválenia a konfigurácie sa live test nevykonáva; stav je BLOCKED/NEOVERENÉ,
nie FAIL za chýbajúci opt-in. Aktuálny readiness eviduje ownerov a blockery.

## Kontrolovateľný D1-LIVE checklist

| Gate | Vstup a vykonanie | Akceptovateľný dôkaz | Aktuálny stav |
|---|---|---|---|
| L-ROUTES | Staging Cloud projekt, povolené Routes API/billing, serverové IP/API restrictions, secret mimo klientov, schválená slovenská coverage | Skutočná trasa/ETA pre pickup/VIA/dropoff, provider outage, kvóty/alerts a billing export podľa SKU | BLOCKED: bez schválenej konfigurácie a opt-in |
| L-MATRIX | Staging server identity, Matrix TRAFFIC_AWARE, počet origins×destinations, Pricing rezerva | Reálne dve ETA a sekvenčné decline→B; project quota a AD03 persistent budget sa merajú oddelene | BLOCKED: bez schváleného projektu/credentials |
| L-NAV | Samostatný Android key; package + signing SHA-1, Navigation SDK povolené, billing a Terms | Terms súhlas/odmietnutie, init, route OK, natívna mapa, turn-by-turn/audio, VIA/cleanup a billing usage | BLOCKED: keys prázdne, bez opt-in |
| L-FCM | Firebase projekt + Android app, schválený podpis, app konfigurácia; backend ADC/IAM identity, šifrovací key | Device registration, provider acceptance **aj pozorované doručenie**; tap→/me+bearer GET; expired/no-delivery/denial | BLOCKED: bez projektu/app/ADC, handler injection nie je live delivery |
| L-PHYSICAL | Schválený telefón a testovacia trasa; testujúci spolujazdec alebo bezpečný stojaci test | Nižšie uvedená fyzická/OEM matica so skutočnými časmi a výsledkami | NEOVERENÉ: pripojený je iba API37 emulator |
| L-DELIVERY | Schválený staging SMTP a doručovanie/recovery | Prijatý verification email, retry/outage, bez PII v logoch | BLOCKED: iba Mailpit |

Presné existujúce property a rollout/rollback:
[AD03](../operations/dispatch-rollout.md), [Google Navigation](../operations/google-navigation.md),
[MD01](../operations/mobile-push.md), MD02.
Live staging musí mať TLS; development cookie pravidlá z lokálneho dema sa neprenášajú.

## Fyzický Android/OEM test protokol

Pre každý telefón zaznamenať model/OEM, API, build SHA, app variant/signing cert identifikátor,
backend deployment, policy, dátum a testera bez secret/PII. Nepoužívať API37 emulátor ako OEM dôkaz.
Výsledok každej položky PASS/FAIL/BLOCKED/NEOVERENÉ, skutočné trvanie, očakávanie a sanitizovaný dôkaz.

1. Čistá inštalácia podpísanej staging app; login/refresh, server revocation a logout.
   Overiť Keystore ciphertext, príslušnosť účtu, neprítomnosť plaintext credentials a vypnutý backup;
   hardware-backed podporu zmerať na konkrétnom zariadení, nepredpokladať ju.
2. Schválený driver/vehicle/Fleet → ONLINE → vedomý MD02 START. Presná aj približná location permission;
   Android13+ notification grant/deny/channel-block. ONLINE bez receipt nesmie znamenať GPS READY.
3. GPS v pohybe: accuracy, observedAt/receivedAt freshness a matchability agregáty.
   Po GPS off, permission revoke, OFFLINE a STOP nesmú pribúdať uploady; prirodzená expiry odstráni eligibility.
4. Oddelené úseky **15 min foreground + 15 min zamknutý screen + 15 min background + 15 min Doze/battery saver**,
   celkovo 60 min podľa schváleného plánu. Zaznamenať intervaly a zmeny battery/thermal/CPU/RAM,
   percento času stale, upload success ratio; netvrdiť SLA z krátkeho emulátorového testu.
5. Reálny FCM send počas foreground, background a screen lock; pozorovať notifikáciu,
   tap→čerstvý GET, výslovný ACCEPT v okne, expired push disabled action, nedoručený push/polling fallback.
6. Navigation Terms/init/route/guidance PICKUP→VIA→DROPOFF. Screen lock/audio, mute/STOP,
   provider failure/reroute; navigačný arrival nesmie poslať ARRIVE/COMPLETE. GPS a audio nesmie obsluhovať vodič počas jazdy.
7. Wi-Fi↔mobilné dáta, airplane/network loss pri ACCEPT a pending COMPLETE; process death a opätovný štart.
   Žiadny automatický unsafe replay. Pôvodný COMPLETE A musí ponechať novú aktívnu B.
8. Reboot, Task Manager Stop, force-stop, location/notification revoke a OEM battery restrictions;
   bez automatického obnovenia GPS súhlasu. Nový vedomý START až po fresh reads.
9. Logout a účty A→B, oneskorený push/callback zo starého účtu, sessions revocation;
   žiadny starý kontakt, route alebo GPS owner. Overiť crash/ANR/thermal a spotrebu po ukončení.
10. Tester obnoví nastavenia battery/Doze/permissions, ukončí vlastné testy a odstráni syntetické dáta
    podľa retention. Nepublikovať logcat s tokenmi, FID, telefónmi alebo súradnicami.

## Distribúcia a bezpečnosť

Pred pilotom potrebujeme versionCode/versionName plán, release HTTPS/provider konfiguráciu,
uvoľnený signing proces mimo Git, podpis a overenie certifikátu, Play App Signing/upload key postup,
AAB/internal testing track a kontrolovanú distribúciu. Unsigned assembleRelease ani bundleRelease nie sú store-ready.
Zachovať Navigation LICENSE/NOTICE, JNI a SDK callbacky. R8/ABI/resource shrinking skúšať osobitne
s release smoke na podporovaných ABI; neodstraňovať triedy podľa odhadu. Znovu overiť consumer rules,
Terms/attribution a SDK/API kompatibilitu po každom upgrade.

COMMERCIAL PILOT potrebuje explicitný podpis vlastníkov bezpečnosti a prevádzky:
TLS/secrets/role audit, backup/restore/RPO/RTO, monitoring a incident/support/on-call postupy,
privacy policy/Data Safety/location-purpose/FGS Play deklarácie a retention,
právna spôsobilosť taxislužby/vodičov/vozidiel, schválené reálne tarify, CARD-only platby za nové jazdy, doklady a rekonciliácia,
podpísaná distribúcia a dostatočná spoľahlivosť fyzického pilotu. Toto nie je právne schválenie.

### Google Play – poloha vodiča (otvorené)

Aplikácia používa location foreground service, ktorú vodič spúšťa z viditeľnej obrazovky.
`ACCESS_BACKGROUND_LOCATION` sa nepridáva a zber neobnovuje prihlásenie, boot, reštart procesu ani FCM.
Pred distribúciou treba:

- overiť typ foreground service a oprávnenia v podpísanom merged manifeste,
- vyplniť FGS deklaráciu v Play Console: používateľom spustené zdieľanie polohy pri čakaní na jazdy;
  dopad prerušenia je expirácia GPS a možná strata ponuky,
- dodať demonštračné video (ONLINE → oprávnenia → notifikácia služby → pozadie/zámok → návrat → STOP),
- zverejniť privacy policy s účelom, príjemcom a retenciou polohy vrátane záloh a vyplniť Data Safety,
- overiť odmietnutie, zastavenie a obnovu v distribuovanom builde bez testovacích vstupov.

## Nákladové vstupy bez vymysleného mesačného rozpočtu

| Položka | Samostatná merateľná jednotka / potrebný vstup |
|---|---|
| PostgreSQL/VPS | Inštancia, vCPU/RAM/disk, zálohy, retention, egress a restore; ponuka konkrétneho hostingu |
| Server Routes | Compute Routes requests podľa použitej SKU a retry; nie Matrix elements |
| Matrix ETA | Origins×destinations a všetky pokusy/roundy, TRAFFIC_AWARE feature/SKU; AD03 DB quota counters |
| Google Navigation | Requested destinations/Navigation Request SKU, nové route requests vrátane restartu |
| Maps/Places web | Map loads a konkrétne Places request/session SKU; web D1-TECH live usage nemá |
| Firebase | FCM pricing je no-cost; súvisiaci compute/identity/logging/egress posúdiť osobitne |
| E-mail | Odoslané správy, deliverability/retry, doména; Mailpit nie je externý delivery rozpočet |
| Monitoring | Ingest, retention, metriky/logy/alerts a obsluha incidentov |
| Android distribúcia | Signing/key custody, store účet, test zariadenia a release práca |
| Domény/TLS | Doménová registrácia, certifikáty, proxy/hosting a obnova |
| Mapbox v3 alternatíva | Navigation MAU + active-guidance/free-drive trips alebo schválený unlimited plán; map/search a migrácia osobitne |

Overené oficiálne zdroje 28. 10. 2026: [Google pricing](https://developers.google.com/maps/billing-and-pricing/pricing),
[Routes billing a jednotky](https://developers.google.com/maps/documentation/routes/usage-and-billing),
[Firebase pricing](https://firebase.google.com/pricing),
[Mapbox v3 billing](https://docs.mapbox.com/android/navigation/guides/pricing/).
Produkčné objemy, zmluva, mena/daň a reálny billing export chýbajú; mesačný súčet sa nevypočítava.
Google vs. Mapbox TCO/quality zostáva [Issue #14](https://github.com/jelgorn/TAXIDO/issues/14).
D1 dodáva meranie artifactov a fake route calls/destinations; tie sa nezamieňajú za platenú spotrebu.
