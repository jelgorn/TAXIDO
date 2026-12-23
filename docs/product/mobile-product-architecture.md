# Produktový baseline a hranice TAXIDO

## Aktuálna záväzná priorita — najprv kompletný Android produkt

1. **Driver Android**: stabilizovať existujúce I20–I22/MD01/MD02/MN01; live Google Routes/Matrix/Navigation, FCM, fyzické GPS/OEM, UX, bezpečnosť a release pripravenosť sú samostatné neoverené gates.
2. **Customer Android**: vytvoriť **druhú samostatnú Android APK** bez KMP predpokladu: I23 auth/profil → I24 mapa/adresy/trasa/quote → I25 booking/status/cancel/história/recovery → I26 tracking/notification kontrakt iba v schválenom privacy scope; podľa výsledku doplniť customer push a end-to-end UI.
3. **Android cross-app gate**: CUSTOMER Android → automatický AD03 dispatch → DRIVER Android → ARRIVE/START/COMPLETE → CUSTOMER Android história, s fyzickými zariadeniami a živými providermi na schválenom stagingu. Označiť osobitne technický PASS, live PASS a komerčný pilot GO.
4. **Až potom KMP/iOS**: KMP01/IOS01/IOS02 sú **ON HOLD, bez termínu a nie sú závislosťou Androidu**. Neskoršie extrakcie do commonMain musia zachovať hotové Android API, UX a testy. Žiadna teraz plánovaná Android etapa nesmie meniť iOS toolchain.

**Poznámka k „100 %“:** znamená hotové, overené a používateľsky použiteľné dohodnuté funkcie dvoch Android aplikácií, nie automaticky každú funkciu konkurencie. Produkčná pripravenosť vyžaduje živé provider/test/release/compliance dôkazy, ktoré zatiaľ chýbajú. D2B ostáva BLOCKED a beží ako samostatná prevádzková línia.


## 1. Produktové hranice (záväzné)

**Aktuálny cieľ sú dve samostatné Android aplikácie:**
- **Driver Android** pre vodiča (existujúca Kotlin/Compose APK).
- **Customer Android** pre cestujúceho (nová samostatná Kotlin/Compose APK).

**Neskorší, teraz odložený cieľ:** iOS pre oba produkty, teda potenciálne štyri samostatné distribuované aplikácie. Nejde o štyri backendy ani o požiadavku na KMP počas Android vývoja. Samostatné Android application ID/iOS bundle ID, store listing, permission deklarácie, release proces, push device identity a role-focused navigácia sú produktové hranice. Finálne názvy/package ID rozhodnúť pred verejným vydaním.

**Jeden existujúci Spring Boot modulárny monolit /api/v1** vlastní Identity, Customers, Drivers, Vehicles, Fleet, Pricing, Bookings, Dispatch, GPS eligibility, kapacitné rezervácie, stavový automat a audity. React customer web zostáva plnohodnotným webovým klientom a demo kanálom. Interný I16 ADMIN dispečing je diagnostika/fallback; AD03 automatický scheduler je cesta bežnej jazdy.

**Nepridávať CUSTOMER funkcie do existujúcej Driver APK ako budúci spôsob rozdelenia.** DRIVER-only použitie existujúceho `mobile/driver-android` je vedomý migračný stav; jeho generické `eu.taxido.mobile` application ID sa nesmie bez samostatného rozhodnutia a migračného testu potichu premenovať.

## 3. Technologický smer: Kotlin / Jetpack Compose — Android-first

