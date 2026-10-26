import { test, expect } from '@playwright/test';
import { readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';

test.skip(process.env.TAXIDO_REAL_QUOTES_E2E !== 'yes', 'Requires the explicitly started isolated I06 Spring/PostgreSQL fixture.');

test('real Spring HTTP/PostgreSQL/browser quote using a local Google Routes stub and isolated tariff', async ({ page, context }) => {
  const fixture = JSON.parse(await readFile(fileURLToPath(new URL('../../backend/target/i06-browser-fixture.json', import.meta.url)), 'utf8')) as { email: string; password: string; accountId: string };
  expect(fixture.email).toBe('i06-customer@example.test');
  const external: string[] = [], bookings: string[] = [];
  await context.route('**/*', route => {
    if (new URL(route.request().url()).origin !== 'http://127.0.0.1:4174') { external.push(route.request().url()); return route.abort(); }
    if (new URL(route.request().url()).pathname.startsWith('/api/v1/bookings')) { bookings.push(route.request().method()); return route.abort(); }
    return route.continue();
  });
  await page.goto('/prihlasenie');
  await page.getByLabel('Email', { exact: true }).fill(fixture.email); await page.getByLabel('Heslo', { exact: true }).fill(fixture.password);
  await page.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click(); await expect(page.locator('.auth-identity')).toHaveText(fixture.email);
  await page.locator('.header-action').click();
  for (const [label, value] of [['Vyzdvihnutie: zemepisná šírka', '48.1'], ['Vyzdvihnutie: zemepisná dĺžka', '17.1'], ['Cieľ: zemepisná šírka', '48.4'], ['Cieľ: zemepisná dĺžka', '17.4']]) await page.getByLabel(label, { exact: true }).fill(value);
  const posted = page.waitForResponse(response => new URL(response.url()).pathname === '/api/v1/quotes' && response.request().method() === 'POST');
  await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click(); const response = await posted;
  expect(response.status()).toBe(201); const quote = await response.json();
  expect(quote.ownerAccountId).toBe(fixture.accountId); expect(quote.route.provider).toMatch(/^google_[0-9a-f]{32}$/);
  expect(quote.route.distanceMeters).toBe(1000); expect(quote.route.durationSeconds).toBe(60); expect(quote.breakdown.grossTotal).toBe(1.23);
  await expect(page.locator('.quote-total')).toContainText('1,23');
  await expect(page.getByRole('link', { name: 'doplňte zákaznícky profil' })).toBeVisible();
  const read = page.waitForResponse(response => new URL(response.url()).pathname === `/api/v1/quotes/${quote.quoteId}`);
  await page.getByRole('button', { name: 'Overiť ponuku', exact: true }).click(); const saved = await read;
  expect(saved.status()).toBe(200); expect(await saved.json()).toEqual(quote);
  const csrfDenied = await page.evaluate(async () => (await fetch('/api/v1/quotes', { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': 'wrong' }, body: '{}' })).status);
  expect(csrfDenied).toBe(403);
  for (const width of [375, 1440]) {
    await page.setViewportSize({ width, height: 960 }); await page.getByRole('heading', { level: 1 }).focus();
    await page.screenshot({ path: fileURLToPath(new URL(`../../docs/product/google-routes-evidence/real-spring-quote-${width}.png`, import.meta.url)), fullPage: true });
  }
  expect(external).toEqual([]); expect(bookings).toEqual([]);
});
