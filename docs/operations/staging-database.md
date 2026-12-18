# STAGING-DB-UPGRADE-01

| Pole | Hodnota |
|---|---|
| type | RUNBOOK |
| status | CURRENT |
| owner | Backend/DB a staging maintainer |
| scope | #66 · hosted DEMO V64 a historický PostgreSQL/PostGIS restore drill, #69 · V63 cutover a rollback, #25 · hranice V64 |
| sources | [V60](../../backend/src/main/resources/db/migration/V60__tariff_sets_and_sandbox_commission.sql), [V59](../../backend/src/main/resources/db/migration/V59__restrict_tracking_point_deletion.sql), [staging TLS/ACL](../../ops/staging/runtime-check.sql), [kandidát A1](sandbox-candidate.md), [stav](../STATUS.md#staging-db-upgrade-01) |
| checked_at | 2026-12-14 |
| checked_ref | Hosted V64 nad `7b5b61df4d13a98115c7965936d0a5491572c526` a pracovný diff #94. Historické FIX-02 nad `483c82e6debc62f5880da856f5684491f458323e` podľa [PR #118](https://github.com/jelgorn/TAXIDO/pull/118). |

## Hosted DEMO V64 · nová syntetická DB #66

1. Vlastník potvrdí `NEW_SYNTHETIC`, cieľový host, dva originy, DNS, certifikáty, privátny PostgreSQL
   endpoint a CA, jedinečné staging DB meno a nový samostatný volume. Eviduj existujúce DB a volume
   read-only a zachovaj ich. Na `PRESERVE_UPGRADE` použi osobitne schválený [maintenance postup](#staging-maintenance-a-rollback).
2. Pripni manifest zo schváleného integrovaného `main` a úspešného full CI pokusu. Zaznamenaj SHA/tree,
   run/attempt, `candidate_id`, štyri payload SHA-256, V1–V64 inventár z JAR-u, POM a konfiguráciu.
   Over presné payloady na cieľ a skutočný hostový POM podľa [candidate preflightu](sandbox-candidate.md#hosted-demo-94).
   Nainštaluj root-owned runtime tooling do `/srv/taxido-staging/ops` a POM pod názvom `backend-pom.xml`
   z presného zdrojového stromu. Preflight porovná ich digesty a použitý staging overlay s manifestom.
   Overené `manifest.json` ulož bez úprav ako root-only `/etc/taxido-staging/hosted-release.json`.
   Použi existujúce [hostové rozloženie a spúšťač](../product/d2-staging-architecture.md).
3. Na autorizovanom novom cieli priprav PostgreSQL 17/PostGIS podľa [bootstrapu](../../backend/docker/postgres/bootstrap.sql).
   Použi oddelenú provisioning identitu pre DB, extension, ownerov, roly a privátne secrets, samostatný
   `taxido_migration` pre Flyway a `taxido_app` pre Spring. `taxido_role_writer` a `taxido_admin_provisioner`
   ostávajú NOLOGIN. Povoľ DB prístup iba schváleným klientom. Migration a runtime login používajú
   vlastné heslá a `verify-full` s overenou CA/SAN. Runtime SQL kontroluje neprítomnosť nadbytočných
   práv, role membership aj efektívne ACL.
4. Vykonaj explicitné Flyway `migrate` na novom cieli s balenými SQL a overeným Maven POM.
   Spring má Flyway vypnuté. Vyžaduj presne úspešné V1–V64, Flyway `validate` bez ignorovaných
   migrácií, `D2_DB_PASS`, správne extension, indexy, constraints a V2 dáta. Urob chránený dump
   s digestom, obnov ho na ďalšom izolovanom cieli a zopakuj kontrolu verzie, checksumov, ACL,
   dát a provider-OFF health. Zaznamenaj bod, postup obnovy a výsledok.
5. Priprav aktuálny Web a mobilný nginx include pre potvrdené originy. Prever `nginx -t`, TLS trust
   v browseri aj na oboch telefónoch, smer cookie/CSRF a Bearer routov, readiness, ARRIVE/START
   recovery a ochranu admin/actuator ingressu. Customer App Links asociuj s presným package a
   overeným podpisom APK. GoPay callback ingress ostáva zatvorený do vlastnej brány.
6. S ingressom zatvoreným pre novú prácu nechaj dobehnúť existujúce operácie cez autorizovanú recovery.
   Po overení zálohy a izolovaného restore potvrď bod obnovy pre túto DB a release. Root-only
   `/etc/taxido-staging/recovery.approved` obsahuje JSON polia `manifest_sha256`, `database`
   vo formáte `hostname:port/database`, `backup_sha256` a `restore_reference` na existujúci
   záznam úspešného restore. Preflight kontroluje väzbu záznamu na presný manifest a endpoint.
   Obsah mimo-hostovej zálohy a výsledok obnovy overuje správca podľa bodu 4.

   ```bash
   sudo /usr/local/sbin/taxido-stage-backend --preflight --hosted-manifest "$MANIFEST_SHA256" "$JAR_SHA256" < "$CANDIDATE_JAR"
   ```

   Príkaz skontroluje SHA-256 JAR-u, provider-OFF konfiguráciu, presnú Flyway schému, checksumy,
   runtime TLS/ACL, aktívne bookingy, pending/unknown/authorized intenty, pending/review operácie
   a GoPay REVIEW alebo hold. `PASS HOST_PREFLIGHT` nevyužíva ani nespotrebuje stop approval.
   Potvrď efektívnu jednotku systemd, jej drop-in súbory, env a ingress proti schválenému presetu.
   Až po owner GO nastav root-only `deployment.approved` na jeden riadok s troma SHA-256 oddelenými
   jednou medzerou v poradí JAR, manifest, súbor `recovery.approved`. Hosted nasadenie používa rovnakú
   invokáciu bez `--preflight` a spotrebuje stop approval. Ak je hosted manifest nainštalovaný,
   pôvodná invokácia iba s JAR digestom sa odmietne. Po stop sa zopakujú DB kontroly vrátane runtime
   sessions a pred výmenou sa znovu overí JAR v privátnom staging adresári. Pri Webe a APK over
   nemenný výber payloadov tesne pred prepnutím Web adresára alebo distribúciou APK.
7. S presným JAR/Web/APK spusti provider-OFF smoke s vypnutou realtime delivery. Over health,
   cookie/CSRF a Bearer ownership, REST recovery, disabled provider výsledky a schopnosť Spring/DB
   prežiť reštart s perzistentnými dátami. Priprav výlučne syntetický ADMIN, Customer a dvojicu
   Driver účtov, vozidiel a assignmentov. Heslá, tokeny ani raw diagnostika nepatria do evidencie.
8. Pred booking admission nech #82 schváli EUR hodnoty a pokrytie, publikuje úplný verziovaný cenník
   Economy/Business/First Class/XX7 a zvolí sandbox commission policy 2 (5 %). Google aktivuj až po
   #7/#69, schválení scope, coverage, provenance a budgetu. GoPay Sandbox aktivuj až po schválení
   merchant/v3, callback ingressu, finančných limitov, selectoru, okna a recovery podľa
   [GoPay runbooku](gopay-sandbox.md). Hostové, finančné a fyzické výsledky eviduj v #66/#83/#41.

Rollback má samostatné rozhodnutie o kompatibilite. Pri nezhodnej generácii backendu najprv vypni
realtime delivery, ukonči streamy, ustáľ tracking autoritu a zastav príjem novej práce. Automatická
obnova JAR-u pri neúspešnom štarte vyžaduje spravovaný predchádzajúci digest, identické balené SQL
a opakovaný drain/Flyway/TLS/ACL po zastavení neúspešného kandidáta.
Nekompatibilnú schému rieši schválená oprava dopredu alebo obnova do izolovaného cieľa s finančným
reconciliation plánom. Automatický downgrade DB sa nevykonáva.

## Historický referenčný kontrakt V60

`SOURCE_SCHEMA_INVENTORY` je V1–V60. `PACKAGED_SCHEMA_INVENTORY` je inventár z overeného JAR-u.
`TARGET_SCHEMA_VERSION` je 60. `ACTUAL_STAGING_SCHEMA` vyžaduje autorizovaný inventár konkrétnej DB.
V52 a V58 sú referenčné restore fixture baseline. V59 je bezprostredný predchodca V60. Neznámy alebo
nesúvislý prefix, chýbajúca migrácia, iný checksum a zlyhaný či out-of-order záznam zastavia údržbu.

V57 udelila runtime široký `DELETE` na `tracking_current_location`. Staging guard túto tabuľku
odmietol. V58 spúšťa `invalidate_tracking_source()` s právami `taxido_migration` aj pri zdrojovej
zmene pod `taxido_role_writer`. Samotný `clear_tracking_point()` pred V59 bežal ako invoker.

| Možnosť | Prínos | Riziko a náklady | Voľba |
|---|---|---|---|
| A · allowlist pre existujúci grant | Zachová SQL volania a poradie zámkov bez V59 | Runtime môže odstrániť všetky aktuálne chránené body vrátane čerstvých. Rozsah presahuje transakčné revokácie a bounded retention. | Nie |
| B · jedna privilegovaná cesta mazania | Odoberie priamy grant | Spoločný vstup by musel kombinovať dva odlišné predikáty a oprávnenia. Vstup na výber bookingu by rozšíril možnosti runtime a vedel obísť zámok autority. | Nie |
| C · trigger a samostatná retenčná funkcia | Trigger dedí lock autority a viaže mazanie na `NEW.booking_id`. Retenčný vstup nemá identifikátor jazdy ani veľkosť dávky. | Dve malé definície a koordinovaný upgrade kódu. Užší vstup stále dovolí opakované volania a najskorší možný cutoff podľa podporovanej politiky. | Áno |

V59 udeľuje `taxido_app` iba `EXECUTE` pre `remove_expired_tracking_points(timestamptz)` a odoberá
priamy `DELETE`. Dávka vyberá maximálne 500 prijatých bodov s `FOR UPDATE SKIP LOCKED`. Databázový
strop cutoffu je čas príkazu mínus päť sekúnd, čo je dolná hranica aplikačnej politiky pri nulovom
future-skew. Aplikácia odovzdáva vlastnú nastavenú retenciu. Obe funkcie majú vlastníka
`taxido_migration`, kvalifikované objekty, `search_path = pg_catalog, pg_temp` a odobraté PUBLIC EXECUTE.
Čítanie a zápis aktuálneho bodu naďalej autorizuje aplikácia na základe session, rezervácie a generácie.
Predvolené nastavenia schedulerov určuje existujúca konfigurácia.

`taxido_app` sa prihlasuje priamo a podľa bootstrapu nemá žiadne explicitné členstvo v databázovej
role. Runtime gate to overuje podľa OID v `pg_catalog.pg_auth_members`. Odmietne každú priamu väzbu
bez ohľadu na `ADMIN`, `INHERIT`, `SET` a efektívne ACL. Tým pokryje aj začiatok každej tranzitívnej
cesty. Implicitné oprávnenia `PUBLIC` nemajú v tomto katalógu členskú väzbu. Samostatné kontroly
efektívnych práv vrátane `PUBLIC EXECUTE` naďalej platia. `taxido_migration` je členom
`taxido_role_writer` s `INHERIT FALSE`. `taxido_role_writer` aj `taxido_admin_provisioner` sú `NOLOGIN`.

### Cesty mazania a zámky

| Operácia a volajúci | SQL a efektívna rola | Zámky, transakcia a výsledok |
|---|---|---|
| Prepare po predchádzajúcom štarte, confirm, explicit revoke · `RideLocationService` a `TrackingAuthorityRepository` | `INSERT … ON CONFLICT` / `UPDATE tracking_authority` pod `taxido_app`. Trigger `clear_tracking_point()` maže pod `taxido_migration`. | Doménové zámky podľa cesty, autorita pred bodom. V rovnakej transakcii zmizne bod danej jazdy po zmene generácie. Prvý prechod z generácie 0 odstraňuje aj prípadný legacy bod. |
| Renew · `RideLocationService` | `UPDATE expires_at` pod `taxido_app` | Doménové zámky a autorita. Platné obnovenie lehoty nemení generáciu. |
| Session revoke, zmena alebo delete · identity lifecycle | V57 session triggery → `invalidate_tracking_source()` a `clear_tracking_point()` pod `taxido_migration` | Session → autority podľa booking ID → body. Aktualizácia zdroja, odobratie ticketu a zmazanie bodu commitujú spolu. |
| Odobratie/zmena DRIVER roly, deaktivácia Accountu · owner/role writer | V57 account/role triggery → rovnaké SECURITY DEFINER funkcie | ACCOUNT alebo zdieľaný Account lock pri role → autority podľa booking ID → body. Role writer nepotrebuje priamy prístup k tracking tabuľkám. |
| Zmena schválenia alebo identity Drivera | Driver lifecycle → `tracking_driver_loss` pod `taxido_migration` | Driver → autorita → bod v zdrojovej transakcii. |
| Zmena vlastníka, ukončenie alebo zrušenie Bookingu | Booking lifecycle → `tracking_booking_loss` pod `taxido_migration` | Booking → autorita → bod. Stav/oprávnenie a zmazanie sú súčasťou zdrojovej transakcie. |
| Strata kapacity alebo zmena bindingu | Capacity lifecycle → `tracking_reservation_loss` pod `taxido_migration` | Rezervácia → autorita → bod v zdrojovej transakcii. |
| Expirácia autority a retention worker · `removeExpiredBatch` | Bounded `UPDATE` expirácie pod `taxido_app` a trigger pod ownerom. `removeBefore` volá funkciu cez EXECUTE pre protected tabuľku. | Autorita → bod pri expirácii. Retenčná dávka zamyká len body v poradí `received_at, booking_id`. Čítanie odmietne expirovaný ticket hneď, fyzické zmazanie je samostatné. |
| Legacy ride a Driver GPS cleanup | Existujúci `DELETE` na `ride_current_location` a `driver_current_location` pod `taxido_app` | Existujúce bounded dávky a zámky. `guard_legacy_tracking_write()` blokuje legacy zápis chráneného Bookingu. |
| FK cascade pri autorizovanom zmazaní Bookingu | Booking → authority → point cez PostgreSQL FK triggery | Jeden commit, interné referenčné akcie. Runtime nemá široký SQL DELETE na Booking ani authority. |

## Handoff PRICING-STATIC-01 pre #66

1. Na schválenom staging cieli najprv inventarizuj PostgreSQL/PostGIS, schému a Flyway históriu
   vrátane checksumov, ownership/role memberships, ACL, tarify podľa scope/version/status,
   existujúce Sandbox earnings podľa verzie a otvorené platobné operácie. Stačia počty a sanitizované
   dôkazy. Skutočná staging schéma ostáva UNKNOWN do autorizovaného inventára.
2. V60 zachováva historické tarifné ID, quote, booking, payment a earnings. Pridáva klasifikáciu
   novej sady, nemennosť a kontrolu kompletnosti pri commite. Pridáva referenčnú tabuľku
   Sandbox provízií a validovaný FK vrátane sadzby. Runtime dostane iba SELECT na novú tabuľku.
   INSERT taríf je po stĺpcoch a vkladá DRAFT; runtime nemá zápis do publikovaných hodnôt.
3. Pred staging migráciou odlož a over obnoviteľnú zálohu. Obnov ju do izolovaného cieľa
   s rovnakými rolami a verziami PostgreSQL/PostGIS. Over checksumy, dáta, V60 migráciu,
   finančné väzby, TLS/runtime ACL, kompatibilný JAR a Provider-OFF health. Použi schválený
   rollback obnovou pre-upgrade zálohy spolu s kompatibilným JAR-om. Po nových zápisoch treba
   najprv rozhodnúť, ako zachovať ich účtovné a prevádzkové účinky.
4. Tarifu schváľ samostatne pre konkrétne prostredie, coverage, interval, menu a všetky štyri
   sadzby. Publikuj cez autorizovaného ADMIN až po potvrdení obnovy a schválení. Prípadný návrat
   k sadzbám je publikácia vyššej verzie so schválenými hodnotami.
5. Pre Sandbox earnings V2 získa samostatné schválenie prevádzkovateľ v rámci #83 a viaže ho na
   existujúce Sandbox CARD/provider schválenia. Explicitne určí verziu 2, UTC čas a referenciu.
   Nasadenie schémy necháva tieto aktivačné údaje prázdne. [Pricing a commission kontrakt](../architecture/pilot-pricing.md).

## Izolovaný release drill

Použi PowerShell 7, Java 21, Maven wrapper, OpenSSL a lokálny Docker s pripnutým PostGIS image.
Pre presnú identitu najprv úspešne vykonaj Maven `verify` na čistom candidate checkout-e.
Pri hosted JAR-e z rovnakého checkoutu over receipt, digest a A1 manifest podľa [postupu kandidáta](sandbox-candidate.md).

```powershell
pwsh -NoProfile -File ops/staging/Run-LocalDbGate.ps1 -OpenSsl <openssl> -Jar <verified-backend.jar> -RestoreDrill
```

Bez `-RestoreDrill` ten istý runner overí runtime TLS/ACL a inventár rolí na disposable klastroch.
Pre tento režim vyžaduje aj Python 3. Regresia premenovania používa produkčný inventarizačný SQL súbor.

Runner používa lokálny Docker socket, náhodne pomenované kontajnery, nové bootstrap credentials a
TLS viazané na loopback porty. Zdroj dostane historické účtenky a earnings z `HistoricalEarningsFixture`
a syntetickú GoPay frontu bez I/O k providerovi. V58 pridáva tombstones autority ukončených jázd.
Runner obnoví celé archívy V52 a V58 vrátane vlastníctva, PostGIS a Flyway histórie. Pred obnovou kontroluje
identitu a prázdny cieľ, digest na hoste aj v kontajneri a odmietne upravenú kópiu. Cielené negatívne
kontroly vyvolajú chybu zálohy pre neexistujúci zdroj a odmietnutie zmeneného Flyway checksumu na
obnovenom V58. Kontrola checksumu mení kópiu SQL súboru v dočasnom adresári. Obnova zlyhá pri
prvej chybe. Po obnove porovná definície, počty, usporiadané SHA-256 digesty všetkých tabuliek a finančné
väzby. Potom spustí Flyway na V60, overí prázdny pending zoznam, dáta, TLS/ACL a JAR cez private health a
Bearer smoke. Rollback obnoví archív V58 ešte raz do nového DB klastra po úspešnom upgrade.
Samostatný čerstvý install a TLS drift guard bežia v backend CI. Celý restore drill je release gate.

Sanitizované `backup-v52.json` a `backup-v58.json` vzniknú až po úspešnom overení danej zálohy.
Obsahujú ID, UTC recovery point, klasifikáciu, PostgreSQL/PostGIS, Flyway históriu, revíziu, JAR digest,
tooling, veľkosť, hash a časy. Dump súbory a diagnostiku nechaj v privátnom adresári mimo versionovaných
zdrojov. Uchovávaj ich podľa schválených pravidiel pre testovacie dáta.

RPO je viazané na konzistentný snapshot. Pri návrate sa zmeny po snapshote musia zachovať alebo
vyhodnotiť pred cutoverom. Syntetický beh má zdroj bez ďalších zápisov počas backupu.
RTO meraj od vytvorenia obnovovacieho cieľa cez restore, kontroly a zdravý backend. Manifest zvlášť
zaznamenáva čas backupu, restore, validácie, štartu a celkovej obnovy vrátane provisioningu a upgrade.
Rozsah a veľkosť reálnej staging DB zostávajú samostatné vstupy do odhadu.

Lokálny drill `7f6c8dd9ad0c4ac0a0800e66b8e3483d` na revízii
`630a3bc2f58acd8f1adca85acacba2c28060281f` meral obnovu a prechod V52/V58 na V59
za 22,27 s a 21,98 s. Samostatná rollback obnova V58 trvala 9,23 s. PostgreSQL 17.11, PostGIS 3.6.4
a archívy veľkosti približne 0,6 MB určujú rozsah merania. [Evidencia PR #118](https://github.com/jelgorn/TAXIDO/pull/118).

## Staging maintenance a rollback

1. Vyber jeden kandidát schváleného `main` a archivuj jeho A1 manifest, Git checkout/tree, JAR SHA-256,
   zdrojový a balený inventár. Získaj od prevádzkovateľa potvrdenie prostredia, endpointu, DB mena, CA
   a aktívneho artefaktu. Zaznamenaj aktuálnu backup evidenciu. Pred každým príkazom over host, DB a rolu.
2. Na autorizovanom endpointe nastav v privátnom shelli `PGSSLMODE=verify-full` a dôveryhodnú
   `PGSSLROOTCERT` s oddeleným migration loginom. Použi chránený password file. Spusť read-only inventár
   `psql -X -v ON_ERROR_STOP=1 -f ops/staging/db-inventory.sql`. Inventár v jednej read-only transakcii
   vypíše atribúty vrátane `LOGIN` a `INHERIT` a úplné väzby členstva v prepojených skupinách rolí
   TAXIDO a vlastníkov databázy a schém `taxido` a `taxido_geo`. Zahŕňa oba smery a tranzitívne väzby
   aj pri rolách mimo `taxido_`. Každá väzba obsahuje názvy člena, udelenej roly, grantora a príznaky
   `ADMIN`, `INHERIT`, `SET`. Poradie je deterministické a výstup rolí neobsahuje heslá ani hashe.
   Názvy a atribúty rolí pochádzajú z jedného materializovaného snapshotu `pg_roles` v transakcii
   `REPEATABLE READ READ ONLY`. OID člena, udelenej roly a grantora sa používajú pri spájaní katalógov.
   Porovnávací výstup používa názvy a pri nevyriešenej členskej referencii príkaz zlyhá pred výpisom rolí
   a členstiev. Pôvodný `pg_get_userbyid()` mohol pri súbežnom premenovaní vidieť novší názov, než videli
   priame čítania katalógu. Aj názvy vlastníkov sa teraz čítajú z katalógu v tej istej transakcii.
   Funkcie `has_*_privilege` zisťujú aktuálne efektívne ACL. Pri ich vyhodnotení zohľadni súbežné zmeny
   oprávnení. [Izolácia systémových katalógov v PostgreSQL 17](https://www.postgresql.org/docs/17/mvcc-caveats.html).
   Runtime rolu skontroluj cez `runtime-check.sql` podľa verzie. Históriu porovnaj s candidate inventárom.
   Pre baseline použi Flyway
   `validate` s výnimkou iba `versioned:pending`; po upgrade vyžaduj všetky migrácie a nulový pending.
3. V schválenom maintenance okne zavri ingress, dobehni aktívne jazdy, holdy, pending GoPay operácie,
   workery a callbacky podľa [GoPay runbooku](gopay-sandbox.md). Potvrď snapshot hranicu a získaj
   samostatný owner approval. Zastav `taxido-staging.service`, ostatných writerov a over absenciu
   runtime sessions. Pri unresolved operácii zostáva NO-GO.
4. V privátnom šifrovanom úložisku s `umask 077` vezmi `pg_dump --no-password -Fc -f "$dump"`
   z overeného zdroja. Použi nástroj kompatibilný s verziou PostgreSQL a capture požadovaných
   extension verzií a tablespaces. Zapíš `sha256sum "$dump"` a rovnaké polia ako v manifeste drillu.
   Migration/history rola nemusí čítať všetky objekty. Pre dump použi schválenú backup/owner identitu.
   Databázový `pg_dump` obsahuje grants s pôvodnými identitami. Clusterové roly a členstvá provisionuj
   na oddelenom cieli samostatne podľa [bootstrapu](../../backend/docker/postgres/bootstrap.sql)
   a schváleného read-only inventára. Použi vlastné tajomstvá cieľa.
5. Na výslovne autorizovanom novom klastri over, že databáza z archívu neexistuje a služby na cieľ
   nesmerujú. Použi oddelený `PGSERVICE` pre restore a pre zdroj. Po kontrole `sha256sum -c`
   spusti `pg_restore --exit-on-error --create --dbname=postgres "$dump"` na restore klastri.
   Obnovu s `--create` PostgreSQL smeruje na DB meno v archíve. Porovnaj záznamy `role` a `membership`
   zo zdroja a cieľa podľa názvov a over schválené atribúty a členstvá vrátane grantora. Pred aktiváciou
   vyrieš každý rozdiel oproti schválenej konfigurácii. Porovnaj tiež schému vrátane ACL a ownerov,
   Flyway checksumy, počty a obsahové digesty, referenčné a finančné väzby, idempotency a historické
   snapshoty. Kontroly vykonaj v autorizovanom prostredí a publikuj len sanitizovaný výsledok.
6. Na obnovenej kópii vyskúšaj presné balené SQL cez Flyway `migrate`, potom `validate`, TLS/ACL,
   finančné porovnanie a Provider-OFF smoke s kandidátom. Po PASS a samostatnom schválení spusti
   rovnaké balené SQL cez migrator v staging DB. Použi existujúci `migration` Maven profil
   s explicitnou TLS URL a `taxido_migration`. Po `validate` over verziu, nulový pending,
   integritu a `D2_DB_PASS`. Host release command vyžaduje už pripravenú schému.
7. Použi schválený Provider-OFF deployment a loopback health, Bearer hranicu a integritu.
   Uvoľni ingress po owner GO. Pri odchýlke nechaj ho zatvorený a zaznamenaj posledný bezpečný bod.

**Application rollback** používa iba predchádzajúci artefakt preukázateľne kompatibilný s novou schémou.
Automatika overí spravovaný digest a rovnaké balené migrácie. V58 kód môže stále používať priamy
DELETE pri cleanup, preto návrat na V58 JAR pri V59 vyžaduje presnú verifikáciu a schválenie.
**Forward fix** je nová migrácia, ak sa dá bezpečne opraviť drift alebo chybná schéma pri zachovaní dát.
**DB recovery** používa pre-upgrade snapshot v novom izolovanom cieli. Ponechaj pozastavené zápisy,
zachovaj pôvodnú DB a urči rozdiel po recovery pointe a jeho dopad vrátane externých finančných
faktov. Owner musí schváliť reconciliation plán, cieľ, artefakt a cutover. Flyway história ostáva
v pôvodnom stave snapshotu, bez ručných úprav, `repair` alebo down migrácií.

### Cutover V62 → V63 (#69)

Použi kroky 1–7 s V62 zálohou a kandidátom obsahujúcim V1–V63. V63 vyžaduje uzavretý ingress,
dobeh rozpracovaných jázd a platieb a zastavených writerov. Na obnovenej kópii over presun zastávok
v pôvodnom poradí, nemenné ceny a payment väzby, replay a čítanie histórie. Host release command
migráciu nevykonáva. Pred výmenou JAR-u vyžaduje úspešnú históriu V1–V63, zhodné Flyway checksumy,
TLS a runtime ACL.

Ak V63 zlyhá, transakčná migrácia zanechá V62 bez čiastočného presunu. Ingress nechaj zatvorený
a over stav a checksumy V62, údaje a zdravie schváleného V62 artefaktu pred obnovením služby.
Po úspešnej V63 je V62 JAR nekompatibilný. Jeho quote writer používa odstránený stĺpec
`pricing_quote_route.point_labels`. Automatický rollback vyžaduje rovnaký balený inventár
migrácií, preto ho pri prvom V63 cutovere nemožno použiť. Pri probléme nechaj ingress zatvorený
a zvoľ kompatibilný V63 forward fix alebo schválenú obnovu pre-upgrade V62 snapshotu s V62 JAR-om
podľa postupu vyššie.

[Migrácia V63](../../backend/src/main/resources/db/migration/V63__separate_confirmed_places.sql) ·
[Overenie a otvorené podmienky](../STATUS.md#data-fix-03i).

### Kandidát V68

Artefakt musí obsahovať presne Flyway V1–V68. V65 a V67 upravujú dočasné Places súradnice, V66 pridáva voliteľný denný limit do existujúceho Sandbox rozpočtu a V68 odoberá grant `PUBLIC EXECUTE` z jeho dvoch trigger funkcií. Stav stagingu vyžaduje samostatný inventár a overenie kandidáta. [Lokálne overenie](../STATUS.md#local-dev-simplification-02)

### Cutover V63 → V64 (#25)

Kandidát vyžaduje inventár Flyway V1–V64. Host release command naďalej vyžaduje samostatne
schválenú údržbu schémy, TLS, runtime ACL a neukončené finančné operácie blokujú bežný deploy.
Pri posúdení obnovenej V63 kópie over zachovanie immutable pozorovaní, účtovných väzieb a V2
snapshotov. V64 dáva známym UNKNOWN položkám STATUS-only budget a neviazaný CREATE posiela do
REVIEW. Rozpracované leases zostávajú použiteľné do svojho vypršania. Po úspešnej migrácii vyžaduje
návrat na starý artefakt schválený recovery postup vyššie, vrátane kontroly finančných faktov od
zálohy. V izolovanom TLS teste V63 JAR z PR #133 na V64 v režime Provider-OFF naštartoval a
odpovedal na health. Podporovaný rollback vyžaduje rovnaký inventár a bajty Flyway v oboch
JAR-och, takže deployment odmietne automatický návrat na V63. Starý worker nemá pravidlá
V64 pre budget a REVIEW. [Migrácia](../../backend/src/main/resources/db/migration/V64__bounded_gopay_recovery.sql) ·
[Operátorský postup](gopay-sandbox.md#txd-005006-operator-recovery).