- **Driver Android:** ponechať aktuálny Kotlin/Jetpack Compose, Android Keystore, FCM, MD02 location FGS a Google Navigation SDK; žiadny plošný refactoring.
- **Customer Android:** vytvoriť nezávislú Kotlin/Jetpack Compose aplikáciu s vlastným package/application ID, release a notification identitou. Zdieľa **serverové REST kontrakty a zdokumentované bezpečnostné pravidlá**, nie povinne build modul s Driver app.
- **Bez KMP v aktuálnom scope:** nepoužívať Kotlin Multiplatform, Compose Multiplatform, iOS targets, Mac/Xcode ani AGP downgrade iba pre KMP. Prípadná duplicita malých DTO medzi dvoma APK je teraz prijateľná, ak sú oba kontrakty testované voči jednému backendu.
- **Budúci KMP/iOS:** samostatné rozhodnutie po dokončení Android aplikácií a live readiness. Ak sa zdieľanie neskôr oplatí, extrahovať čisté testované DTO/API/recovery inkrementálne; native Keystore/Keychain, FCM/APNs, GPS a Navigation SDK zostanú za platformovými adaptérmi. Zatiaľ to nie je implementačná priorita.
- React/TypeScript web zostáva samostatným klientom spoločného REST API a D1-TECH regresným kanálom.

## 6. Dôležité hard boundaries

- **Push je signál na refresh**, nie oprávnenie na accept. TTL notification ≤ platnosť offer; výsledný `actionable` vždy overí backend.
- **FCM ≠ garantované okamžité doručenie.** Pri locked-screen/Doze/OEM sa správanie musí fyzicky overiť; fallback nemôže byť neobmedzený background polling.
- **Foreground service ≠ neobmedzené GPS na pozadí.** Oprávnenia, súhlas, deklarácie a system restrictions overiť v čase implementácie.
- **Driver ONLINE ≠ skutočne dosiahnuteľný.** Bez čerstvej polohy a pripraveného delivery kanála orchestration musí degradovať pravdivo; nesľubovať prijatie ponuky.
- **Dve Android aplikácie nezdieľajú credentials ani lokálnu session.** Každá má vlastný bezpečný credential store, package/app ID a vlastníctvo notifikácií; backendový Identity kontrakt zostáva spoločný.
- **Integrovaná navigácia** zobrazuje trasu/odbočky, ale server zostáva vlastníkom ASSIGNED/ARRIVED/IN_PROGRESS/COMPLETED. Vodič stále potvrdzuje kroky.
- **I16** je interný operátorský fallback; hlavný D1 tok musí prejsť bez ADMIN offer.
- Bez povoleného provider účtu, fyzického zariadenia a produkčných TLS/secrets nemožno označiť infra/pilot gates za PASS.

## DEMO-01 — Schválený produktový baseline interného Android dema

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT vo výslovne schválenom produktovom rozsahu |
| decision | PRODUCT_BASELINE_APPROVED; čiastočné a otvorené rozhodnutia podľa registra nižšie |
| owner | Vlastník produktu/rozsahu (používateľ); technickú správu zabezpečujú Technical Lead a príslušní Android/Backend maintainers |
| scope | Interné Customer Android ↔ jeden Spring backend ↔ Driver Android demo; implementácia a prevádzkové povolenia sa evidujú oddelene |
| approval_source | Výslovné zadanie používateľa „DEMO-01 — Schválenie rozsahu a produktových rozhodnutí Android dema“, 2026-11-26; prijatie realizačného smeru DEMO-PLAN-01 a jednotlivých DEC-01 až DEC-09 |
| sources | Akceptovaný realizačný plán, nezmenený pôvodný audit, [ADR-004](../architecture/adr-004-card-only-gopay.md), [governance](../GOVERNANCE.md), [stav/gates](../STATUS.md), [implementačná matica](../FEATURE_MATRIX.md) |

Táto sekcia vlastní **zamýšľaný schválený demo rozsah**, nie implementované API. Kód/migrácie určujú dnešnú implementáciu, FEATURE_MATRIX jej rozsah/aktiváciu a STATUS overenie. Pôvodný audit sa neprepisuje: jeho CASH DEMO_NOT_READY ostáva platným výsledkom pôvodného briefu. Nový baseline nevyžaduje CASH a nemení ADR-004 ani existujúce DB obmedzenia. DEMO-PLAN-01 má schválený realizačný smer; technické návrhy detailov, ktoré používateľ výslovne neuzavrel, nie sú automaticky produktovým rozhodnutím.

