import { test, expect, request, type APIRequestContext, type Page } from '@playwright/test';
import { readFile, mkdir, writeFile } from 'node:fs/promises';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
type Fixture = { email: string; password: string; adminEmail: string; driverEmail: string; driverAccountId: string; secondDriverEmail: string; secondDriverAccountId: string; postgresContainerId: string; database: string; backend: string };
let fixture: Fixture, admin: APIRequestContext, customer: APIRequestContext, second: APIRequestContext, driverId: string, secondDriverId: string;
const origin = 'http://127.0.0.1:4187', uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const evidence = fileURLToPath(new URL('../../docs/product/web-driver-evidence/', import.meta.url)), results: Record<string, unknown> = {};
const sql = (query: string) => execFileSync('docker', ['exec', fixture.postgresContainerId, 'psql', '-U', 'test_bootstrap', '-d', fixture.database, '-At', '-c', query], { encoding: 'utf8' }).trim();
async function mutate(context: APIRequestContext, path: string, data: unknown, status: number, method = 'POST', key?: string) {
  const csrf = await context.get('/api/v1/web/auth/csrf'); expect(csrf.status()).toBe(200); const metadata = await csrf.json();
  const cookies = (await context.storageState()).cookies.filter(cookie => cookie.name === metadata.cookieName); expect(cookies).toHaveLength(1);
  const response = await context.fetch(`/api/v1${path}`, { method, headers: { [metadata.headerName]: cookies[0].value, ...(key ? { 'Idempotency-Key': key } : {}) }, ...(data === undefined ? {} : { data }) });
  expect(response.status(), `${method} ${path}: ${await response.text()}`).toBe(status); return status === 204 ? undefined : response.json();
}
async function login(email: string) { const context = await request.newContext({ baseURL: origin }); await mutate(context, '/web/auth/login', { email, password: fixture.password }, 204); return context; }
async function onboard(accountId: string, registrationNumber: string) {
  const driver = await mutate(admin, '/admin/drivers', { accountId }, 201); expect(driver.driverId).toMatch(uuid); await mutate(admin, `/admin/drivers/${driver.driverId}/approve`, undefined, 200);
  const vehicle = await mutate(admin, '/admin/vehicles', { registrationNumber, brand: 'Synthetic', model: 'I17', passengerCapacity: 4, category: 'ECONOMY' }, 201); expect(vehicle.vehicleId).toMatch(uuid);
  await mutate(admin, `/admin/vehicles/${vehicle.vehicleId}/approve`, undefined, 200); await mutate(admin, `/admin/vehicles/${vehicle.vehicleId}/activity`, { active: true }, 200); await mutate(admin, `/admin/drivers/${driver.driverId}/vehicle-assignments`, { vehicleId: vehicle.vehicleId }, 201); return driver.driverId as string;
}
async function booking() {
  const quote = await mutate(customer, '/quotes', { serviceType: 'TAXI', vehicleCategory: 'ECONOMY', pickup: { latitude: 48.123456, longitude: 17.123456 }, dropoff: { latitude: 48.423456, longitude: 17.423456 } }, 201);
  const created = await mutate(customer, '/bookings', { quoteId: quote.quoteId, paymentMethod: 'CASH' }, 201, 'POST', crypto.randomUUID()); expect(created.status).toBe('SEARCHING'); expect(created.bookingId).toMatch(uuid); return created.bookingId as string;
}
async function createOffer(id: string, driver = driverId) { return mutate(admin, '/admin/dispatch/offers', { bookingId: id, driverId: driver }, 201); }
async function browserLogin(page: Page) {
  await page.goto('/prihlasenie'); await page.getByLabel('Email', { exact: true }).fill(fixture.driverEmail); await page.getByLabel('Heslo', { exact: true }).fill(fixture.password); await page.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click(); await expect(page.locator('.auth-identity')).toHaveText(fixture.driverEmail);
  await page.getByRole('navigation', { name: 'Hlavná navigácia' }).getByRole('link', { name: 'Vodič', exact: true }).click(); await expect(page.getByRole('heading', { name: /^Dostupnosť:/ })).toBeVisible();
  const online = page.getByRole('button', { name: 'Prejsť ONLINE', exact: true }); if (await online.isEnabled()) await online.click(); await expect(page.getByRole('heading', { name: 'Dostupnosť: ONLINE' })).toBeVisible();
}
async function openOffer(page: Page, id: string) { await page.getByRole('navigation', { name: 'Vodičská navigácia' }).getByRole('link', { name: 'Ponuky jázd', exact: true }).click(); await page.getByRole('button', { name: `Otvoriť ponuku ${id}` }).click(); }
function counts(id: string) { return sql(`SELECT (SELECT status FROM taxido.booking WHERE id='${id}'), (SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id='${id}' AND status='ACTIVE'), (SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id='${id}' AND new_state='ASSIGNED')`); }
test.describe.serial('I17 real Spring/PostgreSQL/browser', () => {
  test.beforeAll(async () => {
    fixture = JSON.parse(await readFile(fileURLToPath(new URL('../../backend/target/i17-browser-fixture.json', import.meta.url)), 'utf8'));
    expect(fixture.database).toMatch(/^taxido_i17_browser_[0-9a-f]{8}$/); expect(fixture.postgresContainerId).toMatch(/^[0-9a-f]{64}$/); expect(fixture.backend).toBe('http://127.0.0.1:18106'); expect(fixture.driverEmail).toBe('i17-driver@example.test'); expect(fixture.driverAccountId).toMatch(uuid); expect(fixture.secondDriverAccountId).toMatch(uuid);
    expect(execFileSync('docker', ['inspect', '--format', '{{.Name}}', fixture.postgresContainerId], { encoding: 'utf8' }).trim()).toMatch(/^\/taxido-i17-postgres-[0-9a-f]{8}$/); expect(sql('SELECT max(version::int) FROM taxido.flyway_schema_history WHERE success')).toBe('23');
    admin = await login(fixture.adminEmail); customer = await login(fixture.email); second = await login(fixture.secondDriverEmail);
    await mutate(customer, '/customers/me', { firstName: 'Synthetic', lastName: 'I17', phoneNumber: '+421905123456' }, 201); driverId = await onboard(fixture.driverAccountId, 'I17ONE'); secondDriverId = await onboard(fixture.secondDriverAccountId, 'I17TWO'); await mutate(second, '/drivers/me/presence', { online: true }, 200, 'PATCH');
    expect((await customer.get('/api/v1/drivers/me')).status()).toBe(403); expect((await admin.get('/api/v1/drivers/me/offers')).status()).toBe(403); expect(Number(sql("SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND usename='taxido_app'"))).toBeGreaterThan(0);
    await mkdir(evidence, { recursive: true }); results.infrastructure = { postgres: 17, flyway: 'V1–V23', runtime: 'taxido_app', routing: 'explicit isolated local Google Routes HTTP stub', origin, customerDenied: 403, adminOnlyDenied: 403 };
  });
  test.beforeEach(async ({ context }) => { await context.route('**/*', route => { expect(new URL(route.request().url()).origin).toBe(origin); return route.continue(); }); });
  test.afterAll(async () => { await admin?.dispose(); await customer?.dispose(); await second?.dispose(); await writeFile(`${evidence}/real-results.json`, JSON.stringify(results, null, 2) + '\n'); });
  test('DRIVER cookie UI goes ONLINE, discovers ADMIN HTTP offer, accepts once, reloads reservation and rejects second driver', async ({ page, context }) => {
    await browserLogin(page); const id = await booking(), offered = await createOffer(id), competing = await createOffer(id, secondDriverId); await openOffer(page, offered.offerId); await page.getByRole('button', { name: 'Prijať ponuku', exact: true }).click();
    const posted = page.waitForResponse(response => response.url().endsWith(`/${offered.offerId}/accept`)); await page.getByRole('button', { name: 'Potvrdiť prijatie', exact: true }).click(); const response = await posted, receipt = await response.json(); expect(response.status()).toBe(200); expect(receipt.acceptedOfferId).toBe(offered.offerId); expect(receipt.status).toBe('ASSIGNED'); expect(response.request().postData()).toBeNull(); expect(response.request().headers()['idempotency-key']).toBeUndefined(); expect(response.request().headers().authorization).toBeUndefined(); expect(response.request().headers()['x-xsrf-token']).toBeTruthy(); expect(response.headers()['cache-control']).toContain('no-store');
    expect((await context.cookies()).some(cookie => cookie.name.includes('SESSION') && cookie.httpOnly)).toBe(true); await expect(page.locator('.driver-active-status')).toContainText('ASSIGNED'); expect(counts(id)).toBe('ASSIGNED|1|1');
    await page.reload(); await expect(page.locator('.driver-active-status')).toContainText(id); expect(counts(id)).toBe('ASSIGNED|1|1');
    const denied = await mutate(second, `/drivers/me/offers/${competing.offerId}/accept`, undefined, 409); expect(denied.code).toBe('OFFER_NOT_ACTIONABLE'); expect(counts(id)).toBe('ASSIGNED|1|1');
    await page.getByRole('navigation', { name: 'Vodičská navigácia' }).getByRole('link', { name: 'Profil a dostupnosť' }).click(); await page.getByRole('button', { name: 'Prejsť OFFLINE', exact: true }).click(); await expect(page.getByRole('heading', { name: 'Dostupnosť: OFFLINE' })).toBeVisible(); expect(counts(id)).toBe('ASSIGNED|1|1');
    for (const colorScheme of ['light', 'dark'] as const) for (const width of [375, 1440]) { await page.setViewportSize({ width, height: 960 }); await page.emulateMedia({ colorScheme }); await page.screenshot({ path: `${evidence}/real-dashboard-${width}-${colorScheme}.png`, fullPage: true }); }
    results.accept = { http: 200, noRequestBodyOrKey: true, cookieCsrf: true, reloadNoDuplicate: true, secondDriverRejected: 409, offlinePreservesReservation: true, counts: counts(id) };
    await mutate(admin, `/admin/bookings/${id}/abort`, { reasonCode: 'OTHER' }, 200, 'POST', crypto.randomUUID());
  });
  test('DRIVER UI explicitly declines, without assigning a booking or reserving capacity', async ({ page }) => {
    await browserLogin(page); const id = await booking(), offered = await createOffer(id); await openOffer(page, offered.offerId); await page.getByRole('button', { name: 'Odmietnuť ponuku', exact: true }).click();
    const posted = page.waitForResponse(response => response.url().endsWith(`/${offered.offerId}/decline`)); await page.getByRole('button', { name: 'Potvrdiť odmietnutie', exact: true }).click(); const response = await posted; expect(response.status()).toBe(200); expect((await response.json()).status).toBe('DECLINED'); await expect(page.getByRole('heading', { name: 'Odmietnutie potvrdené serverom: DECLINED.' })).toBeVisible(); expect(counts(id)).toBe('SEARCHING|0|0');
    results.decline = { http: 200, offerStatus: sql(`SELECT status FROM taxido.dispatch_offer WHERE id='${offered.offerId}'`), counts: counts(id) };
  });
  test('real accept response is lost after commit; original offer plus active-booking reconcile without duplicate POST', async ({ page }) => {
    await browserLogin(page); const id = await booking(), offered = await createOffer(id); await openOffer(page, offered.offerId); let posts = 0;
    await page.route(`**/api/v1/drivers/me/offers/${offered.offerId}/accept`, async route => { posts++; const actual = await route.fetch(); expect(actual.status()).toBe(200); expect((await actual.json()).acceptedOfferId).toBe(offered.offerId); expect(counts(id)).toBe('ASSIGNED|1|1'); await route.abort('failed'); });
    await page.getByRole('button', { name: 'Prijať ponuku', exact: true }).click(); await page.getByRole('button', { name: 'Potvrdiť prijatie', exact: true }).click(); await expect(page.getByRole('heading', { name: 'Prijatie overené cez ponuku a aktívnu jazdu: ASSIGNED.' })).toBeVisible(); expect(posts).toBe(1); expect(counts(id)).toBe('ASSIGNED|1|1');
    await page.reload(); await expect(page.locator('.driver-active-status')).toContainText(id); expect(posts).toBe(1); expect(counts(id)).toBe('ASSIGNED|1|1'); expect(await page.evaluate(() => Object.keys(sessionStorage).filter(key => key.startsWith('taxido.driver.pending.')))).toEqual([]);
    for (const colorScheme of ['light', 'dark'] as const) for (const width of [375, 1440]) { await page.setViewportSize({ width, height: 960 }); await page.emulateMedia({ colorScheme }); await page.getByRole('button', { name: `Otvoriť ponuku ${offered.offerId}` }).click(); await expect(page.getByText('Približná oblasť trasy', { exact: true })).toBeVisible(); await page.screenshot({ path: `${evidence}/real-offers-${width}-${colorScheme}.png`, fullPage: true }); }
    results.responseLoss = { lostAfterRealCommit: true, reconciledViaOriginalOfferAndActiveBooking: true, browserPosts: posts, reloadNoDuplicate: true, counts: counts(id), retainedRouteInStorage: false };
  });
});
