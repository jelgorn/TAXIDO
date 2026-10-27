import { test, expect, request, type APIRequestContext, type Page } from '@playwright/test';
import { readFile, mkdir, writeFile } from 'node:fs/promises';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
type Fixture = { email: string; password: string; adminEmail: string; driverEmail: string; driverAccountId: string; secondDriverEmail: string; secondDriverAccountId: string; postgresContainerId: string; database: string; backend: string };
let fixture: Fixture, admin: APIRequestContext, customer: APIRequestContext, second: APIRequestContext, driverId: string;
const origin = 'http://127.0.0.1:4188', uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const evidence = fileURLToPath(new URL('../../docs/product/web-driver-active-ride-evidence/', import.meta.url)), results: Record<string, unknown> = {};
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
  const vehicle = await mutate(admin, '/admin/vehicles', { registrationNumber, brand: 'Synthetic', model: 'I18', passengerCapacity: 4, category: 'ECONOMY' }, 201); expect(vehicle.vehicleId).toMatch(uuid);
  await mutate(admin, `/admin/vehicles/${vehicle.vehicleId}/approve`, undefined, 200); await mutate(admin, `/admin/vehicles/${vehicle.vehicleId}/activity`, { active: true }, 200); await mutate(admin, `/admin/drivers/${driver.driverId}/vehicle-assignments`, { vehicleId: vehicle.vehicleId }, 201); return driver.driverId as string;
}
async function booking() {
  const quote = await mutate(customer, '/quotes', { serviceType: 'TAXI', vehicleCategory: 'ECONOMY', pickup: { latitude: 48.123456, longitude: 17.123456 }, stops: [{ latitude: 48.2234567, longitude: 17.2234567 }], dropoff: { latitude: 48.423456, longitude: 17.423456 } }, 201);
  const created = await mutate(customer, '/bookings', { quoteId: quote.quoteId, paymentMethod: 'CASH' }, 201, 'POST', crypto.randomUUID()); expect(created.status).toBe('SEARCHING'); expect(created.bookingId).toMatch(uuid); return created.bookingId as string;
}
async function createOffer(id: string) { return mutate(admin, '/admin/dispatch/offers', { bookingId: id, driverId }, 201); }
async function browserLogin(page: Page) {
  await page.goto('/prihlasenie'); await page.getByLabel('Email', { exact: true }).fill(fixture.driverEmail); await page.getByLabel('Heslo', { exact: true }).fill(fixture.password); await page.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click(); await expect(page.locator('.auth-identity')).toHaveText(fixture.driverEmail);
  await page.getByRole('navigation', { name: 'Hlavná navigácia' }).getByRole('link', { name: 'Vodič', exact: true }).click(); await expect(page.getByRole('heading', { name: /^Dostupnosť:/ })).toBeVisible();
  const online = page.getByRole('button', { name: 'Prejsť ONLINE', exact: true }); if (await online.isEnabled()) await online.click(); await expect(page.getByRole('heading', { name: 'Dostupnosť: ONLINE' })).toBeVisible();
}
async function openOffer(page: Page, id: string) { await page.getByRole('navigation', { name: 'Vodičská navigácia' }).getByRole('link', { name: 'Ponuky jázd', exact: true }).click(); await page.getByRole('button', { name: `Otvoriť ponuku ${id}` }).click(); }
async function confirmStep(page: Page, label: string) {
  await page.getByRole('button', { name: label, exact: true }).click();
  await page.getByRole('region', { name: `Potvrdenie: ${label}`, exact: true }).getByRole('button', { name: `Áno, ${label.toLocaleLowerCase('sk-SK')}`, exact: true }).click();
}

