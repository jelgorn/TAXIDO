import { test, expect, request, type APIRequestContext, type BrowserContext, type Page } from '@playwright/test';
import { readFile, writeFile, mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';

// Gate B. Every business response is from Spring; interception only discards a committed COMPLETE response.
type Fixture = { password: string; adminEmail: string; adminAccountId: string; backend: string; mailpit: string; postgresContainerId: string; database: string };
type Driver = { email: string; accountId: string; driverId: string; vehicleId: string; api: APIRequestContext; context: BrowserContext; page: Page };
const origin = 'http://127.0.0.1:4189', uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const evidence = fileURLToPath(new URL('../../docs/product/full-ride-evidence/', import.meta.url));
const results: Record<string, unknown> = {}, contexts: BrowserContext[] = [], apis: APIRequestContext[] = [], external: string[] = [];
let fixture: Fixture, admin: Page, customer: Page, secondCustomer: BrowserContext, one: Driver, two: Driver, mailpit: APIRequestContext;
let customerEmail: string, owner: string;
const sql = (query: string) => execFileSync('docker', ['exec', fixture.postgresContainerId, 'psql', '-v', 'ON_ERROR_STOP=1', '-U', 'test_bootstrap', '-d', fixture.database, '-At', '-c', query], { encoding: 'utf8' }).trim();
async function csrf(api: APIRequestContext) {
  const response = await api.get('/api/v1/web/auth/csrf', { timeout: 10_000 }); expect(response.status()).toBe(200);
  const metadata = await response.json(), cookies = (await api.storageState()).cookies.filter(cookie => cookie.name === metadata.cookieName);
  expect(cookies).toHaveLength(1); return { [metadata.headerName]: cookies[0].value } as Record<string, string>;
}
async function mutate(api: APIRequestContext, path: string, body: unknown, expected: number, method = 'POST', key?: string) {
  const response = await api.fetch(`/api/v1${path}`, { method, timeout: 20_000, headers: { ...await csrf(api), ...(key ? { 'Idempotency-Key': key } : {}) }, ...(body === undefined ? {} : { data: body }) });
  const errorCode = response.status() === expected ? '' : String((await response.json()).code);
  expect(response.status(), `${method} ${path}: ${errorCode} (payload redacted)`).toBe(expected);
  return expected === 204 ? undefined : response.json();
}
async function code(email: string) {
  let id = '';
  await expect.poll(async () => {
    const response = await mailpit.get('/api/v1/messages'); expect(response.status()).toBe(200);
    const box = await response.json() as { messages: { ID: string; To: { Address: string }[] }[] };
    id = box.messages.find(message => message.To.some(recipient => recipient.Address === email))?.ID ?? '';
    return Boolean(id);
  }, { timeout: 20_000, message: 'Isolated SMTP delivery deadline (proof redacted)' }).toBe(true);
  const message = await (await mailpit.get(`/api/v1/message/${id}`)).json() as { Text: string; Subject: string };
  expect(message.Subject === 'TAXIDO – Overenie e-mailovej adresy').toBe(true);
  await expect.poll(() => sql(`SELECT count(*) FROM taxido.identity_email_verification v JOIN taxido.identity_account a ON a.id=v.account_id WHERE a.email_normalized='${email}' AND v.last_sent_at IS NOT NULL`), { timeout: 10_000, message: 'Scheduled SMTP delivery confirmation' }).toBe('1');
  const proof = message.Text.match(/^([0-9]{6})\r?$/m)?.[1] ?? '';
  expect(/^[0-9]{6}$/.test(proof)).toBe(true); return proof;
}
async function register(api: APIRequestContext, email: string) {
  // A separate cookie-free runner context for public provisioning; no offline activation.
  expect((await mailpit.post(`${origin}/api/v1/auth/register`, { data: { email, password: fixture.password } })).status()).toBe(202);
  const proof = await code(email);
  expect((await mailpit.post(`${origin}/api/v1/auth/verify-email`, { data: { email, code: proof } })).status()).toBe(204);
  await mutate(api, '/web/auth/login', { email, password: fixture.password }, 204);
  const me = await (await api.get('/api/v1/web/auth/me')).json(); expect(me.roles).toEqual(['CUSTOMER']); return me.accountId as string;
}
async function login(page: Page, email: string) {
  await page.goto('/prihlasenie'); await expect(page.getByLabel('Email', { exact: true })).toBeEditable({ timeout: 15_000 });
  await page.getByLabel('Email', { exact: true }).fill(email); await page.getByLabel('Heslo', { exact: true }).fill(fixture.password);
  await page.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click(); await expect(page.locator('.auth-identity')).toHaveText(email);
}
async function onboard(context: BrowserContext, page: Page, index: number): Promise<Driver> {
  const email = `i19-driver-${index}-${crypto.randomUUID()}@example.test`, accountId = await register(context.request, email);
  const driver = await mutate(admin.request, '/admin/drivers', { accountId }, 201);
  const me = await (await context.request.get('/api/v1/web/auth/me')).json(); expect(me.roles).toContain('DRIVER');
  const driverId = driver.driverId as string; expect(driverId).toMatch(uuid);
  await mutate(admin.request, `/admin/drivers/${driverId}/approve`, undefined, 200);
  const vehicle = await mutate(admin.request, '/admin/vehicles', { registrationNumber: `I19TEST${index}`, brand: 'Synthetic', model: 'I19', passengerCapacity: 4, category: 'ECONOMY' }, 201);
  const vehicleId = vehicle.vehicleId as string; expect(vehicleId).toMatch(uuid);
  await mutate(admin.request, `/admin/vehicles/${vehicleId}/approve`, undefined, 200);
  await mutate(admin.request, `/admin/vehicles/${vehicleId}/activity`, { active: true }, 200);
  await mutate(admin.request, `/admin/drivers/${driverId}/vehicle-assignments`, { vehicleId }, 201);
  await mutate(context.request, '/web/auth/logout', undefined, 204); // DRIVER UI performs its own password login.
  const api = await request.newContext({ baseURL: origin, timeout: 20_000 }); apis.push(api);
  await mutate(api, '/web/auth/login', { email, password: fixture.password }, 204);
  return { email, accountId, driverId, vehicleId, api, context, page };
}
async function online(driver: Driver) {
  await login(driver.page, driver.email); await driver.page.goto('/vodic');
  await expect(driver.page.getByText(driver.driverId, { exact: true })).toBeVisible();
  await expect(driver.page.getByText(driver.vehicleId, { exact: true })).toBeVisible();
  await expect(driver.page.getByText('APPROVED', { exact: true })).toHaveCount(2);
  const posted = driver.page.waitForResponse(r => new URL(r.url()).pathname === '/api/v1/drivers/me/presence' && r.request().method() === 'PATCH');
  await driver.page.getByRole('button', { name: 'Prejsť ONLINE', exact: true }).click();
  const response = await posted; expect(response.status()).toBe(200); expect((await response.json()).online).toBe(true);
  await expect(driver.page.getByRole('heading', { name: 'Dostupnosť: ONLINE' })).toBeVisible();
}
function privateProjection(value: unknown) {
  // Do not include a failing raw DTO in reporter output.
  expect(/Synthetic|\+421|latitude|longitude|phoneNumber|firstName|lastName|customerContact|stops/.test(JSON.stringify(value))).toBe(false);
}
async function noSensitiveStorage(page: Page) {
  const clean = await page.evaluate(() => {
    const values = [JSON.stringify({ ...localStorage }), JSON.stringify({ ...sessionStorage })].join();
    return !/Synthetic|\+421|48\.123456|17\.123456|48\.2234567|17\.2234567|48\.423456|17\.423456|phoneNumber|latitude|longitude|accessToken|refreshToken/.test(values);
  }); expect(clean).toBe(true);
}
function counts(id: string) {
  expect(id).toMatch(uuid);
  return sql(`SELECT (SELECT status FROM taxido.booking WHERE id='${id}'),
    (SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id='${id}' AND status='ACTIVE'),
    (SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id='${id}' AND status='RELEASED'),
    (SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id='${id}' AND operation='ARRIVE'),
    (SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id='${id}' AND operation='START'),
    (SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id='${id}' AND operation='COMPLETE'),
    (SELECT count(*) FROM taxido.dispatch_capacity_release_audit WHERE booking_id='${id}' AND reason_code='RIDE_COMPLETED')`);
}
function completedInvariants(id: string, driver: Driver) {
  expect(counts(id)).toBe('COMPLETED|0|1|1|1|1|1');
  const facts = sql(`SELECT
    (SELECT count(*) FROM taxido.booking WHERE id='${id}' AND owner_account_id='${owner}'),
    (SELECT count(*) FROM taxido.booking_creation_idempotency WHERE booking_id='${id}'),
    (SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id='${id}' AND operation='CREATE' AND actor_account_id='${owner}'),
    (SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id='${id}' AND operation='ASSIGN' AND actor_driver_id='${driver.driverId}'),
    (SELECT count(*) FROM taxido.dispatch_offer_audit a JOIN taxido.dispatch_offer o ON o.id=a.offer_id WHERE o.booking_id='${id}' AND a.actor_type='ADMIN' AND a.actor_account_id='${fixture.adminAccountId}' AND a.reason_code='OFFER_CREATED'),
    (SELECT count(*) FROM taxido.dispatch_offer_audit a JOIN taxido.dispatch_offer o ON o.id=a.offer_id WHERE o.booking_id='${id}' AND a.actor_type='DRIVER' AND a.actor_driver_id='${driver.driverId}' AND a.reason_code='DRIVER_ACCEPTED'),
    (SELECT count(*) FROM taxido.dispatch_capacity_reservation r JOIN taxido.dispatch_offer o ON o.id=r.accepted_offer_id
      JOIN taxido.booking b ON b.id=r.booking_id WHERE b.id='${id}' AND o.status='ACCEPTED' AND o.driver_id=r.driver_id AND o.vehicle_id=r.vehicle_id
      AND r.driver_id='${driver.driverId}' AND r.vehicle_id='${driver.vehicleId}' AND b.created_at<=r.created_at AND r.created_at<=b.arrived_at
      AND b.arrived_at<=b.started_at AND b.started_at<=b.completed_at AND b.completed_at=r.released_at),
    (SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE (driver_id='${driver.driverId}' OR vehicle_id='${driver.vehicleId}') AND status='ACTIVE')`);
  expect(facts).toBe('1|1|1|1|1|1|1|0'); return { lifecycle: counts(id), receiptsOwnershipTimesCapacity: facts };
}
async function booking() {
  const quote = await mutate(customer.request, '/quotes', { serviceType: 'TAXI', vehicleCategory: 'ECONOMY', pickup: { latitude: 48.123456, longitude: 17.123456 }, stops: [{ latitude: 48.2234567, longitude: 17.2234567 }], dropoff: { latitude: 48.423456, longitude: 17.423456 } }, 201);
  const value = await mutate(customer.request, '/bookings', { quoteId: quote.quoteId, paymentMethod: 'CASH' }, 201, 'POST', crypto.randomUUID()); expect(value.bookingId).toMatch(uuid); return value.bookingId as string;
}
async function offer(id: string, driver: Driver) { return mutate(admin.request, '/admin/dispatch/offers', { bookingId: id, driverId: driver.driverId }, 201); }
async function acceptUI(driver: Driver, offerId: string, id: string) {
  await driver.page.goto('/vodic/ponuky'); await driver.page.getByRole('button', { name: `Otvoriť ponuku ${offerId}` }).click();
  const detail = await driver.context.request.get(`/api/v1/drivers/me/offers/${offerId}`); expect(detail.status()).toBe(200); expect((await detail.json()).actionable).toBe(true);
  await driver.page.getByRole('button', { name: 'Prijať ponuku', exact: true }).click();
  const posted = driver.page.waitForResponse(r => r.url().endsWith(`/${offerId}/accept`) && r.request().method() === 'POST');
  await driver.page.getByRole('button', { name: 'Potvrdiť prijatie', exact: true }).click();
  const response = await posted; expect(response.status()).toBe(200); const receipt = await response.json();
  expect(receipt).toMatchObject({ bookingId: id, acceptedOfferId: offerId, driverId: driver.driverId, vehicleId: driver.vehicleId, status: 'ASSIGNED' });
  await expect(driver.page.locator('.driver-active-status')).toContainText(id); await driver.page.getByRole('link', { name: 'Aktívna jazda', exact: true }).click();
  await expect(driver.page.getByText('Synthetic I19', { exact: true })).toBeVisible();
}
async function step(page: Page, label: string) {
  await page.getByRole('button', { name: label, exact: true }).click();
  await page.getByRole('region', { name: `Potvrdenie: ${label}`, exact: true }).getByRole('button', { name: `Áno, ${label.toLocaleLowerCase('sk-SK')}`, exact: true }).click();
}
async function lifecycle(driver: Driver, id: string, operation: string, label: string) {
  const posted = driver.page.waitForResponse(r => r.url().endsWith(`/${id}/${operation}`) && r.request().method() === 'POST');
  await step(driver.page, label); const response = await posted; expect(response.status()).toBe(200);
  expect(response.request().postData()).toBeNull(); expect(response.request().headers()['idempotency-key']).toBeUndefined();
  expect(response.request().headers().authorization).toBeUndefined(); expect(response.request().headers()['x-xsrf-token']).toBeTruthy();
  expect(response.headers()['cache-control']).toContain('no-store'); return response.json();
}

test.describe.serial('I19 Gate B — real customer → dispatch → driver', () => {
  test.beforeAll(async ({ browser }) => {
    fixture = JSON.parse(await readFile(fileURLToPath(new URL('../../backend/target/i19-browser-fixture.json', import.meta.url)), 'utf8'));
    expect(fixture.database).toMatch(/^taxido_i19_[0-9a-f]{8}$/); expect(fixture.postgresContainerId).toMatch(/^[0-9a-f]{64}$/);
    expect(fixture.backend).toBe('http://127.0.0.1:18126'); expect(fixture.mailpit).toBe('http://127.0.0.1:18128');
    expect(execFileSync('docker', ['inspect', '--format', '{{.Name}}', fixture.postgresContainerId], { encoding: 'utf8' }).trim()).toMatch(/^\/taxido-i19-postgres-[0-9a-f]{8}$/);
    expect(sql('SELECT max(version::int) FROM taxido.flyway_schema_history WHERE success')).toBe('23');
    expect(Number(sql("SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND usename='taxido_app'"))).toBeGreaterThan(0);
    const isolated = async () => {
      const context = await browser.newContext({ baseURL: origin }); contexts.push(context);
      context.setDefaultTimeout(15_000); context.setDefaultNavigationTimeout(20_000);
      await context.route('**/*', route => { if (new URL(route.request().url()).origin !== origin) { external.push('blocked external origin'); return route.abort(); } return route.continue(); }); return context;
    };
    mailpit = await request.newContext({ baseURL: fixture.mailpit, timeout: 10_000 });
    admin = await (await isolated()).newPage(); await login(admin, fixture.adminEmail);
    customer = await (await isolated()).newPage(); secondCustomer = await isolated();
    await register(secondCustomer.request, `i19-other-${crypto.randomUUID()}@example.test`);
    const first = await isolated(), second = await isolated();
    one = await onboard(first, await first.newPage(), 1); two = await onboard(second, await second.newPage(), 2);
    await mkdir(evidence, { recursive: true });
    results.infrastructure = { flyway: 'V1–V23', runtime: 'taxido_app verified', routing: 'local isolated Google Routes HTTP stub', smtp: 'fresh Mailpit and scheduled production delivery worker', offlineBootstrap: 'first ADMIN identity/password only', separateBrowserContexts: 5 };
  });
  test.afterEach(async ({ browser }, info) => { void browser; results[info.title] = { status: info.status, expectedStatus: info.expectedStatus }; });
  test.afterAll(async () => {
    results.externalRequests = external.length;
    results.executedAt = new Date().toISOString();
    for (const context of contexts) await context.close(); for (const api of apis) await api.dispose(); await mailpit?.dispose();
    await writeFile(`${evidence}/real-results.json`, JSON.stringify(results, null, 2) + '\n');
  });

  test('one integrated UI scenario: register → SMTP verify → profile → quote → CASH → ADMIN offer → accept → arrive → start → complete → history', async () => {
    customerEmail = `i19-customer-${crypto.randomUUID()}@example.test`;
    const publicCredentials: boolean[] = [];
    customer.on('request', req => { if (new URL(req.url()).pathname.startsWith('/api/v1/auth/')) publicCredentials.push(Boolean(req.headers().cookie || req.headers().authorization)); });
    await customer.goto('/registracia'); await customer.getByLabel('E-mailová adresa', { exact: true }).fill(customerEmail);
    await customer.getByLabel('Heslo', { exact: true }).fill(fixture.password); await customer.getByLabel('Potvrdenie hesla').fill(fixture.password);
    const registered = customer.waitForResponse(r => r.url().endsWith('/auth/register'));
    await customer.getByRole('button', { name: 'Vytvoriť účet', exact: true }).click(); expect((await registered).status()).toBe(202);
    expect(sql(`SELECT state FROM taxido.identity_account WHERE email_normalized='${customerEmail}'`)).toBe('PENDING_VERIFICATION');
    expect(sql(`SELECT count(*) FROM taxido.identity_email_verification v JOIN taxido.identity_account a ON a.id=v.account_id WHERE a.email_normalized='${customerEmail}' AND v.consumed_at IS NULL`)).toBe('1');
    await customer.getByRole('link', { name: 'Pokračovať na overenie' }).click();
    await customer.getByLabel('Overovací kód', { exact: true }).fill(await code(customerEmail));
    const verified = customer.waitForResponse(r => r.url().endsWith('/auth/verify-email'));
    await customer.getByRole('button', { name: 'Overiť e-mail', exact: true }).click(); expect((await verified).status()).toBe(204);
    expect(sql(`SELECT a.state FROM taxido.identity_account a JOIN taxido.identity_email_verification v ON v.account_id=a.id WHERE a.email_normalized='${customerEmail}' AND v.consumed_at IS NOT NULL AND v.last_sent_at IS NOT NULL`)).toBe('ACTIVE');
    expect(publicCredentials).toEqual([false, false]);
    await customer.getByRole('link', { name: 'Prejsť na prihlásenie' }).click(); await login(customer, customerEmail);
    const me = await (await customer.request.get('/api/v1/web/auth/me')).json(); expect(me.roles).toEqual(['CUSTOMER']); owner = me.accountId; expect(owner).toMatch(uuid);
    await customer.goto('/profil'); await customer.getByLabel('Meno', { exact: true }).fill('Synthetic'); await customer.getByLabel('Priezvisko', { exact: true }).fill('I19'); await customer.getByLabel('Telefón', { exact: true }).fill('+421900000000');
    await customer.getByRole('button', { name: 'Vytvoriť profil', exact: false }).click(); await expect(customer.getByText(/Profil je pripravený/)).toBeVisible();
    const profile = await (await customer.request.get('/api/v1/customers/me')).json(); expect(profile.accountId).toBe(owner);
    await customer.goto('/jazda'); await customer.getByRole('button', { name: 'Pridať zastávku', exact: false }).click();
    for (const [label, value] of [['Vyzdvihnutie: zemepisná šírka', '48.123456'], ['Vyzdvihnutie: zemepisná dĺžka', '17.123456'], ['Zastávka 1: zemepisná šírka', '48.2234567'], ['Zastávka 1: zemepisná dĺžka', '17.2234567'], ['Cieľ: zemepisná šírka', '48.423456'], ['Cieľ: zemepisná dĺžka', '17.423456']]) await customer.getByLabel(label, { exact: true }).fill(value);
    await customer.locator('input[name="vehicleCategory"][value="ECONOMY"]').check();
    const quoted = customer.waitForResponse(r => new URL(r.url()).pathname === '/api/v1/quotes' && r.request().method() === 'POST');
    await customer.getByRole('button', { name: 'Zistiť cenu', exact: true }).click(); const quoteResponse = await quoted; expect(quoteResponse.status()).toBe(201); const quote = await quoteResponse.json();
    expect(quote.currency).toBe('EUR'); expect(quote.ownerAccountId).toBe(owner); expect(quote.route.distanceMeters).toBe(2000);
    await expect(customer.locator('.quote-total')).toContainText('2,46');
    await customer.getByRole('button', { name: 'Pokračovať na potvrdenie jazdy' }).click(); await customer.getByRole('checkbox', { name: 'Potvrdzujem objednávku a platbu v hotovosti.' }).check();
    const posted = customer.waitForResponse(r => new URL(r.url()).pathname === '/api/v1/bookings' && r.request().method() === 'POST');
    await customer.getByRole('button', { name: 'Potvrdiť objednávku s platbou v hotovosti' }).click(); const created = await posted; expect(created.status()).toBe(201);
    const booked = await created.json(), id = booked.bookingId as string, key = created.request().headers()['idempotency-key']; expect(id).toMatch(uuid); expect(key).toMatch(uuid);
    expect(created.request().postDataJSON()).toEqual({ quoteId: quote.quoteId, paymentMethod: 'CASH' }); expect(booked.price.grossTotal).toBe(quote.breakdown.grossTotal); expect(booked.status).toBe('SEARCHING');
    await expect(customer).toHaveURL(`/jazdy/${id}`);
    expect((await mutate(customer.request, '/bookings', { quoteId: quote.quoteId, paymentMethod: 'CASH' }, 201, 'POST', key)).bookingId).toBe(id);
    await online(one); await online(two);
    await admin.goto('/admin/dispecing');
    const queue = await (await admin.request.get('/api/v1/admin/dispatch/queue')).json(); privateProjection(queue); expect(queue.items.some((item: { bookingId: string }) => item.bookingId === id)).toBe(true);
    await admin.getByRole('button', { name: `Vybrať objednávku ${id}`, exact: true }).click();
    const candidates = await (await admin.request.get(`/api/v1/admin/dispatch/queue/${id}/candidates`)).json(); privateProjection(candidates);
    expect(candidates.items.some((item: { driverId: string }) => item.driverId === one.driverId)).toBe(true);
    await admin.getByRole('button', { name: `Vybrať vodiča ${one.driverId}`, exact: true }).click();
    const offered = admin.waitForResponse(r => r.url().endsWith('/admin/dispatch/offers') && r.request().method() === 'POST');
    await admin.getByRole('button', { name: 'Odoslať ponuku', exact: true }).click(); const offerResponse = await offered; expect(offerResponse.status()).toBe(201);
    const receipt = await offerResponse.json(); privateProjection(receipt); expect(receipt.status).toBe('OFFERED');
    const replay = await mutate(admin.request, '/admin/dispatch/offers', { bookingId: id, driverId: one.driverId }, 200); expect(replay.offerId).toBe(receipt.offerId);
    await acceptUI(one, receipt.offerId, id); expect(counts(id)).toBe('ASSIGNED|1|0|0|0|0|0');
    await customer.reload(); await expect(customer.locator('.booking-status')).toHaveText('Vodič bol priradený.');
    const assignment = await customer.request.get(`/api/v1/bookings/${id}/assignment`); expect(assignment.status()).toBe(200); expect((await assignment.json()).driverId).toBe(one.driverId);
    const active = await (await one.page.request.get('/api/v1/drivers/me/active-booking')).json();
    expect(active).toMatchObject({ bookingId: id, driverId: one.driverId, vehicleId: one.vehicleId, status: 'ASSIGNED', stops: booked.stops });
    await expect(one.page.getByRole('heading', { name: 'Medzizastávka 1', exact: true })).toBeVisible();
    await expect(one.page.getByText('Zemepisná šírka: 48.2234567', { exact: false })).toBeVisible();
    await expect(one.page.getByRole('link', { name: '+421900000000', exact: true })).toBeVisible();
    expect((await (await one.page.request.get('/api/v1/drivers/me/active-booking/customer-contact')).json()).bookingId).toBe(id);
    await noSensitiveStorage(customer); await noSensitiveStorage(admin); await noSensitiveStorage(one.page);
    expect((await one.context.cookies()).some(cookie => cookie.name.includes('SESSION') && cookie.httpOnly && cookie.sameSite === 'Lax')).toBe(true);
    const arrived = await lifecycle(one, id, 'arrive', 'Potvrdiť príchod'); await expect(one.page.locator('.driver-active-status')).toContainText('ARRIVED');
    expect(await mutate(one.api, `/drivers/me/bookings/${id}/arrive`, undefined, 200)).toEqual(arrived);
    const started = await lifecycle(one, id, 'start', 'Začať jazdu'); await expect(one.page.locator('.driver-active-status')).toContainText('IN_PROGRESS');
    expect(await mutate(one.api, `/drivers/me/bookings/${id}/start`, undefined, 200)).toEqual(started);
    await mutate(one.api, `/drivers/me/bookings/${id}/arrive`, undefined, 409);
    const completed = await lifecycle(one, id, 'complete', 'Dokončiť jazdu'); expect(completed).toMatchObject({ bookingId: id, driverId: one.driverId, vehicleId: one.vehicleId, status: 'COMPLETED', completed: true });
    expect(Date.parse(completed.arrivedAt)).toBeLessThanOrEqual(Date.parse(completed.startedAt)); expect(Date.parse(completed.startedAt)).toBeLessThanOrEqual(Date.parse(completed.completedAt));
    await expect(one.page.getByRole('region', { name: 'Potvrdenie dokončenia jazdy' })).toContainText(id);
    expect(await mutate(one.api, `/drivers/me/bookings/${id}/complete`, undefined, 200)).toEqual(completed);
    await expect(one.page.getByRole('region', { name: 'Potvrdenie dokončenia jazdy' })).toContainText(id); await expect(one.page.getByText('Synthetic I19', { exact: true })).toHaveCount(0);
    await expect(one.page.getByRole('link', { name: '+421900000000', exact: true })).toHaveCount(0);
    expect((await one.page.request.get('/api/v1/drivers/me/active-booking')).status()).toBe(404); expect((await one.page.request.get('/api/v1/drivers/me/active-booking/customer-contact')).status()).toBe(404);
    expect((await customer.request.get(`/api/v1/bookings/${id}/assignment`)).status()).toBe(404);
    const detail = await (await customer.request.get(`/api/v1/bookings/${id}`)).json(); expect(detail.status).toBe('COMPLETED'); expect(detail.completedAt).toBe(completed.completedAt);
    await customer.goto('/prihlasenie');
    const loggedOut = customer.waitForResponse(r => r.url().endsWith('/web/auth/logout') && r.request().method() === 'POST');
    await customer.getByRole('button', { name: 'Odhlásiť sa', exact: true }).click(); expect((await loggedOut).status()).toBe(204);
    await expect(customer.getByLabel('Email', { exact: true })).toBeEditable(); await login(customer, customerEmail);
    await customer.goto('/moje-jazdy'); await customer.getByRole('tab', { name: 'História', exact: true }).click();
    const card = customer.locator('.ride-list-card').filter({ has: customer.locator(`a[href="/jazdy/${id}"]`) }); await expect(card).toContainText('dokončen');
    await card.getByRole('link', { name: 'Zobraziť detail', exact: false }).click(); await expect(customer.locator('.booking-status')).toContainText('dokončen');
    results.integratedScenario = { passed: true, uiRegistration: 202, workerSmtpDelivered: true, uiVerification: 204, publicCredentialsOmitted: true, customerRole: true, serverQuote: true, uiCashBooking: 201, uiAdminOffer: 201, pairReplay: 200, uiDriverAccept: 200, uiLifecycle: ['ARRIVED', 'IN_PROGRESS', 'COMPLETED'], reloginServerHistory: true, sql: completedInvariants(id, one) };
    expect(external).toEqual([]);
  });

  test('real role/ownership/CSRF boundaries, live suspension and session revocation without automatic business replay', async () => {
    const id = await booking(), offered = await offer(id, one); await acceptUI(one, offered.offerId, id);
    expect((await customer.request.get('/api/v1/admin/dispatch/queue')).status()).toBe(403);
    await mutate(customer.request, '/admin/dispatch/offers', { bookingId: id, driverId: two.driverId }, 403);
    expect(sql(`SELECT count(*) FROM taxido.dispatch_offer WHERE booking_id='${id}'`)).toBe('1');
    for (const api of [customer.request, admin.request]) await mutate(api, `/drivers/me/bookings/${id}/arrive`, undefined, 403);
    expect((await one.page.request.get(`/api/v1/bookings/${id}`)).status()).toBe(404);
    expect((await secondCustomer.request.get(`/api/v1/bookings/${id}`)).status()).toBe(404);
    expect((await secondCustomer.request.get(`/api/v1/bookings/${id}/assignment`)).status()).toBe(404);
    expect((await two.page.request.get('/api/v1/drivers/me/active-booking/customer-contact')).status()).toBe(404);
    expect((await two.page.request.get(`/api/v1/drivers/me/offers/${offered.offerId}`)).status()).toBe(404);
    expect((await one.page.request.post(`/api/v1/drivers/me/bookings/${id}/arrive`, { headers: { 'X-XSRF-TOKEN': 'invalid' } })).status()).toBe(403);
    const anonymous = await request.newContext({ baseURL: origin });
    try {
      expect((await anonymous.get('/api/v1/drivers/me/active-booking')).status()).toBe(401);
      const denied = await anonymous.post(`/api/v1/drivers/me/bookings/${id}/arrive`, { headers: await csrf(anonymous) });
      expect(denied.status()).toBe(403); expect((await denied.json()).code).toBe('CSRF_INVALID');
    } finally { await anonymous.dispose(); }
    expect(counts(id)).toBe('ASSIGNED|1|0|0|0|0|0');
    await mutate(admin.request, `/admin/drivers/${one.driverId}/suspend`, { reason: 'Synthetic I19 entitlement boundary' }, 200);
    expect((await one.page.request.get('/api/v1/drivers/me/active-booking/customer-contact')).status()).toBe(404);
    await mutate(one.api, `/drivers/me/bookings/${id}/arrive`, undefined, 409);
    await one.page.getByRole('button', { name: 'Obnoviť aktívnu jazdu', exact: true }).click(); await expect(one.page.getByText('Synthetic I19', { exact: true })).toHaveCount(0);
    await mutate(admin.request, `/admin/drivers/${one.driverId}/approve`, undefined, 200);
    await one.page.reload(); await expect(one.page.getByText('Synthetic I19', { exact: true })).toBeVisible();
    await mutate(one.page.request, '/web/auth/logout', undefined, 204);
    expect((await one.page.request.get('/api/v1/web/auth/me')).status()).toBe(401);
    let posts = 0; one.page.on('request', req => { if (req.url().endsWith(`/${id}/arrive`) && req.method() === 'POST') posts++; });
    const denied = one.page.waitForResponse(r => r.url().endsWith(`/${id}/arrive`) && r.request().method() === 'POST');
    await step(one.page, 'Potvrdiť príchod'); const rejected = await denied; expect(rejected.status()).toBe(403); expect((await rejected.json()).code).toBe('CSRF_INVALID');
    await expect(one.page.getByText('Synthetic I19', { exact: true })).toHaveCount(0);
    await expect(one.page.getByRole('heading', { name: 'Vodičský prístup je pozastavený.' })).toBeVisible(); expect(posts).toBe(1); expect(counts(id)).toBe('ASSIGNED|1|0|0|0|0|0');
    await mutate(admin.request, `/admin/bookings/${id}/abort`, { reasonCode: 'OTHER' }, 200, 'POST', crypto.randomUUID());
    results.security = { customerAdminDenied: 403, customerAndAdminLifecycleDenied: 403, foreignOwnerAndDriver: 404, wrongCsrf: 403, anonymousGet: 401, anonymousUnsafe: 403, suspendedContact: 404, suspendedLifecycle: 409, revokedSessionMe: 401, revokedSessionUnsafe: 403, browserBusinessPosts: posts, noUnauthorizedMutation: true };
  });

  test('competing offers and post-commit COMPLETE loss: reload does not POST; original replay cannot alter a new ride', async () => {
    // Suspension clears presence; restore it through the real driver endpoint for this focused scenario.
    await mutate(one.api, '/drivers/me/presence', { online: true }, 200, 'PATCH');
    // The security scenario deliberately retains an unconfirmed intent; the other DRIVER has clean UI storage.
    const winner = two, competitor = one;
    const a = await booking(), first = await offer(a, winner), second = await offer(a, competitor);
    await acceptUI(winner, first.offerId, a);
    await mutate(competitor.api, `/drivers/me/offers/${second.offerId}/accept`, undefined, 409);
    expect(sql(`SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id='${a}' AND status='ACTIVE' AND driver_id='${winner.driverId}'`)).toBe('1');
    expect(counts(a)).toBe('ASSIGNED|1|0|0|0|0|0');
    await lifecycle(winner, a, 'arrive', 'Potvrdiť príchod'); await expect(winner.page.locator('.driver-active-status')).toContainText('ARRIVED');
    await lifecycle(winner, a, 'start', 'Začať jazdu'); await expect(winner.page.locator('.driver-active-status')).toContainText('IN_PROGRESS');
    let posts = 0, original: unknown, committed!: () => void; const loss = new Promise<void>(resolve => { committed = resolve; });
    await winner.page.route(`**/api/v1/drivers/me/bookings/${a}/complete`, async route => {
      posts++; const actual = await route.fetch(); expect(actual.status()).toBe(200); const receipt = await actual.json(); expect(counts(a)).toBe('COMPLETED|0|1|1|1|1|1');
      if (posts === 1) { original = receipt; await route.abort('failed'); committed(); }
      else { expect(receipt).toEqual(original); await route.fulfill({ response: actual }); }
    });
    await step(winner.page, 'Dokončiť jazdu'); await loss;
    await expect(winner.page.getByRole('button', { name: 'Zopakovať pôvodný príkaz' })).toBeEnabled();
    expect((await winner.page.request.get('/api/v1/drivers/me/active-booking')).status()).toBe(404);
    await expect(winner.page.getByRole('region', { name: 'Potvrdenie dokončenia jazdy' })).toHaveCount(0);
    await noSensitiveStorage(winner.page); await winner.page.reload();
    await expect(winner.page.getByRole('button', { name: 'Zopakovať pôvodný príkaz' })).toBeEnabled(); expect(posts).toBe(1);
    const b = await booking(), offered = await offer(b, winner); await mutate(winner.api, `/drivers/me/offers/${offered.offerId}/accept`, undefined, 200);
    await winner.page.getByRole('button', { name: 'Obnoviť aktívnu jazdu', exact: true }).click(); await expect(winner.page.locator('.driver-active-status')).toContainText(b);
    await winner.page.getByRole('button', { name: 'Zopakovať pôvodný príkaz' }).click();
    await expect(winner.page.getByRole('region', { name: 'Potvrdenie dokončenia jazdy' })).toContainText(a); await expect(winner.page.locator('.driver-active-status')).toContainText(b);
    expect(posts).toBe(2); expect(counts(a)).toBe('COMPLETED|0|1|1|1|1|1'); expect(counts(b)).toBe('ASSIGNED|1|0|0|0|0|0');
    await noSensitiveStorage(winner.page); await mutate(admin.request, `/admin/bookings/${b}/abort`, { reasonCode: 'OTHER' }, 200, 'POST', crypto.randomUUID());
    results.concurrencyAndLoss = { twoRealOffers: true, firstAccept: 200, secondAccept: 409, oneActiveReservation: true, responseDiscardedAfterCommit: true, active404DoesNotConfirm: true, reloadNoPost: true, originalReceiptOnReplay: true, completePosts: posts, newRideUnaffected: true, completionSql: counts(a) };
    expect(external).toEqual([]);
  });
});
