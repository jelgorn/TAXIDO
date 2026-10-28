# I24 — Customer Android route builder

Samostatná Customer APK v `mobile/customer-android/`. Auth-first: I23 `/me` musí potvrdiť CUSTOMER.
Guest príprava je UX follow-up pre I25; nevzniká anonymný quote endpoint. Rozsah končí cenovou
ponukou, bez `/bookings`, objednávky, histórie alebo prístupu k internej AD01 polohe vodiča.
I23 viaže celý feature workspace na serverovo overenú session a epoch. Guest flow by potreboval
samostatného navigačného/session ownera; v I24 zostáva menší auth-first rez bez oslabenia autorizácie.

## Používateľský postup

Home **Kam cestujete?** → **1/3 Kam cestujete?** → **2/3 Kategória vozidla** → **3/3 Cena a rekapitulácia**.
Zoznam PICKUP, číslovaných VIA a DROPOFF zostáva textovo dostupný aj bez mapových gest.
Aktívny bod sa dá zmeniť v zozname alebo markerom; vyhľadávanie adresy, klik na mapu a vedomé
získanie jednej polohy nastavujú iba tento bod. Otvorenie nového adresného vyhľadávania zruší jeho
staré potvrdenie: samotný napísaný text nikdy nepredstavuje platné súradnice.

Najviac 8 VIA, stabilné ID, posun vyššie/nižšie a potvrdenie odstránenia. ECONOMY, BUSINESS,
FIRST_CLASS, XX7 sú voľby pre Pricing, bez tvrdenia o počte či dostupnosti áut. Mapa sa otvára
vedomým tlačidlom a dá sa zatvoriť; formulár zostáva použiteľný. Bez key je `NOT_CONFIGURED`.
Ručné súradnice sú výlučne označená debug diagnostika, nie náhrada finálneho adresného UX.

Material 3 svetlý/tmavý režim, scroll, safeDrawing/IME z I23, štandardné minimálne dotykové
plochy tlačidiel, heading/live-region a selected semantics. Ovládanie nezávisí iba od farby.
Mapa ukazuje body; nemáme schválenú polyline v quote API a nekreslíme priamku ako cestu.

## Architektúra a validácia

`RouteScreen` → jeden `RouteViewModel` → `QuoteRepository` → existujúci `AuthRepository` →
`MobileHttpApi`. Ručná constructor injection v `CustomerApplication`/`MainActivity`; bez DI frameworku.
Čistý immutable `RouteDraft` je nezávislý od Compose: pickup, dropoff, usporiadané VIA,
vehicleCategory, revision a platná quoteReference. `Coordinates` používa normalizovaný BigDecimal.
2–10 bodov, PICKUP prvý/DROPOFF posledný, žiadne susedné rovnaké súradnice, šírka ±90/dĺžka ±180,
najviac 7 desatinných miest na wire. SDK Double sa validuje pred zaokrúhlením na 7 miest.
Wire obsahuje iba pickup/dropoff/stops/serviceType/vehicleCategory, poradie VIA vyplýva z poľa.

Každá zmena bodu/poradia/kategórie zvýši revision, zruší call a odstráni quote aj reference.
Generácia, revision, accountId a session epoch chránia pred neskorými odpoveďami. Same-account
foreground revalidácia zachová draft; zmena epoch/účtu alebo logout ho vymaže. Rotácia používa
Activity ViewModel; process death úmyselne nezachová polohu/adresy/quote. Žiadny SavedStateHandle,
disková cache trasy, offline upload queue ani location história. I23 FLAG_SECURE zostáva.

Provider hranice: `CustomerMapAdapter`, `PlaceSearchProvider`, `CustomerLocationProvider`.
Fake implementácie existujú iba v test source setoch. Produkcia nikdy nevyberá fake podľa chýbajúceho key.

## Aktuálna poloha a offline režim

Runtime COARSE + FINE iba po stlačení **Použiť moju polohu**. AndroidX LocationManagerCompat
poskytne jednu vzorku s cancellation signal; timeout 12 s. Bez background permission, FGS,
pravidelných updates, backend uploadu alebo preberania Driver súradníc. Approximate-only je
označené s presnosťou a výzvou skontrolovať bod; max 5 km oproti 200 m pri precise. Freshness ≤60 s,
nezáporný monotónny vek, konečná kladná accuracy. Denied/disabled/unavailable/stale/timeout a
explicitné zrušenie majú textovú alternatívu. ON_STOP/zmena bodu/accounta zrušia lookup.
Oneskorený výsledok permission dialógu je viazaný na pôvodný epoch.

Bez internetu nemožno potvrdiť Places ani quote; existujúce body ostanú v pamäti. Nevzniká
0 € ani odhadovaná lokálna cena/vzdialenosť. [Quotes a recovery](android-customer-quotes.md).

## Overenie a I25

[Reprodukovateľné výsledky a limity](android-customer-route-evidence/README.md).
Ďalšie UX body: guest-to-login zachovanie iba správneho ownera; finálne objednanie/história/recovery;
adresy pre pickup entrance a approximate confirmation; fyzický TalkBack/IME audit; schválené verejné
Terms/Privacy URLs pred live distribúciou. Process-death draft recovery vyžaduje samostatné privacy
rozhodnutie; nevkladať presné polohy do saved instance state ako skratku.
