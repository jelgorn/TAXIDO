# AD01 — Driver Location Foundation

Základ I19 `95e9299ea38506025ce7c313a07046916fa0242a`, vetva `dev`. Pred implementáciou čistý checkout TAXIDO1.0 a fetch potvrdil totožný origin/dev. Bez branch/worktree/PR/GitHub Actions. [ADR a AD02 hranica](automatic-dispatch-architecture.md), [presné výsledky a reprodukcia](driver-location-evidence/README.md).

## API a vlastníctvo

Nový produkčný kontrakt je iba `PUT /api/v1/drivers/me/location`, application/json. Identity pochádza zo živej cookie alebo existujúcej verified bearer session. DRIVER rola nestačí bez ACTIVE účtu, APPROVED profilu a ONLINE. Location write nepotrebuje voľnú kapacitu/vozidlo; GPS samo nikdy nespraví vodiča eligible a nezasiahne prijatú jazdu. Plnú matchable podmienku skladá až interný Dispatch read.

```json
{"latitude":48.123456,"longitude":17.123456,"accuracyMeters":10,"observedAt":"2026-10-26T12:00:00Z"}
```

Príklad je výhradne syntetický. Štyri polia sú povinné. Súradnice a accuracy musia byť skutočné konečné JSON čísla, nie string/boolean/null/NaN/Infinity. Latitude −90..90, longitude −180..180, accuracy kladná a najviac nakonfigurovaný limit. observedAt musí byť ISO-8601 instant string, nie číselný epoch. Pri uložení sa normalizuje na PostgreSQL mikrosekundy; reálny browser dodáva milisekundy. Extraneous fields vrátane driverId/accountId sa odmietnu. Neexistuje foreign-resource location endpoint ani public GPS read.

200 receipt obsahuje iba `{driverId,observedAt,receivedAt,expiresAt}`. GPS sa nevracia ani v receipt. receivedAt je dôveryhodný serverový čas spracovania po získaní eligibility lockov, nie client timestamp alebo sľub merania prvého TCP bajtu. expiresAt = min(observedAt,receivedAt) + freshness; povolený mierne budúci client clock teda nepredĺži platnosť. Receipt potvrdzuje prijatie vzorky, nie matching/voľnú kapacitu.

| Stav | Kód / význam |
|---|---|
| 400 | INVALID_REQUEST alebo INVALID_LOCATION — typy, chýbajúce/extra polia, rozsahy, neplatný instant/číslo |
| 401 | Neplatná/revokovaná session pri autentifikácii |
| 403 | CUSTOMER/ADMIN-only/stratená DRIVER rola; CSRF_INVALID pri unsafe cookie requeste |
| 404 | DRIVER účet bez vlastného profilu; cudzie ID v body nie je oprávnenie, ale invalid request |
| 409 | DRIVER_NOT_ELIGIBLE pre OFFLINE/suspended; LOCATION_OUT_OF_ORDER pre staršie alebo konfliktné rovnaké observedAt |
| 422 | LOCATION_STALE, LOCATION_IN_FUTURE, LOCATION_INACCURATE |
| 429 | LOCATION_RATE_LIMITED pre príliš skorý novší sample |
| 503 | DRIVERS_UNAVAILABLE, bez SQL/coords alebo provider detailov |

Všetky úspechy aj owning-controller chyby sú no-store. Existujúca HTTP security vracia svoje no-store identity/CSRF errors. Anonymný unsafe request bez verified bearer/cookie môže skončiť CSRF_INVALID 403 ešte pred authorization; anonymný GET driver je 401. Žiadne CSRF ignorovanie alebo nový credential transport. DRIVER/account sa po čakaní na Account/Driver locky revalidujú. DTO a interné GPS toString sú redigované; handler neloguje exception/body/SQL s bodmi.

## Konfigurovateľná politika

Hodnoty sú bezpečný počiatočný návrh, nie namerané GPS/backend SLA.

