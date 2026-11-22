> **DRV-02C:** nová Navigation a samostatná Recovery prezentácia na DS-01/C2/Lato nad zachovaným MN01/I22. [Implementácia](drv02c-driver-navigation-recovery.md), [referencie](drv02c-reference-comparison.md), [aktuálna evidencia a gates](drv02c-evidence/README.md). **VISUAL_APPROVAL_PENDING**, live Google BLOCKED, Issue #16 OPEN / INCONCLUSIVE.

> **DRV-02B:** nová Active Ride prezentácia ASSIGNED/ARRIVED/IN_PROGRESS, explicitné potvrdenia a serverové receipts nad zachovaným I22. [Implementácia](drv02b-driver-active-ride.md), [porovnanie referencií](drv02b-reference-comparison.md), [aktuálne gates](drv02b-evidence/README.md). **VISUAL_APPROVAL_PENDING**, Issue #16 OPEN / INCONCLUSIVE; DRV-02C v samostatnej evidencii.

> **DRV-01:** nový Driver Android shell, Login a stavový Home na DS-01/C2/Lato; serverová presence, GPS/FGS a pôvodné ponuky/I22/MN01 zachované. [Shell](drv01-driver-shell.md), [Home](drv01-driver-home.md), [mapová hranica](drv01-map-sdk-boundary.md), [aktuálne testy a screenshoty](drv01-evidence/README.md). DRV-02 prezentácia čaká; **VISUAL_APPROVAL_PENDING**, **LIVE_GOOGLE_BLOCKED**, D2B/D2-LIVE BLOCKED, fyzický TalkBack/OEM NOT RUN.

> **CUST-03 / I25:** CASH create a šifrované durable recovery, ACTIVE/detail/assignment/cancel/HISTORY a skutočný Android↔Android AD03 lifecycle.
> Samostatné [A/B/C gates a aktuálne výsledky](cust03-evidence/README.md). **VISUAL_APPROVAL_PENDING**, fyzický TalkBack/OEM OPEN, D2B/D2-LIVE BLOCKED; KMP/iOS ON HOLD.

# TAXIDO — schválený UI/UX smer a implementačné pravidlá

**CUST-AP01:** Customer Android má nové Login/Register/Verify/Password Reset a Profile Onboarding/Detail/Edit nad CUST-01/CUST-02/DS-01. Account/Profile už nepoužívajú LegacyPresentation; celé aktuálne Customer UI používa C2/Lato. [Account](cust-ap01-account-experience.md), [Profile](cust-ap01-profile-experience.md), [security/navigácia](cust-ap01-security-navigation.md), [referencie](cust-ap01-reference-comparison.md), [aktuálne gates](cust-ap01-evidence/README.md). **VISUAL_APPROVAL_PENDING**, fyzická accessibility otvorená, CUST-03/I25 implementované v samostatných A/B/C gates, D2B/D2-LIVE BLOCKED, KMP/iOS ON HOLD.

**Aktualizácia:** 29. 10. 2026 · **Zdroj:** používateľom dodaný `TAXIDO-05-Developer-Handoff-Pack.zip` (blueprint v1.0 a `design-tokens.reference.json`).
**Stav:** nový produktový/UI smer schválený na používanie pri ďalšom vývoji; **nie** vyhlásenie, že existujúci web/Android runtime už používa nový design system.
**Dôležité:** ZIP obsahuje implementačný blueprint a referenčné tokeny, ale **nie HTML/PNG vizuálne prototypy** 03M/03N/03O a 04A–04C, na ktoré blueprint odkazuje. CUST-01 dodatočne našlo 03M/04B2/04C v inom Downloads archíve; pozri novú provenienciu. Samostatný 04A a finálne schválenie kompozície ostávajú otvorené. Originálny blueprint a JSON sú od DS-01 importované bez obsahových úprav; oba SHA-256 presne zodpovedajú zadaniu. [Pôvod, tokenová architektúra a odchýlky](ds01-token-architecture.md).

**DS-01-A:** implementovaný izolovaný C2/Lato token contract a nové Button/Surface primitives pre React, Customer Compose a Driver Compose. Staré obrazovky, ich themes a business logika neboli prestavané. [Kontrakty](ds01-component-contracts.md), [skutočné testy/screenshoty a hranice](ds01-evidence/README.md). CUST-01 nahrádza shell/Home, CUST-02 Route/category/quote a CUST-AP01 Account/Profile; CUST-03/I25 teraz používa tento základ; samostatné A/B/C dôkazy sú dostupné.

## ZÁVÄZNÉ SPRESNENIE OD VLASTNÍKA (29. 10. 2026): kompletne NOVÉ UI/UX

**ŽIADNE súčasné UI vo webe, Customer Android ani Driver Android nie je schválený cieľový dizajn.** Všetky doterajšie obrazovky vznikli len ako generické/testovacie rozhrania na overenie HTTP toku, stavov, simulátorov a integračných testov. Nemajú sa považovať za hotový vizuálny základ, ktorému stačí nový font, farba či výmena jednotlivých buttonov.

**Scope implementácie: plná náhrada prezentačnej vrstvy a používateľských ciest na všetkých troch produktoch**, podľa schválených 03M/03N/03O a 04A–04C podkladov, keď budú dodané. Zvolený C2/Lato/tokeny v tomto balíku sú smer, ale **bez referenčných HTML/PNG nie je možné preukázať vernosť konkrétnych screen layoutov**.

