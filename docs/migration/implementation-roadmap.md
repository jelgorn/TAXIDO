# TAXIDO V2 – implementačný a migračný plán

Dátum: 23. 10. 2026. **Stav: návrh, žiadna etapa nebola implementovaná ani spustená.** Nadväzuje na [architektúru a dôkazy E01–E10](target-architecture.md) a [doménové pravidlá](domain-modules.md).

## 1. Odporúčaný postup a hranica prepnutia

Vytvoriť nový modulárny monolit a PostgreSQL vedľa legacy. Postupne presúvať ucelený objednávkový tok a jeho klientov, nie jednotlivé zápisy do dvoch databáz. React môže pribúdať po obrazovkách až po stabilizácii API; používateľská obrazovka neurčuje vlastníka objednávky.

| Alternatíva | Prínos | Riziko / odporúčanie |
|---|---|---|
| Kompletný prepis a jednorazová výmena | Jedna konečná hranica | Veľká parita vrátane platieb, faktúr a plánovania pred prvým nasadením; neodporúča sa |
| Nahrádzať PHP/JDBC jednotlivými tabuľkami v zdieľanej DB | Krátkodobo jednoduché čítanie existujúcich údajov | Zachová závislosti od triggerov a runtime DDL a multiwriter súbeh; neodporúča sa ako cieľ |
| Nová aplikácia + presun celých tokov v kohortách | Menší overiteľný pilot, čistý PG model | Vyžaduje prísne oddelenie kapacity, routing a plán klientských verzií; odporúčané |

**Kohorta** znamená explicitne určených zákazníkov, vodičov a vozidlá, ktoré nemajú súčasne aktívny zápis v oboch systémoch. Nestačí príznak vo V2 UI: staré APK a PHP môžu stále zapisovať do MariaDB. Pred pilotom treba technicky zabrániť legacy zápisom pre kohortu, napríklad odobrať starému klientovi DB prístup a vynútiť novú verziu, plus uzavrieť príslušné legacy portálové cesty. Konkrétna uskutočniteľná ochrana závisí od zistených DB grants a distribúcie APK. Ak nemožno oddelenie preukázať, pilot je iba izolované testovanie; produkčný cutover vyžaduje spoločné servisné okno po odčerpaní jázd.

Rovnaký vodič ani vozidlo nesmie obsluhovať aktívne jazdy z oboch systémov. Rezervácie do budúcna patria do inventára kapacity. Zdieľané tarify/profily majú pre každú kohortu určeného vlastníka; jednosmerný snapshot je read-only, nie ďalší writer. Automatické obojsmerné dual-write ani CDC sa na začiatku nezavádza.

## 2. Etapy, závislosti a akceptácia

Priority: P0 je podmienka bezpečného pilotu, P1 úplný základný tok, P2 rozšírenia. Etapy sú brány, nie kalendárny prísľub; odhad vznikne až po inventári dát a kapacít tímu.

### Etapa 0 – potvrdenie baseline a bezpečnostná príprava (P0)

**Obsah:** schváliť vlastnenie pravidiel a MVP, získať manifest aktuálneho nasadenia, sanitizovanú kópiu dát a prevádzkový inventár. Vytvoriť čistý projektový Git repozitár alebo určiť správny existujúci; teraz Git v projektovom priečinku siaha do nadradeného používateľského repozitára. Nepridávať jeho nesúvisiace súbory do commitu.

**Závislosti:** prístup vlastníka prevádzky, distribúcie Androidu a produktové rozhodnutia. **Riziká:** lokálny deployment sa líši od produkcie, DB/SMTP údaje v klientovi, otvorený tracking a fail-open endpointy (E04/E09).

**Akceptácia:** podpísaný manifest zdrojov/verzií bez tajomstiev; register všetkých writerov vrátane Python, cron, webov a starých APK; rozhodnuté roly/fleet scope, payment gate a politika prvej kohorty. Samostatné urgentné legacy opravy majú konkrétne tasky: odstránenie bypassu, ochrana trackingu/platobných operácií, rotácia kompromitovateľných secrets a obmedzenie DB prístupu. Pred produkčným pilotom musí byť ich účinok overený negatívnymi testami. Tento dokument ich nevykonáva.

