# TAXIDO — schválený UI/UX smer a implementačné pravidlá

**Aktualizácia:** 29. 10. 2026 · **Zdroj:** používateľom dodaný `TAXIDO-05-Developer-Handoff-Pack.zip` (blueprint v1.0 a `design-tokens.reference.json`).
**Stav:** nový produktový/UI smer schválený na používanie pri ďalšom vývoji; **nie** vyhlásenie, že existujúci web/Android runtime už používa nový design system.
**Dôležité:** ZIP obsahuje implementačný blueprint a referenčné tokeny, ale **nie HTML/PNG vizuálne prototypy** 03M/03N/03O a 04A–04C, na ktoré blueprint odkazuje. Na verný vizuálny audit a pixel-level implementáciu treba tieto podklady doplniť. Originálny `05-DEVELOPER-HANDOFF-IMPLEMENTATION-BLUEPRINT.md` treba vložiť bez obsahových úprav do `docs/design/05-developer-handoff.md` z pôvodného balíka.

## Záväzný produktový smer

- **React web:** verejná homepage primárne na objednávanie, krokový booking Variant A; desktop formulár vľavo / mapa vpravo, mobil formulár prioritne; samostatná `/pre-vodicov` sekcia.
- **Customer Android (`mobile/customer-android/`):** map-first; kontextový bottom sheet; kroky trasa → kategória/cena → rekapitulácia → potvrdenie objednávky → SEARCHING → ASSIGNED → priebeh → výsledok. Vstup do I25 ostáva aktuálne neimplementovaný.
- **Driver Android (`mobile/driver-android/`):** mapa a stavovo riadené panely OFFLINE/ONLINE/ponuka/aktívna jazda. Minimum interakcií počas jazdy; Google Navigation SDK safety a atribúcia majú prednosť pred dekoráciami.
- **Brand/UI:** Lato; C2 „Jemná slivková“, primárna farba `#664B68`; vzdušná hustota, prevádzkovo kompaktný Driver stav pri zachovaní čitateľnosti; sémantické success/warning/danger oddelené od brand farby; systém light/dark; neutrálne textové TAXIDO, bez vymýšľania loga, wordmarku či finálnych ikon.
- **Web a Compose:** zdieľajú sémantické tokeny, komponentové pravidlá a UX kontrakty, **nie runtime UI/kód**. Bez KMP, iOS alebo ďalšieho spoločného Gradle modulu.

Priložený `design-tokens.reference.json` je snapshot **referenčného** C2 variantu, nie automaticky produkčne validovaný set. Pred použitím prever kontrast, focus, disabled, WCAG 2.2 AA web, Android 48 dp touch, 200 % scaling, TalkBack, map overlay a reálne screenshoty.

## Implementačné zásady

1. **Najprv read-only audit DS-00** aktuálneho `origin/dev`: existujúce CSS Inter/petrol-coral vs Lato/C2, Android Material3 témy, mapové UI a route/quote/driver komponenty, server API/DTO a testy. Matica `ALREADY_IMPLEMENTED / NEEDS_UI_CHANGE / BACKEND_GAP / UNKNOWN`; kým audit neskončí, nerobiť plošný redizajn.
2. **DS-01** zaviesť kanonické sémantické tokeny (primitive → semantic → component), migráciu cez aliasy. Fonty použiť iba z legálne licencovaného zdroja; tento handoff neobsahuje font súbory.
3. **WEB-01/02**, **CUST-01/02**, **DRV-01/02** implementovať v samostatných malých inkrementoch, bez prepísania auth, Keystore, GPS owner, FCM, Google Navigation, booking/dispatch/recovery. Pred každou obrazovkou porovnať schválený vizuálny podklad a reálny API kontrakt.
4. **I25 / CUST-03 zostáva TODO**: až po UI základe integrovať existujúce `POST /api/v1/bookings` s jedným durable idempotency key, vlastným Keystore pending intentom, explicitnou CASH confirmation, ACTIVE/HISTORY, CANCEL a cross-app E2E. I24 nikdy nevytvorila booking.
5. **QA-01** medzi web, Customer Android a Driver Android: svetlý/tmavý režim, 320–1440 web viewporty, 360/384 dp Android, 200 % font, dlhé adresy, IME, accessibility a screenshot pred/po.
6. **R1 backend návrhy sú oddelené od UI refactoringu**: plánované jazdy, CARD/3DS/capture/refund, guest pricing, customer tracking/ETA a rozšírené fleet tvrdenia sú aktuálne **GAP**, nie funkčné API.

**Autorita:** existujúci Spring controller + DTO + integration test majú prednosť pred HTML prototypom. UI nesmie počítať cenu, meniť business status lokálne, vytvárať fake ETA či kartovú platbu. Pre aktuálne dáta: `CASH` ≠ `PAID`, `SEARCHING` ≠ `ASSIGNED`; quote vyžaduje CUSTOMER identitu; typy kategórií sú `ECONOMY / BUSINESS / FIRST_CLASS / XX7`; server quote neobsahuje road polyline.

## Git a rollout

Handoff navrhuje malé feature PR, zatiaľ však **existujúci TAXIDO vývojový režim** v tomto projekte používa prácu priamo na `dev` a push po overení (bez novej branch, worktree, PR či Actions). Zmena Git workflow si vyžaduje samostatné rozhodnutie. Implementácie deliť na malé, jasne reviewovateľné commity.

**D2B/D2-LIVE** zostáva BLOCKED až do skutočného Google/Firebase/SMTP/TLS/physical-device overenia. Visual design PASS nikdy nezmení live/provider/pilot verdikt.

## Stav projektu pri prijatí dizajnu

- **I23:** Customer auth/profile — implementované.
- **I24:** Customer Maps/Places, route, server quotes — technicky PASS; živé Google NEOVERENÉ.
- **I25:** Customer booking/recovery/history a Android↔Android kompletná jazda — **NEIMPLEMENTOVANÉ**.
- **DS-00, DS-01 a nové UI slice:** návrh pripravený; audit a implementácia čakajú.
- **iOS/KMP:** ON HOLD.

Pozri [frontend roadmapu](../product/frontend-mvp-roadmap.md) a [mobilnú produktovú architektúru](../product/mobile-product-architecture.md).
