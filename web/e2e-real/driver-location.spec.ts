import { test, expect, request, type APIRequestContext, type BrowserContext, type Page } from '@playwright/test';
import { readFile, writeFile, mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';

// Only the device Geolocation source/visibility signal is simulated. All auth and location HTTP responses are Spring.
type Fixture = { password: string; driverEmail: string; adminEmail: string; customerEmail: string; driverId: string; driverAccountId: string; backend: string; database: string; postgresContainerId: string };
type Gps = { emit: (accuracy?: number) => void; deny: () => void; active: () => number; watches: () => number; hidden: boolean };
declare global { interface Window { __ad01Gps: Gps } }
const origin = 'http://127.0.0.1:4190', evidence = fileURLToPath(new URL('../../docs/product/driver-location-evidence/', import.meta.url));
let fixture: Fixture, admin: APIRequestContext, customer: APIRequestContext, driver: APIRequestContext;
const results: Record<string, unknown> = {}, external: string[] = [];
const sql = (query: string) => execFileSync('docker', ['exec', fixture.postgresContainerId, 'psql', '-v', 'ON_ERROR_STOP=1', '-U', 'test_bootstrap', '-d', fixture.database, '-At', '-c', query], { encoding: 'utf8' }).trim();
async function csrf(api: APIRequestContext) {
  const response = await api.get('/api/v1/web/auth/csrf'); expect(response.status()).toBe(200); const metadata = await response.json();
  const cookie = (await api.storageState()).cookies.find(c => c.name === metadata.cookieName); expect(Boolean(cookie)).toBe(true); return { [metadata.headerName]: cookie!.value } as Record<string, string>;
}
async function session(email: string) {
  const api = await request.newContext({ baseURL: origin, timeout: 15_000 });
  expect((await api.post('/api/v1/web/auth/login', { headers: await csrf(api), data: { email, password: fixture.password } })).status()).toBe(204); return api;
}
async function login(page: Page, email: string) {
  await page.goto('/prihlasenie'); await expect(page.getByLabel('Email', { exact: true })).toBeEditable(); await page.getByLabel('Email', { exact: true }).fill(email); await page.getByLabel('Heslo', { exact: true }).fill(fixture.password);
  await page.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click(); await expect(page.locator('.auth-identity')).toHaveText(email);
}
async function prepare(context: BrowserContext) {
  await context.route('**/*', route => { if (new URL(route.request().url()).origin !== origin) { external.push('blocked external origin'); return route.abort(); } return route.continue(); });
  await context.addInitScript(() => {
    const listeners = new Map<number, { success: PositionCallback; failure?: PositionErrorCallback | null }>(); let id = 0;
    window.__ad01Gps = {
      hidden: false, active: () => listeners.size, watches: () => id,
      emit: (accuracy = 10) => { for (const listener of listeners.values()) listener.success({ timestamp: Date.now(), coords: { latitude: 48.123456, longitude: 17.123456, accuracy, altitude: null, altitudeAccuracy: null, speed: null, heading: null, toJSON: () => ({}) }, toJSON: () => ({}) }); },
      deny: () => { for (const listener of [...listeners.values()]) listener.failure?.({ code: 1, message: 'Synthetic permission denial', PERMISSION_DENIED: 1, POSITION_UNAVAILABLE: 2, TIMEOUT: 3 }); },
    };
    Object.defineProperty(navigator, 'geolocation', { configurable: true, value: {
      watchPosition: (success: PositionCallback, failure?: PositionErrorCallback | null) => { listeners.set(++id, { success, failure }); return id; },
      clearWatch: (watch: number) => { listeners.delete(watch); },
    } });
    Object.defineProperty(document, 'hidden', { configurable: true, get: () => window.__ad01Gps.hidden });
  });
}
async function online(page: Page) {
  await page.goto('/vodic'); const current = await (await page.request.get('/api/v1/drivers/me')).json();
  if (!current.online) { const response = page.waitForResponse(r => r.url().endsWith('/drivers/me/presence') && r.request().method() === 'PATCH'); await page.getByRole('button', { name: 'Prejsť ONLINE', exact: true }).click(); expect((await response).status()).toBe(200); }
  await expect(page.getByRole('heading', { name: 'Dostupnosť: ONLINE' })).toBeVisible();
}
async function noStorage(page: Page) { expect(await page.evaluate(() => !/48\.123456|17\.123456|latitude|longitude|accuracyMeters|observedAt/.test(JSON.stringify({ ...sessionStorage, ...localStorage })))).toBe(true); }
test.describe.serial('AD01 real Spring/PostgreSQL/browser with test-only synthetic GPS', () => {
  test.beforeAll(async () => {
    await expect.poll(async () => {
      try { fixture = JSON.parse(await readFile(fileURLToPath(new URL('../../backend/target/ad01-browser-fixture.json', import.meta.url)), 'utf8')); return true; }
      catch { return false; }
    }, { timeout: 60_000, message: 'Isolated AD01 fixture readiness (credentials redacted)' }).toBe(true);
    expect(fixture.backend).toBe('http://127.0.0.1:18136'); expect(fixture.database).toMatch(/^taxido_ad01_[0-9a-f]{8}$/); expect(fixture.postgresContainerId).toMatch(/^[0-9a-f]{64}$/); expect(fixture.driverId).toMatch(/^[0-9a-f-]{36}$/);
    expect(execFileSync('docker', ['inspect', '--format', '{{.Name}}', fixture.postgresContainerId], { encoding: 'utf8' }).trim()).toMatch(/^\/taxido-ad01-postgres-[0-9a-f]{8}$/);
    expect(sql("SELECT max(version::int) FROM taxido.flyway_schema_history WHERE success")).toBe('25'); expect(sql("SELECT count(*) FROM pg_extension WHERE extname='postgis'")).toBe('0');
    admin = await session(fixture.adminEmail); customer = await session(fixture.customerEmail); driver = await session(fixture.driverEmail); await mkdir(evidence, { recursive: true });
  });
  test.beforeEach(async ({ context }) => { await prepare(context); });
  test.afterEach(async ({ browser }, info) => { void browser; results[info.title] = { status: info.status, expectedStatus: info.expectedStatus }; });
  test.afterAll(async () => { for (const api of [admin, customer, driver]) await api?.dispose(); results.externalRequests = external.length; results.executedAt = new Date().toISOString(); results.physicalGpsSmoke = 'NOT PERFORMED — test-only synthetic Geolocation source'; await writeFile(`${evidence}/real-results.json`, JSON.stringify(results, null, 2) + '\n'); });

  test('explicit consent → real PUT → one SQL sample; visibility pause, real freshness expiry, stop and logout/account boundary', async ({ page, context }) => {
    let puts = 0; page.on('request', r => { if (r.url().endsWith('/drivers/me/location') && r.method() === 'PUT') puts++; });
    await login(page, fixture.driverEmail); await online(page); expect(await page.evaluate(() => window.__ad01Gps.watches())).toBe(0); expect(puts).toBe(0);
    await expect(page.getByRole('button', { name: 'Súhlasím a zapnúť zdieľanie GPS', exact: true })).toBeEnabled();
    await page.getByRole('button', { name: 'Súhlasím a zapnúť zdieľanie GPS', exact: true }).click(); expect(await page.evaluate(() => window.__ad01Gps.active())).toBe(1);
    const posted = page.waitForResponse(r => r.url().endsWith('/drivers/me/location') && r.request().method() === 'PUT'); await page.evaluate(() => window.__ad01Gps.emit()); const accepted = await posted; expect(accepted.status()).toBe(200);
    const receipt = await accepted.json(); expect(receipt.driverId).toBe(fixture.driverId); expect(Object.keys(receipt).sort()).toEqual(['driverId', 'expiresAt', 'observedAt', 'receivedAt']);
    expect(Object.keys(accepted.request().postDataJSON()).sort()).toEqual(['accuracyMeters', 'latitude', 'longitude', 'observedAt']); expect(accepted.request().headers()['x-xsrf-token']).toBeTruthy(); expect(accepted.request().headers().authorization).toBeUndefined(); expect(accepted.request().headers()['idempotency-key']).toBeUndefined(); expect(accepted.headers()['cache-control']).toContain('no-store');
    expect((await context.cookies()).some(c => c.name.includes('SESSION') && c.httpOnly)).toBe(true);
    expect(sql(`SELECT count(*) FROM taxido.driver_current_location WHERE driver_id='${fixture.driverId}' AND latitude=48.123456 AND longitude=17.123456 AND accuracy_meters=10 AND observed_at<=received_at+interval '2 seconds'`)).toBe('1');
    await expect(page.getByRole('status').filter({ hasText: 'GPS poloha je dostupná' })).toBeVisible(); await noStorage(page);
    await page.evaluate(() => { window.__ad01Gps.hidden = true; document.dispatchEvent(new Event('visibilitychange')); });
    await expect.poll(() => page.evaluate(() => window.__ad01Gps.active())).toBe(0); const before = puts; await page.evaluate(() => window.__ad01Gps.emit()); expect(puts).toBe(before);
    await page.evaluate(() => { window.__ad01Gps.hidden = false; document.dispatchEvent(new Event('visibilitychange')); });
    await expect.poll(() => page.evaluate(() => window.__ad01Gps.active())).toBe(1); expect(puts).toBe(before);
    const updated = page.waitForResponse(r => r.url().endsWith('/drivers/me/location') && r.request().method() === 'PUT'); await page.evaluate(() => window.__ad01Gps.emit()); expect((await updated).status()).toBe(200); expect(puts).toBe(2);
    await expect.poll(() => sql(`SELECT count(*) FROM taxido.driver_current_location WHERE driver_id='${fixture.driverId}' AND observed_at>now()-interval '30 seconds' AND received_at>now()-interval '30 seconds'`), { timeout: 35_000, intervals: [500, 1000], message: 'Real server freshness expiry' }).toBe('0');
    await expect(page.getByRole('status').filter({ hasText: 'GPS poloha je zastaraná' })).toBeVisible();
    await page.getByRole('button', { name: 'Zastaviť zdieľanie GPS', exact: true }).click(); expect(await page.evaluate(() => window.__ad01Gps.active())).toBe(0);
    await page.getByRole('button', { name: 'Súhlasím a zapnúť zdieľanie GPS', exact: true }).click(); expect(await page.evaluate(() => window.__ad01Gps.active())).toBe(1);
    await page.goto('/prihlasenie'); expect(await page.evaluate(() => window.__ad01Gps.active())).toBe(0);
    const logout = page.waitForResponse(r => r.url().endsWith('/web/auth/logout') && r.request().method() === 'POST'); await page.getByRole('button', { name: 'Odhlásiť sa', exact: true }).click(); expect((await logout).status()).toBe(204); await expect(page.getByLabel('Email', { exact: true })).toBeEditable();
    await login(page, fixture.customerEmail); await page.goto('/vodic'); await expect(page.getByRole('heading', { name: 'Prístup nie je povolený.' })).toBeVisible(); expect(await page.evaluate(() => window.__ad01Gps.watches())).toBe(0); expect(puts).toBe(2); await noStorage(page);
    results.location = { consentRequired: true, httpPut: 200, csrfAndHttpOnly: true, latestRecord: 1, hiddenAndResume: true, noAutomaticReplay: true, freshnessExpiresOnRealServer: true, stopAndAccountBoundary: true, puts, noGpsInStorage: true };
  });
  test('permission denial, server accuracy policy, role/CSRF/identity fields rejected with no GPS disclosure', async ({ page }) => {
    await login(page, fixture.driverEmail); await online(page);
    await page.getByRole('button', { name: 'Súhlasím a zapnúť zdieľanie GPS', exact: true }).click(); await page.evaluate(() => window.__ad01Gps.deny());
    await expect(page.getByRole('status').filter({ hasText: 'GPS je bez povolenia' })).toBeVisible(); expect(await page.evaluate(() => window.__ad01Gps.active())).toBe(0);
    await page.getByRole('button', { name: 'Súhlasím a zapnúť zdieľanie GPS', exact: true }).click();
    const inaccurate = page.waitForResponse(r => r.url().endsWith('/drivers/me/location') && r.request().method() === 'PUT'); await page.evaluate(() => window.__ad01Gps.emit(1000)); expect((await inaccurate).status()).toBe(422);
    await expect(page.getByRole('status').filter({ hasText: 'GPS poloha nie je dostatočne presná' })).toBeVisible();
    const sample = { latitude: 48.123456, longitude: 17.123456, accuracyMeters: 10, observedAt: new Date().toISOString() };
    for (const api of [admin, customer]) expect((await api.put('/api/v1/drivers/me/location', { data: sample, headers: await csrf(api) })).status()).toBe(403);
    expect((await driver.put('/api/v1/drivers/me/location', { data: { ...sample, driverId: fixture.driverId }, headers: await csrf(driver) })).status()).toBe(400);
    expect((await driver.put('/api/v1/drivers/me/location', { data: sample, headers: { 'X-XSRF-TOKEN': 'invalid' } })).status()).toBe(403);
    const queue = await admin.get('/api/v1/admin/dispatch/queue'); expect(queue.status()).toBe(200); expect(/latitude|longitude|accuracyMeters|observedAt/.test(JSON.stringify(await queue.json()))).toBe(false);
    expect(sql(`SELECT count(*) FROM taxido.driver_current_location WHERE driver_id='${fixture.driverId}' AND accuracy_meters=10`)).toBe('1'); await noStorage(page); expect(external).toEqual([]);
    results.security = { permissionDeniedStopsWatch: true, inaccurate: 422, customerAndAdmin: 403, identityField: 400, csrf: 403, noMutationFromDeniedRequests: true, adminGpsDisclosure: false, gpsStorage: false };
  });
});
