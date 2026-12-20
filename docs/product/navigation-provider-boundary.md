# MN01 — hranica navigačného providera

`core/navigation/DriverNavigationEngine` má initialize, prepareRoute, listen, startGuidance, stopGuidance,
advanceWaypoint, mute a cleanup. Typy na tejto hranici sú vlastné NavigationPlan/NavigationStatus a jednoduché
callback hodnoty. `DriverNavigationOwner.state` poskytuje jeden StateFlow automatu. Android SDK typy sú iba
v `core/navigation/google`. Adapter nie je súčasťou Identity/AuthRepository/DriverCommands/booking DTO/backendu.

```text
Active-booking HTTP + strict I22 parser
    → DriverViewModel: nový autorizovaný read + identity/status check
    → NavigationPlan (pamäť, epoch + generácia)
    → DriverNavigationOwner (state/lease/token/dedup)
    → DriverNavigationEngine
    → GoogleDriverNavigationEngine / GoogleNavigationViewport
```

`DriverWorkspace` má explicitnú konštruktorovú injekciu rozhrania a viewportu pre testy. Produkčný composition
root vždy zostavuje Google adaptér; neexistuje runtime fake prepínač, reflection selector ani provider fallback.
Ovládanie v DriverScreen aj jeho mapový slot odoberajú stav toho istého ownera. Zmena rozmerov
alebo odpojenie náhľadu trasy neautorizujú štart ani nový route request.
JVM boundary test zakazuje Google nav/maps imports mimo adaptéra a command/contact/GPS upload závislosti
v navigačnom core. Samotný Google SDK obsahuje mapovú vrstvu; samostatný play-services-maps sa nepridáva.

Navigačné udalosti nevracajú business commands. Backend quote/Route Matrix nevkladajú provider route tokeny
do navigácie. Pri strate session sa odstránia body, ETA a listeners. Contacts ani GPS história sa do plánu nedostanú.
Jediné usage counters sú počty route requests/destinácií, bez identity, súradníc alebo per-driver labels.

Budúci Mapbox adaptér môže implementovať rovnaký úzky kontrakt bez zmeny Bookings/Dispatch. Bude potrebovať
vlastný mapový viewport, Terms/licencie, map matching, route/waypoint semantics, location/session ownership,
audio, billing a celú regresnú sadu. Toto nie je beznákladová výmena SDK ani hotové KMP commonMain.
O migrácii rozhodne otvorené [Issue #14](https://github.com/jelgorn/TAXIDO/issues/14) po porovnateľnom TCO
a quality pilote. Google route obsah sa automaticky nepremiestňuje na Mapbox mapu.
