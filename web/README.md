# TAXIDO web1

Isolated Next.js App Router implementation of the completed TAXIDO MagicPath project `467263758293696512`. The existing `../web`, Spring Boot backend, mobile applications and their pre-existing working-tree changes were not migrated or modified.

## Run locally

Use **Node 24.15.x or later in Node 24**, npm 10 or 11, and Chrome for the browser tests.

```powershell
Set-Location -LiteralPath 'C:\Users\Sebastián Šatan\source\repos\TAXIDO1.0\web1'
npm ci
npm run dev
```

Open [http://127.0.0.1:3001](http://127.0.0.1:3001). This port is independent of the old Vite application.

For the production server:

```powershell
npm run build
npm run start
```

Do not run dev and start on port 3001 simultaneously. The preview left running by this implementation is a production build; stop it before starting another server on that port.

## Source of truth and architecture

- `docs/magicpath-revisions.json` pins all 10 completed canvas revisions. Both components in the archive frame are excluded.
- Official MagicPath `get_component_code_context(componentId, revisionId)` supplied the exact editable source into isolated `.reference/<componentId>/` directories. Generated `App.tsx` and entry wrappers were **not** installed over Next.js entry files. `.reference` is temporary local staging and is ignored by Git.
- `docs/export-checksums.json` records the untouched exported files; `docs/assets.json` records public source URLs and SHA-256 hashes. There are 11 unique local assets, including the exact Lato font files and 3D auth illustration.
- `src/app`: server-rendered pages, metadata, root layout and real file-based routes.
- `src/components/design`: shared exported forms, route controls, progress bars, SVG map, illustrations, driver contact and cookie banner. The original layout classes and presentation CSS are retained.
- `src/features/screens`: page-specific JSX extracted from each screen's pinned revision, not a screenshot recreation.
- `src/features/experience`: shared in-memory booking/UI state across App Router navigation. Credentials are never stored in localStorage/sessionStorage.
- `src/components/layout`: shared navigation, server-rendered page headings/footer and cookie integration.
- `src/styles`: source CSS in the export dependency order. The six polished source screens retain their own styles via a zero-specificity scope; older duplicated designs embedded inside other exports do not override the selected completed screens.
- `src/lib/api`: Spring contract types, same-origin cookie/CSRF transport and prepared feature adapters. Next.js contains no replacement backend or separate authentication provider.

Dimensioned images use Next/Image with the original source bytes, styles and proportions; fonts and assets are local. The SVG artwork, colours, spacing, copy and responsive breakpoints come from the export. Framework adaptations include SSR-safe cookie initialization, semantic Next links, strict types, and route-derived auth/legal/booking/detail state.

## Routes

| Screen/state | Route |
|---|---|
| Landing | `/` |
| Route entry / ride selection | `/jazda`, `/jazda/vyber` |
| Confirmation and payment | `/jazda/potvrdenie` |
| Login / registration | `/prihlasenie`, `/registracia` |
| Email verification | `/overenie-emailu` |
| Password reset request / confirmation | `/obnova-hesla`, `/nove-heslo?token=…` |
| Active ride | `/aktivna-jazda` |
| Ride history / illustrative detail | `/moje-jazdy`, `/moje-jazdy/1`, `/moje-jazdy/2`, `/moje-jazdy/3` |
| Account | `/ucet` |
| Driver information | `/pre-vodicov` |
| Help | `/pomoc` |
| Terms / privacy / cookies | `/pravne`, `/pravne/sukromie`, `/pravne/cookies` |

The three detail IDs refer to the **existing illustrative MagicPath records**, not backend booking UUIDs. Invalid detail IDs return 404. Hashes are used only for landing-page section anchors, never application routing. Browser back/forward and nested refresh are supported. Booking state survives client navigation and intentionally resets to the source defaults on full reload; no sensitive booking/contact draft is persisted.

## Backend integration boundaries

Default `NEXT_PUBLIC_BACKEND_ENABLED=false` preserves the source's explicitly labelled prototype interactions for design review. Preview login is not production authentication; rides, prices, driver data and receipts remain illustrative. This default does not call Spring or send orders/messages/payments.

To enable verified Spring **authentication** adapters, copy `.env.example` to `.env.local` (without overwriting an existing file), set:

```dotenv
TAXIDO_BACKEND_ORIGIN=http://127.0.0.1:8081
NEXT_PUBLIC_BACKEND_ENABLED=true
```

Restart dev, or rebuild before `npm run start`: `NEXT_PUBLIC_` values are compiled into the client. `/api/:path*` is a same-origin rewrite to Spring. Cookie flags, names, paths, session issuance, authorization and CSRF enforcement remain owned by Spring; they are not rewritten. Production requires the existing HTTPS/cookie deployment setup. For local HTTP, use the backend's documented `local` profile, loopback bind and `taxido.identity.web.development-http` configuration; this application does not weaken those settings.

| Capability | Implementation/status |
|---|---|
| Password login, current session, refresh, logout | Opt-in real HTTP adapter to `/api/v1/web/auth/*`; verified 204, fresh CSRF metadata/token, validated `/me` identity. Concurrent refresh uses one rotation. Mutations are not automatically retried. |
| Register, verify email, resend | Opt-in HTTP adapter to `/api/v1/auth/register`, `/verify-email`, `/verification/resend`. Verification does not manufacture a logged-in session. Name-to-profile mapping remains pending; registration DTO accepts email/password only. |
| Password reset request/confirm | Opt-in HTTP adapter to `/api/v1/web/auth/password-reset/*`. Confirmation requires the actual email token. |
| Google login | Opt-in capability check and Spring-owned authorization start; no Google credentials or replacement OAuth implementation in Next. Actual provider/callback deployment is not live-verified. |
| Customer profile, quotes and booking reads | Contract types/prepared adapters only; not connected to illustrative screens yet. Full DTO/error/state integration remains pending. |
| Booking creation/cancel, real addresses/maps, live location, prices/history | Pending UI integration. No placeholder coordinates, tariff mapping or backend booking creation is invented. |
| Card payment, paid receipts, driver ratings/contact, support delivery, driver onboarding | Source-labelled prototype UI only. Existing booking API accepts `CASH`; this app does not invent card payment endpoints. |
| “Remember me” | Source preview control only. Disabled in Spring mode because existing session durations are server-owned and the login DTO has no remember-me field. |
| Cookies and legal content | Source information banner with local preference persistence and SSR-safe hydration. No analytics added. Legal copy is still the approved prototype copy and requires a deployment-specific content review before public launch. |

Backend sources inspected: `WebIdentityController`, `IdentityController`, `PasswordResetController`, `GoogleAuthenticationController`, `GoogleOidcFlow`, `SecurityConfiguration`, `WebCookiePolicy`, `CustomerController`, `QuoteController`, `BookingController`, and associated product/API documentation. No Java source, backend settings, database or credentials were changed.

## Verification

```powershell
npm run typecheck
npm run lint
npm test
npm run build
npm run test:browser
```

Browser tests target the default **preview** build at port 3001 and use Chrome. They cover 20 URLs at desktop/mobile dimensions, navigation/history, booking controls, validation, dialogs, cookie persistence, driver contact, receipt download, help/account/driver forms and accessibility basics. Screenshots, videos and traces are disabled in accordance with the repository policy.

Opt-in Spring contract browser tests use explicit intercepted responses, not real accounts or a database. Against a build compiled with `NEXT_PUBLIC_BACKEND_ENABLED=true`, run:

```powershell
npx playwright test --config=playwright.spring.config.ts
```

Restore `NEXT_PUBLIC_BACKEND_ENABLED=false` and rebuild for reference/preview tests afterwards. Live Spring/database/provider end-to-end verification remains **NOT RUN** because the local backend was unavailable. See `docs/verification.md` for measured results and limitations.

To reproduce source comparisons locally, leave the exact export staging in `.reference`, run `node scripts/reference-server.cjs` on port 4174 alongside the preview build, then `node scripts/compare-browser.cjs` and `node scripts/compare-states.cjs`. If staging is absent after a clone, retrieve the pinned sources using the official MagicPath plugin first. These scripts compare DOM geometry and computed styles; they do not create screenshots or constitute user visual approval.
