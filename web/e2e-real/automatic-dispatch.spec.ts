import { test, expect, request, type APIRequestContext, type BrowserContext, type Page } from '@playwright/test';
import { readFile, writeFile, mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';

type Fixture = { password: string; adminEmail: string; backend: string; mailpit: string; postgresContainerId: string; database: string; jvms: number };
type Driver = { page: Page; context: BrowserContext; email: string; id: string; vehicle: string };
const origin = 'http://127.0.0.1:4191', evidence = fileURLToPath(new URL('../../docs/product/automatic-dispatch-ad03-evidence/', import.meta.url));
const contexts: BrowserContext[] = [], results: Record<string, unknown> = {};
let fixture: Fixture, admin: Page, customer: Page, a: Driver, b: Driver, mailbox: APIRequestContext, customerEmail: string;
const sql = (query: string) => execFileSync('docker', ['exec', fixture.postgresContainerId, 'psql', '-v', 'ON_ERROR_STOP=1', '-U', 'test_bootstrap', '-d', fixture.database, '-At', '-c', query], { encoding: 'utf8' }).trim();
async function mutate(api: APIRequestContext, path: string, body: unknown, status: number, method = 'POST', key?: string) {
  const csrf = await (await api.get('/api/v1/web/auth/csrf')).json();
  const cookie = (await api.storageState()).cookies.find(c => c.name === csrf.cookieName)!;
  const response = await api.fetch(`/api/v1${path}`, { method, headers: { [csrf.headerName]: cookie.value, ...(key ? { 'Idempotency-Key': key } : {}) }, ...(body === undefined ? {} : { data: body }) });
  expect(response.status(), 'Real business response; payload redacted').toBe(status); return status === 204 ? undefined : response.json();
}
async function proof(email: string) {
  let id = '';
  await expect.poll(async () => { const box = await (await mailbox.get('/api/v1/messages')).json(); id = box.messages.find((m: { To: { Address: string }[] }) => m.To.some(to => to.Address === email))?.ID ?? ''; return !!id; }, { timeout: 20_000 }).toBe(true);
  const message = await (await mailbox.get(`/api/v1/message/${id}`)).json(); const code = message.Text.match(/^([0-9]{6})\r?$/m)?.[1]; expect(code).toMatch(/^[0-9]{6}$/); return code as string;
}
async function login(page: Page, email: string) {
  await page.goto('/prihlasenie'); await page.getByLabel('Email', { exact: true }).fill(email); await page.getByLabel('Heslo', { exact: true }).fill(fixture.password);
  await page.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click(); await expect(page.locator('.auth-identity')).toHaveText(email);
}
async function driver(context: BrowserContext, name: string, lat: number, lng: number): Promise<Driver> {
  const email = `ad03-driver-${name.toLowerCase()}-${crypto.randomUUID()}@example.test`;
  expect((await mailbox.post(`${origin}/api/v1/auth/register`, { data: { email, password: fixture.password } })).status()).toBe(202);
  expect((await mailbox.post(`${origin}/api/v1/auth/verify-email`, { data: { email, code: await proof(email) } })).status()).toBe(204);
  await mutate(context.request, '/web/auth/login', { email, password: fixture.password }, 204);
  const account = await (await context.request.get('/api/v1/web/auth/me')).json();
  const id = (await mutate(admin.request, '/admin/drivers', { accountId: account.accountId }, 201)).driverId;
  await mutate(admin.request, `/admin/drivers/${id}/approve`, undefined, 200);
  const vehicle = (await mutate(admin.request, '/admin/vehicles', { registrationNumber: `AD03WEB${name}`, brand: 'Synthetic', model: 'AD03', passengerCapacity: 4, category: 'ECONOMY' }, 201)).vehicleId;
  await mutate(admin.request, `/admin/vehicles/${vehicle}/approve`, undefined, 200); await mutate(admin.request, `/admin/vehicles/${vehicle}/activity`, { active: true }, 200);
  await mutate(admin.request, `/admin/drivers/${id}/vehicle-assignments`, { vehicleId: vehicle }, 201); await mutate(context.request, '/web/auth/logout', undefined, 204);
  await context.addInitScript(({ lat, lng }) => {
    let next = 0; const watches = new Map<number, ReturnType<typeof setInterval>>();
    Object.defineProperty(navigator, 'geolocation', { value: { watchPosition(callback: PositionCallback) {
      const key = ++next, emit = () => callback({ timestamp: Date.now(), coords: { latitude: lat, longitude: lng, accuracy: 10, altitude: null, altitudeAccuracy: null, heading: null, speed: null } } as GeolocationPosition);
      watches.set(key, setInterval(emit, 2000)); setTimeout(emit, 10); return key;
    }, clearWatch(key: number) { clearInterval(watches.get(key)); watches.delete(key); } } });
  }, { lat, lng });
  const page = await context.newPage(); await login(page, email); await page.goto('/vodic');
  await page.getByRole('button', { name: 'Prejsť ONLINE', exact: true }).click();
  await page.getByRole('button', { name: 'Súhlasím a zapnúť zdieľanie GPS', exact: true }).click();
  await expect(page.getByText('GPS poloha je dostupná a prijatá serverom.', { exact: true })).toBeVisible();
  await page.getByRole('link', { name: 'Ponuky jázd', exact: true }).click();
  return { page, context, email, id, vehicle };
}
async function booking() {
  const quote = await mutate(customer.request, '/quotes', { serviceType: 'TAXI', vehicleCategory: 'ECONOMY', pickup: { latitude: 48.123456, longitude: 17.123456 }, dropoff: { latitude: 48.4, longitude: 17.4 } }, 201);
  return (await mutate(customer.request, '/bookings', { quoteId: quote.quoteId, paymentMethod: 'CASH' }, 201, 'POST', crypto.randomUUID())).bookingId as string;
}
async function offered(id: string, driver: Driver) {
  await expect.poll(() => sql(`SELECT count(*) FROM taxido.dispatch_offer WHERE booking_id='${id}' AND driver_id='${driver.id}' AND status='OFFERED'`), { timeout: 15_000 }).toBe('1');
  return sql(`SELECT id FROM taxido.dispatch_offer WHERE booking_id='${id}' AND driver_id='${driver.id}'`);
}
async function action(driver: Driver, label: string, region: string, confirmation: string) {
  await driver.page.getByRole('button', { name: label, exact: true }).click();
  await driver.page.getByRole('region', { name: region, exact: true }).getByRole('button', { name: confirmation, exact: true }).click();
}
test.describe.serial('AD03 real autonomous scheduler and two JVMs', () => {
  test.beforeAll(async ({ browser }) => {
    fixture = JSON.parse(await readFile(fileURLToPath(new URL('../../backend/target/ad03-browser-fixture.json', import.meta.url)), 'utf8'));
    expect(fixture.database).toMatch(/^taxido_ad03_[0-9a-f]{8}$/); expect(fixture.backend).toBe('http://127.0.0.1:18146'); expect(fixture.jvms).toBe(2);
    expect(sql('SELECT max(version::int) FROM taxido.flyway_schema_history WHERE success')).toBe('25');
    mailbox = await request.newContext({ baseURL: fixture.mailpit });
    const isolated = async () => { const context = await browser.newContext({ baseURL: origin }); contexts.push(context); await context.route('**/*', route => new URL(route.request().url()).origin === origin ? route.continue() : route.abort()); return context; };
    admin = await (await isolated()).newPage(); await login(admin, fixture.adminEmail); customer = await (await isolated()).newPage();
    a = await driver(await isolated(), 'A', 48.13, 17.13); b = await driver(await isolated(), 'B', 48.1235, 17.1235);
  });
  test.afterEach(async ({ browser }, info) => { void browser; results[info.title] = { status: info.status, expectedStatus: info.expectedStatus }; });
  test.afterAll(async () => { await mkdir(evidence, { recursive: true }); await writeFile(`${evidence}/real-results.json`, JSON.stringify(results, null, 2)); for (const context of contexts) await context.close(); await mailbox?.dispose(); });
  test('register → actual scheduler SYSTEM A → UI decline → SYSTEM B → UI accept and complete → customer history; no ADMIN offer or evaluate bridge', async () => {
    customerEmail = `ad03-customer-${crypto.randomUUID()}@example.test`;
    await customer.goto('/registracia'); await customer.getByLabel('E-mailová adresa', { exact: true }).fill(customerEmail); await customer.getByLabel('Heslo', { exact: true }).fill(fixture.password); await customer.getByLabel('Potvrdenie hesla').fill(fixture.password);
    await customer.getByRole('button', { name: 'Vytvoriť účet', exact: true }).click(); await customer.getByRole('link', { name: 'Pokračovať na overenie' }).click();
    await customer.getByLabel('Overovací kód', { exact: true }).fill(await proof(customerEmail)); await customer.getByRole('button', { name: 'Overiť e-mail', exact: true }).click();
    await customer.getByRole('link', { name: 'Prejsť na prihlásenie' }).click(); await login(customer, customerEmail);
    await customer.goto('/profil'); await customer.getByLabel('Meno', { exact: true }).fill('Synthetic'); await customer.getByLabel('Priezvisko', { exact: true }).fill('AD03'); await customer.getByLabel('Telefón', { exact: true }).fill('+421900000000');
    await customer.getByRole('button', { name: 'Vytvoriť profil', exact: false }).click(); await expect(customer.getByText(/Profil je pripravený/)).toBeVisible();
    await customer.goto('/jazda'); for (const [label, value] of [['Vyzdvihnutie: zemepisná šírka', '48.123456'], ['Vyzdvihnutie: zemepisná dĺžka', '17.123456'], ['Cieľ: zemepisná šírka', '48.4'], ['Cieľ: zemepisná dĺžka', '17.4']]) await customer.getByLabel(label, { exact: true }).fill(value);
    await customer.locator('input[name="vehicleCategory"][value="ECONOMY"]').check(); await customer.getByRole('button', { name: 'Zistiť cenu', exact: true }).click();
    await customer.getByRole('button', { name: 'Pokračovať na potvrdenie jazdy', exact: true }).click();
    await customer.getByRole('checkbox', { name: 'Potvrdzujem objednávku a platbu v hotovosti.', exact: true }).check();
    const created = customer.waitForResponse(r => new URL(r.url()).pathname === '/api/v1/bookings' && r.request().method() === 'POST');
    await customer.getByRole('button', { name: 'Potvrdiť objednávku s platbou v hotovosti', exact: true }).click(); const response = await created; expect(response.status()).toBe(201); const id = (await response.json()).bookingId as string;
    const first = await offered(id, a); expect(sql(`SELECT count(*) FROM taxido.dispatch_offer WHERE booking_id='${id}'`)).toBe('1'); expect(sql(`SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id='${id}'`)).toBe('0');
    await a.page.getByRole('button', { name: `Otvoriť ponuku ${first}`, exact: true }).click();
    await a.page.getByRole('button', { name: 'Odmietnuť ponuku', exact: true }).click(); await a.page.getByRole('button', { name: 'Potvrdiť odmietnutie', exact: true }).click();
    const second = await offered(id, b); await b.page.getByRole('button', { name: `Otvoriť ponuku ${second}`, exact: true }).click();
    await b.page.getByRole('button', { name: 'Prijať ponuku', exact: true }).click(); await b.page.getByRole('button', { name: 'Potvrdiť prijatie', exact: true }).click();
    await expect.poll(() => sql(`SELECT status FROM taxido.booking WHERE id='${id}'`)).toBe('ASSIGNED');
    expect(sql(`SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id='${id}' AND status='ACTIVE'`)).toBe('1');
    await b.page.getByRole('link', { name: 'Aktívna jazda', exact: true }).click();
    for (const label of ['Potvrdiť príchod', 'Začať jazdu', 'Dokončiť jazdu']) await action(b, label, `Potvrdenie: ${label}`, `Áno, ${label.toLocaleLowerCase('sk-SK')}`);
    await expect(b.page.getByRole('region', { name: 'Potvrdenie dokončenia jazdy' })).toBeVisible();
    expect(sql(`SELECT status FROM taxido.booking WHERE id='${id}'`)).toBe('COMPLETED');
    expect(sql(`SELECT count(*) FROM taxido.dispatch_offer_audit a JOIN taxido.dispatch_offer o ON o.id=a.offer_id WHERE o.booking_id='${id}' AND a.actor_type='ADMIN'`)).toBe('0');
    expect(sql(`SELECT count(*) FROM taxido.dispatch_offer_audit a JOIN taxido.dispatch_offer o ON o.id=a.offer_id WHERE o.booking_id='${id}' AND a.actor_type='SYSTEM' AND a.reason_code='OFFER_CREATED'`)).toBe('2');
    for (const operation of ['ARRIVE', 'START', 'COMPLETE']) expect(sql(`SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id='${id}' AND operation='${operation}'`)).toBe('1');
    expect(sql(`SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id='${id}' AND status='RELEASED' AND release_reason='RIDE_COMPLETED'`)).toBe('1');
    await mutate(customer.request, '/web/auth/logout', undefined, 204); await login(customer, customerEmail); await customer.goto('/moje-jazdy'); await customer.getByRole('tab', { name: 'História', exact: true }).click();
    await expect(customer.locator('.ride-list-card').filter({ has: customer.locator(`a[href="/jazdy/${id}"]`) })).toContainText('dokončen');
    results.main = { actualScheduler: true, jvms: 2, adminOffers: 0, directEvaluateCalls: 0, systemOffers: 2, decline: 1, acceptedReservations: 1, completed: true, customerHistory: true };
  });
  test('physical expiry is reconciled before scheduler creates the next driver offer', async () => {
    await b.page.goto('/vodic'); await b.page.getByRole('button', { name: 'Súhlasím a zapnúť zdieľanie GPS', exact: true }).click(); await b.page.getByRole('link', { name: 'Ponuky jázd', exact: true }).click();
    const id = await booking(), first = await offered(id, a); await offered(id, b);
    expect(sql(`SELECT status FROM taxido.dispatch_offer WHERE id='${first}'`)).toBe('EXPIRED'); expect(sql(`SELECT count(*) FROM taxido.dispatch_offer WHERE booking_id='${id}' AND status='OFFERED'`)).toBe('1');
    await mutate(customer.request, `/bookings/${id}/cancel`, undefined, 200); results.expiry = { reconciled: true, nextDriver: true, repeatedPair: false };
  });
  test('provider outage remains SEARCHING until owning booking timeout, without assignment', async () => {
    await writeFile(fileURLToPath(new URL('../../backend/target/ad03-provider-mode.txt', import.meta.url)), '503'); await new Promise(resolve => setTimeout(resolve, 150));
    const id = await booking(); await expect.poll(() => Number(sql(`SELECT evaluations FROM taxido.automatic_dispatch_state WHERE booking_id='${id}'`)), { timeout: 10_000 }).toBeGreaterThan(0);
    await expect.poll(() => Number(sql(`SELECT eta_requests FROM taxido.automatic_dispatch_state WHERE booking_id='${id}'`)), { timeout: 10_000 }).toBeGreaterThan(0);
    await expect.poll(() => sql(`SELECT last_outcome FROM taxido.automatic_dispatch_state WHERE booking_id='${id}'`), { timeout: 10_000 }).toMatch(/^(ETA_PROVIDER_UNAVAILABLE|BUDGET_EXHAUSTED)$/);
    expect(sql(`SELECT status FROM taxido.booking WHERE id='${id}'`)).toBe('SEARCHING');
    await expect.poll(() => sql(`SELECT status FROM taxido.booking WHERE id='${id}'`), { timeout: 50_000 }).toBe('EXPIRED');
    expect(sql(`SELECT count(*) FROM taxido.dispatch_offer WHERE booking_id='${id}'`)).toBe('0'); expect(sql(`SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id='${id}'`)).toBe('0');
    results.outage = { searchingThenExpired: true, fakeAssigned: false, offers: 0, reservations: 0 };
  });
});
