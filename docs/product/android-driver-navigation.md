# MN01 — integrovaná navigácia vodiča

Implementácia 28. 10. 2026 nad I22/MD02, existujúca Driver APK. Google provider live gate je
**NEOVERENÉ** bez schváleného staging projektu, billing a obmedzeného Android kľúča.
[Aktuálne dôkazy](android-navigation-evidence/README.md), [Google konfigurácia](google-navigation-integration.md),
[provider hranica](navigation-provider-boundary.md). Rozhodnutie demo Google a budúci produkčný TCO gate:
[Issue #14](https://github.com/jelgorn/TAXIDO/issues/14).

## Server a plán

`GET /api/v1/drivers/me/active-booking` → pôvodný strict `ActiveRideJson` → `NavigationPlan.from`.
Auditované skutočné Java `DriverBookingView`, `BookingView.Stop`, `BookingFulfillmentReads.CustomerContact`,
`CompletionView` a `DriverBookingController`. Nie OfferView/routePreview, customer-contact, quote alebo AD02 ETA.
Plán obsahuje accountId, driverId, vehicleId, bookingId, epoch, serverStatus, phase, presné ordered stops
a monotónnu generáciu overeného readu. Nezapisuje sa na disk; log reprezentácia neobsahuje súradnice/identitu.
Validuje 2–10 bodov, poradie/position, PICKUP/VIA/DROPOFF, finite/range coordinates a identitu.
Po sebe rovnaké navigované súradnice sú odmietnuté pred SDK, nie potichu premiestnené alebo odstránené.

Navigácia je samostatná oblasť pracovnej obrazovky. I22 confirmation, command mutex, encrypted
pending v1 a serverové receipts zostávajú jedinou cestou ARRIVE/START/COMPLETE. SDK arrival nie je audit jazdy.
Nevzniká endpoint, migrácia, customer tracking, GPS história ani zmena pricing/Dispatch.

## Používateľský tok

1. Po explicitnom ACCEPT ponúkne pracovná obrazovka v ASSIGNED akciu „Navigovať k zákazníkovi“.
   Otvorenie jazdy ani bootstrap nepožiadajú o navigačnú trasu.
2. Tento štart znova načíta profil a presnú jazdu cez HTTP, overí pôvodnú identitu/status/body/session,
   až potom inicializuje SDK s jeho štandardným Terms dialógom a vypočíta iba PICKUP.
3. Po úspešnom callback route status sa spustí guidance. Native NavigationView poskytuje mapu, trasu,
   manévre, lane guidance, bezpečnostné prvky, ETA a atribúciu vo vlastnej oblasti.
4. Pickup arrival zastaví guidance a zobrazí navigačný príchod. Vodič explicitne potvrdí ARRIVE v paneli jazdy.
   Serverovo ARRIVED nemá navigovateľný plán a ukončí pickup ownera aj pri zmene z druhého zariadenia.
5. START zostáva I22 potvrdenie. Po novom IN_PROGRESS reade vodič vedome spustí VIA v serverovom poradí
   a DROPOFF. SDK `setDestinations` sa vykoná raz pre tento plán.
6. Arrival sa identifikuje podľa konkrétneho SDK waypointu a server position. Pri VIA sa zastaví guidance;
   jediné tlačidlo pokračovania zavolá `continueToNextDestination` a `startGuidance`, bez nového route requestu.
   Duplikovaný/starý arrival nepreskočí ďalšiu zastávku.
7. DROPOFF arrival zastaví guidance. Vodič stále musí explicitne potvrdiť COMPLETE a dostať CompletionView.

Pri opakovanom čítaní rovnakej trasy sa zachová dosiahnutý waypoint v pamäti. Server nemá VIA progress
kontrakt: po STOP, strate ownera alebo process death sa preskočenie VIA **nepredpokladá**. Nový vedomý
štart IN_PROGRESS použije všetky VIA + DROPOFF. Trvalý checkpoint/progression medzi zariadeniami je budúci scope.

## State machine a ochrana requestov

`INITIALIZING → TERMS_REQUIRED/READY → ROUTE_LOADING → ROUTE_READY → GUIDING → ARRIVED_AT_WAYPOINT`.
Explicitné VIA pokračovanie vracia GUIDING. STOP/nový serverový kontext odstránia plán a ETA.
NOT_CONFIGURED, UNAVAILABLE, PAUSED (Terms odmietnuté), NO_ROUTE, LOCATION_UNAVAILABLE,
NETWORK_UNAVAILABLE, QUOTA_EXCEEDED, TIMEOUT a FAILED sú odlíšiteľné; chyba nemá úspešné ETA.
READY/GUIDING neznamenajú business IN_PROGRESS. Rerouting je príznak SDK guidance, nie nový booking/request.

Jeden main-thread `DriverNavigationOwner` deduplikuje route podľa identity, epochu, statusu a bodov,
nezávisle od generácie identického readu. Init/route deadline 30 s; serverové overenie má konzervatívnu
15 s monotónnu lease, obnovovanú úspešným I22 polling readom. Zlyhanie readu ownera zastaví ihneď.
Callback musí mať platný cancellation token, session a lease. Oneskorený callback po STOP/logout sa zahodí.
Žiadny automatický platený retry ani výpočet pri recomposition, obyčajnom refreshi alebo FCM.
Zmena plánu zastaví pôvodný owner; náhradný route request vyžaduje vedomý štart a nový HTTP preflight.

## Android lifecycle, GPS a UI

Zámerný bezpečný rozsah MN01: **foreground-only navigácia**. PAUSE, screen lock, odchod zo sekcie,
Activity recreate, logout/epoch/role zmena, suspension, active 404, completion/abort, permission revoke
alebo strata presnej GPS zastavia a vyčistia ownera. Návrat nikdy automaticky neobnoví route request.
Offline read sa neinterpretuje ako aktuálna autorita; pôvodné I22 bezpečné body možno zobraziť až po novom reade.

MD02 dispatch FGS sa po ACCEPT zastaví pôvodným flow. Google navigačná poloha nemá DriverRepository
location writer a neodosiela AD01 PUT. COMPLETE nespustí novú MD02 službu. SDK môže spravovať vlastnú
navigation service podľa svojho manifestu, ale TAXIDO pri PAUSE zastaví guidance/clear/cleanup a používa
QUIT_SERVICE. Audio na zamknutej obrazovke **nie je schválená ani overená schopnosť tohto rezu**.
Nepoužíva sa ACCESS_BACKGROUND_LOCATION, FCM štart navigácie ani druhý MD02 upload owner.

<a id="driver-experience-05"></a>
### DRIVER-EXPERIENCE-05 — navigácia v pracovnej obrazovke jazdy

V PICKUP a ACTIVE je mapový viewport nad panelom jazdy pri zvislom zobrazení a vedľa neho
pri vodorovnom. Pri dostatočnej výške je hlavná akcia jazdy stále viditeľná a podrobnosti sa posúvajú
samostatne. Pri malej výške alebo zväčšenom písme sa dá posúvať celý panel.
SDK vykresľuje svoje prvky a atribúciu v oddelenom priestore. Viewport počas guidance dostáva nulový
TAXIDO overlay padding. Existujúci výpočet paddingu mapy pod prekrývaným panelom zostáva pre
ostatné režimy. Jediný mapový slot zobrazuje prehliadanie alebo navigačný režim podľa stavu ownera.
Medzi nimi sa používa existujúci lifecycle most a aktívny je vždy najviac jeden `NavigationView`.
ARRIVED nemá guidance. Navigačná chyba ponechá panel jazdy dostupný. Guidance s presnou polohou
pri vypnutom tracking režime nezobrazuje hlásenie o vypnutej dispatch službe. Zastavenie navigácie aj systémové
Späť počas plánu ukončujú guidance bez zmeny Bookingu. Stíšenie je lokálne.
[Overenie DRIVER-EXPERIENCE-05](../STATUS.md#driver-experience-05).

NavigationView bridge odovzdáva create/start/resume/pause/stop/destroy/configuration/save/trim-memory,
vrátane neskorého pripojenia a ručného odpojenia. Provider saved UI sa neobnovuje/persistuje s jazdou.
Listeners sa odregistrujú, destinations sa vymažú a Navigator.cleanup sa volá pri každom konci ownera.
Globálny pending-init guard zabraňuje súbežným getNavigator pri oneskorenom callbacku starej Activity.
`getNavigator` neposkytuje cancellation handle: timeout odpojí náš owner, neskorý výsledok sa vyčistí.
Nový init čaká na skončenie pôvodného callbacku; ak ho SDK nikdy nevráti, nový proces obnoví možnosť
vedomého initu. Skutočný provider timeout/leak scenár zostáva súčasťou live smoke.

Google SDK vlastné GPS indikátory sú autoritou kvality navigačného fixu; aplikácia navyše vyžaduje FINE
a zapnutý GPS provider, kontrolované každú sekundu počas aktívneho ownera. Approximate-only sa nepripustí.
Fyzické GPS outage/tunnel, OEM, Doze, low-memory a battery merania vyžadujú samostatný pilot.

## Overenie

Fake engine je výhradne `src/navigationTest`, pripojený cez AGP built-in Kotlin test source sets do JVM
a test APK; nie runtime fallback. Testy pokrývajú kontrakt/plány, identity, phase, duplicates, 0–8 VIA,
late callbacks, errors, Terms denial, timeout, quota, GPS guard, lease, dedup, UI recomposition a business boundary.
Device/Spring fixture používa pôvodný I22 HTTP/AD03 a MD02, bez ADMIN offer/evaluate.
Fyzický provider viewport, skutočné Terms/route/guidance a prevádzkové SLA sa fake výsledkami nedokazujú.

MD02 regresia odhalila NETWORK pri foreground `/me` po návrate z pozadia: pôvodná revalidácia okamžite
zneplatnila session. `AuthRepository.revalidate` teraz dovolí presne jeden ďalší bezpečný GET, iba pokiaľ
sa nezmenil epoch ani session revision. Druhý výpadok zostáva fail-closed; logout/account switch potlačia
retry. Login, refresh a business mutácie sa automaticky neopakujú. Samostatné JVM testy chránia tento rozsah;
do auth nevstupujú žiadne Google typy. SDK mute sa sprístupňuje až po inicializácii a každý nový owner
nastaví známy audio režim, aby UI nemohlo sľubovať stíšenie pred existenciou Navigatora.