### Register rozhodnutí DEC-01 až DEC-09

**DEMO-RC-FINAL · stav k 2026-11-28.** Schválené hodnoty sú produktová policy interného dema.
Autorizácia cieľového hosta, live okna, individuálneho quote alebo finančnej operácie a záverečné
GO sú samostatné úkony. Baseline `6488d1fdd2046097b51141ec60cf0936de0d418c` plus lokálny V46
a DEMO-RC-02 WIP na `chore/ci-staging-readiness`. Staging checklist · [Overenie](../STATUS.md).

| DEC a vlastník | Schválené | Implementované a overené | Otvorené na rozhodnutie | Odporúčanie | Dopad na staging / produkčný pilot |
| --- | --- | --- | --- | --- | --- |
| **DEC-01 · APPROVED** · produkt | CARD-only GoPay Sandbox. Povinný natívny lifecycle s overeným AUTHORIZED pred Bookingom a oddeleným PAID/CAPTURED. DEMO-13-I a DEMO-13-V sú povinné. Výplaty ostávajú mimo rozsahu. | CARD-only, durable lifecycle a lokálny V46 CONTROLLED PASS. | Konkrétny live merchant a finančná autorizácia patria DEC-02/08. | Pri akceptácii viazať úhradu na GoPay S2S dôkaz a sumu v centoch. | **Demo:** DEMO-13-V ostáva otvorené. **Pilot:** vlastné schválenie checkoutu a platobnej prevádzky. |
| **DEC-02 · PARTIALLY_APPROVED** · produkt, financie, Ops | Dva Customer a dva Driver účty. Na intent najviac **1 500 centov**, najviac **5** intentov na účet, **10** spolu a **10 000 centov** kumulatívne. Minimálne dve dokončené jazdy. Schválenie quote a finančných operácií jednotlivo a manuálne. | V46 atómovo vynucuje GoID, cohort, schválené okno, všetky štyri stropy a auditný budget UUID/reference. Uzavretie a vyčerpanie blokujú nový CREATE. | GoID a credentials, konkrétne identity, nemenné okno od/do, UUID a referencia, operátor a zástup, dobeh holdov, HTTPS return/callback a individuálne autorizácie. | Pripraviť jeden nemenný budget a schválený predcapture VOID. Stropy platia naraz. Pri 1 500 centoch sa dá vykonať najviac šesť takých intentov, pokiaľ už rozpočet nemá iné čerpanie. VOID ani REFUND kumulatívny limit neobnoví. | **Demo:** finančné okno stále uzavreté. **Pilot:** vlastný merchant, rozpočet, finančná policy a prevádzková autorizácia. |
| **DEC-03 · APPROVED pre Sandbox v1** · produkt, financie | Existujúcich **10 %** z `grossTotal` vrátane DPH, EUR, HALF_UP na centy a deň Europe/Bratislava. Snapshot pri bookingu, ledger po COMPLETED, bez výplat. Odhad zárobku pred ACCEPT a čiastočný refund sú odložené. | V43 ledger, vlastná história, súhrny, platobný receipt a existujúca schvaľovaná cesta plného refundu s ledger korekciou. V43 pripúšťa izolovaný `staging` so samostatnou Sandbox autorizáciou. | Účinnosť a referencia aktivácie. Konkrétna staging aktivácia a neskoršie rozhodnutia o odhade/čiastočnom refunde. | Zachovať Sandbox v1 evidenciu po dokončení. Pri komerčnom návrhu riešiť odhad, refund oprávnenia, rounding a účtovnú korekciu spoločne. | **Demo:** V43 akceptácia na `staging` závisí od schválenej účinnosti a live dôkazu. **Pilot:** samostatné daňové, výplatné a finančné pravidlá. |
| **DEC-04 · APPROVED** · produkt, bezpečnosť, Ops | Customer SEARCHING→CANCELLED, Driver ASSIGNED/ARRIVED→ABORTED s dôvodom, bez poplatku, s release a bezpečným VOID. Incident IN_PROGRESS sa eskaluje manuálne operátorovi. | V44 terminálne prechody a owner recovery. Neistý CAPTURE ide do reconciliation. Manuálny protokol je prevádzkový. | Menovaný operátor a zástup, schválené stop podmienky a spôsob záznamu následkov. | Bezpečne zastaviť test, kontaktovať schváleného operátora a odovzdať stav jazdy a hold. Ops zdokumentuje ďalší postup. | **Demo:** operator contact a protokol pred jazdou. **Pilot:** kontrakt predčasného ukončenia, zodpovednosť a finančné následky. |
| **DEC-05 · APPROVED** · produkt, Android, Notifications | Customer aj Driver push ako hint pre autorizované čítanie. Trvalý notifikačný inbox je odložený. | V45 outbox, device registrácie, oba Android adaptéry a controlled recovery. | Konkrétne Firebase projekty a signery, send IAM, povolený čas, zariadenia a operátor vypnutia. | Znovu použiť existujúce oddelené neprodukčné Firebase identity a overiť obidve finálne APK vrátane denial a stale/foreign tap. | **Demo:** DEMO-08-V je povinné. **Pilot:** samostatné release identity, monitoring a prípadné rozhodnutie o inboxe. |
| **DEC-06 · PARTIALLY_APPROVED** · produkt, Pricing, Dispatch, Ops | Bratislava, **Economy**, dva Customer a dva Driver účty. Testovacia cena **5,00 EUR minimum**, **1,00 EUR/km vrátane testovacej DPH**. Kapacita najviac **4 Economy, 4 Business, 3 First Class, 7 XX7**, vždy obmedzená skutočnou kapacitou vozidla. Doplniť pickup ETA a vzdialenosť v Driver ponuke pred komerčným pilotom. | Serverový quote/TTL, verzovaná tarifa a coverage, štyri kategórie a evidovaná skutočná kapacita. Driver pred ACCEPT dostáva kategóriu, odpočet a približný route preview. Matrix ETA má serverové použitie. | Konkrétne účty/vozidlá, coverage a trasa, tarifa a účinnosť, testovacia daňová sadzba, rozpočty providerov. Efektívna kapacita vozidla rešpektuje maximá kategórie. Checkout nemá pole počtu osôb. ETA/vzdialenosť pred ACCEPT je pilotná medzera. | Pre demo potvrdiť Economy vozidlo s kapacitou najviac 4 a úzku trasu. Pred pilotom rozhodnúť o počte osôb na objednávke a dodať čerstvé road ETA/vzdialenosť vodič→pickup so stavom nedostupnosti. | **Demo:** schválené testovacie vstupy a lokálne riadený cohort. **Pilot:** overený cenník, coverage, kapacitné pravidlá a predakceptačné metriky. |
| **DEC-07 · PARTIALLY_APPROVED** · produkt, privacy, bezpečnosť | Existujúce FAQ a schválený kontakt na testovacieho operátora. Nový kontaktný systém je mimo rozsahu. Existujúca **5-minútová** retencia surového ride trackingu a terminal cleanup. | Owner projekcie, FAQ, receipt a rating, približné route preview bez kontaktu pred ACCEPT, stale stav a `PT5M` surového ride trackingu. | Konkrétny kontakt a spôsob jeho privátneho odovzdania. PII scope a lehota pre účty, jazdy, logy, backupy a finančnú evidenciu. | Kontakt odovzdať testerom privátne. Schváliť retenciu ostatných tried a postup čistenia po uzavretí holdov a incidentov. Pôvodný návrh 7 dní ostáva otvorený. | **Demo:** FAQ, prevádzkový kontakt a schválený PII postup. **Pilot:** vlastný support, incidenty a schválené retencie po dátových triedach. |
| **DEC-08 · PARTIALLY_APPROVED** · produkt, Payments, Security, Ops | Existujúci PaymentIntent/GoPay a Custom Tabs, durable idempotencia a GET-first recovery, Booking po overenom AUTHORIZED, CAPTURE vlastní server. Jednotlivé Sandbox quote a finančné operácie sa schvaľujú **manuálne**. | V46 budget a natívny admission vynucujú všeobecné limity, V47 na stagingu vynucuje presný quote UUID, účet, sumu a schválený CAPTURE alebo len bezpečný VOID. Return a callback sú hinty, S2S vlastní potvrdenie. | Menovaný operátor, referencia a kontrolovaný záznam povolení, konkrétne quote/operácie, presné HTTPS a callback provenance. | Operátor pred akciou zapíše owner-scoped quote UUID, EUR/centy a TTL. Po expiry alebo zmene trasy vyžiada nové povolenie. Pred COMPLETE potvrdiť CAPTURE a vopred schváliť prípustný VOID. UNKNOWN odovzdať do reconciliation. | **Demo:** operátorská kontrola jednej jazdy naraz a DEMO-13-V ostávajú podmienkou. **Pilot:** samostatný sign-off a formálny audit finančných oprávnení. |
| **DEC-09 · PARTIALLY_APPROVED** · produkt, QA, Ops | Dve APK a oddelené identity, jeden backend. Minimálne **dve nové úplné dokončené jazdy**, fyzický GPS/navigácia/FCM, storno/recovery, história/earning, malé/veľké displeje, IME, vizuálny sign-off a GO/NO-GO. | Existujú controlled párové toky a V46 dôkaz. DEMO-RC-02 necháva AC-11 PARTIAL. | Modely/OS, signery, bezpečný protokol a termín, osoby, P2 výnimky, vizuálne schválenie a finálny GO. | Dva Android telefóny s Google Play službami a rôznym OEM/formátom, jeden API 33+ pre permission test. Pri súbežnom dvojkandidátovom teste potvrdiť ďalšie vhodné zariadenie. | **Demo:** povinné fyzické dôkazy, AC-11 a explicitné schválenie oboch APK pred GO. **Pilot:** širšia device matica, release signing a prevádzková akceptácia. |