### Etapa 1 – technický základ nového backendu a DB (P0)

**Obsah:** presne prvá implementačná úloha uvedená nižšie: Java 21/Boot 4.1.x, wrapper, izolovaný Compose PostgreSQL, Flyway, testy a predvolene uzavreté API.

**Závislosti:** schválené založenie backendu a kompatibilná sada stabilných verzií. **Riziká:** nekompatibilný starter/Flyway/JUnit, produkčný default v konfigurácii.

**Akceptácia:** čistý build a Testcontainers test na prázdnej DB, opakovaný Flyway migrate bez zmien, runtime účet bez DDL práv, žiadny produkčný hostname/secret, health bez detailov; prázdny scaffold ešte nie je aplikácia pripravená pre klientov.

### Etapa 2 – Identity a minimálne základné domény (P0/P1)

**Obsah:** serverová registrácia/OTP/login, role a sessions; Customer, Driver, Vehicle, väzby a minimálny Fleet scope. Zaviesť mapovanie legacy identity bez automatického spájania účtov podľa emailu.

**Závislosti:** etapa 1, schválený session/OIDC variant a matica práv. **Riziká:** bcrypt kompatibilita, kolízie identít, nesprávna fleet izolácia.

**Akceptácia:** vlastný profil funguje, cudzie ID je odmietnuté; neaktívny vodič nemôže pracovať, guest nemôže editovať; OTP je jednorazové, časovo obmedzené a limitované serverom; logout/revokácia fungujú; import hashov overený sanitizovanými prípadmi alebo vyžadovaný reset. Testovací email ide iba do lokálneho mail sinku.

### Etapa 3 – jeden kompletný tok cez jednotné REST API (P1)

**Obsah:** Pricing quote, Bookings, Dispatch, Rides, základné GPS cez API a hotovostné vyúčtovanie/doklad. Idempotencia, audit, outbox a constraints od začiatku. Prvé MVP odporúčané: okamžitá jazda, CASH, schválený vodič/vozidlo; bez promo/paušálu, rezervácií a online úhrad. Toto zúženie je produktové rozhodnutie, nie strata historických dát.

**Závislosti:** etapa 2; potvrdený cenník, storno, nástup, dokončenie a doklady. **Riziká:** E02/E03/E05/E08; neúplná náhrada DB triggerov.

**Akceptácia:** zákazník → quote → objednávka → ponuka → accept/reject → príchod → štart → koniec → settlement/doklad je vykonateľný cez OpenAPI v izolácii. Rovnaká trasa/stops/trieda/verzia má rovnakú cenu vo všetkých klientoch. Súbežné testy z doménového dokumentu prejdú, rollback nezanechá Ride/kapacitu/promo bez Booking. Zastávky zachová create/read/driver round-trip; cena sa nedá prepísať klientom. Doklad retry nevytvorí nové číslo.

### Etapa 4 – Android z JDBC na API (P0/P1, po jednotlivých celých use cases)

**Obsah:** zachovať Compose obrazovky a presúvať dátový prístup za jednoduchý API repository. Najprv login/profil, potom celý objednávkový tok, história/doklad a GPS; presun všetkých pomocných DB volaní vrátane splash, prekladov, cenníkov a emailov pred produkčným API-only vydaním. Žiadny fallback na JDBC.

**Závislosti:** etapy 2–3, inventár [obrazoviek a volaní](../../../TAXIDO/docs/technical-audit/analysis/11-screen-route-catalog.md). **Riziká:** prehliadnutý DB prístup, uložené ID bez tokenu, offline retry, staré verzie APK.

**Akceptácia:** objednávka z Androidu skončí rovnakými serverovými prechodmi ako REST test; strata siete po accept/complete nevytvorí duplicitu; re-login obnoví vlastnú aktívnu jazdu. APK/build konfigurácia neobsahuje DB/SMTP/provider secrets ani DEV USER cestu, závislosť MariaDB JDBC je odstránená; pri blokovanom DB porte fungujú všetky podporované obrazovky. Starý klient nemôže zapisovať do kohorty. Kontrola zdrojov sa doplní kontrolou zostaveného APK.

