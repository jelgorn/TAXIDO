# ADR-001 — jednotná poloha počas vedome aktivovanej služby

| Pole | Hodnota |
|---|---|
| type | ADR |
| status | DRAFT |
| owner | Driver Android maintainer; produktový/privacy vlastník |
| scope | DRV-LOCATION-UX-01: disclosure, permission a dispatch/ride lifecycle |
| sources | Zadanie DRV-LOCATION-UX-01; [DriverShift](../../mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/DriverShift.kt), [MD02](../../mobile/driver-android/README.md), [governance](../GOVERNANCE.md) |
| decision | PROPOSED; implementácia autorizovaná zadaním, samostatné doménové/privacy schválenie nebolo doložené |

Pôvodný flow oddeľoval ONLINE, dispatch consent, OS grant a ride consent. ACCEPT ukončil službu.
Zadanie požaduje jednu výslovne aktivovanú službu bez zmeny serverovej business autority.

Zostáva rovnaký DriverShift, DriverLocationOwner, LocationManager source, mutex a FGS.
Samostatný úvodný dialóg v aplikácii bol odstránený: jediným krokom súhlasu s polohou je systémová výzva
Androidu a voľba zákazníckeho zdieľania sa uloží ako vypnutá. Zapnúť ju možno v nastaveniach, ak
sledovanie jazdy nie je automatické. Prominentné zverejnenie pre Google Play je otvorené.
Acknowledgement v noBackupFilesDir je viazaný na účet a verziu účelu; neobsahuje GPS, tokeny,
OS grant ani aktívny start ticket. Zmena účtu/purpose nemôže zdediť oprávnenie. Úprava voľby
najprv zastaví službu. Opakovaný ONLINE potrebuje novú vedomú akciu, nie nové platné vysvetlenie.

Permission/settings callback dokončuje len aktuálny setup. Od 2026-12-24 (rozhodnutie produktového vlastníka,
DRIVER-RELIABILITY-01) viditeľná appka službu online vodiča po procesnom reštarte alebo prerušení obnoví sama, ak už
bolo zverejnenie potvrdené, trvá precise grant a vodič zdieľanie sám nezastavil. Boot a pozadie službu nespustia. Precise grant a systémová lokalizácia sa overujú pri štarte aj počas zberu.
Približná poloha nie je GPS-ready. Denial nemá request loop; Android môže vyžadovať nový grant
po ONLY_THIS_TIME/revokácii a uložené vysvetlenie to nikdy neobchádza.

Živý shift prepne upload na autorizovaný vlastný booking iba pri zvolenom customer sharing
a existujúcom feature gate. Po ukončení obnoví dispatch, ak stále platí ONLINE a autorizácia.
Nový binding zruší starý listener/in-flight upload a overí sa serverom. Mutex nepovolí súbežné
zdroje. Existujúce foreground reads obnovujú ride lease; background overovanie zostáva bounded.
Stop/OFFLINE/logout/revokácia zastavia zber; manuálne ride príkazy sú nezávislé od GPS.

Povinný spoločný customer consent bol odmietnutý: voliteľné zdieľanie sa nesmie ticho zmeniť
na povinné. Release ride gate zostáva OFF. ADR nie je právne ani release schválenie.
Implementáciu a testy eviduje [STATUS](../STATUS.md).
