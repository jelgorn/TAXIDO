# CUST-03 — booking experience

Základ: DS-01/CUST-01/CUST-02/CUST-AP01 na `ebd528b3b0f5f0a302ffc54916e4e02c2c81f9bc`.
I25-A: QuoteReview → explicitné CASH RideConfirmation → serverový receipt/GET alebo BookingRecoveryPanel.
Nové obsahy používajú existujúce C2 semantic farby, Lato, TaxidoButton/Surface/FormLayout, spacing a radiusy.
Bez nového loga, ilustrácií, dekoratívnych gradientov alebo simulačných business akcií.

Route CTA iba otvorí potvrdenie. ViewModel/command owner rozhodnú podľa aktuálnej session/profilu/quote a durable intentu.
Back je navigácia a nikdy cancel. Počas mutácie sa ďalší submit/Back blokuje; pri UNKNOWN je dostupný GET a
samostatne potvrdený pôvodný replay. Storage blocker nemá optimistické potvrdenie ani tlačidlo nového zámeru.
Home sprístupní memory/server-confirmed alebo unresolved objednávku cez Overiť objednávku.

I25-B ACTIVE/detail/assignment/HISTORY/cancel a map-first stavový panel sú ďalší gate; I25-C overí skutočnú jazdu dvoch APK.
Celé I25 sa týmto create checkpointom nepovažuje za PASS. [Aktuálne gates](cust03-evidence/README.md).
Automatizované native semantics, 48 dp, scroll, light/dark, font100/200 a 360/384/landscape nezastupujú fyzický TalkBack/OEM.
**VISUAL_APPROVAL_PENDING**, D2B/D2-LIVE BLOCKED, KMP/iOS ON HOLD.

## I25-B

Home má samostatné Moje jazdy. ACTIVE/HISTORY a detail sú pamäťové serverové dáta, oddelené od create recovery.
BookingStatusPanel je neutrálna spodná plocha pod mapovým kontextom potvrdených bodov. SEARCHING rešpektuje
04B.2 bez simulačného priradenia. AssignedDriverCard ukazuje iba autorizovanú značku/model/EČV/kategóriu.
BookingHistoryRow obsahuje len skutočné list DTO polia a jednoznačný detail. CancelConfirmationDialog
vyžaduje vedomý súhlas; Back/dismiss neodosiela POST. Posledný stav pri chybe je označený ako neaktuálny.
Veľké písmo/landscape používa spoločný scroll namiesto odrezaných akcií.36 nových syntetických renderov
je v samostatnej B evidencii; vizuálny sign-off zostáva PENDING.
