# MD02 — Android location Foreground Service a policy audit

Audit oficiálnych zdrojov: 27.–28. 10. 2026. Projekt naďalej používa minSdk 26, compile/targetSdk 37,
Gradle 9.6.1, AGP 9.4.1, Kotlin 2.4.21. [Implementácia](android-driver-shift-service.md),
[aktuálne gates](android-background-location-evidence/README.md).

## Pravidlá a kompatibilita

| API / Android | Relevantné správanie a implementácia |
|---|---|
| 26–27 / 8 | startForegroundService + včasná promotion a povinný channel; bez API 29 runtime type constant |
| 28 / 9 | FOREGROUND_SERVICE permission; kontrola isLocationEnabled |
| 29–30 / 10–11 | location manifest type a runtime LOCATION type; foreground location service pokračuje po screen-off |
| 31–32 / 12 | Background FGS start restrictions, FINE+COARSE spoločný prompt a approximate-only; iba viditeľný START |
| 33 / 13 | POST_NOTIFICATIONS je oddelené od oprávnenia spustiť FGS; Task Manager Stop môže odstrániť celý proces bez callbacku |
| 34 / 14 | FOREGROUND_SERVICE_LOCATION a kontrola runtime while-in-use permission pri vytvorení služby; žiadny štart z backgroundu |
| 35–36 / 15–16 | Predchádzajúce obmedzenia zostávajú; nepoužíva sa boot, overlay, alarm ani iná startup výnimka |
| 37 / 17 | Rovnaký explicitný location FGS kontrakt; preskúmané behavior changes all/target 17; process/memory kill musí zostať bezpečný |

Tabuľka je audit kódu a dokumentácie, **nie device PASS pre každé API**. Runtime overenie sa deklaruje iba
pre skutočne spustené zariadenia v evidencii. Android negarantuje nepretržitú dostupnosť GPS/siete ani
prežitie procesu. FGS nemení serverové eligibility alebo permission pravidlá.

## Manifest a rozhodnutie bez background permission

Deklarované INTERNET, POST_NOTIFICATIONS, ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION,
FOREGROUND_SERVICE a FOREGROUND_SERVICE_LOCATION. Service exported=false, foregroundServiceType=location.
Nie sú zbytočné dataSync/remoteMessaging/shortService/specialUse typy.
Merged release manifest navyše zachováva existujúce MD01 Firebase/AndroidX deklarácie vrátane
ACCESS_NETWORK_STATE, WAKE_LOCK, C2DM RECEIVE a chránených knižničných receivers. MD02 nepridáva
vlastný WakeLock, test receiver alebo bypass permission; test-only fixture/source patria iba do test APK.

`ACCESS_BACKGROUND_LOCATION` sa **nepridáva**: vedome spustená location FGS z viditeľnej aktivity môže
pokračovať pri skrytej Activity a zhasnutej obrazovke s foreground location permission. To je schválený
use case časovo ohraničenej používateľskej služby. Boot/FCM callback nemá oprávnenie obnoviť tento súhlas.
Nie je dôvod žiadať trvalý background grant ani obchádzať jeho Play policy posudzovanie.

Pri POST_NOTIFICATIONS denial sa stále vytvorí FGS notification objekt. Android môže obmedziť drawer
a zobraziť službu v Task Manager. UI vysvetľuje toto obmedzenie pred START a stav ponukových upozornení
zostáva samostatný. Permission denial sa nezmení na implicitný súhlas.

## Google Play — otvorená schvaľovacia hranica

Lint/manifest/build ani tento audit nie sú Play Console schválenie. Pred distribúciou musí release owner
doplniť a schváliť:

- [ ] FGS type location a permissions zodpovedajú skutočnému podpísanému merged manifestu.
- [ ] Hlavná funkcionalita: vodič vedome zdieľa aktuálnu polohu počas čakania na nové taxi jazdy.
- [ ] Opis dopadu prerušenia/odkladu: GPS expiruje, vodič môže stratiť eligibility a ponuku; nič sa neautoacceptuje.
- [ ] Play Console App content FGS declaration, konkrétny use case user-initiated location sharing.
- [ ] Demonštračné video: overený DRIVER → ONLINE → účel/súhlas/permissions → START → ongoing notification
      → background/lock → návrat → STOP. Ukázať aj jednoduché ukončenie a aktívnu jazdu bez dispatch GPS.
- [ ] Verejná privacy policy, jasný účel, príjemca/server, retencia aktuálneho bodu/WAL/backups, prístupové práva.
- [ ] Data Safety formulár zodpovedajúci presnej/približnej lokalizácii a skutočnej backend/provider prevádzke.
- [ ] Permission/denial/stop/recovery UX overené v reálnom distribuovanom builde; žiadne test-only entry points.
- [ ] Podpis, package ID, distribučný track, store listing, test credentials a schválený release proces.
- [ ] Samostatný fyzický/OEM/battery pilot, produkčné HTTPS a schválené MD01 Firebase prostredie.

Nepoužíva sa full-screen intent. Play Console sa v tejto implementácii nemení; review/video/policy/release
zostávajú NEOVERENÉ až do príslušného schválenia.

## Oficiálne zdroje

- [FGS types/location a prerequisites](https://developer.android.com/develop/background-work/services/fgs/service-types)
- [Background a while-in-use startup restrictions](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start)
- [Launch/promotion a runtime exceptions](https://developer.android.com/develop/background-work/services/fgs/launch)
- [Foreground location, screen-off a permissions](https://developer.android.com/develop/sensors-and-location/location/permissions)
- [User Task Manager Stop bez callbacku](https://developer.android.com/develop/background-work/services/fgs/handle-user-stopping)
- [Android 12 behavior changes](https://developer.android.com/about/versions/12/behavior-changes-12)
- [Notification runtime permission](https://developer.android.com/develop/ui/compose/notifications/notification-permission)
- [Android 15 FGS types](https://developer.android.com/about/versions/15/changes/foreground-service-types)
- [Android 16 all apps/job quota changes](https://developer.android.com/about/versions/16/behavior-changes-all)
- [Android 17 all apps](https://developer.android.com/about/versions/17/behavior-changes-all)
- [Android 17 target changes](https://developer.android.com/about/versions/17/behavior-changes-17)
- [Google Play declaration a demonštračné video](https://support.google.com/googleplay/android-developer/answer/13392821)
