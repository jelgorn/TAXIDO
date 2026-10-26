# I16 — Web Dispatch Console

Dátum: 26. 10. 2026. Interná ADMIN diagnostická, testovacia a núdzová konzola nad I13/I14 a existujúcim recovery API. Cieľová produkcia má automatický matching a distribúciu ponúk v samostatnej backendovej etape. I16 nevyžaduje operátora pre každú budúcu jazdu a neimplementuje I17/I18/I19.

## Audit a architektúra

Pred implementáciou boli porovnané frontend roadmap, API gap analýza, I13/I14, fulfillment a web authentication s Java controllermi, DTO, DispatchService, security a integračnými/recovery testami. Java je zdroj pravdy. Kontrakty zodpovedajú zadaniu; navyše existujú napríklad CAPACITY_UNAVAILABLE a BOOKING_NOT_READY, ktoré majú bezpečný fallback s HTTP statusom/kódom. Staré roadmap tvrdenie o ručnom dispatchi ako cieľovej stratégii bolo nahradené produktovým rozhodnutím z 26. 10. 2026. Historické I13/I14/I15 dôkazy sa nemenia.

`web/src/features/dispatch/` obsahuje:

- `DispatchConsolePage`: skladanie obrazovky, výber objednávky, invalidácia read snapshotov, odpojenie celého obsahu po 401/403.
- `QueuePanel`, `CandidatePanel`, `useDispatchPage`: dva bounded serverové zoznamy, ručná obnova, opaque cursor, deduplikácia podľa UUID a ochrana proti cursor cyklu. Kandidátsky komponent má key objednávky a verzie snapshotu.
- `OfferConfirmation`: samostatný confirmation panel a immutable offer intent, receipt a explicitný reconciliation/replay.
- `RecoveryPanel`, `AbortConfirmation`: čítanie známeho UUID a oddelený, dvakrát potvrdený prevádzkový zásah.
- `api`: overené wire typy, runtime parsre, bezpečné lokálne chyby a AuthSession volania; `pending`: prísny parser a minimálne account-scoped sessionStorage hinty.
- `dispatch.css`: existujúce brand tokeny, light/dark, jeden stĺpec na mobile a dva na desktope, zalamovanie UUID, minimálne 44 px ovládacie prvky.

Nevzniká nový state manager, auth systém, BFF, backend endpoint ani migrácia. Jediné rozšírenie zdieľaného transportu je callback `onStatus` pre úspešný HTTP status; výsledný JSON a existujúce volania sa nemenia. Je potrebný na kontrolu status/created, ktoré samotný JSON nedokáže overiť.

## Navigácia, authorization a privacy

`/admin/dispecing` používa pôvodný AdminLayout a RequireRole ADMIN. Desktop aj mobilná navigácia zobrazia Dispečing iba pri overenej ADMIN role z `/web/auth/me`. ADMIN neimplikuje CUSTOMER ani DRIVER. Každý request naďalej autorizuje server.

Doménové volania používajú výlučne AuthSession.request: same-origin cookies, no-store, CSRF bootstrap/rotáciu, koordinovaný refresh, generation kontrolu a AbortSignal. Feature nenastavuje Authorization ani CSRF hlavičky a nečíta HttpOnly cookies. Mutácie sa po 401/refresh automaticky neopakujú. Vlastný controller s 15-sekundovým timeout signálom dopĺňa existujúce rušenie session. Pri 401/403 konzola odpojí všetky panely a umožní serverové opätovné overenie; mutácia sa násilne neopakuje. Focus, account switch, logout a serverom zistená zmena role využívajú existujúci AuthSession boundary a keyed Outlet. Neexistuje klientská autorita nad serverovými rolami.

Zrušený/unmounted request sa nesmie aplikovať ani pri transporte ignorujúcom abort. Queue ani kandidáti neobsahujú kontakty, GPS, adresy, cenu, ETA či fiktívne mená. Persistujú sa iba UUID účtu/objednávky/vodiča, čas, typ operácie a pri aborte reasonCode, stabilný UUID key a prípadný diagnostický blok. Kľúče úložiska sú viazané na accountId. Predchádzajúci účet sa novému nevykreslí. Bez credentials alebo celých response payloadov.

## Existujúce HTTP kontrakty

| Operácia | HTTP |
|---|---|
| SEARCHING queue | GET `/api/v1/admin/dispatch/queue?limit=20[&cursor=…]` |
| Kandidáti | GET `/api/v1/admin/dispatch/queue/{bookingId}/candidates?limit=20[&cursor=…]` |
| Ponuka | POST `/api/v1/admin/dispatch/offers`, presne `{bookingId,driverId}`, bez Idempotency-Key |
| Aktívny recovery detail | GET `/api/v1/admin/bookings/{bookingId}` |
| ADMIN abort | POST `/api/v1/admin/bookings/{bookingId}/abort`, presne `{reasonCode}` a UUID Idempotency-Key |

Parsre vyžadujú UUID, povinné polia, UTC timestamps vrátane kontroly neplatných kalendárnych dní, explicitné null hodnoty, boolean readiness a konzistentný dôvod. Neznámy dôvod/status ponuky sa zobrazí ako bezpečný text. Opaque cursory sa kontrolujú iba podľa dokumentovaného wire obalu; nikdy sa nedekódujú ani neupravujú. Neexistuje OFFSET, COUNT ani tvrdenie o konzistentnom snapshote medzi stránkami.

## Queue a kandidáti

Obnova začne prvou stránkou bez cursoru. Ďalšie stránky sa zlúčia podľa bookingId/driverId; opakovaný cursor ukončí traversal s chybou. Pri chybe sa predchádzajúca eligibility zneplatní a ponúkne sa čítanie prvej stránky. Loading, chyba, prázdna queue, nepripravený booking a ready booking bez kandidátov majú odlišné texty.

