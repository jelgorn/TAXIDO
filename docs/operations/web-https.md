# Web za HTTPS: secure cookies a Next reverse proxy

## Topológia a hranice

- Edge nginx ukončuje TLS a posiela stránky aj webové API do Next.js (staging loopback `127.0.0.1:3001`).
  Next posiela len presné rewrites z [`web/next.config.ts`](../../web/next.config.ts) do Springu
  (`127.0.0.1:8081`).
- Jediná obchádzka Next je same-origin ingress pre presné Customer realtime `GET` requesty priamo do
  Springu. [Realtime ingress](../architecture/adr-005-transactional-realtime.md#staging-ingress-pre-rt-ingress).
- Žiadne široké nginx → Spring `/api`, žiadny otvorený cieľ z parametra, žiadny CORS. ADMIN, Driver,
  mobile auth, GPS zápis a actuator ostávajú cez Next neprístupné (404).
- Spring má `taxido.identity.web.development-http=false` a `server.forward-headers-strategy=framework`
  ([`application-staging.properties`](../../ops/staging/application-staging.properties)). Forwardovaným
  hlavičkám sa verí iba od lokálneho Next za sanitizujúcim edge. Žiadny externý klient nesmie dosiahnuť
  Next ani Spring priamo; listenery a firewall over na cieľovom hoste.

## Konfigurácia a nasadenie

Predlohy: [`nginx-next.conf.example`](../../ops/staging/nginx-next.conf.example) (nahraď
`staging.invalid`, doplň schválený certifikát) a
[`taxido-next.service.example`](../../ops/staging/taxido-next.service.example). Sú to neaktívne
predlohy, nie nainštalované služby. `nginx.conf.example` je historický Vite-only variant; pre App
Router ho nepoužívaj.

- Node `>=24.15.0 <25` podľa `web/package.json`; bežný `next start`, nie standalone výstup.
- Build aj runtime musia mať zhodné `NEXT_PUBLIC_BACKEND_ENABLED=true` a `TAXIDO_BACKEND_ORIGIN`.
  Zmena runtime premenných nenahradí správne zostavený build. `TAXIDO_WEB_PREVIEW=true` je povolený
  iba v `next dev`.
- Stavaj na cieľovej Linux architektúre z lockfile (nekopíruj Windows natívne moduly). Nemenné release
  adresáre, samostatný neprivilegovaný používateľ, zapisovateľný iba `.next/cache`.
- Secrets nikdy nemajú prefix `NEXT_PUBLIC_`; Node nepotrebuje DB ani Google client secret. Kľúče a
  backend env sú mimo release.
- Surové request/debug/error logy môžu obsahovať OAuth query, preto ostávajú vypnuté. Edge loguje len
  čas, metódu, status, bajty a trvanie.
- Aktivácia HSTS je samostatné rozhodnutie o doméne; bez `includeSubDomains` a `preload`.
- Šablóna dáva Node heap 512 MiB; natívne alokácie, Spring, OS a PostgreSQL potrebujú ďalšiu RAM.

Poradie: build so zhodnými flagmi → typecheck, lint, unit a browser testy → kontrola `BUILD_ID` →
`nginx -t` → štart privátnej Node služby → status landing stránky na loopbacku → HTTPS a auth cez
nginx. [Backend preflight](../../ops/staging/preflight.py) nekontroluje pripravenosť Next nasadenia.

**Rollback:** prepni `web-current` na ponechaný predchádzajúci schválený build so zodpovedajúcim env,
reštartuj Node a pred reloadom over nginx. Nemeň DB schému a nenahrádzaj Next historickým Vite SPA.

## Lokálny HTTPS gate

[`Run-NextHttpsGate.ps1`](../../ops/staging/Run-NextHttpsGate.ps1) je voliteľný Windows runner:
Chromium → HTTPS nginx `127.0.0.1:8443` → Next `3002` → Spring `18160` → jednorazová PostgreSQL
(Testcontainers), fixture control `18161`, HTTP redirect `8088`. Vyžaduje Java 21, bežiaci Docker,
nainštalované web závislosti a Chrome, Node 24.15+, natívny nginx a OpenSSL (predvolene z Gitu).
Porty `3001`, `3002`, `8088`, `8443`, `18160`, `18161` musia byť voľné; dev server a produkčný build
nesmú zdieľať `web/.next`.

```powershell
./ops/staging/Run-NextHttpsGate.ps1 -ConfirmIsolated `
  -PrivateDirectory C:\Temp\taxido-https-fresh-run `
  -Node <absolute-path-to-node24.exe> `
  -Nginx <absolute-path-to-official-nginx.exe>
```

`-PrivateDirectory` musí byť nový ASCII adresár mimo repozitára. Certifikát, logy a artefakty v ňom
ostávajú chránené ACL a nikdy sa nestagujú. Úspech základného behu je `HTTPS_NEXT_SPRING_E2E_PASS`.

Gate má overovať (a tieto vlastnosti musí zachovať aj cieľový ingress):

- `__Host-TAXIDO_SESSION` a `__Host-TAXIDO_REFRESH`: Secure, HttpOnly, `Path=/`, `SameSite=Lax`, bez
  `Domain`, neviditeľné pre JavaScript; `__Host-XSRF-TOKEN` je Secure a čitateľný pre JavaScript.
- `__Host-TAXIDO_DEVICE` (známe zariadenie, 90 dní, prežije logout) má rovnaké vlastnosti ako relačné cookies.
- Login, refresh s rotáciou a logout; po logout staré cookies vracajú 401.
- Podvrhnuté `Forwarded`/`X-Forwarded-*`/`X-Real-IP` sa prepíšu.
- 308 HTTP→HTTPS, cudzí Origin 403, chýbajúci CSRF 403, priveľké telo 413, neplatný Host odmietnutý.
- Auth odpovede `no-store`, `proxy_cache` a `proxy_buffering` vypnuté, žiadny upstream retry.
- Logy bez URI/query, hlavičiek, tiel a secrets.

Test používa self-signed certifikát a `ignoreHTTPSErrors`: **neoveruje verejnú PKI ani obnovu
certifikátu**. Windows nginx je iba testovací nástroj.

## Google OAuth

Živý Google OAuth nebol spustený. Vypnutá capability vracia `enabled=false`. Verejné nasadenie musí
registrovať schválený HTTPS origin a presný callback `/api/v1/web/auth/google/callback` (bez
credentials, query a fragmentu); loopback origin nie je verejný callback. Next vystavuje len
capability, login, authorize a callback; link/unlink/methods nie. Súhlas providera, výmena tokenu,
callback routing a UI prepojenia účtov sú samostatné gates.

## Otvorené release gates

Verejná PKI a obnova certifikátu, schválená verejná doména, živý Google OAuth, beh služby a firewall
na cieľovom Linux hoste, kapacita a záťaž, rolling/multi-instance nasadenie a výslovne schválené
staging nasadenie.

Referencie: [Next.js self-hosting](https://nextjs.org/docs/app/guides/self-hosting),
[nginx pre Windows](https://nginx.org/en/docs/windows.html).