### Etapa 5 – postupná náhrada PHP rozhraní Reactom (P1/P2)

**Obsah:** zákaznícky tok, vodičský tok, potom dispečing/admin/fleet. React používa rovnaké endpointy. Dočasný PHP API adaptér len ak uľahčí prechod vodičského portálu; explicitne nahradiť používateľský auth a odstrániť SQL zápisy migrovaných operácií.

**Závislosti:** etapy 2–3; krok 4 môže prebiehať vedľa UI práce, produkčný pilot však potrebuje funkčného zákazníka aj vodiča. **Riziká:** zdvojené pravidlá, CSRF/session prechod, mutácie cez starý admin.

**Akceptácia:** porovnané podporované flow zo [staršej mapy parity](../../../TAXIDO/docs/web-app-order-flow-parity.md) s aktuálnym auditom; browser E2E pre customer/driver a negatívne fleet/guest testy. Cookie mutácie bez CSRF sú odmietnuté. Migráciou dotknuté PHP routes sú vypnuté alebo volajú API s overenou identitou; admin nevykonáva priamu zmenu stavu/ceny cez SQL.

### Etapa 6 – platby, pokročilý tracking a ďalšie funkcie (P1/P2)

**Obsah:** GoPay sandbox, payment methods, refund/reconciliation, QR/Fio podľa potvrdeného použitia; doplniť promo/paušály a plánovanie po samostatných pravidlách. Tracking retencia, zdieľanie a až podľa merania WebSocket. Neskôr Bolt/ML, ak majú preukázanú hodnotu.

**Závislosti:** stabilná etapa 3; klienti musia poznať WAITING_PAYMENT a retry. **Riziká:** dvojitá platba, callback mimo poradia, zmena providera, bankové oprávnenia a odlišné legacy payment aliases.

**Akceptácia:** sandbox overí úspech/odmietnutie/timeout, duplicitný aj oneskorený webhook, refund po storne a zhodu meny/sumy/provider ID. Žiadna úhrada nereaktivuje CANCELLED/EXPIRED, CASH sa neoznačí ako bankový príjem. Uložené metódy sú izolované podľa identity. Reconciliation nájde zaseknutý UNKNOWN stav; Fio platobný príkaz vyžaduje osobitné oprávnenie. Tracking cudzej objednávky/expirujúceho tokenu je odmietnutý. Ak prvý pilot potrebuje online úhradu, táto brána sa musí splniť pred jeho spustením.

### Etapa 7 – dátový nácvik, produkčný pilot a rozširovanie (P0/P1)

**Obsah:** opakovateľný import, klientská parita, záťaž, obnova a cutover nácvik. Začať malou oddelenou kohortou až po všetkých pre ňu relevantných bránach.

**Závislosti:** etapy 0–5 a relevantná časť 6; rozhodnuté SLO, RPO/RTO a podpora. **Riziká:** nekonzistentné exporty, starí writeri, neobnoviteľný rollback, nesúlad finančných údajov.

**Akceptácia:** migračný report bez nevysvetlených orphan/duplicitných kľúčových záznamov; počty a finančné súčty po mene/období sú zhodné alebo majú schválenú výnimku. Nácvik restore spĺňa potvrdené RPO/RTO; záťaž spĺňa schválené limity API/DB/GPS. Cutover aj návrat majú zodpovednú osobu a odskúšaný runbook, staré DB účty/route zápisy sú zablokované. Počas pilotu sa sledujú konflikty, outbox/reconciliation, latencia a chyby; rozšírenie až po schválení výsledkov.

## 3. Dátový nácvik, cutover a návrat