Queue zobrazuje iba serverové polia; null deadline znamená „Server neurčil“. Celé booking UUID je dostupné na kopírovanie aj v názve výberu. Zmena objednávky okamžite odpojí kandidátov a nepotvrdený výber vodiča, abortuje requests a resetuje cursor. Kandidát je snapshot, nie živé online meranie. Refresh/pagination zruší nepotvrdený výber. Kandidát s false eligibleSnapshot alebo stránka s false ready nedovolia ponuku. 404 candidates nepotvrdzuje ASSIGNED.

## Offer create/replay a strata odpovede

Výber vodiča iba pripraví panel s Booking ID a Driver ID. Samostatné „Odoslať ponuku“ spustí POST. Synchronický flight lock zabráni dvojitému submitu. Identita response sa overuje voči konkrétnemu immutable zámeru, nezávisle od aktuálne prehliadanej objednávky.

Validné sú iba 201/created=true a 200/created=false. Ostatné kombinácie, chybné JSON a nesúlad UUID sú nepotvrdený protokolový výsledok. Receipt ukazuje offer/booking/driver/vehicle ID, status, effectiveStatus, actionable, oba časy, dôvod a create/replay. **OFFERED nie je ASSIGNED.** Replay nepotvrdzuje nové upozornenie a môže byť terminálny/neakčný. Rezerváciu vytvára až skutočný driver accept na serveri.

Pred POST sa uloží minimálny pending intent. Network/timeout/503/protocol výsledok ostáva nejednoznačný. Konzola uchová pôvodnú dvojicu, zobrazí „Výsledok odoslania ponuky sa nepodarilo potvrdiť“ a umožní iba explicitné „Overiť opakovaním“. Konzervatívne sa zablokujú všetky nové offer zámery v tejto karte do reconciliation. Po reload sa nič automaticky neposiela. Validný replay môže byť 200 alebo nový create 201. Prvé definitívne 4xx odmietnutie umožní nový vedomý výber po obnove; ak už šlo o reconciliation nepotvrdeného pokusu, pôvodný zámer sa zachová aj pri ďalšom odmietnutí. 409 obnoví reads, nevytvorí optimistic offer ani ASSIGNED.

## Recovery a abort

Recovery načíta iba známe celé UUID. Aktívny, reserved detail musí byť ASSIGNED/ARRIVED/IN_PROGRESS; nie je to všeobecný history/search endpoint. Zmena vstupu, nový request alebo neúspešné čítanie odpojí starý detail. Iba platný aktuálne načítaný detail sprístupní výber dôvodu a prípravu abortu. Nasleduje osobitný confirmation panel s UUID, stavom, dôvodom a dôsledkom ukončenia/uvoľnenia kapacity.

Pri potvrdení vznikne UUID Idempotency-Key. Pred prvým POST sa musí úspešne zapísať a overiť pending zámer s rovnakým bookingId/reasonCode/key. Bez bezpečného sessionStorage sa POST nevykoná. Note sa vôbec neposiela. Počas letu sa zámer nemení. Retry aj po reload použije presne pôvodný payload/key. Read kontrola môže vrátiť 404 aj po úspešnom commite a nepotvrdzuje abort. Jediným potvrdením je validný AbortView z pôvodného pokusu alebo replayu.

IDEMPOTENCY_CONFLICT a RECOVERY_STATE_INCONSISTENT persistujú diagnostický blok; konzola nesmie vytvoriť nový key alebo nový abort intent. Vyžadujú manuálne prevádzkové preverenie. UI neponúka obchádzanie politiky, priamy SQL zápis ani status editor.

## Chyby, prístupnosť a prevádzkové limity

Chyby zobrazujú lokálny zrozumiteľný text plus skutočný status/code. Serverové message sa nepreberá do HTML. Neznámy kód má fallback. Ručná obnova je primárny režim; nie je background dispatch polling, klientský ranking ani klientská expirácia. Snapshot môže zastarať ihneď; server pri každej mutácii znova kontroluje politiku/kapacitu.

Confirmation panely sú pomenované regiony s explicitnými tlačidlami; formuláre majú labels, status/alert správy a zdedený viditeľný focus. Mock browser sada overuje 320/375/768/1440, light/dark, klávesnicu, axe aj 200 % text. Reálne screenshoty používajú iba syntetické údaje.

Pending metadata sú lokálny recovery hint pre tú istú kartu/účet, nie cross-device register. Ak používateľ vymaže browser storage, klient stratený key nevie rekonštruovať. Manuálne preverenie znamená oprávnený prevádzkový postup mimo konzoly; nejde o UI tlačidlo na zabudnutie neistého výsledku. Produkčná routing/dispatch konfigurácia ani Google API neboli aktivované.

## Testovanie a automatický dispatch

Kontraktové Vitest/RTL testy, mock Playwright, samostatné reálne Spring/PostgreSQL/browser scenáre A/B/C a kompletný Maven verify sú zaznamenané v [I16 evidencii](web-dispatch-evidence/README.md). Mock nie je integračný dôkaz. Reálny fixture má vlastnú databázu/kontajner I16, V1–V23, runtime taxido_app, offline bootstrap syntetických identít a HTTP provisioning všetkých dostupných business operácií. Response-loss intercept najprv počká na skutočný serverový commit a až potom zahodí odpoveď browseru.

Konzola používa existujúce command/read hranice bez automatického matching enginu. Budúca automatizácia ich môže bezpečne rozšíriť na backende; I16 nemení authority ani kapacitné pravidlá a nezavádza predpoklad ručného pridelenia každej jazdy.