**Čo sa má zachovať:** Spring Boot REST, vlastníctvo stavových automatov, dostupné funkcionality I20–I24, React/Android API adaptery, bezpečnosť session (cookie+CSRF/bearer/Keystore), booking idempotency/recovery, Driver command manager, FCM, foreground GPS service, Google SDK integration, testy a serverové audit invariants. Kód starých Composable, JSX a CSS je **dočasná testovacia prezentácia**, ktorej štruktúru možno prepísať alebo nahradiť podľa nového UI. Ak starý ViewModel kombinuje prezentáciu a doménové rozhodnutia, oddeliť ich testami; nevymeniť bezpečnostnú logiku bez dôkazu.

**Revízia postupu:** DS-00 neslúži na hlasovanie, *ktoré staré obrazovky vizuálne zachovať*. Je to read-only inventár funkčných/API závislostí, serverových stavov, testov a všetkých obrazoviek, ktoré treba **nahradiť**. DS-01 poskytne design system, potom samostatné úplné screen-by-screen rebuild rezy pre Web, Customer Android a Driver Android. Každý rez obsahuje kompletné stavy/loading/error/recovery, nie iba natreté statické mocky. I25 sa implementuje až do nového Customer UI.

**Definition of Done:** ak funkcionalita prešla pôvodným testom, ale UI neprešlo screenshot/accessibility porovnaním so schválenou referenciou, výsledok je „funkčne PASS, vizuálne NEHOTOVÉ“. D2B/D2-LIVE ostáva BLOCKED, KMP/iOS ON HOLD. Ani kompletný UI rebuild nesmie simulovať neexistujúce CARD, scheduled bookings, guest quotes či driver tracking API.

## Záväzný produktový smer

- **React web:** verejná homepage primárne na objednávanie, krokový booking Variant A; desktop formulár vľavo / mapa vpravo, mobil formulár prioritne; samostatná `/pre-vodicov` sekcia.
- **Customer Android (`mobile/customer-android/`):** map-first; kontextový bottom sheet; kroky trasa → kategória/cena → rekapitulácia → potvrdenie objednávky → SEARCHING → ASSIGNED → priebeh → výsledok. CUST-03/I25 implementuje tento flow cez existujúce booking a Driver API.
- **Driver Android (`mobile/driver-android/`):** mapa a stavovo riadené panely OFFLINE/ONLINE/ponuka/aktívna jazda. Minimum interakcií počas jazdy; Google Navigation SDK safety a atribúcia majú prednosť pred dekoráciami.
- **Brand/UI:** Lato; C2 „Jemná slivková“, primárna farba `#664B68`; vzdušná hustota, prevádzkovo kompaktný Driver stav pri zachovaní čitateľnosti; sémantické success/warning/danger oddelené od brand farby; systém light/dark; neutrálne textové TAXIDO, bez vymýšľania loga, wordmarku či finálnych ikon.
- **Web a Compose:** zdieľajú sémantické tokeny, komponentové pravidlá a UX kontrakty, **nie runtime UI/kód**. Bez KMP, iOS alebo ďalšieho spoločného Gradle modulu.

Priložený `design-tokens.reference.json` je snapshot **referenčného** C2 variantu, nie automaticky produkčne validovaný set. Pred použitím prever kontrast, focus, disabled, WCAG 2.2 AA web, Android 48 dp touch, 200 % scaling, TalkBack, map overlay a reálne screenshoty.

## Implementačné zásady

1. **Najprv read-only audit DS-00** aktuálneho `origin/dev`: inventár funkčných API, dát, kontrolných stavov, security a testov; audit starých React/Compose obrazoviek len kvôli bezpečnému odpojeniu ich UI a mapovaniu nových screenov. Matica používa `FUNCTIONAL_LOGIC_REUSE / FULL_UI_REBUILD / API_GAP / UNKNOWN`. **Každá existujúca obrazovka má automaticky `FULL_UI_REBUILD`**, aj keby jej testy prešli; audit nesmie toto rozhodnutie znovu spochybniť.
2. **DS-01** zaviesť kanonické sémantické tokeny (primitive → semantic → component) a nové web/Compose primitíva. Tokenový facelift starých obrazoviek **nie je** finálny produkt. Fonty použiť iba z legálne licencovaného zdroja; handoff neobsahuje font súbory.
3. **WEB-01/02/03/04**, **CUST-01/02/03** a **DRV-01/02** sú **kompletná náhrada prezentačnej vrstvy screen-by-screen**, nie iba theme migration. Každý rez musí mať nové layouty, ovládanie a stavové varianty podľa schváleného návrhu; používame existujúce API/auth, Keystore, GPS owner, FCM, Google Navigation, booking/dispatch/recovery. Handoff task názvy „theme migration/primitives“ sú implementačné podkroky, nie povolenie ponechať pôvodné generické UI.
4. **I25 / CUST-03 je implementované**: po UI základe integruje existujúce `POST /api/v1/bookings` s jedným durable idempotency key, vlastným Keystore pending intentom, explicitnou CASH confirmation, ACTIVE/HISTORY, CANCEL a cross-app E2E. I24 nikdy nevytvorila booking.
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
- **DS-00:** audit v chate; **DS-01-A:** izolovaný token/komponentový základ implementovaný, výsledky v novej evidencii. CUST-01/CUST-02/CUST-AP01 nahrádzajú všetky aktuálne Customer obrazovky; ďalšie produktové a I25 rezy čakajú.
- **iOS/KMP:** ON HOLD.

Pozri [frontend roadmapu](../product/frontend-mvp-roadmap.md) a [mobilnú produktovú architektúru](../product/mobile-product-architecture.md).