1. Vytvoriť izolovanú sanitizovanú kópiu konzistentného snapshotu. Inventár zahŕňa aj prílohy/doklady mimo DB, budúce rezervácie a otvorené platby. Reálny objem a kvalita dnes nie sú známe.
2. Spísať mapovanie vybraných tabuliek, ID a stavov podľa architektúry. Import cez staging, validáciu a idempotentný batch; report orphan, duplicitných Ride, časových nejednoznačností a kolízií. Každá výnimka má rozhodnutie, nie tiché zahodenie.
3. Porovnať počty, FK, reprezentatívne snapshoty/stops, ceny/DPH a historické čísla dokladov. Pri finančných súčtoch neagregovať rozdielne meny. Pôvodné exporty a legacy mapu zachovať pre vysvetlenie pôvodu.
4. Pred prepnutím zastaviť nové legacy objednávky kohorty a nechať aktívne dobehnúť. Vypnúť príslušných writerov/jobov; vyriešiť budúce rezervácie a otvorené PSP operácie. Urobiť finálny konzistentný export/delta počas write freeze, zálohu a kontrolu reportu. Nulový počet aktívnych jázd sám nevyrieši pending platby.
5. Zapnúť V2 routing a API-only klientov, s dôkazom blokovania legacy zápisov. Ak zostáva PSP callback v PHP, existuje jednoznačné mapovanie provider payment ID na vlastníka systému a presmerovanie výsledku; nikdy oba systémy nespracujú tú istú platbu nezávisle.
6. **Návrat pred prvým V2 zápisom:** vypnúť V2 routing a obnoviť legacy po overení, že nevznikla nová platobná operácia. **Po prvom V2 zápise:** zastaviť nové objednávky, rozbehnuté bezpečne dokončiť vo V2 alebo individuálne vyrovnať; až potom riadený export/reconciliation. Samotné prepnutie URL späť stratí jazdy/platby a nie je rollback. Dopredná oprava je preferovaná pri už vytvorených finančných udalostiach.

Nové schéma migrácie sú oddelené od dátového importu. Obnova zálohy nie je bezpečný spôsob vrátenia už uskutočnenej bankovej platby. Legacy história môže zostať read-only dostupná cez serverový adaptér/archív, autorizovaný rovnako ako V2; nie cez JDBC klienta.

## 4. Presný rozsah prvej implementačnej úlohy

**Názov:** „Izolovaný bootstrap TAXIDO V2 backendu s PostgreSQL a Flyway“.

**Povolený rozsah budúcej úlohy:** nový `backend/`, samostatný Maven Wrapper a Java 21 toolchain, pripnutý stabilný Boot 4.1.x; Spring MVC, Security, Data JPA, PostgreSQL driver, Flyway vrátane potrebnej podpory PG, Actuator; test starter/JUnit a Testcontainers kompatibilné s Boot. Presné verzie potvrdiť buildom a uzamknúť v konfigurácii. Žiadny zásah do Android Gradle, PHP alebo MariaDB.

V `backend/compose.yaml` izolovaná DB na localhost s vlastným volume; vzor lokálnej konfigurácie bez produkčných hodnôt. Odlišný migračný a runtime účet, bootstrap rolí len v novej lokálnej DB. `ddl-auto=validate`. Prvá `V1__create_application_metadata.sql` vytvorí iba technickú tabuľku verzie/metadát aplikácie; neprenáša legacy entity. API predvolene vyžaduje autentifikáciu, zatiaľ bez login implementácie; verejný len minimálny health bez detailov, ostatné management rozhrania zavreté. Nepoužiť generované predvolené heslo ako cieľový auth mechanizmus.

**Definition of done:**

- Z čistého checkoutu s Java 21 a Docker funguje `./mvnw verify` (Windows `mvnw.cmd verify`) v `backend/`; README obsahuje lokálny štart/stop a potrebné premenné.
- Testcontainers vytvorí prázdny PostgreSQL, Flyway aplikuje V1 a druhé spustenie nemení schému; checksum validácia prejde.
- Aplikácia štartuje s runtime účtom, ktorý vie potrebné DML nad technickou tabuľkou, ale CREATE/ALTER zlyhá. Migračný účet funguje samostatne, runtime ho nepoužíva.
- HTTP integračný test: minimálny health dostupný, anonymný doménový request odmietnutý, interné management detaily neprístupné. V testoch žiadne produkčné pripojenia.
- Dokumentované a overené verzie závislostí, žiadne credentials v zdrojoch/artefakte, konfigurácia mimo lokálneho/test profilu nemá implicitný produkčný endpoint.

