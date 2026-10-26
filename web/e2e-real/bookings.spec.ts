import { test, expect } from '@playwright/test';
import { readFile, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';

test.skip(process.env.TAXIDO_REAL_BOOKINGS_E2E !== 'yes', 'Requires the explicit disposable Spring/PostgreSQL/Google Routes stub fixture.');

test('real customer profile, quote, CASH booking, DB proof, replay and cancel through cookie HTTP', async ({ page, context }) => {
  const fixture = JSON.parse(await readFile(fileURLToPath(new URL('../../backend/target/i06-browser-fixture.json', import.meta.url)), 'utf8')) as { email: string; password: string; accountId: string; postgresContainerId: string; database: string };
  expect(fixture.email).toBe('i06-customer@example.test'); expect(fixture.database).toBe('taxido_i06_browser_test'); expect(fixture.postgresContainerId).toMatch(/^[0-9a-f]{64}$/);
  const external: string[] = [], forbidden: string[] = [];
  await context.route('**/*', route => {
    const url = new URL(route.request().url());
    if (url.origin !== 'http://127.0.0.1:4174') { external.push(url.origin); return route.abort(); }
    if (/\/api\/v1\/(driver|admin|dispatch)/.test(url.pathname)) { forbidden.push(url.pathname); return route.abort(); }
    return route.continue();
  });
  await page.goto('/prihlasenie'); await page.getByLabel('Email', { exact: true }).fill(fixture.email); await page.getByLabel('Heslo', { exact: true }).fill(fixture.password);
  await page.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click(); await expect(page.locator('.auth-identity')).toHaveText(fixture.email);
  await page.goto('/profil'); await page.getByLabel('Meno', { exact: true }).fill('Isolated'); await page.getByLabel('Priezvisko', { exact: true }).fill('Customer'); await page.getByLabel('Telefón', { exact: true }).fill('+421905123456');
  await page.getByRole('button', { name: 'Vytvoriť profil', exact: false }).click(); await expect(page.getByText(/Profil je pripravený/)).toBeVisible();
  await page.goto('/jazda');
  for (const [label, value] of [['Vyzdvihnutie: zemepisná šírka', '48.1'], ['Vyzdvihnutie: zemepisná dĺžka', '17.1'], ['Cieľ: zemepisná šírka', '48.4'], ['Cieľ: zemepisná dĺžka', '17.4']]) await page.getByLabel(label, { exact: true }).fill(value);
  await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click(); await expect(page.locator('.quote-total')).toContainText('1,23');
  await page.getByRole('button', { name: 'Pokračovať na potvrdenie jazdy' }).click(); await page.getByRole('checkbox', { name: 'Potvrdzujem objednávku a platbu v hotovosti.' }).check();
  const posted = page.waitForResponse(response => new URL(response.url()).pathname === '/api/v1/bookings' && response.request().method() === 'POST');
  await page.getByRole('button', { name: 'Potvrdiť objednávku s platbou v hotovosti' }).click(); const created = await posted;
  expect(created.status()).toBe(201); const booking = await created.json(), request = created.request(), body = request.postDataJSON(), key = request.headers()['idempotency-key'];
  expect(Object.keys(body).sort()).toEqual(['paymentMethod', 'quoteId']); expect(body.paymentMethod).toBe('CASH'); expect(key).toMatch(/^[0-9a-f-]{36}$/);
  expect(booking.bookingId).toMatch(/^[0-9a-f-]{36}$/); expect(booking.status).toBe('SEARCHING');
  await expect(page).toHaveURL(`/jazdy/${booking.bookingId}`); await expect(page.locator('.booking-status')).toContainText('čaká na pridelenie');
  const sql = (query: string) => execFileSync('docker', ['exec', fixture.postgresContainerId, 'psql', '-U', 'test_bootstrap', '-d', fixture.database, '-At', '-c', query], { encoding: 'utf8' }).trim();
  const id = booking.bookingId as string;
  expect(sql(`SELECT count(*) FROM taxido.booking WHERE id='${id}' AND status='SEARCHING' AND payment_method='CASH'`)).toBe('1');
  expect(sql(`SELECT count(*) FROM taxido.booking_creation_idempotency WHERE booking_id='${id}'`)).toBe('1');
  const replay = () => page.evaluate(async ({ body, key }) => {
    const metadata = await (await fetch('/api/v1/web/auth/csrf')).json();
    const cookie = document.cookie.split(';').map(value => value.trim()).find(value => value.startsWith(`${metadata.cookieName}=`))!;
    const response = await fetch('/api/v1/bookings', { method: 'POST', headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key, [metadata.headerName]: cookie.slice(metadata.cookieName.length + 1) }, body: JSON.stringify(body) });
    return { status: response.status, value: await response.json() };
  }, { body, key });
  const same = await replay(); expect(same.status).toBe(201); expect(same.value.bookingId).toBe(id);
  const csrfDenied = await page.evaluate(async id => (await fetch(`/api/v1/bookings/${id}/cancel`, { method: 'POST', headers: { 'X-XSRF-TOKEN': 'wrong' } })).status, id); expect(csrfDenied).toBe(403);
  for (const colorScheme of ['light', 'dark'] as const) for (const width of [375, 1440]) {
    await page.setViewportSize({ width, height: 960 }); await page.emulateMedia({ colorScheme });
    await page.screenshot({ path: fileURLToPath(new URL(`../../docs/product/web-booking-evidence/real-spring-detail-${width}-${colorScheme}.png`, import.meta.url)), fullPage: true });
  }
  const cancelled = page.waitForResponse(response => new URL(response.url()).pathname === `/api/v1/bookings/${id}` && response.request().method() === 'GET');
  await page.getByRole('button', { name: 'Zrušiť objednávku', exact: true }).click(); await page.getByRole('button', { name: 'Áno, zrušiť objednávku' }).click();
  expect((await (await cancelled).json()).status).toBe('CANCELLED'); await expect(page.locator('.booking-status')).toContainText('zrušená');
  const historical = await replay(); expect(historical.status).toBe(201); expect(historical.value.status).toBe('SEARCHING');
  await page.getByRole('button', { name: 'Overiť aktuálny stav' }).click(); await expect(page.locator('.booking-status')).toContainText('zrušená');
  const counts = sql(`SELECT (SELECT count(*) FROM taxido.booking WHERE id='${id}'), (SELECT count(*) FROM taxido.booking_creation_idempotency WHERE booking_id='${id}'), (SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id='${id}' AND operation='CREATE'), (SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id='${id}' AND operation='CANCEL'), (SELECT count(*) FROM taxido.booking_stop WHERE booking_id='${id}'), (SELECT status FROM taxido.booking WHERE id='${id}')`);
  expect(counts).toBe('1|1|1|1|2|CANCELLED'); expect(external).toEqual([]); expect(forbidden).toEqual([]);
  await writeFile(fileURLToPath(new URL('../../docs/product/web-booking-evidence/real-results.json', import.meta.url)), JSON.stringify({ scenario: 'Disposable Spring/PostgreSQL/local Google Routes stub; synthetic tariff', bookings: 1, receipts: 1, createAudits: 1, cancelAudits: 1, stops: 2, finalStatus: 'CANCELLED', historicalReceiptStatus: historical.value.status, csrfDenied, externalRequests: external.length, forbiddenRequests: forbidden.length }, null, 2) + '\n');
});
