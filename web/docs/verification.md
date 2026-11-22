# Verification — TAXIDO web1

Verified on 2026-10-31 using Node 24.15.0, a clean `npm ci`, Next.js 16.4.3 production builds and installed Google Chrome through Playwright.

## Results

| Check | Result |
|---|---|
| Clean dependency installation | PASS — `npm ci` with the project lockfile |
| Strict TypeScript | PASS — `npm run typecheck` |
| ESLint | PASS — zero warnings |
| API transport/contract tests | PASS — 7 tests |
| Production build | PASS — all App Router pages generated successfully |
| Default preview browser suite | PASS — 6 tests, including 20 independently refreshed URLs at desktop/mobile sizes |
| Opt-in Spring-mode browser suite | PASS — 2 tests with explicit intercepted contract responses; separate build with backend flag enabled |
| Source integrity | PASS — 232 exported source/provenance file checksums unchanged |
| Existing frontend isolation | PASS — all 10,168 files in `../web` identical to the pre-work SHA-256 snapshot |
| Existing Git status outside `web1` | PASS — all 326 pre-existing status entries unchanged |
| Production dependency audit | PASS — zero reported vulnerabilities |

The full npm audit reports 17 development-tool advisories (1 low, 16 moderate). These are not production dependencies. No forced dependency downgrade or unrelated toolchain migration was applied.

## Browser coverage

Routes include the landing page, all three booking steps, login, registration, email verification, both password-reset screens, active ride, history and all three illustrative ride details, account, driver page, help and the three legal pages. Browser back/forward, direct nested refresh, mobile navigation, invalid detail IDs, missing assets, horizontal overflow and hydration errors are checked.

Interaction checks cover swapping addresses, vehicle/payment selection, booking-to-login return, five password requirements and validation, password visibility, preview verification/Google controls, ride status progression, contact composer, cancellation, receipt download, account forms, driver form, FAQ/search/support, cookie dismissal/persistence/reopening and legal tabs. These preserve the source's explicit prototype boundaries; completing a preview interaction is not proof of a real booking, payment or message delivery.

Axe checks found no **critical** WCAG 2 A/AA violations on the four sampled pages (landing, login, confirmation, cookies). This is a limited accessibility check, not a claim that every accessibility criterion passes. Existing approved presentation was preserved.

## Reference comparison

The exact pinned MagicPath component source is compiled separately from `.reference` on port 4174. This is compared with the production Next.js app on port 3001 using the same local asset bytes and font files. No generated app entry overwrites the Next.js entry.

- `visual-comparison.json`: all 10 completed screens at 1440 px and 390 px widths, using matching reference/application viewport heights.
- `state-comparison.json`: 10 expanded/interactive states at both widths, including registration/error, cash payment, driver form, empty help search, ride detail, receipt, contact message, account contact and cookies information.
- The selected DOM elements are compared for dimensions, position, font family/size/weight/line height, backgrounds, padding, border radii and other recorded computed styles. Numeric geometry tolerance is 1 CSS pixel; recorded style strings must match exactly.
- Both comparison sets have zero measured differences. Comparisons wait for fonts and settled transitions; state measurement brings each page to the foreground to avoid background-tab animation throttling.

These checks measure selected elements, not every pixel or every possible UI state. No screenshot gallery, video or trace was created. Final visual approval remains with the user.

## Integration limits

The running preview is built with `NEXT_PUBLIC_BACKEND_ENABLED=false`. Source rides, prices, ratings, maps, payment choices, contact interactions and receipts remain clearly illustrative.

Opt-in real HTTP adapters implement existing Spring cookie/CSRF login, identity/session refresh/logout, registration, email verification/resend, password reset and Google authorization start. The adapter payloads/statuses are tested against inspected Java contracts. The opt-in browser tests use intercepted responses and do not establish a live session with Spring.

Live Spring/database/email/Google-provider end-to-end testing was **not run**: the local backend at `127.0.0.1:8081` was unavailable. Profile, quotes and booking-read adapters are prepared but not connected to the prototype screens. Booking creation/cancellation, real address search/maps, live ride data, card payment, messaging, paid receipts and service delivery remain pending. The existing booking contract supports CASH; no card-payment endpoint was invented.

Legal copy is preserved from the approved source and needs a deployment-specific review before public release. No analytics or marketing tracking was added.

## Reproduction and handover

See `../README.md` for all routes, commands, architecture and integration settings. Run with Node 24:

```powershell
npm ci
npm run typecheck
npm run lint
npm test
npm run build
npm run start
npm run test:browser
```

The frontend runs independently at `http://127.0.0.1:3001`. The final build restores preview mode after the separate Spring-contract test build. No commit or push was performed.
