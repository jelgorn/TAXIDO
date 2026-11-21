# ADR-002 — lokálny Google mapový náhľad vodiča

| Pole | Hodnota |
|---|---|
| type | ADR |
| status | DRAFT |
| owner | Driver Android a Backend maintainers |
| scope | DRIVER-MAP-DEMO-01, lokálny prototyp TAXIDO_API_37 |
| sources | [Lokálne demo](../demo/README.md#driver-map-demo-01), [mapový kontrakt](../FEATURE_MATRIX.md) |
| checked_at | 2026-11-07 |
| checked_ref | c2c4ccda76cf21177135a0f0d7379deb33a449d5 + WIP DRIVER-MAP-DEMO-01 |
| decision | PROPOSED. Lokálne overenie autorizované zadaním. |

Demo Key umožňuje Maps JavaScript API a Compute Routes. Pre lokálny APK
použijeme existujúci mapový slot Compose a samostatnú stránku na loopback HTTPS.
Opt-in debug build dostane iba verejný certifikát konkrétneho behu. Trust anchor
platí pre 127.0.0.1 a všetky TLS chyby WebView odmietne. Nový beh má nový certifikát.
Release a bežný debug build používajú existujúcu konfiguráciu.

WebView prijíma mapový stav jednosmerne cez `postWebMessage` s presným originom.
Stránka využíva existujúci Maps JS loader a prehliadačovú konfiguráciu dema.
WebView zakazuje cookies a obmedzuje dokument aj zdroje. Stav obsahuje iba body,
geometriu a príkaz na vycentrovanie. Native session a bearer token zostávajú v APK.
V režime náhľadu sa Navigation SDK neinicializuje.

Android používa poslednú platnú vzorku z existujúceho DriverLocationOwner.
Platí existujúci životný cyklus služby, oprávnenia a opt-in počas jazdy.
Náhľad nespúšťa location source ani zmeny stavu jazdy.

Existujúci endpoint aktívnej jazdy neposkytuje geometriu. Lokálny endpoint
overí priradenie pred výpočtom aj pred odpoveďou. Použije immutable body jazdy
a existujúci Google Routes adaptér raz pri otvorení aktívnej jazdy v workspace.
Odpoveď je `no-store` a náhľad drží geometriu iba v pamäti aktívnej jazdy.
Výpočet ceny a existujúce quote snapshoty sa nemenia. Použitie existujúcej
trvalo uloženej geometrie na ďalší účel vyžaduje samostatné posúdenie retencie.

[Google Demo Key](https://developers.google.com/maps/documentation/javascript/demo-key).
[Pravidlá retencie Google Maps Platform](https://cloud.google.com/maps-platform/terms/maps-service-terms).
[Android WebView messaging](https://developer.android.com/privacy-and-security/risks/insecure-webview-native-bridges).