let driver: APIRequestContext;
function invariants(id: string) {
  expect(id).toMatch(uuid);
  return sql(`SELECT (SELECT status FROM taxido.booking WHERE id='${id}'),
    (SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id='${id}' AND status='ACTIVE'),
    (SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id='${id}' AND status='RELEASED'),
    (SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id='${id}' AND operation='ARRIVE'),
    (SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id='${id}' AND operation='START'),
    (SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id='${id}' AND operation='COMPLETE'),
    (SELECT count(*) FROM taxido.dispatch_capacity_release_audit WHERE booking_id='${id}')`);
}
async function accept(page: Page) {
  const id = await booking(), offered = await createOffer(id); await openOffer(page, offered.offerId);
  await page.getByRole('button', { name: 'Prijať ponuku', exact: true }).click(); await page.getByRole('button', { name: 'Potvrdiť prijatie', exact: true }).click();
  await expect(page.locator('.driver-active-status')).toContainText(id); await page.getByRole('link', { name: 'Aktívna jazda', exact: true }).click();
  await expect(page.getByText('Synthetic I18', { exact: true })).toBeVisible(); expect(invariants(id)).toBe('ASSIGNED|1|0|0|0|0|0'); return id;
}
async function screenshots(page: Page, state: string) {
  for (const colorScheme of ['light', 'dark'] as const) for (const width of [375, 1440]) {
    await page.setViewportSize({ width, height: 960 }); await page.emulateMedia({ colorScheme });
    await page.screenshot({ path: `${evidence}/real-${state}-${width}-${colorScheme}.png`, fullPage: true });
  }
}
function consistentTimes(id: string) {
  return sql(`SELECT bool_and(b.arrived_at<=b.started_at AND b.started_at<=b.completed_at AND b.completed_at=r.released_at)
    FROM taxido.booking b JOIN taxido.dispatch_capacity_reservation r ON r.booking_id=b.id WHERE b.id='${id}'`);
}
test.describe.serial('I18 real Spring/PostgreSQL/browser', () => {
  test.beforeAll(async () => {
    fixture = JSON.parse(await readFile(fileURLToPath(new URL('../../backend/target/i18-browser-fixture.json', import.meta.url)), 'utf8'));
    expect(fixture.database).toMatch(/^taxido_i18_browser_[0-9a-f]{8}$/); expect(fixture.postgresContainerId).toMatch(/^[0-9a-f]{64}$/); expect(fixture.backend).toBe('http://127.0.0.1:18116');
    expect(execFileSync('docker', ['inspect', '--format', '{{.Name}}', fixture.postgresContainerId], { encoding: 'utf8' }).trim()).toMatch(/^\/taxido-i18-postgres-[0-9a-f]{8}$/);
    expect(sql('SELECT max(version::int) FROM taxido.flyway_schema_history WHERE success')).toBe('25');
    admin = await login(fixture.adminEmail); customer = await login(fixture.email); second = await login(fixture.secondDriverEmail); driver = await login(fixture.driverEmail);
    await mutate(customer, '/customers/me', { firstName: 'Synthetic', lastName: 'I18', phoneNumber: '+421900000000' }, 201); driverId = await onboard(fixture.driverAccountId, 'I18ONE'); await onboard(fixture.secondDriverAccountId, 'I18TWO');
    await mkdir(evidence, { recursive: true }); results.infrastructure = { postgres: 17, flyway: 'V1–V25', runtime: 'taxido_app', routing: 'isolated local Google Routes HTTP stub', origin };
  });
  test.beforeEach(async ({ context }) => { await context.route('**/*', route => { expect(new URL(route.request().url()).origin).toBe(origin); return route.continue(); }); });
  test.afterAll(async () => { await admin?.dispose(); await customer?.dispose(); await second?.dispose(); await driver?.dispose(); await writeFile(`${evidence}/real-results.json`, JSON.stringify(results, null, 2) + '\n'); });
  test('A: CASH customer booking → ADMIN offer → DRIVER accept/arrive/start/complete, SQL audit and release', async ({ page, context }) => {
    await browserLogin(page); const id = await accept(page); await screenshots(page, 'assigned');
    const active = await (await driver.get('/api/v1/drivers/me/active-booking')).json();
    expect(active.stops).toEqual([{ position: 0, kind: 'PICKUP', latitude: 48.123456, longitude: 17.123456 }, { position: 1, kind: 'VIA', latitude: 48.2234567, longitude: 17.2234567 }, { position: 2, kind: 'DROPOFF', latitude: 48.423456, longitude: 17.423456 }]);
    await expect(page.getByRole('heading', { name: 'Medzizastávka 1', exact: true })).toBeVisible(); await expect(page.getByText('Zemepisná šírka: 48.2234567', { exact: false })).toBeVisible();
    const httpOnly = (await context.cookies()).some(cookie => cookie.name.includes('SESSION') && cookie.httpOnly); expect(httpOnly).toBe(true);
    await mutate(driver, '/drivers/me/presence', { online: false }, 200, 'PATCH');
    await confirmStep(page, 'Potvrdiť príchod'); await expect(page.locator('.driver-active-status')).toContainText('ARRIVED'); expect(invariants(id)).toBe('ARRIVED|1|0|1|0|0|0'); await screenshots(page, 'arrived');
    await confirmStep(page, 'Začať jazdu'); await expect(page.locator('.driver-active-status')).toContainText('IN_PROGRESS'); expect(invariants(id)).toBe('IN_PROGRESS|1|0|1|1|0|0'); await screenshots(page, 'in-progress');
    const posted = page.waitForResponse(response => response.url().endsWith(`/${id}/complete`)); await confirmStep(page, 'Dokončiť jazdu'); const response = await posted, receipt = await response.json();
    expect(response.status()).toBe(200); expect(receipt.bookingId).toBe(id); expect(receipt.completed).toBe(true); expect(response.request().postData()).toBeNull(); expect(response.request().headers().authorization).toBeUndefined(); expect(response.request().headers()['idempotency-key']).toBeUndefined(); expect(response.request().headers()['x-xsrf-token']).toBeTruthy(); expect(response.headers()['cache-control']).toContain('no-store');
    await expect(page.getByRole('region', { name: 'Potvrdenie dokončenia jazdy' })).toContainText(id); await expect(page.getByText('Synthetic I18', { exact: true })).toHaveCount(0); await expect(page.getByText('Služba nevrátila žiadnu aktívnu jazdu.', { exact: true })).toBeVisible(); await screenshots(page, 'completed');
    expect(invariants(id)).toBe('COMPLETED|0|1|1|1|1|1'); expect(consistentTimes(id)).toBe('t'); expect((await driver.get('/api/v1/drivers/me/active-booking/customer-contact')).status()).toBe(404);
    expect(sql(`SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE driver_id='${driverId}' AND status='ACTIVE'`)).toBe('0');
    results.A = { passed: true, httpOnly, cookieCsrf: true, offlineRetainsLifecycle: true, invariants: invariants(id), consistentTimes: true, receiptMatchesServer: true, contactAfterComplete: 404 };
  });
  test('B/C: lost response after real COMPLETE commit, reload, external accept B and explicit original A replay', async ({ page }) => {
    await browserLogin(page); const a = await accept(page); await confirmStep(page, 'Potvrdiť príchod'); await expect(page.locator('.driver-active-status')).toContainText('ARRIVED'); await confirmStep(page, 'Začať jazdu'); await expect(page.locator('.driver-active-status')).toContainText('IN_PROGRESS');
    let posts = 0, original: unknown, committed!: () => void; const loss = new Promise<void>(resolve => { committed = resolve; });
    await page.route(`**/api/v1/drivers/me/bookings/${a}/complete`, async route => {
      posts++; const actual = await route.fetch(); expect(actual.status()).toBe(200); const receipt = await actual.json(); expect(receipt.bookingId).toBe(a); expect(invariants(a)).toBe('COMPLETED|0|1|1|1|1|1');
      if (posts === 1) { original = receipt; await route.abort('failed'); committed(); } else { expect(receipt).toEqual(original); await route.fulfill({ response: actual }); }
    });
    await confirmStep(page, 'Dokončiť jazdu'); await loss; await expect(page.getByRole('button', { name: 'Zopakovať pôvodný príkaz' })).toBeEnabled(); await expect(page.getByRole('region', { name: 'Nepotvrdený vodičský príkaz' })).toContainText(a); await expect(page.getByRole('region', { name: 'Potvrdenie dokončenia jazdy' })).toHaveCount(0); await expect(page.getByText('Synthetic I18', { exact: true })).toHaveCount(0);
    expect((await driver.get('/api/v1/drivers/me/active-booking')).status()).toBe(404); await page.reload(); await expect(page.getByRole('button', { name: 'Zopakovať pôvodný príkaz' })).toBeEnabled(); expect(posts).toBe(1);
    const b = await booking(), offered = await createOffer(b); await mutate(driver, `/drivers/me/offers/${offered.offerId}/accept`, undefined, 200);
    await page.getByRole('button', { name: 'Obnoviť aktívnu jazdu', exact: true }).click(); await expect(page.locator('.driver-active-status')).toContainText(b); await expect(page.getByText('Synthetic I18', { exact: true })).toBeVisible();
    await page.getByRole('button', { name: 'Zopakovať pôvodný príkaz' }).click(); await expect(page.getByRole('region', { name: 'Potvrdenie dokončenia jazdy' })).toContainText(a); await expect(page.locator('.driver-active-status')).toContainText(b); await expect(page.getByText('Synthetic I18', { exact: true })).toBeVisible();
    expect(posts).toBe(2); expect(invariants(a)).toBe('COMPLETED|0|1|1|1|1|1'); expect(invariants(b)).toBe('ASSIGNED|1|0|0|0|0|0'); expect(consistentTimes(a)).toBe('t');
    expect(await page.evaluate(() => Object.keys(sessionStorage).filter(key => key.startsWith('taxido.driver.pending.')))).toEqual([]);
    results.B = { passed: true, lostAfterRealCommit: true, active404DoesNotConfirmCompletion: true, reloadNoAutomaticPost: true, originalReceiptOnExplicitReplay: true, posts, invariants: invariants(a) };
    results.C = { passed: true, externalOwnDriverHttpAcceptB: true, replayAWhileBActive: true, bUnchanged: invariants(b), aNoDuplicateAuditOrRelease: true };
    await mutate(admin, `/admin/bookings/${b}/abort`, { reasonCode: 'OTHER' }, 200, 'POST', crypto.randomUUID());
  });
  test('D: I15 role boundaries, suspension, delayed A/B contact and abort removal', async ({ page }) => {
    await browserLogin(page); const a = await accept(page);
    for (const foreign of [admin, customer]) { expect((await foreign.get('/api/v1/drivers/me/active-booking/customer-contact')).status()).toBe(403); await mutate(foreign, `/drivers/me/bookings/${a}/arrive`, undefined, 403); }
    expect((await second.get('/api/v1/drivers/me/active-booking/customer-contact')).status()).toBe(404); await mutate(second, `/drivers/me/bookings/${a}/arrive`, undefined, 404);
    await mutate(admin, `/admin/drivers/${driverId}/suspend`, { reason: 'Synthetic I18 suspension' }, 200); expect((await driver.get('/api/v1/drivers/me/active-booking/customer-contact')).status()).toBe(404); await mutate(driver, `/drivers/me/bookings/${a}/arrive`, undefined, 409);
    await page.getByRole('button', { name: 'Obnoviť aktívnu jazdu', exact: true }).click(); await expect(page.getByText('Synthetic I18', { exact: true })).toHaveCount(0); await expect(page.getByRole('button', { name: 'Potvrdiť príchod', exact: true })).toBeDisabled();
    await mutate(admin, `/admin/drivers/${driverId}/approve`, undefined, 200);
    await mutate(driver, '/drivers/me/presence', { online: true }, 200, 'PATCH');
    let release!: () => void, observed!: () => void; const gate = new Promise<void>(resolve => { release = resolve; }), fetched = new Promise<void>(resolve => { observed = resolve; }); let hold = true;
    await page.route('**/api/v1/drivers/me/active-booking/customer-contact', async route => {
      const actual = await route.fetch(); if (hold) { hold = false; expect((await actual.json()).bookingId).toBe(a); observed(); await gate; } await route.fulfill({ response: actual }).catch(() => {});
    });
    await page.getByRole('button', { name: 'Obnoviť aktívnu jazdu', exact: true }).click(); await fetched;
    await mutate(driver, `/drivers/me/bookings/${a}/arrive`, undefined, 200); await mutate(driver, `/drivers/me/bookings/${a}/start`, undefined, 200); await mutate(driver, `/drivers/me/bookings/${a}/complete`, undefined, 200);
    await mutate(customer, '/customers/me', { lastName: 'I18B', phoneNumber: '+421900000001' }, 200, 'PATCH');
    const b = await booking(), offered = await createOffer(b); await mutate(driver, `/drivers/me/offers/${offered.offerId}/accept`, undefined, 200); await page.getByRole('button', { name: 'Obnoviť aktívnu jazdu', exact: true }).click(); await expect(page.locator('.driver-active-status')).toContainText(b); release();
    const latest = await driver.get('/api/v1/drivers/me/active-booking/customer-contact'); expect((await latest.json()).bookingId).toBe(b); await expect(page.getByText('Synthetic I18B', { exact: true })).toBeVisible(); await expect(page.getByText('Synthetic I18', { exact: true })).toHaveCount(0);
    await mutate(admin, `/admin/bookings/${b}/abort`, { reasonCode: 'OTHER' }, 200, 'POST', crypto.randomUUID()); await page.getByRole('button', { name: 'Obnoviť aktívnu jazdu', exact: true }).click(); await expect(page.getByText('Synthetic I18B', { exact: true })).toHaveCount(0); await expect(page.locator('.driver-active-status')).toHaveCount(0); expect((await driver.get('/api/v1/drivers/me/active-booking/customer-contact')).status()).toBe(404);
    await mutate(customer, '/customers/me', { lastName: 'I18', phoneNumber: '+421900000000' }, 200, 'PATCH');
    results.D = { passed: true, foreignRole: 403, foreignDriver: 404, suspendedContact: 404, suspendedArrive: 409, delayedAContactDiscarded: true, bContactCorrelated: true, afterAbortContact: 404 };
  });
  test('START response loss after commit: explicit replay keeps original timestamp and a single audit', async ({ page }) => {
    await browserLogin(page); const id = await accept(page); await confirmStep(page, 'Potvrdiť príchod'); await expect(page.locator('.driver-active-status')).toContainText('ARRIVED');
    let posts = 0, startedAt: string, committed!: () => void; let holdRead = false; const loss = new Promise<void>(resolve => { committed = resolve; });
    await page.route('**/api/v1/drivers/me/active-booking', route => holdRead ? route.fulfill({ status: 503, json: { status: 503, code: 'DISPATCH_UNAVAILABLE', message: 'Synthetic isolated read outage' } }) : route.continue());
    await page.route(`**/api/v1/drivers/me/bookings/${id}/start`, async route => {
      posts++; const actual = await route.fetch(); expect(actual.status()).toBe(200); const receipt = await actual.json(); expect(invariants(id)).toBe('IN_PROGRESS|1|0|1|1|0|0');
      if (posts === 1) { startedAt = receipt.startedAt; holdRead = true; await route.abort('failed'); committed(); } else { expect(receipt.startedAt).toBe(startedAt); holdRead = false; await route.fulfill({ response: actual }); }
    });
    await confirmStep(page, 'Začať jazdu'); await loss; await expect(page.getByRole('button', { name: 'Zopakovať pôvodný príkaz' })).toBeEnabled(); await expect(page.getByRole('region', { name: 'Nepotvrdený vodičský príkaz' })).toContainText(id); await page.reload(); await expect(page.getByRole('button', { name: 'Zopakovať pôvodný príkaz' })).toBeEnabled(); expect(posts).toBe(1);
    await page.getByRole('button', { name: 'Zopakovať pôvodný príkaz' }).click(); await expect(page.getByRole('heading', { name: 'Server potvrdil začiatok jazdy: IN_PROGRESS.' })).toBeVisible(); expect(posts).toBe(2); expect(invariants(id)).toBe('IN_PROGRESS|1|0|1|1|0|0');
    results.startLoss = { passed: true, lostAfterRealCommit: true, explicitOriginalReplay: true, stableTimestamp: true, singleStartAudit: true, posts };
    await mutate(driver, `/drivers/me/bookings/${id}/complete`, undefined, 200);
  });
});