#### Uplatnenie rozhodnutí DEC-02, DEC-06 a DEC-09

- **Tarifa a coverage.** Platí schválená hrubá testovacia cena. Existujúci Economy draft pracuje s netto hodnotami a obsahuje návrhovú daňovú sadzbu. Pricing pripraví zodpovedajúcu verziu až po schválení sadzby, režimu mimo coverage a účinnosti. Pri 5 km je schválené očakávanie 5,00 EUR, pri 15 km 15,00 EUR bez ďalších testovacích položiek. Overiť skutočný quote a jeho TTL. Kandidát na potvrdenie je úzka trasa Bratislava hlavná stanica → Nivy, voliteľne cez Hodžovo námestie. Pri nepokrytí alebo prekročení stropu checkout zavrieť. [Tarifný draft](../../backend/config/pilot-tariffs.json) · [Coverage šablóna](../../backend/config/pilot-coverage.template.json).
- **Fyzický protokol.** Najprv TLS, role, permission denial a obnova. Na schválenej trase zariadenia obsluhuje spolujazdec alebo sa testujú počas bezpečného státia. Dve samostatné dokončenia overia GPS/FGS, navigation, push, históriu a earning. Oddelene overiť schválený predcapture VOID, výpadok siete, logout a obnovu procesu. Pri bezpečnostnej, cenovej alebo stavovej nezhode zastaviť nové pokusy a odovzdať operátorovi.
- **Vizuálna akceptácia.** Vlastník schváli obe APK s hashmi a rozsahom obrazoviek. Overiť malé a veľké zobrazenie, 100/200 % písmo, IME Back, landscape, TalkBack a aktívnu jazdu vrátane mapy, CTA, fallbackov a platieb. Zapísať model/OS a konkrétne výnimky. Screenshoty iba na výslovnú žiadosť.