| Spring property / env suffix `TAXIDO_DRIVER_LOCATION_` | Default | Povolená hranica |
|---|---|---|
| freshness / FRESHNESS | PT30S | 5 s..2 min, mikrosekundová presnosť |
| future-skew / FUTURE_SKEW | PT2S | 0..5 s |
| max-accuracy-meters / MAX_ACCURACY_METERS | 100 | konečné, >0..10000 m |
| min-interval / MIN_INTERVAL | PT2S | 1..30 s |
| retention / RETENTION | PT5M | aspoň freshness + future-skew, najviac 24 h |
| cleanup-enabled / CLEANUP_ENABLED | true | Worker možno vypnúť v deterministickom teste; freshness funguje nezávisle |
| cleanup-delay / CLEANUP_DELAY | PT1M | Prevádzkový interval Spring scheduleru |

Stará vzorka na presnej hranici freshness sa odmietne. ObservedAt nad povoleným future skew sa odmietne. Povolené maximá DB sú technické, aplikačná politika je užšia. Prevádzkové intervaly treba nastaviť tak, aby upload mal rezervu vo freshness okne; web predvolene odosiela najskôr každých päť sekúnd, serverové throttling konflikty rešpektuje.

## V24, concurrency a retencia

V1–V23 sú nezmenené. V24 pridáva `driver_current_location`: driver_id PK/FK na skutočný profil, latitude/longitude/accuracy double precision, observed_at/received_at timestamptz. Jeden aktuálny **prijatý** bod na driver, žiadna trasa ani rastúca GPS história. DB kontroluje geografické hranice, nenulovú presnosť, finite timestamps a technické časové hranice; NaN/Infinity neprejdú cez číselné CHECK podmienky.

Pred nasadením nového buildu treba vykonať štandardnú explicitnú V24 migráciu cez taxido_migration podľa existujúceho DB runbooku. Aplikácia naďalej nemigruje pri štarte a runtime rola nemá DDL. Nevykonávať down/reset historických migrácií; návrat aplikácie nemení V1–V24 alebo existujúcu jazdnú históriu.

Zápis pod Account → Driver lockmi používa atómový INSERT ON CONFLICT UPDATE s observedAt > predchádzajúci a receivedAt ≥ predchádzajúci. DB trigger samostatne zakazuje prepis starším/rovnakým observedAt a spätný receivedAt. Presný opakovaný platný sample vráti pôvodný receipt bez update a bez obnovenia času prijatia. Iný payload s rovnakým časom alebo starší čas je 409. Novší sample skôr než minInterval je 429, nie zápis. Súbeh môže odmietnuť novší sample na rate limite, ak starší práve vyhral; garantuje sa poradie **prijatých** vzoriek a jediný riadok, nie prijatie všetkých meraní.

Runtime taxido_app má SELECT/DELETE a iba potrebný column INSERT/UPDATE; driver_id nemožno meniť. Bez table-wide UPDATE, TRUNCATE, DDL, runtime vlastníctva alebo public execute na novom trigger function. Retention index je received_at. Worker po minúte odstráni najviac 500 záznamov starších než retention cez FOR UPDATE SKIP LOCKED; pri backlogu/odstávke môže odstránenie z aktívnej tabuľky meškať. Čerstvosť a zákaz párovania po expiracii platia ihneď pri každom reade a nezávisia od cleanupu. Cleanup nikdy nemení reservation/booking/offer.

OFFLINE/suspension/revokácia/vehicle alebo Fleet neplatnosť odstránia vodiča z matchable výsledku aj pri uloženom čerstvom bode. Nevykonáva sa plošný GPS audit/history. Neplatný alebo nepresný nový sample nezmení posledný prijatý bod; ten môže zostať platný iba do pôvodnej expiry. Zber nie je zákaznícky tracking, vykázanie fyzickej polohy nie je dôveryhodný dôkaz identity zariadenia ani ochrana proti GPS spoofingu.

## Interná matchable projekcia

Drivers vlastní `DriverLocationDiscovery` relation; Dispatch `MatchableDriverLocations` kombinuje GPS s existujúcou operational/capacity relation cez `DispatchDiscoveryRepository.availableRelationSql()`. ADMIN `page()` používa ten istý operational/capacity základ a nezískava GPS. Žiadna duplicita Fleet/vehicle/role/kapacity pravidiel. Interný read je RR snapshot, bounded limit 1–100, stabilná UUID keyset enumerácia bez rankingu; po SQL odfiltruje už expirované body aj pri pomalom reade.

