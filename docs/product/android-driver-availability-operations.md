# MD02 — dostupnosť, stop/recovery a battery plán

[Vlastníctvo a implementácia](android-driver-shift-service.md), [policy](android-background-location.md),
[reprodukcia a výsledky](android-background-location-evidence/README.md).

## Diagnostika

| Pozorovanie | Význam / akcia |
|---|---|
| Server OFFLINE | Nie je eligible; vedomý I21 ONLINE command pred službou |
| ONLINE + GPS OFF/STALE | Žiadne potvrdenie dostupnosti; zapnúť službu alebo počkať na nový platný fix |
| STARTING | Android promotion/serverové preflight reads ešte nepotvrdili zber |
| RUNNING + SEARCHING/INACCURATE | Služba beží, ale GPS nie je serverom potvrdená |
| RUNNING + CONFIRMED | Platný receipt jednej vzorky; kompletnú matchability stále rozhoduje backend |
| NETWORK | Neoverený serverový stav, upload odpojený, bounded read recovery |
| SERVICE_INTERRUPTED | Android/permission/provider/server readiness odmietli pokračovanie; nový vedomý START |
| ACTIVE_RIDE | Dispatch collection sa skončila; ďalšie kroky v I22 |
| SESSION_INVALID | Bez ďalších uploads; bezpečný login/recovery pred novým START |

Súhlas/Service objekt neznamenajú available=true. Fleet/kapacita zostávajú serverové. Offer notifications
sú samostatné MD01 nastavenie; FGS s čerstvou GPS negarantuje live Firebase delivery ani prijatie ponuky.

## Stop/recovery matica

| Udalosť | Lokálny zber / server | Návrat |
|---|---|---|
| Activity PAUSE/STOP/screen off s aktívnou službou | Jeden FGS owner pokračuje podľa OS | UI iba pozoruje, neštartuje druhý stream |
| Activity recreate | Ten istý application/session owner | Čerstvé UI reads, bez nového GPS súhlasu |
| UI/notification STOP | Cancel listener + PUT, clear receipt/consent, odstráni FGS | Vedomý START; uložený bod prirodzene expiruje |
| Prejsť OFFLINE | Lokálny stop ešte pred pôvodným command; receipt/read rozhodne server | Neistota zostáva pending, nevymýšľať OFFLINE |
| Sieť/503/429 alebo vypršaná read lease | Upload pozastavený, žiadna offline queue | Read backoff max60 s; iba nová GPS vzorka |
| 401 | Koordinovaný I20 refresh, PUT sa nereplayuje | Neistá rotácia vedie na login; nová služba vedome |
| 403/role/epoch/account/logout/forget | Stop a clear | Nová overená session a vedomý START |
| Suspension/OFFLINE/vehicle/assignment loss/pending | Stop po serverovom overení | Vyriešiť stav/pôvodný command, fresh reads, START |
| Location permission revoke | AppOps/callback/watchdog alebo OS process death | Po povolení žiadne automatické GPS obnovenie |
| POST_NOTIFICATIONS revoke | OS môže zabiť proces; inak notification objekt/Task Manager zostáva | Žiadne automatické GPS obnovenie po process death |
| Provider vypnutý/nedostupný | Služba sa konzervatívne ukončí | Zapnúť lokalizáciu a vedome START |
| ASSIGNED/active-booking | Stop collection aj FGS | I22 funguje; COMPLETE nespustí GPS |
| Task Manager Stop/force-stop/low memory/reboot | Callback nemusí prísť; serverová expiry je bezpečnostná hranica | START_NOT_STICKY, bez boot/FCM/job obnovy |

Server prijíma/odmieta GPS podľa živých oprávnení pri každom PUT. Externú zmenu klient môže zistiť až
pri nasledujúcom reade/requeste. Stop nemôže zrušiť už committed upload. SQL current record nie je
neobmedzená história; jeho fyzické retention odstránenie je oddelené od okamžitej freshness expiry.

## DRV-DEVICE-02 — cielená diagnostika kontinuity

Debug APK poskytuje sanitizovaný tag `TaxidoLocation`; release ho nezapína. Neobsahuje
súradnice, session/account identifikátory, tokeny ani HTTP bodies. Nezapína ďalšieho GPS writera,
nemení observedAt, consent, provider interval, 30 s serverovú freshness ani eligibility.
Hostiteľ ho môže zachytiť cez `adb -s <serial> logcat -v epoch -s TaxidoLocation:D '*:S'`;
nečistiť cudzie logy. Screenshoty zostávajú OFF.

| Event | Čo rozlišuje |
| --- | --- |
| REGISTER / UNREGISTER | Životnosť pôvodného LocationManager listenera |
| CALLBACK | Skutočný provider (`gps` verzus `network`), fix `observedAt` a monotónny `fixNs`, prijatie callbacku `callbackNs`, presnosť a mock flag |
| COLLECT / DROP | Prijatie v existujúcom ownere a konkrétny dôvod zahodenia; neznamená HTTP |
| PUT_START / PUT_OK / PUT_ERROR | Čas pokusu/odpovede a korelácia cez fixNs; OK obsahuje pôvodný observedAt a serverový receivedAt/expiresAt |
| PREFLIGHT_START / OK / ERROR | Existujúce serverové overenie session, presence, vozidla a aktívnej jazdy; pokračovanie CPU/siete nezávislé od GPS callbackov |
| SESSION_REVALIDATION | Obnova session/revízie credentials; bez tokenov alebo identity. Dispatch provider ostáva registrovaný najviac do konca pôvodnej 15 s read lease, upload/receipt čaká na AUTHENTICATED a nové serverové čítania. Neúspešné čítanie alebo expirácia lease odber zastaví. |

