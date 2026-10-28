# I24 — Google Maps v Customer APK

Pripnuté závislosti: `com.google.android.gms:play-services-maps:20.1.0`,
`com.google.maps.android:maps-compose:9.0.1`. Overené 28. 10. 2026 podľa
[Maps release notes](https://developers.google.com/maps/documentation/android-sdk/release-notes)
a [oficiálneho Compose release](https://github.com/googlemaps/android-maps-compose/releases/tag/v9.0.1).
Všeobecný [Compose návod](https://developers.google.com/maps/documentation/android-sdk/maps-compose)
ešte uvádzal 8.4.0; použitý je novší stabilný release. Customer minSdk26, SDK37, JDK21/bytecode17,
existujúci AGP/Kotlin/Compose toolchain; Driver Navigation8.0.0 ostáva v inej APK.

`GoogleCustomerMapAdapter` používa lifecycle integráciu Maps Compose. Potvrdené body majú
PICKUP/VIA n/DROPOFF názvy markerov a dostupný textový zoznam. Klik nastavuje aktívny bod;
marker vyberie jeho ID. Bounds používa SDK builder (vrátane dátumovej hranice); jediná unikátna
poloha dostane primeraný zoom namiesto degenerovaných bounds. Fit až po `onMapLoaded`.
CameraPositionState vzniká cez memory-only `remember`, pretože SDK helper
`rememberCameraPositionState` používa rememberSaveable a ukladal by presnú kameru do Bundle.
Po rotácii sa kamera opiera o potvrdené body vo ViewModeli; presný posledný používateľský pan sa
neukladá do Bundle. SDK default 20.1.0 sleduje systémový svetlý/tmavý režim.
15 s init deadline zobrazí obmedzený režim, formulár sa dá používať ďalej.

Nie je polyline API, samostatný Android Routes request, navigation guidance ani falošné autá.
Zobrazené body nie sú dôkaz cestnej trasy. Reálne vykreslenie/bounds/camera s Google key sú
samostatné live gates; bez key technické fake testy nepreukazujú renderer.

## Customer-specific Cloud setup

Ignorovaný `mobile/customer-android/local.properties`, príklad v susednom `.example`:

```properties
taxido.debug.google.enabled=false
taxido.debug.google.key=
taxido.release.google.enabled=false
taxido.release.google.key=
```

Vyžaduje sa **neprázdny key aj enabled=true** pre príslušný variant. Prázdny key nikdy
nepreberá Driver Navigation alebo serverový Routes key. V UI je navyše vedomé otvorenie mapy;
Places inicializácia je lazy až pri vyhľadávaní. Key je Android credential viditeľný v APK,
preto bezpečnosť stojí na Cloud restrictions, nie na predstieraní APK secrecy.

1. Vlastník schváli Customer projekt, billing, neprodukčný cohort a explicitný objem live volaní.
2. Zapne Maps SDK for Android a Places API (New)/Places SDK podľa Cloud Console.
3. Vytvorí oddelené Android restricted keys pre `eu.taxido.customer.debug` a `eu.taxido.customer`.
4. Každý key obmedzí na správny package + **jeho vlastné signing SHA-1** a potrebné API.
   `gradlew :app:signingReport` slúži na lokálny debug SHA-1; Play App Signing/release SHA-1 dodá owner.
   Release je stále unsigned. Driver SHA-1/key nie je zákaznícke oprávnenie.
5. Nastaví API/project quotas, budget/usage alerts a monitoring. Až potom explicitný opt-in.
6. Overí odmietnutie nesprávneho package/SHA-1, init, reálne tiles, Places details a billing SKU osobitne.

Maps podlieha [Google Maps Platform Terms](https://cloud.google.com/maps-platform/terms)
a pre EEA aj príslušným EEA podmienkam. Maps Compose je Apache-2.0
([LICENSE](https://github.com/googlemaps/android-maps-compose/blob/main/LICENSE)); SDK je Google
produkt pod vlastnými podmienkami. Zachovať SDK attribution/logo, neprekrývať ich ovládaním.
Oficiálna Apache2.0 licencia z tagu9.0.1 je pribalená v APK `assets/licenses/`.
Pred distribúciou dodať schválené verejné TAXIDO Terms/Privacy odkazy a právny review.

Maps SDK usage a Places Autocomplete/Details sú **samostatné SKU**. Bezplatný allowance nie je
garancia nulovej faktúry; alerts nie sú hard cap. Server Routes/Matrix a Driver Navigation sú ďalšie
samostatné produkty. Živé platené requesty sa v I24 lokálnom gate neposielajú.
Presné ceny pri rollout overí owner podľa aktuálneho cenníka; tento dokument negarantuje sumy.

[Sedem live gates a stav](android-customer-route-evidence/README.md),
[Places session billing](android-customer-places.md). D2B/D2-LIVE zostáva BLOCKED.