Matchable vyžaduje aktívny verified DRIVER účet, APPROVED/ONLINE profil, aktuálne priradené schválené aktívne vozidlo správnej kategórie, platný Fleet kontext, voľnú driver aj vehicle kapacitu a čerstvý prijateľný GPS sample. UNKNOWN nie je 0 vzdialenosť. Táto projekcia nikdy neautorizuje offer command. AD02 revalidácia, pravý ETA a SYSTEM create sú presne oddelené v [ADR](automatic-dispatch-architecture.md).

## Web a súhlas

Existujúca `/vodic` stránka dostupnosti má panel „GPS pre automatické párovanie“. Nevyžiada Geolocation po login/ONLINE automaticky. Až tlačidlo „Súhlasím a zapnúť zdieľanie GPS“ spustí foreground watchPosition v secure context (HTTPS/localhost), s approved ONLINE profilom a pripraveným vozidlom. Google Maps/Places nie sú pre GPS potrebné. UI zobrazuje dostupnú, zastaranú, nepresnú, nepovolenú alebo nedostupnú GPS a otvorene uvádza, že ONLINE samo nestačí a automatický matching ešte nie je spustený.

Hook drží iba najnovší queued sample v pamäti, posiela presné štyri polia cez existujúci AuthSession a má jeden flight + päťsekundový throttle, ktorý sa zachová aj cez pause/revalidáciu. Žiadne Idempotency-Key, bearer injection, log/telemetry, storage GPS bodov alebo testovacia poloha v produkcii. Response obsahuje iba prijímací receipt. UI freshness používa serverové receipt okno a monotónny čas od začiatku requestu, nie predpoklad synchronizovaných browser/server hodín.

Hidden/offline/unmount/stop okamžite clearWatch, zahodia queued point/timery a abortujú request. Foreground/reconnect pri trvajúcom súhlase založí nový watch; pôvodný PUT sa nereplayuje, čaká sa na nový sample. Watch epoch a account/generation guard zahodia aj callback alebo response ignorujúce abort. Súhlas je iba v pamäti a scoped na account/generation; pri logout/role/account boundary sa neobnoví v inom účte. Pri 401/403 sa workspace odpojí bez business retry. Pri pozorovanej zmene na OFFLINE/neschválený profil sa zber vypne; GPS neukončí prijatú jazdu. Pri zmene stránky na ponuky/aktívnu jazdu sa dashboard odmontuje a GPS stopne. Background tracking sa nesľubuje. Externá revokácia sa klientovi prejaví až pri ďalšom reade/uploade; server odmietne zápis podľa živej identity a už odoslané meranie nemožno spätne odvolať.

Explicitný clear-location command bol zvážený a v AD01 sa nepridáva: pri strate siete by nebol zárukou, pri neistom in-flight PUT by samotný DELETE bez ordering tombstone/generation mohol vzorku obnoviť a pridal by ďalší stavový kontrakt. Stop znamená okamžité zastavenie nových údajov na klientovi, nie potvrdené serverové vymazanie. UI vysvetľuje, že posledný prijatý bod môže platiť do expiry a pre okamžité ukončenie dostupnosti má vodič prejsť OFFLINE. Serverová expiry a eligibility fungujú aj bez akéhokoľvek clearing requestu. Retencia DB záznamu je oddelená od freshness; WAL a zálohy potrebujú samostatnú prevádzkovú retenčnú politiku.

## Dôkazy a limity

Nové unit/integration tests overujú typy, hranice a clock, role/ownership/CSRF, SQL poradie/upsert/grants, súbeh, retenciu, occupancy aj Fleet/vehicle/Identity kontext. Deterministický clock existuje iba v test configuration, nie v produkcii. Testy bezpečnostných zmien cez privilegovaný SQL sa obmedzujú na disposable fixtures podľa existujúcich read/security testov; reálne browser provisioning a dostupné business operácie idú HTTP. Nepribudol debug/test-only produkčný endpoint.

Browser E2E používa skutočný production React/Spring/PostgreSQL a test-only syntetický Geolocation/visibility zdroj. To dokazuje aplikačný tok, nie fyzickú GPS presnosť či správanie OS na pozadí. Reálny GPS mobilný smoke zostáva pilotným gate. AD01 nemení trusted DispatchService.offer, nevytvára automatické ponuky, nevolá ETA provider a nedokazuje hotový matching engine.
