# I25 — Customer Android booking

Implementácia postupuje cez samostatné I25-A/B/C gates. [Aktuálne dôkazy](../design/cust03-evidence/README.md).
I25-A pridáva explicitné CASH confirmation a durable create recovery. ACTIVE/HISTORY/cancel a cross-app ride
sa nepovažujú za dokončené len na základe create gate. Vizuálny sign-off je samostatný PENDING.

## API a vlastníctvo

`BookingRequest` je uzavretý transportný typ. Create má iba UUID quoteId a validovaný key; request body je vždy
`{quoteId,paymentMethod:"CASH"}`, práve jeden Idempotency-Key, očakávaná odpoveď201.
Detail/list sú autorizované GET cez ten istý MobileHttpApi a AuthRepository. Scope je ACTIVE/HISTORY,
limit20, cursor opaque a URL-encoded. Composable nemôže poslať vlastný URL/header/metódu.
Jeden privátny autorizovaný executor zachováva pôvodné epoch/role/refresh pravidlá; iba GET môže mať bounded replay po401.
POST zostáva one-shot, bez interceptor retry, cookies, redirects alebo druhého klienta.

`BookingJson` overuje BookingView/contact/price/stops a zjednodušený list DTO. CustomerId sa neporovnáva s accountId.
Prvý receipt sa porovná s aktuálnym customer profilom a quote kontextom; všetky ďalšie čítania musia mať aktuálnu serverovú autorizáciu/epoch.
UUID, EUR/CASH, štyri wire kategórie, BigDecimal net+VAT=gross, 2–10 súvislých PICKUP/VIA/DROPOFF bodov,
súradnice a konzistentné lifecycle časy sú povinné. Neznámy budúci status je bezpečný UNKNOWN bez business akcií.
História DTO nemá adresy/auto/ETA; klient ich nevymýšľa.

## Create UI

QuoteReview otvorí samostatné potvrdenie. Zobrazuje všetky body z memory-only RouteDraft,
kategóriu a sumu zo serverového QuoteView, Hotovosť a vysvetlenie vzniku objednávky.
Potvrdiť objednávku je explicitná dominantná CTA. Žiadny POST pri compose/RESUME/reštarte.
Vyžaduje platnú CUSTOMER session, načítaný platný profil, neexpirovaný quote s ownerom a zhodnou route reference,
úspešný write-ahead a žiadny unresolved intent účtu. Double-submit blokuje ViewModel aj process-wide tryLock.
Po potvrdenom GET sa použitá quote odstráni z route prezentácie; ďalšia jazda vyžaduje novú serverovú cenu.

Session/Keystore/FLAG_SECURE sú zachované. Žiadne CARD, scheduledAt, customer push/tracking/ETA alebo nové migrácie.
Rollback je koordinovaný revert checkpointu; vymazanie lokálneho intentu nikdy nie je serverové cancel.

I25-B pridáva typované Cancel/Assignment v tom istom transporte a ACTIVE/HISTORY/detail.
[Serverové stavy, polling a zrušenie](android-customer-ride-status.md). A gate `d7a0121` predchádzal B;
skutočný Android↔Android C gate je zdokumentovaný v [cross-app evidencii](android-cross-app-e2e.md).

Sumy sa po validácii kanonizujú na numeric18,2; aj nulové číslo s extrémnym exponentom má pred UI/arithmetic ohraničenú scale2 reprezentáciu.
