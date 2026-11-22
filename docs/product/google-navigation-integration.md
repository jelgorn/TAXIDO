# MN01 — Google Navigation SDK integrácia a bezpečná konfigurácia

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT |
| owner | Driver Android maintainer |
| scope | Navigation SDK ownership, HOME mapa a historický MN01 |
| sources | [Feature matica](../FEATURE_MATRIX.md), [overenie](../STATUS.md#google01), [lokálny runbook](../demo/README.md#voliteľný-google-režim-taxido-google-01) |
| checked_at | 2026-11-07 |
| checked_ref | 56a912e1db7434bd04697e6a95830e8587fa82fd + WIP TAXIDO-GOOGLE-01 |

## TAXIDO-GOOGLE-01 — HOME mapa (2026-11-07, WIP)

GoogleNavigationViewport ponecháva NavigationView a existujúci lifecycle/start/stop/destroy,
saved-state, memory a attribution padding mechanizmus. HOME inicializuje Bratislavu,
povoľuje mapové gestá a my-location layer iba s aktuálnym OS povolením. Pri udelení/odňatí
povolenia sa vrstva aktualizuje bez nového Navigatora. Recenter používa aktuálnu SDK myLocation
cez moveCamera; `followMyLocation` je vyhradené navigačnému viewportu, pretože podľa
[NavigationView kontraktu](https://developers.google.com/maps/documentation/navigation/android-sdk/reference/com/google/android/libraries/navigation/NavigationView)
zapína navigačné UI. Prehliadanie mapy teda nevyžaduje navigačnú session.

DriverWorkspace predáva aktuálne permissionState; overené pickup/destination/stops markery,
bottom sheet a ponuky ostávajú. GoogleDriverNavigationEngine zostáva jediný Navigator owner;
getNavigator/terms/routing/guidance sa spustia až explicitnou používateľskou akciou cez
existujúci DriverNavigationOwner. Serverové ARRIVE/START/COMPLETE, foreground GPS consent,
Keystore, durable commands a dve izolované APK identity sa nemenia. Maps SDK ani Maps Compose
sa nepridávajú. Kľúč naďalej patrí do ignorovaného taxido.debug.navigation.apiKey.

[Lokálny Google režim](../demo/README.md#voliteľný-google-režim-taxido-google-01) povoľuje kľúč
v APK gate iba explicitným interaktívnym persistent opt-in a overuje BuildConfig aj manifest.
Automatizované/disposable gates naďalej odmietajú provider keys. [Čerstvé výsledky a device
blokátory](../STATUS.md#google01); live Google a vizuálny súhlas zostávajú nevykonané/PENDING.

## Historický checkpoint MN01

Audit 28. 10. 2026. Pin `com.google.android.libraries.navigation:navigation:8.0.0` vo version catalogu
a Gradle lockfile. Gradle 9.6.1 / AGP 9.4.1 / Kotlin 2.4.21 / compile+target 37 / min 26 zostávajú.
Skutočný AAR resolution/build vyžaduje core-library desugaring
`com.android.tools:desugar_jdk_libs_nio:2.1.5`; nestačí starší setup príklad 2.0.3.
Samostatný play-services-maps nie je v závislostiach tejto APK. Web Google Maps ostáva samostatný klient.

[Release notes 8.0.0](https://developers.google.com/maps/documentation/navigation/android-sdk/release-notes)
uvádzajú callback overloads, ROUTING_TIMEOUT a aktualizované build minimá. Časť referencie stále opisuje
staré future API. Overené podpisy publikovaného 8.0.0 AAR: top-level `RouteDescriptionLoadCallback.onRouteDescription`,
`RouteDescription.routeStatus`, `Waypoint.Builder`, callback setDestination/setDestinations,
`AudioGuidanceSettings.Builder`, start/stop/continue/clear/cleanup a add/remove listeners.
Nepoužívame deprecated ListenableResultFuture ani SupportNavigationFragment.

## Konfigurácia a opt-in

V **ignorovanom** `mobile/driver-android/local.properties`, oddelene od Firebase a backend Routes credential:

```properties
taxido.debug.navigation.apiKey=
taxido.release.navigation.apiKey=
```

Prázdny key = NOT_CONFIGURED; SDK sa neinicializuje ani neroutuje, I20–I22/MD01/MD02 zostávajú funkčné.
Žiadny produkčný default/fallback key. Build vloží príslušný Android key do manifest metadata
`com.google.android.geo.API_KEY` a variant BuildConfig. Android key je runtime dostupný identifikátor,
nie serverový secret. Nezapisovať živé hodnoty do Git, issue, testov, logov ani CLI. Žiadny service-account key v APK.

Pred dodaním kľúča release owner pripraví schválený **staging** projekt, povolí Navigation SDK for Android
a billing, overí zmluvu a nastaví minimálne project quotas a billing alerts. Android application restriction:
debug `eu.taxido.mobile.debug` + skutočný debug signing SHA-1; release `eu.taxido.mobile` + príslušný podpis
(pri Play App Signing distribučný certifikát). API restriction iba na potrebné povolené SDK služby podľa
[oficiálneho setupu](https://developers.google.com/maps/documentation/navigation/android-sdk/android-studio-setup).
Samostatné debug/release kľúče/prostredia; serverový Routes key sa nekopíruje do zariadenia.

Dodanie schváleného staging key a vedomý štart v UI sú opt-in. Táto implementácia sama nepovoľuje
platené produkčné routovanie. Firebase konfigurácia je nezávislá a nenahrádza Navigation projekt.
Rollback: odstrániť príslušný key z build konfigurácie, rebuild; pri incidente odvolať/rotovať Android key
v Cloud Console a zachovať I22. Už odoslaný route request nemožno refundovať klientskym STOP.

## Terms, licencie, privacy a EEA

Štandardný `NavigationApi.getNavigator(Activity, listener)` ponecháva Terms kontrolu zapnutú. Bez súhlasu
sa guidance nespustí; odmietnutie je PAUSED, vyžaduje ďalšiu vedomú akciu. Žiadny no-ToS ani reset/auto-accept.
Pred štartom UI opisuje presnú navigačnú polohu, Google ako príjemcu, vlastný úsudok vodiča a mýto/náklady.
V aplikácii sú dostupné informácie a nezmenené `LICENSE`/`NOTICE.txt` skopírované z publikovaného 8.0.0 AAR
do `app/src/main/assets/navigation`; pri upgrade sa obe prílohy aktualizujú zo zhodného artefaktu.

[Google policies](https://developers.google.com/maps/documentation/navigation/android-sdk/policies) povoľujú
komerčný navigačný use case; taxi implementácia nesmie odstrániť attribution alebo zakryť bezpečnostné pokyny.
Native SDK viewport zostáva bez vlastných overlays a bez extrakcie/ukladania road-name/speed-limit obsahu.
Právny release owner musí potvrdiť konkrétnu zmluvu, privacy policy a komerčný pilot, nie odvodiť súhlas z buildu.
[EEA service terms](https://cloud.google.com/terms/maps-platform/eea/maps-service-terms) viažu EEA billing účty
na [safety requirements](https://cloud.google.com/terms/maps-platform/eea-safety-requirements).
Používa sa vlastná Google trasa na Google mape, nie kombinácia s backend/provider polyline.

Play Location Purpose Declaration pre target 37 musí zahŕňať Navigation aj samostatný MD02 dispatch účel.
Zachovať MD02 FGS/Play checklist; žiadne nové tvrdenie o Play schválení alebo background-location oprávnení.
Presné/približné permissions, GPS výpadok, device/OEM, TalkBack, fyzická bezpečnosť a podpísaná distribúcia
zostávajú pilotné gates. [Android politika MD02](android-background-location.md).

## Billing a model pre Issue #14

[Navigation Usage and Billing](https://developers.google.com/maps/documentation/navigation/android-sdk/pricing)
počíta destinácie v route requeste; samotný startGuidance a provider rerouting už získanej trasy sú odlišné.
V pamäti ownera `routeRequests` a `destinationsRequested` inkrementujú tesne pred prepareRoute, vrátane
neúspešných/neurčitých pokusov. Nie sú účtovnou garanciou: skutočnú spotrebu overiť podľa Navigation Request
SKU v Cloud Console/billing exporte, projekt/variant a časové okno bez PII. Klientsky counter nie je finančný limit.

| Syntetický scenár bez opakovania | Route calls | Requested destinations |
|---|---:|---:|
| PICKUP + DROPOFF | 2 | 2 |
| PICKUP + 1 VIA + DROPOFF | 2 | 3 |
| PICKUP + 8 VIA + DROPOFF | 2 | 10 |
| Explicitný nový štart journey s N zostávajúcimi bodmi | +1 | +N |
| Refresh, recomposition, explicitné VIA continue | +0 | +0 |

Žiadny background bootstrap request, automatický retry loop alebo klientsky odhad cesty z Haversine.
Po STOP/process death sa VIA progress neobnovuje a nový štart môže účtovať všetky VIA znova.
Pred škálovaním porovnať skutočné requesty/destinácie, Mapbox v3 MAU/trips, migráciu a quality v Issue #14;
kompletný produkčný TCO nie je rozsah MN01.

## Samostatný live smoke (NEOVERENÉ)

Po schválení projektu/key/billing/kvót a jednej test trasy: staging Play-services zariadenie → syntetická
serverová jazda → explicitný štart → skutočné Google Terms → SDK initialized → callback routeStatus OK
→ guidance/native maneuvers/audio → provider simulator alebo fyzický pohyb → VIA/stop/cleanup.
Simulator sa smie zapnúť iba vedome v testovacom prostredí; produkčný adaptér ho nespúšťa.
Zaznamenať oddelene cold/warm init, route latency, map render, reroute, RAM/CPU/FPS/ANR, battery a usage SKU.
Bez projektu sa tieto metriky nevyplňujú fake latenciami.

Ďalšie overené zdroje: [overview](https://developers.google.com/maps/documentation/navigation/android-sdk/overview),
[setup overview](https://developers.google.com/maps/documentation/navigation/android-sdk/setup-overview),
[multi-destination](https://developers.google.com/maps/documentation/navigation/android-sdk/multi-destination),
[Navigator reference](https://developers.google.com/maps/documentation/navigation/android-sdk/reference/com/google/android/libraries/navigation/Navigator),
[NavigationView lifecycle](https://developers.google.com/maps/documentation/navigation/android-sdk/reference/com/google/android/libraries/navigation/NavigationView).
