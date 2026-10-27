import { test, expect, request, type APIRequestContext, type Page, type Route } from '@playwright/test';
import { readFile, writeFile, mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';

// Real Spring HTTP and disposable PostgreSQL. The only dropped responses have already returned from the real server.
type Fixture = { email: string; password: string; accountId: string; adminEmail: string; driverEmail: string; adminAccountId: string; driverAccountId: string; postgresContainerId: string; database: string; backend: string };
let fixture: Fixture, admin: APIRequestContext, customer: APIRequestContext, driver: APIRequestContext, driverId: string;
const origin = 'http://127.0.0.1:4186', uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const evidence = fileURLToPath(new URL('../../docs/product/web-dispatch-evidence/', import.meta.url));
const results: Record<string, unknown> = {};
function sql(query: string) {
  return execFileSync('docker', ['exec', fixture.postgresContainerId, 'psql', '-U', 'test_bootstrap', '-d', fixture.database, '-At', '-c', query], { encoding: 'utf8' }).trim();
}
async function csrf(context: APIRequestContext) {
  const response = await context.get('/api/v1/web/auth/csrf'); expect(response.status()).toBe(200);
  const metadata = await response.json(), cookies = (await context.storageState()).cookies.filter(cookie => cookie.name === metadata.cookieName); expect(cookies).toHaveLength(1);
  return { [metadata.headerName]: cookies[0].value } as Record<string, string>;
}
async function mutate(context: APIRequestContext, path: string, data: unknown, status: number, method = 'POST', key?: string) {
  const response = await context.fetch(`/api/v1${path}`, { method, headers: { ...await csrf(context), ...(key ? { 'Idempotency-Key': key } : {}) }, ...(data === undefined ? {} : { data }) });
  expect(response.status(), `${method} ${path}: ${await response.text()}`).toBe(status);
  return status === 204 ? undefined : response.json();
}
async function login(email: string) {
  const context = await request.newContext({ baseURL: origin }); await mutate(context, '/web/auth/login', { email, password: fixture.password }, 204);
  expect((await context.get('/api/v1/web/auth/me')).status()).toBe(200); return context;
}
async function booking() {
  const quote = await mutate(customer, '/quotes', { serviceType: 'TAXI', vehicleCategory: 'ECONOMY', pickup: { latitude: 48.1, longitude: 17.1 }, dropoff: { latitude: 48.4, longitude: 17.4 } }, 201);
  const value = await mutate(customer, '/bookings', { quoteId: quote.quoteId, paymentMethod: 'CASH' }, 201, 'POST', crypto.randomUUID()); expect(value.bookingId).toMatch(uuid); expect(value.status).toBe('SEARCHING'); return value.bookingId as string;
}
async function browserLogin(page: Page) {
  await page.goto('/prihlasenie'); await page.getByLabel('Email', { exact: true }).fill(fixture.adminEmail); await page.getByLabel('Heslo', { exact: true }).fill(fixture.password); await page.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click();
  await expect(page.locator('.auth-identity')).toHaveText(fixture.adminEmail); await page.getByRole('navigation', { name: 'Hlavná navigácia' }).getByRole('link', { name: 'Dispečing' }).click();
}
async function choose(page: Page, id: string) {
  await page.getByRole('button', { name: `Vybrať objednávku ${id}`, exact: true }).click(); await page.getByRole('button', { name: `Vybrať vodiča ${driverId}`, exact: true }).click();
}
async function assigned(id: string) {
  const receipt = await mutate(admin, '/admin/dispatch/offers', { bookingId: id, driverId }, 201); expect(receipt.offerId).toMatch(uuid);
  await mutate(driver, `/drivers/me/offers/${receipt.offerId}/accept`, {}, 200); expect(sql(`SELECT status FROM taxido.booking WHERE id='${id}'`)).toBe('ASSIGNED');
}
async function prepareAbort(page: Page, id: string) {
  await page.getByLabel('Booking ID (UUID)').fill(id); await page.getByRole('button', { name: 'Načítať recovery detail' }).click(); await page.getByLabel('Dôvod ukončenia').selectOption('VEHICLE_BREAKDOWN'); await page.getByRole('button', { name: 'Pripraviť ukončenie jazdy' }).click();
  await expect(page.getByRole('region', { name: 'Potvrdenie abortu' })).toContainText(id);
}
function counts(id: string) {
  return sql(`SELECT (SELECT count(*) FROM taxido.dispatch_offer WHERE booking_id='${id}'), (SELECT count(*) FROM taxido.dispatch_offer_audit a JOIN taxido.dispatch_offer o ON o.id=a.offer_id WHERE o.booking_id='${id}' AND a.reason_code='OFFER_CREATED'), (SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id='${id}' AND status='ACTIVE'), (SELECT status FROM taxido.booking WHERE id='${id}')`);
}
test.describe.serial('I16 real Spring/PostgreSQL/browser', () => {
  test.beforeAll(async () => {
    fixture = JSON.parse(await readFile(fileURLToPath(new URL('../../backend/target/i16-browser-fixture.json', import.meta.url)), 'utf8'));
    expect(fixture.database).toMatch(/^taxido_i16_browser_[0-9a-f]{8}$/); expect(fixture.postgresContainerId).toMatch(/^[0-9a-f]{64}$/); expect(fixture.backend).toBe('http://127.0.0.1:18096'); expect(fixture.adminEmail).toBe('i16-admin@example.test'); expect(fixture.driverAccountId).toMatch(uuid);
    expect(execFileSync('docker', ['inspect', '--format', '{{.Name}}', fixture.postgresContainerId], { encoding: 'utf8' }).trim()).toMatch(/^\/taxido-i16-postgres-[0-9a-f]{8}$/);
    expect(sql('SELECT max(version::int) FROM taxido.flyway_schema_history WHERE success')).toBe('25');
    admin = await login(fixture.adminEmail); customer = await login(fixture.email); driver = await login(fixture.driverEmail);
    await mutate(customer, '/customers/me', { firstName: 'Synthetic', lastName: 'I16', phoneNumber: '+421905123456' }, 201);
    const profile = await mutate(admin, '/admin/drivers', { accountId: fixture.driverAccountId }, 201); driverId = profile.driverId; expect(driverId).toMatch(uuid);
    await mutate(admin, `/admin/drivers/${driverId}/approve`, undefined, 200);
    const vehicle = await mutate(admin, '/admin/vehicles', { registrationNumber: 'I16TEST', brand: 'Synthetic', model: 'Fixture', passengerCapacity: 4, category: 'ECONOMY' }, 201); expect(vehicle.vehicleId).toMatch(uuid);
    await mutate(admin, `/admin/vehicles/${vehicle.vehicleId}/approve`, undefined, 200); await mutate(admin, `/admin/vehicles/${vehicle.vehicleId}/activity`, { active: true }, 200);
    await mutate(admin, `/admin/drivers/${driverId}/vehicle-assignments`, { vehicleId: vehicle.vehicleId }, 201); await mutate(driver, '/drivers/me/presence', { online: true }, 200, 'PATCH');
    expect((await customer.get('/api/v1/admin/dispatch/queue')).status()).toBe(403); expect((await driver.get('/api/v1/admin/dispatch/queue')).status()).toBe(403);
    const deniedCsrf = await admin.post('/api/v1/admin/dispatch/offers', { data: { bookingId: crypto.randomUUID(), driverId }, headers: { 'X-XSRF-TOKEN': 'invalid' } }); expect(deniedCsrf.status()).toBe(403);
    expect(Number(sql("SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND usename='taxido_app'"))).toBeGreaterThan(0);
    await mkdir(evidence, { recursive: true }); results.infrastructure = { postgres: 17, flyway: 'V1–V25', runtime: 'taxido_app (verified active datasource connections)', customerDenied: 403, driverDenied: 403, csrfDenied: 403, routing: 'explicit isolated local Google Routes HTTP stub', origin };
  });
  test.beforeEach(async ({ context }) => {
    await context.route('**/*', route => { expect(new URL(route.request().url()).origin).toBe(origin); return route.continue(); });
  });
  test.afterAll(async () => { await admin?.dispose(); await customer?.dispose(); await driver?.dispose(); await writeFile(`${evidence}/real-results.json`, JSON.stringify(results, null, 2) + '\n'); });

  test('A: ADMIN UI creates 201 and replays 200, one offer/audit and no reservation or ASSIGNED', async ({ page, context }) => {
    const id = await booking(); await browserLogin(page); await choose(page, id);
    const posted = page.waitForResponse(response => response.url().endsWith('/admin/dispatch/offers') && response.request().method() === 'POST'); await page.getByRole('button', { name: 'Odoslať ponuku', exact: true }).click();
    const response = await posted; expect(response.status()).toBe(201); const receipt = await response.json(); expect(receipt.created).toBe(true); expect(receipt.status).toBe('OFFERED');
    expect(response.request().postDataJSON()).toEqual({ bookingId: id, driverId }); expect(response.request().headers()['idempotency-key']).toBeUndefined(); expect(response.request().headers()['x-xsrf-token']).toBeTruthy(); expect(response.request().headers().authorization).toBeUndefined(); expect(response.headers()['cache-control']).toContain('no-store');
    const cookies = await context.cookies(); expect(cookies.some(cookie => cookie.name.includes('SESSION') && cookie.httpOnly)).toBe(true);
    await expect(page.getByRole('heading', { name: 'Nová ponuka vytvorená (201)' })).toBeVisible(); expect(counts(id)).toBe('1|1|0|SEARCHING');
    const replay = page.waitForResponse(response => response.url().endsWith('/admin/dispatch/offers')); await page.getByRole('button', { name: 'Overiť túto ponuku opakovaním' }).click(); const found = await replay; expect(found.status()).toBe(200); expect((await found.json()).offerId).toBe(receipt.offerId);
    await expect(page.getByRole('heading', { name: 'Existujúca ponuka overená (200 replay)' })).toBeVisible(); expect(counts(id)).toBe('1|1|0|SEARCHING');
    for (const colorScheme of ['light', 'dark'] as const) for (const width of [375, 1440]) { await page.setViewportSize({ width, height: 960 }); await page.emulateMedia({ colorScheme }); await page.screenshot({ path: `${evidence}/real-${width}-${colorScheme}.png`, fullPage: true }); }
    results.A = { create: 201, replay: 200, sameOfferId: true, counts: counts(id), cookieSession: true, csrf: true };
  });
  test('B: response is lost after the real offer commit; reload and same-pair retry return original 200', async ({ page }) => {
    const id = await booking(); await browserLogin(page); await choose(page, id); let committedOffer = '';
    const drop = async (route: Route) => { const actual = await route.fetch(); expect(actual.status()).toBe(201); committedOffer = (await actual.json()).offerId; expect(counts(id)).toBe('1|1|0|SEARCHING'); await route.abort('failed'); };
    await page.route('**/api/v1/admin/dispatch/offers', drop); await page.getByRole('button', { name: 'Odoslať ponuku', exact: true }).click();
    await expect(page.getByRole('region', { name: 'Nepotvrdená ponuka' })).toContainText('Výsledok odoslania ponuky sa nepodarilo potvrdiť'); await expect(page.getByRole('heading', { name: 'Nová ponuka vytvorená (201)' })).toHaveCount(0);
    await page.unroute('**/api/v1/admin/dispatch/offers', drop); await page.reload(); await expect(page.getByRole('region', { name: 'Nepotvrdená ponuka' })).toContainText(id); expect(counts(id)).toBe('1|1|0|SEARCHING');
    const replay = page.waitForResponse(response => response.url().endsWith('/admin/dispatch/offers')); await page.getByRole('button', { name: 'Overiť opakovaním', exact: true }).click(); const found = await replay; expect(found.status()).toBe(200); expect((await found.json()).offerId).toBe(committedOffer); expect(found.request().postDataJSON()).toEqual({ bookingId: id, driverId });
    await expect(page.getByRole('heading', { name: 'Existujúca ponuka overená (200 replay)' })).toBeVisible(); expect(counts(id)).toBe('1|1|0|SEARCHING'); results.B = { lostAfterCommit: true, retry: 200, sameOfferId: true, counts: counts(id) };
  });
  test('C: real DRIVER accept then explicit ADMIN abort; identical key replay does not repeat release', async ({ page }) => {
    const id = await booking(); await assigned(id); await browserLogin(page); await prepareAbort(page, id);
    expect(sql(`SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id='${id}' AND status='ACTIVE'`)).toBe('1');
    const posted = page.waitForResponse(response => response.url().endsWith(`/${id}/abort`)); await page.getByRole('button', { name: 'Potvrdiť abort', exact: true }).click(); const response = await posted, body = response.request().postDataJSON(), key = response.request().headers()['idempotency-key']; expect(response.status()).toBe(200); expect(key).toMatch(uuid); expect(response.request().headers()['x-xsrf-token']).toBeTruthy();
    const receipt = await response.json(); expect(receipt.status).toBe('ABORTED'); expect(receipt.capacityReleased).toBe(true); await expect(page.getByRole('heading', { name: 'Abort potvrdený: ABORTED' })).toBeVisible();
    const replay = await mutate(admin, `/admin/bookings/${id}/abort`, body, 200, 'POST', key); expect(replay).toEqual(receipt);
    expect(sql(`SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id='${id}' AND new_state='ABORTED'`)).toBe('1'); expect(counts(id)).toBe('1|1|0|ABORTED'); results.C = { abort: 200, replay: 200, sameDecision: true, counts: counts(id), transitions: 1 };
  });
  test('C response loss: committed abort followed by GET 404 stays unknown until stable-key POST replay', async ({ page }) => {
    const id = await booking(); await assigned(id); await browserLogin(page); await prepareAbort(page, id); let key = '', body: unknown, decision = '';
    const drop = async (route: Route) => { key = route.request().headers()['idempotency-key']; body = route.request().postDataJSON(); const actual = await route.fetch(); expect(actual.status()).toBe(200); decision = (await actual.json()).decisionId; expect(counts(id)).toBe('1|1|0|ABORTED'); await route.abort('failed'); };
    await page.route(`**/api/v1/admin/bookings/${id}/abort`, drop); await page.getByRole('button', { name: 'Potvrdiť abort', exact: true }).click(); await expect(page.getByRole('region', { name: 'Nepotvrdený abort' })).toBeVisible();
    await page.getByRole('button', { name: 'Načítať recovery detail' }).click(); await expect(page.getByRole('alert').first()).toContainText('BOOKING_NOT_FOUND'); await expect(page.getByRole('heading', { name: 'Abort potvrdený: ABORTED' })).toHaveCount(0);
    await page.unroute(`**/api/v1/admin/bookings/${id}/abort`, drop); await page.reload(); await expect(page.getByRole('region', { name: 'Nepotvrdený abort' })).toContainText(id);
    const posted = page.waitForResponse(response => response.url().endsWith(`/${id}/abort`)); await page.getByRole('button', { name: 'Overiť abort opakovaním' }).click(); const replay = await posted; expect(replay.status()).toBe(200); expect(replay.request().headers()['idempotency-key']).toBe(key); expect(replay.request().postDataJSON()).toEqual(body); expect((await replay.json()).decisionId).toBe(decision);
    await expect(page.getByRole('heading', { name: 'Abort potvrdený: ABORTED' })).toBeVisible(); expect(counts(id)).toBe('1|1|0|ABORTED'); expect(sql(`SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id='${id}' AND new_state='ABORTED'`)).toBe('1'); results.CResponseLoss = { lostAfterCommit: true, recoveryGet: 404, stableKey: true, identicalPayload: true, sameDecision: true, replay: 200, counts: counts(id), transitions: 1 };
  });
});