**Výslovne mimo prvej úlohy:** login/OTP, doménové entity, quote/objednávka, klientské úpravy, kompletné SQL, dátový import, PostGIS, PSP/SMTP volania, deployment. Ďalšia úloha bude Identity a oprávnenia; prvý kompletný doménový rez až etapa 3. Tento návrh teraz nevytvára ani scaffold.

## 5. Najväčšie riziká a čo zachovať

| Riziko | Opatrenie / dôkaz uzavretia |
|---|---|
| Priamy JDBC a secrets v starých APK (E01/E09) | API-only vydanie, odstránenie secrets, rotácia a technické blokovanie starých zápisov; kontrola APK a sieťový test |
| Rozdielne stavy a dvojité prijatie (E02/E03) | Bookings ako jediný vlastník, spoločné slot locks a UNIQUE; súbežné integračné testy |
| Strata trigger správania alebo stops/ceny (E05–E08) | Mapovanie každého aktívneho pravidla, round-trip a cenové/snapshot regresie |
| Finančný efekt po timeoute/rollbacku | Trvalá idempotencia, provider reconciliation a vlastníctvo callbacku; sandbox scenáre |
| Neznáme produkčné dáta a nasadenie | Manifest, sanitizovaný snapshot, karanténa konfliktov a nácvik importu/restore |
| Rozšírenie scope nad kapacitu malého tímu | Okamžitá CASH jazda ako prvý rez; ostatné funkcie s vlastnými akceptačnými bránami |

Zachovať overené doménové významy, existujúce profily a finančnú históriu, čísla/snapshoty dokladov, tarifné pravidlá po potvrdení, použiteľné Kotlin/Compose UI a poznatky z PHP flow. Zachovať pozitívne vzory: serverové password_verify, časti CSRF ochrany, FOR UPDATE/podmienený UPDATE a overenie GoPay stavu u providera. Portovať správanie s testami; nekopírovať DatabaseHelper, runtime DDL, fallback ceny a nedosiahnuteľnú dynamickú vetvu. Existujúce emulátory možno neskôr prispôsobiť API v izolácii, nie spúšťať s produkčnými defaultmi.

## 6. Rozhodnutia vyžadujúce potvrdenie

1. Produkt: rozsah pilotu (CASH/okamžitá jazda), konkrétny vodič verzus automatický dispatch, TTL ponúk a objednávok; vracia sa odmietnutá ponuka do vyhľadávania bez zmeny vodičovej kapacity?
2. Pravidlá: aktívny cenník vrátane dlhej trasy/DPH, zaokrúhľovanie, cena a doplatky, no-show/storno, oprávnenie na štart/dokončenie a refund. Predplatba/autorizácia verzus neskorší capture; kedy je payment gate splnený?
3. Identity: opaque sessions verzus existujúci OIDC, matica rolí/fleet scope, zlučovanie účtov a politika resetu nekompatibilných hashov.
4. Migrácia: aktuálny produkčný manifest a writeri, sanitizované dáta, možnosti vynútenia novej verzie APK, izolovateľná kohorta alebo servisné okno, riešenie plánovaných jázd a otvorených platieb.
5. Prevádzka: hosting, podporovaná verzia PG/PostGIS a provider kontrakty, kapacitné/SLO limity, RPO/RTO, zodpovednosť za incident a cutover.
6. Dáta/doklady: pôvodné časové pásmo, retencia GPS/PII/dokladov, kto vystavuje doklad a aké historické údaje musia zostať dostupné. Potvrdenie vlastníkom produktu/prevádzky a príslušným odborníkom; tento návrh neurčuje zákonné lehoty.

## 7. Overenie tohto návrhu

Vykonaná je statická kontrola vybraného kódu, auditných podkladov, DDL počtov a SHA-256 exportu; technologické rozhodnutia majú odkazy na primárnu dokumentáciu. Skontrolované sú lokálne odkazy a rozsah vytvorených súborov. Nevytvorila sa aplikácia, nemenila sa pôvodná DB ani zdroje a nespustili sa emulátory, bankové smoke skripty alebo migrácie. Build, integračné a runtime skúšky patria až do uvedených implementačných úloh; tento návrh ich neprezentuje ako splnené.
