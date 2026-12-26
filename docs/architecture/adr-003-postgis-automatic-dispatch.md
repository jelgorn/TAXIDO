# ADR-003 — povinný PostGIS a výlučne automatický dispatch

| Pole | Hodnota |
|---|---|
| type | ADR |
| status | CURRENT |
| owner | Produktový vlastník; Backend/DB maintainer |
| scope | Geografická discovery, tvorba ponúk a hranica manuálnych zásahov |
| sources | Zadanie vlastníka projektu TAXIDO-DISPATCH-POSTGIS-ONLY zo 7. 11. 2026; [backend](backend.md#19-postgis-a-automatický-dispatch), [migrácie](../../backend/src/main/resources/db/migration) |
| decision | ACCEPTED — výslovné finálne produktové rozhodnutie v zadaní |

## Problém a rozhodnutie

Experimentálne geografické stratégie a manuálne prideľovanie pridávali alternatívne cesty
k rovnakému Bookingu. Vlastník rozhodol o jedinej produkčnej architektúre:
PostgreSQL 17 + PostGIS + GiST; výhradne automatický dispatch.

Lat/lng, accuracy a GPS timestamps ostávajú autoritatívne v jednej tabuľke posledných polôh.
Databáza generuje geography(Point,4326). Discovery používa ST_DWithin, vzdialenosť PostGIS
a eligibility pred LIMIT; road ETA naďalej vlastní existujúci provider boundary.
H3, Haversine discovery a prepínač stratégie sa odstraňujú. Chýbajúci PostGIS zastaví štart.

Odstraňujú sa manuálne ponuky, takeover, admin queue/candidates a deferred admin ride-abort/read API.
ADMIN rola, pricing, approvals a DEMO settlement zostávajú.
Automatické leases, fencing, reconciliation a crash recovery sa zachovávajú.
Nová automatická ponuka má presne 15 sekúnd podľa PostgreSQL/V32.

## Výslovná výnimka: riešenie incidentov (RIDE-LIFECYCLE-01)

Vlastník schválil výnimočné ukončenie rozbehnutej jazdy. Rozhodnutie o automatickom dispatchi sa nemení:
nevracia sa manuálne prideľovanie, takeover, admin queue/candidates ani všeobecné administrátorské zásahy.
Sú povolené iba dve cesty do existujúceho stavu `ABORTED`:

- **Driver** ukončí vlastnú jazdu s povinným dôvodom a potvrdením (`confirmIncident`) cez
  `POST /api/v1/drivers/me/bookings/{id}/abort`.
- **ADMIN** ukončí jazdu, ktorú vodič ukončiť nedokáže, cez
  `POST /api/v1/admin/bookings/{id}/incident-abort` s `Idempotency-Key`, telom
  `expectedStatus` (ASSIGNED/ARRIVED/IN_PROGRESS), `reason`, `note` a auditným záznamom. Admin panel neexistuje.

Ukončenie atómovo uzavrie booking, uvoľní kapacitu a zruší tracking oprávnenie. Po incidente rozbehnutej
jazdy a po operátorskom zásahu je vodič offline, kým sa sám neprepne online. Samotná strata GPS, internetu
ani timeout jazdu neukončí.

Nedokončená jazda sa nikdy nezaúčtuje: ukončenie rozbehnutej jazdy uvoľní kartovú rezerváciu existujúcim VOID
bez CAPTURE a bez zárobku vodiča. Účtovanie incidentov (čiastočná suma, poplatok) čaká na schválenie vlastníka. Rozbehnutú jazdu možno takto ukončiť iba pri
GoPay SANDBOX blokácii; pri produkčnej platbe to odmieta backend aj DB (V72).

## Migrácia a dôsledky

V33 ani pôvodné optional SQL sa neprepisujú. V34 zavádza povinnú spatial schému a odstraňuje
H3 stĺpce/index/trigger; V35 zakazuje nové runtime manuálne ponuky/takeover a odoberá
runtime právo zapisovať aborted_at. Migration owner zostáva vlastníkom obnovy historických dát.
Optional histories sa uchovajú pre validáciu, ich migrácie sa už neaktivujú.

Historické ponuky, audity, ABORTED a MANUAL_TAKEOVER záznamy sa nemažú. Staré manuálne
workflow sa automaticky nepreberajú; ich neprijaté ponuky sú neakčné a reconciler ich môže uzavrieť.
Už prijaté jazdy si zachovávajú svoje receipts a existujúci driver lifecycle.

CUSTOMER a DRIVER zóny ostávajú nezávislé, neaktívne DRAFT hranice sa nenačítavajú automaticky.
Bratislava coverage a pricing ostávajú zachované. Rozhodnutie neautorizuje nationwide rollout,
živý Google, nasadenie ani zásah do perzistentnej demo DB.

Nie je dostupný runtime legacy fallback. Rollback vyžaduje kompatibilný aplikačný artefakt
a samostatne overenú databázovú obnovu/cutover podľa [runbooku](../../backend/README.md#postgis-only).
Implementáciu a aktiváciu vlastní [matica](../FEATURE_MATRIX.md), vykonané overenia [STATUS](../STATUS.md).

CLEANUP-15 spresnenie následných rozhodnutí (2026-11-21): zmienka o DEMO settlement vyššie
patrí rozhodnutiu zo 7. novembra. Nové syntetické platby/earnings neskôr vyradilo
[ADR-004](adr-004-card-only-gopay.md); súčasný [CARD-only lifecycle](web-payment-intent-lifecycle.md)
a [STATUS](../STATUS.md) neobnovujú manuálny dispatch.

GOOGLE-ROUTING-02 (2026-12-11) zapája existujúci Matrix adaptér do spoločného DEMO presetu s
Compute Routes. PostGIS naďalej vyberá vhodných kandidátov pred volaním Matrixu a potvrdený pickup
z V63 je jediný cieľ Matrix requestu. Výsledok vstupuje do existujúceho poradia kandidátov a
tvorby SYSTEM ponúk s 15-sekundovým oknom. [Konfigurácia a brány](../demo/README.md#google-routing-02)

## Doplnok RIDE-CANCELLATION-RECOVERY-01 (V80)

Driver abort pred začiatkom už nekončí objednávku: uvoľní priradenie a čaká na rozhodnutie zákazníka. Do `ABORTED`
vedie iba ukončenie rozbehnutej jazdy (potvrdený incident vodiča alebo operátor). Operátorské a automatické zásahy
sú opísané v [pravidlách jazdy](../product/booking-rules.md#zásahy-prevádzky-taxido-operations). Panel vyžaduje pred
produkčným sprístupnením MFA a obmedzenie sieťového prístupu; bez nich ostáva vypnutý.
