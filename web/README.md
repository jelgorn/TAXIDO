# TAXIDO web

Next.js (App Router) zákaznícky web. Auth, autorizáciu, ceny a lifecycle vlastní Spring backend; web nemá
náhradný backend. [Architektúra](../docs/architecture/web.md), [stav](../docs/STATUS.md), [pravidlá agentov](AGENTS.md).

## Lokálne spustenie

Node `>=24.15.0 <25`, npm 10/11, pre browser testy Chrome.

```powershell
npm ci
$env:NEXT_PUBLIC_BACKEND_ENABLED='true'
$env:TAXIDO_BACKEND_ORIGIN='http://127.0.0.1:8081'
npm run dev
```

Web beží na `http://127.0.0.1:3001`; `npm run build` a `npm run start` pre produkčný režim.
Reálny režim vyžaduje obe premenné, inak zlyhá uzavretý (`.env.example`). `NEXT_PUBLIC_*` sa kompiluje do
klienta. Návrhový preview režim: `TAXIDO_WEB_PREVIEW=true`, `NEXT_PUBLIC_BACKEND_ENABLED=false` a `npm run dev`.
Povolené proxy cesty určuje `next.config.ts`; reverse proxy a secure cookies [web za HTTPS](../docs/operations/web-https.md).

## Google mapy a adresy

`public/map-config.json` má v repozitári `enabled:false`. Reálny kľúč (obmedzený referrerom, iba Maps
JavaScript, Places UI Kit a Places API (New)) a vlastný Map ID patria mimo Git:

```json
{"enabled":true,"provider":"google","browserApiKey":"<restricted browser key>","mapId":"<own JavaScript Map ID>","language":"sk","region":"SK"}
```

[Nastavenie a podmienky](../docs/operations/google-maps-web.md).

## Password recovery a Customer Android App Links

`/nove-heslo` prijíma fragment reset odkazu, odstraňuje credential z URL a používa Spring cookie/CSRF confirm.
Pre `/.well-known/assetlinks.json` nastavte mimo Git `TAXIDO_CUSTOMER_RELEASE_SHA256`, prípadne
`TAXIDO_CUSTOMER_DEBUG_SHA256` (uppercase SHA-256 s dvojbodkami, viac certifikátov čiarkou). Bez hodnôt sa
publikuje prázdny zoznam. Backend `TAXIDO_PASSWORD_RESET_PUBLIC_ORIGIN` a Customer `taxido.auth.linkHost`
musia patriť tej istej schválenej doméne. [Kontrakt](../docs/architecture/customer-auth.md).

## Úvodná stránka, podpora a vodiči

Úvod je v `src/features/landing/`; jeho trasy a ceny sú ilustračné, objednáva sa až na `/jazda`. Podpora je iba
e-mail: kontakt aj nahlasovanie chýb idú cez `mailto` s adresou `SUPPORT_EMAIL` v `src/lib/support.ts` a `/pomoc`
(verejná aj bez prihlásenia) umožní adresu skopírovať. Vodič si vytvorí bežný účet a z `/pre-vodicov` pošle e-mailom ID účtu; ADMIN ho založí cez
`POST /api/v1/admin/drivers`. Účty s rolou `DRIVER` web do objednávky nepustí (obmedzenie rozhrania, nie
backendu).

## Assety

Verejné zdrojové URL a SHA-256 pôvodných assetov zaznamenáva `docs/assets.json`.

## Testy

Starý Vite web a jeho neportované E2E testy sú dostupné v tagu `archive/web-vite-before-next-01`.

```powershell
npm run lint
npm run typecheck
npm test
npm run build
npm run test:browser
```

`test:browser` cieli na preview build. Ďalšie konfigurácie `playwright.*.config.ts` overujú kontrakty
proti intercept fixture, reálnemu Spring/PostgreSQL alebo lokálnemu HTTPS; živé Google sa netestuje.