`fixNs`, `callbackNs` a `atNs` používajú elapsed realtime toho istého bootu telefónu.
Serverový receivedAt je čas validácie/zápisu v transakcii, nie presný commit timestamp.
Read-only SQL polling zaznamená prvú viditeľnosť committed riadka s vlastným hostiteľským časom;
pri 1 s pollingu ide o hornú hranicu pozorovania, nie o presné meranie commit latencie.
Porovnať aj sanitizovaný čas posledného fixu v Android providerovi: ak napreduje bez CALLBACK,
skúmať OS delivery/permissions; ak nenapreduje ani provider, nevyrábať fix v klientovi.

Na tom istom mieste porovnať screen-on a aspoň 5 min locked pri pôvodnej battery konfigurácii,
potom samostatný locked úsek s výslovne povolenou dočasnou výnimkou iba pre tento debug package.
Uložiť pôvodný whitelist/timeout a obnoviť ich. Android battery exemption nie je dôkaz vypnutia
všetkých Samsung sleeping/deep-sleeping pravidiel. Zaznamenať nabíjanie a skutočný device-idle stav;
zhasnutá/AOD obrazovka nie je automaticky Doze. Bez forced-idle, nového WakeLock alebo zmeny
serverových limitov. Vonkajší satelitný fix vyžaduje skutočný `gps` callback, nie network provider.
Výsledok konkrétneho behu vlastní [STATUS](../STATUS.md#drv-device-02).

DRV-DEVICE-03 používa na meranie bez USB dočasný privátny HTTPS endpoint, debug trust anchor
obmedzený na jediný testovací host a firewall iba pre testovací telefón. Overiť hostname aj
certifikačný reťazec; žiadny trust-all, cleartext alebo verejný tunel. Používateľ telefón prenáša
manuálne; zhasnutie, unplug a skutočný idle stav overiť z Android power histórie po návrate.
Počas úseku nepoužívať ADB, forced-idle, nový WakeLock alebo battery výnimku. Lokálny bounded
logcat iba číta existujúci sanitizovaný tag a nie je druhý GPS writer. Po teste ukončiť helper,
FGS, dočasný endpoint/firewall a vlastný izolovaný runtime; CA/kľúče ani presné polohy nepublikovať.
Pokračovanie GPS odberu počas krátkej obnovy session nepredlžuje serverovú lease ani 30 s freshness.
Ak PUT s expirovaným credentialom vyvolá úspešný refresh, živá dispatch FGS zachová odber iba
v platnej lease a vyžaduje nové serverové čítania/nový fix. Pôvodný PUT sa nereplayuje. Samotná
401 bez úspešnej rotácie/stabilnej identity, 403 alebo zánik lease ostávajú stop podmienkami.

## Reprodukovateľné meranie výkonu a batérie

Na fyzickom schválenom telefóne aj emulátore vykonať oddelene 15 min foreground, 15 min zamknutý screen,
15 min background bez interakcie a 15 min Doze/battery saver. Intervaly sú test plán, nie SLA.
Pred každým úsekom zapísať API/build, model/OEM, thermal/battery saver stav, konektivitu, presnosť grantov,
čas začiatku/konca a verziu serverovej location policy. Použiť syntetické alebo schválené dáta.

1. Fresh fixture/login, ONLINE, vedomý START; skontrolovať ongoing notification a serverový receipt.
2. Baseline `adb shell dumpsys batterystats --reset` iba na vlastnom test zariadení;
   kontrola `dumpsys battery`, `dumpsys thermalservice`, `dumpsys activity services <package>` a `dumpsys cpuinfo`.
3. Odčítať privacy-safe agregáty fixov, PUT pokusov/úspechov, invalid/stale počtu, priemerného/max veku,
   network errors, read lease misses a stop reason. Bez súradníc, kontaktov, per-account telemetry alebo secrets.
4. SQL assertions: aktuálny record count, freshness a matchable projection, nie export presných bodov.
5. Po 15 min uložiť battery/CPU/thermal agregáty a FGS stav; vypočítať accepted ratio a percento času STALE.
   Emulator synthetic battery nie je fyzická spotreba ani OEM dôkaz. Porovnať aj approximate-only a provider loss.
6. Test-only Doze: `dumpsys battery unplug`, `dumpsys deviceidle force-idle`; overiť skutočný IDLE.
   Battery saver `settings put global low_power 1`. Nakoniec vždy unforce, low_power 0 a battery reset.
7. STOP, potvrdiť bez nových PUT a po 30 s expiry žiadny AD03 výber/nový SYSTEM offer.

Bez permanentného WakeLock, automatického whitelistu, presných alarmov alebo bypassov. Thermal throttling
a App Standby môžu zhoršiť fixy/sieť; musí sa ukázať STALE/NETWORK. APK neimplementuje obchádzanie OS.
Záznam skutočne vykonaných krátkych/15-min meraní je výhradne v evidencii. Nemerať/vykazovať batériové SLA
z predpokladov ani z toho, že Service prežila jeden scenár.

## Pilot a MN01

Pred pilotom samostatne schváliť fyzický GPS/OEM/thermal test, live Firebase, produkčné TLS/provider
kvóty, Play declaration/video/privacy a podpísanú distribúciu. Offline/locked device bez čerstvej GPS
nesmie byť prevádzkovo vydávaný za dostupný. Pri incidentoch najprv rozlíšiť session, permission/provider,
freshness, Fleet/kapacitu a delivery; nespúšťať retry storm a nerušiť prijatú jazdu.

MN01 má samostatne vybrať/licencovať navigačné SDK a zdôvodniť location lifecycle počas aktívnej jazdy.
MD02 nezavádza navigation/trip history/customer tracking ani automatický restart po COMPLETE.
