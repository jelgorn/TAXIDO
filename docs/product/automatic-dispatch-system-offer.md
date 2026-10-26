# AD02 — hardened SYSTEM offer command

`DispatchService.createAutomaticOffer(AutomaticOfferDecision)` je interný write command nad existujúcim create jadrom. [ETA a konfigurácia](automatic-dispatch-eta.md), [testy a reprodukcia](automatic-dispatch-ad02-evidence/README.md). Žiadny public/ADMIN/debug trigger, nový booking writer, autoaccept, cena ani rezervácia pri OFFERED.

`AutomaticOfferDecision` je final trieda so súkromným konštruktorom. Package-private factory sa používa až po provider korelácii a rankingu v Dispatch application vrstve. Nejde o deserializovateľný klientsky DTO ani parameter zo security principal. Caller boundary je dôveryhodný backendový use case a jeho nemenná capability, nie falošná ADMIN alebo DRIVER session. Null capability/disabled automatic evaluation sa odmieta. Kód v rovnakom application package je súčasť trusted computing boundary; táto hranica nie je kryptografický token pre vzdialené služby.

## Lock ordering a revalidácia

Command nastaví existujúci transaction-local 5 s lock_timeout a používa READ COMMITTED:

1. Fleet shared dispatch context.
2. Zoradené distinct CUSTOMER/DRIVER Accounts cez existujúce FOR NO KEY UPDATE.
3. Booking FOR UPDATE a Bookings-owned aktuálny kontext.
4. Driver PESSIMISTIC_WRITE + refresh a aktuálny assignment.
5. Vehicle PESSIMISTIC_WRITE + refresh, kategória/active/approval a Fleet operational context.
6. Current GPS FOR UPDATE po Driver/Vehicle; potom existujúci offer insert/audit. Nevzniká reservation lock pri create.

Identity rola/account, approval/ONLINE, Bookings SEARCHING/CASH/aktívny CUSTOMER/searchDeadline aj dispatch enabled sa kontrolujú owning modulmi. Nová vetva vždy odmietne ACTIVE driver **alebo** vehicle kapacitu cez existujúcu reservation query. Vehicle/Driver locks serializujú ACCEPT aj pri inom bookingu. Fleet/Accounts/Booking locks sú rovnaké ako ADMIN create; historické trusted `offer` si ponechá dohodnutú eligibility-first a busy-offer semantiku.

GPS writer ostáva Account → Driver → Location. Cleanup má iba Location FOR UPDATE SKIP LOCKED; nikdy nežiadá skorší business lock. Command čakajúci na GPS cleanup po ňom znovu načíta aktuálnu vzorku. Zhodovať sa musia driver, vehicle, assignment ID, observedAt, receivedAt, latitude, longitude, accuracy aj serverovo odvodená expiry. Zmena assignmentu na to isté vozidlo má nové assignment ID a staré rozhodnutie sa odmietne. Žiadny tichý update pôvodného ETA.

Po každom čakaní sa overuje aktuálnosť ETA/GPS a Bookings readiness; posledná časová kontrola po insert/audit ešte môže vyvolať rollback. ValidUntil neprekročí GPS/5 s/search/round limit. Externý HTTP nie je v business transakcii; provider to aj runtime odmietne pri aktívnej DB transakcii. Lock timeout nie je automatické povolenie retry.

## Permanent pair replay

Existujúce UNIQUE `(booking_id,driver_id)` a Booking lock zostávajú autoritou. Po Fleet/Accounts/Booking lockoch sa najprv vyhľadá pár. Replay overí trusted capability a presnú historickú booking pickup, vehicle aj assignment identitu. Vráti pôvodný `AutomaticOfferReceipt` s `created=false`: offerId, vehicleId, createdAt a expiresAt sa nemenia. Nevyžaduje dnešnú GPS ani novú operational eligibility; preto response-loss recovery funguje aj po DECLINED/EXPIRED/REVOKED. Nepripúšťa nové oslovenie po terminal stave. ADMIN-created pár môže mať SYSTEM replay iba so zhodnou historickou identitou; pôvodný ADMIN audit sa neprepisuje.

Nový create má `created=true`; pri nesúlade historickej identity sa vráti STALE_SNAPSHOT. Nové search rounds už oslovené páry vylúčia pred top K. Samostatná permanentná retry tabuľka ani bypass unique pair nevznikli.

## Audit, capacity a kompatibilita

Ponuka používa pôvodné `DispatchOffer`, insert aj `repository.audit` s actor_type SYSTEM, reason_code OFFER_CREATED a oboma actor identifikátormi null. Trasa v existujúcom driver offer preview sa zaokrúhľuje rovnako ako predtým. GPS, presný pickup ani provider payload sa do auditov nepridávajú. V1–V24, grants, historické audit CHECK/uniqueness a append-only ochrany sa nemenia.

OFFERED ponechá booking SEARCHING a nemá rezerváciu. Iba vlastný živý DRIVER cez existujúci accept atómovo vytvorí ACTIVE reservation, ACCEPTED offer/audit a Bookings ASSIGNED. ADMIN I16 create/replay, I17 offers, I18 lifecycle, booking expiry/reconciliation a Pricing fungujú nezávisle od default-off automatic evaluation.

AD02 nesľubuje jednu aktívnu OFFERED per booking naprieč nepretržitými kolami alebo viacerými workermi. Paralelný ACCEPT inej už existujúcej ponuky môže po commitnutí create zmeniť jej actionable stav; accept stále pod lockmi zabráni druhej rezervácii. Sekvenčná koordinácia, persistentné claimy a pokračovanie patria do AD03.