### Produktová policy DEMO-04-E

Vlastník projektu v samostatnom zadaní DEMO-04-E schválil Sandbox policy v1 s 10 % z
`grossTotal` vrátane DPH. Booking vytvorený od schváleného okamihu izolovanej aktivácie uloží
sumu, menu, verziu, sadzbu, základ a zaokrúhľovanie. Jazda po COMPLETED vytvorí jeden
nevyplatiteľný záznam. AUTHORIZED je čakajúci stav, CAPTURED je potvrdený po overenom receipte
a UNKNOWN/REVIEW čakajú na reconciliáciu. CANCELLED, EXPIRED a ABORTED completed earning
nevytvoria. Overená plná refundácia korekciou nuluje evidovanú sumu pri zachovaní pôvodného
záznamu. Čiastočná refundácia zostáva na manuálne posúdenie, kým má Payments iba schválený
plný refund kontrakt. Schválenie policy pokrýva internú evidenciu. Nasadenie, výplaty,
produkčné finančné pravidlá a účinnosť majú samostatné brány.
[Kontrakt](../architecture/backend.md#sandbox-driver-earnings).

### Povinný rozsah a odložené schopnosti

Schválený rozsah Customer a Driver obrazoviek má tieto záväzné spresnenia:

1. Customer auth/profile, Home/GPS/recenter, adresy/VIA/road route, kategórie/kapacity/pravdivá dostupnosť a server quote/TTL/vedomé prijatie ceny; CARD hosted checkout a durable recovery, stav/identita/vozidlo/live tracking, safety pomoc, completion/payment/rating a vlastná história.
2. Driver auth/approval/vozidlo, serverová ONLINE presence a jeden GPS/FGS owner, ponuka/accept/decline/expiry, reálna navigácia pickup/VIA/dropoff, ARRIVE/START/COMPLETE, schválený ABORTED/reason, recovery, vlastná história/detail a oddelená nevyplatiteľná earning evidencia.
3. Customer push ASSIGNED/ARRIVED/IN_PROGRESS/COMPLETED/zrušenie a ďalšie kritické existujúce doménové stavy; Driver push novej ponuky/zrušenia/relevantného stavu. Doménové udalosti/kontrakty sa nemajú domýšľať z názvu push správy. Foreground/background/tap sú povinné; vždy fresh owner read.
4. Celý nový natívny GoPay Sandbox lifecycle: quote→durable intent→hosted→overené AUTHORIZED→jeden autoritatívny Booking→Driver COMPLETED→durable CAPTURE→overené provider PAID a lokálne CAPTURED. Booking/intent/receipt nie sú zameniteľné stavy. Minimálne dve nové kompletné jazdy; druhý capture nie je povolený prvým súhlasom.
5. Zrušenie Customer len SEARCHING; Driver ASSIGNED/ARRIVED s dôvodom na ABORTED, bez poplatku a s release/bezpečnou kompenzáciou. IN_PROGRESS bežné jednostranné storno vylúčené. Pri neistom capture zachovať bezpečný status recovery bez konkurenčnej finančnej mutácie.
6. Dve samostatné APK/identity, spoločný backend, izolovaná DB/HTTPS, Bratislava/Economy prvý hlavný scenár, skutočné fyzické GPS/navigácia/FCM a predpísané recovery/UX/E2E. Presný deployment/test protokol zostáva otvorený.

**Odložené:** peňaženka, automatické/reálne výplaty a payout API, pokročilý onboarding/dokumenty, promo/bonusy/heatmapy/loyalty, rezervácie neskôr, rozšírený chat, perzistentný notification inbox, rodinné/firemné účty, prepitné, zmena cieľa počas jazdy a produkčné platby. Existujúce nepodporované UI ostáva pravdivé; odloženie inboxu neznamená implementovaný inbox. KMP/iOS ani nový paralelný map/payment/FGS owner nevznikajú.

